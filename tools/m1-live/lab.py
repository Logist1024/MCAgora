"""Spigot 26.1.2 isolated acceptance runner. Never target an existing server directory."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import queue
import re
import selectors
import shutil
import socket
import sqlite3
import subprocess
import threading
import time
import uuid
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[2]
TOOLS = Path(__file__).resolve().parent
HOST = '127.0.0.1'


def port():
    with socket.socket() as s:
        s.bind((HOST, 0))
        return s.getsockname()[1]


def require(value, reason):
    if not value:
        raise AssertionError(reason)
    return value


def until(fn, label, timeout=12):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        result = fn()
        if result:
            return result
        time.sleep(.08)
    raise AssertionError('timeout: ' + label)


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


class Lab:
    def __init__(self, args):
        self.server = args.server.resolve(strict=True)
        self.plugin = args.plugin.resolve(strict=True)
        self.work = args.output.resolve()
        require(not self.work.is_relative_to(ROOT), 'use a new directory outside the project')
        self.work.mkdir(mode=0o700, parents=True, exist_ok=False)
        self.mc = port()
        self.http = port()
        require(self.mc != self.http, 'pick distinct test ports')
        self.checks = []
        self.report = {'server_sha256': sha(self.server), 'plugin_sha256': sha(self.plugin),
                       'host': HOST, 'game_port': self.mc, 'http_port': self.http, 'checks': self.checks}
        self.proc = None
        self.last = None

    def passed(self, case, **evidence):
        item = {'case': case, **evidence}
        self.checks.append(item)
        (self.work / 'results.json').write_text(json.dumps(self.report, ensure_ascii=False, indent=2) + '\n')
        print('PASS', json.dumps(item, ensure_ascii=False), flush=True)

    def fresh(self, name):
        self.folder = self.work / name
        self.folder.mkdir()
        self.profile = self.folder / 'plugins/McAgora/profiles/test'
        self.db = self.profile / 'mcagora.db'
        (self.folder / 'plugins').mkdir()
        shutil.copyfile(self.plugin, self.folder / 'plugins/McAgora.jar')
        (self.folder / 'eula.txt').write_text('eula=true\n')
        (self.folder / 'server.properties').write_text(f'''server-ip={HOST}
server-port={self.mc}
level-name=world
level-type=minecraft:flat
generator-settings={{"biome":"minecraft:plains","layers":[{{"block":"minecraft:bedrock","height":1}},{{"block":"minecraft:dirt","height":2}},{{"block":"minecraft:grass_block","height":1}}]}}
level-seed=104729
generate-structures=false
online-mode=false
enforce-secure-profile=false
enable-rcon=false
enable-query=false
management-server-enabled=false
max-players=5
view-distance=3
simulation-distance=3
spawn-protection=0
allow-nether=false
allow-flight=true
difficulty=easy
motd=M1 isolated lab
''')
        (self.folder / 'bukkit.yml').write_text('settings:\n  allow-end: false\n  connection-throttle: -1\n')
        metrics = self.folder / 'plugins/bStats'
        metrics.mkdir()
        (metrics / 'config.yml').write_text('enabled: false\n')
        self.profile.mkdir(parents=True)
        with ZipFile(self.plugin) as jar:
            cfg = jar.read('config.yml').decode().replace('port: 8080', f'port: {self.http}')
        require('bind: "127.0.0.1"' in cfg and f'port: {self.http}' in cfg, 'loopback config expected')
        (self.profile / 'config.yml').write_text(cfg)

    def change(self, before, after, file='config.yml'):
        path = self.profile / file
        text = path.read_text()
        require(text.count(before) == 1, 'test fixture expected unique field ' + before)
        path.write_text(text.replace(before, after))

    def install_probe(self):
        # Compiled separately, never in McAgora.jar; only needed to control timing or internal-only operations.
        classes=self.work/'probe-classes'
        classes.mkdir()
        with ZipFile(self.server) as src:
            api=next(path for path in src.namelist() if '/spigot-api-' in path and path.endswith('.jar'))
            api=src.extract(api, self.work/'api')
        subprocess.run(['javac','-proc:none','-cp',os.pathsep.join([str(self.plugin),api]),'-d',str(classes),
                        str(TOOLS/'M1Probe.java')],check=True)
        (classes/'plugin.yml').write_text('''name: M1Probe
version: 1
main: local.M1Probe
api-version: '26.1'
depend: [McAgora]
commands:
  m1probe:
    description: Console-only acceptance harness
''')
        (self.folder/'M1-LAB-ONLY').touch(exist_ok=False)
        subprocess.run(['jar','cf',str(self.folder/'plugins/M1Probe.jar'),'-C',str(classes),'.'],check=True)

    def probe(self, action):
        self.command('m1probe '+action)
        return self.wait('PROBE_OK '+action, 8)

    def start(self, name, ok=True, web=True):
        require(self.proc is None, 'server already started')
        require(sha(self.folder/'plugins/McAgora.jar')==self.report['plugin_sha256'], 'snapshot changed')
        log = self.work / (name + '.log')
        self.lines = queue.Queue()
        self.last = log
        self.proc = subprocess.Popen(['java', '-Xms256m', '-Xmx1050m', '-XX:ActiveProcessorCount=2',
            '--enable-native-access=ALL-UNNAMED', '-Dmcagora.profile=test', '-Djava.net.preferIPv4Stack=true',
            '-Duser.home=' + str(self.work), '-jar', str(self.server), '--nogui', '--nojline'],
            cwd=self.folder, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
            text=True, encoding='utf-8', errors='replace', bufsize=1)
        def record(stream):
            with log.open('x', encoding='utf-8') as f:
                for line in stream:
                    safe = re.sub('[a-fA-F0-9]{48,}', '[redacted]', line)
                    f.write(safe)
                    f.flush()
                    self.lines.put(safe)
            self.lines.put(None)
        self.reader = threading.Thread(target=record, args=(self.proc.stdout,), daemon=True)
        self.reader.start()
        self.wait('Done (', 150)
        output = log.read_text()
        require('Spigot version 4632-Spigot-566f972-690a402 (MC: 26.1.2)' in output, 'wrong server version')
        require(f'{HOST}:{self.mc}' in output, 'unexpected server bind')
        require(('McAgora enabled on' in output) == ok, 'unexpected plugin activation: ' + name)
        if ok:
            require(self.db.is_file(), 'test database missing')
            require(not (self.folder / 'plugins/McAgora/mcagora.db').exists(), 'production data path touched')
            require(self.sql('select max(version) from schema_version') == 5, 'schema version')
        else:
            require('启动失败' in output and 'Disabling McAgora' in output, 'failure must be visible')
        require(('网页服务已启动' in output) == (ok and web), 'unexpected Web activation')
        self.passed(name, enabled=ok, web=ok and web, probe=(self.folder/'plugins/M1Probe.jar').exists())

    def command(self, line):
        require('\n' not in line, 'one console command at a time')
        self.proc.stdin.write(line + '\n')
        self.proc.stdin.flush()

    def wait(self, text, timeout=12):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            try:
                line = self.lines.get(timeout=max(.01, end - time.monotonic()))
            except queue.Empty:
                break
            if line is None:
                raise RuntimeError('server exited: ' + self.last.name)
            if text in line:
                return line
        raise TimeoutError(f'{self.last.name}: {text}')

    def sql(self, statement, *values):
        con = sqlite3.connect(self.db.as_uri() + '?mode=ro', uri=True, timeout=3)
        try:
            row = con.execute(statement, values).fetchone()
            return row[0] if row else None
        finally:
            con.close()

    def stop(self, check=True):
        p = self.proc
        if not p:
            return
        try:
            if p.poll() is None:
                self.command('stop')
                p.wait(timeout=60)
        except subprocess.TimeoutExpired:
            p.kill()
            p.wait()
            raise
        finally:
            self.reader.join(5)
            self.proc = None
        if not check:
            return
        require(p.returncode == 0 and 'McAgora disabled' in self.last.read_text(), 'unclean plugin shutdown')
        for number in [self.mc, self.http]:
            with socket.socket() as s:
                require(s.connect_ex((HOST, number)) != 0, 'listener survived shutdown')
        if self.db.exists():
            require(self.sql('PRAGMA integrity_check') == 'ok', 'integrity check')
            require(self.sql('PRAGMA foreign_key_check') is None, 'foreign key check')
        self.passed('stop-' + self.last.stem, exit=p.returncode, listeners=0)

    def interrupt_owned_server(self):
        require(self.proc and self.proc.poll() is None and self.folder.parent == self.work
                and (self.folder/'M1-LAB-ONLY').is_file(), 'not a lab process')
        self.proc.kill()  # Only the child started here; never terminate by port, pattern or external pid.
        require(self.proc.wait(10) == -9, 'expected controlled SIGKILL')
        self.reader.join(5)
        self.proc = None
        self.passed('interrupted-after-save',exit=-9)


def smoke(lab):
    lab.fresh('smoke')
    lab.start('fresh')
    lab.command('version McAgora')
    lab.wait('McAgora version 0.7.0-SNAPSHOT')
    lab.stop()


def failures(lab):
    lab.fresh('faults')
    for name, field, wrong, reason in [('invalid-file', 'file: mcagora.db', 'file: ../bad.db', 'storage.file'),
                                       ('missing-world', 'name: world ', 'name: no_such_world ', 'land.world.name')]:
        lab.change(field, wrong)
        lab.start(name, ok=False)
        require(reason in lab.last.read_text() and not lab.db.exists(), 'must fail before opening storage')
        lab.stop()
        lab.change(wrong, field)
    # A schema collision in this newly generated throwaway database must abort all migrations.
    with sqlite3.connect(lab.db) as c:
        c.execute('CREATE TABLE wallet_ops(collision INTEGER)')
    lab.start('migration-failure', ok=False)
    require('Schema 迁移失败' in lab.last.read_text(), 'migration result not checked')
    require(lab.sql("SELECT count(*) FROM sqlite_master WHERE name='players'") == 0, 'partial schema')
    lab.command('balance')
    lab.command('list')
    lab.wait('players online')
    require('plugin is disabled' in lab.last.read_text(), 'command not blocked after migration failure')
    lab.passed('migration-aborted', partial_schema=False, balance_blocked=True)
    lab.stop()
    with sqlite3.connect(lab.db) as c:
        c.execute('DROP TABLE wallet_ops')
    with socket.socket() as in_use:
        in_use.bind((HOST, lab.http))
        lab.start('web-bind-failure', web=False)
        require('网页服务启动失败' in lab.last.read_text(), 'no web alert')
        lab.command('web token')
        lab.wait('网页服务未启用')
        lab.stop()
    lab.start('after-repair')
    lab.stop()


class Clients:
    def __init__(self, lab):
        self.lab = lab
        self.node = subprocess.Popen(['node', str(TOOLS/'client.cjs'), str(lab.mc), str(lab.http)],
            cwd=lab.work, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True, bufsize=1)

    def call(self, who, op, *args):
        self.node.stdin.write(json.dumps(dict(name='M1Test'+who,op=op,args=args))+'\n')
        self.node.stdin.flush()
        with selectors.DefaultSelector() as sel:
            sel.register(self.node.stdout, selectors.EVENT_READ)
            require(sel.select(35), 'client timeout: ' + op)
        line = self.node.stdout.readline()
        require(line.startswith('{'), 'invalid response from client: ' + op)
        answer = json.loads(line)
        if 'error' in answer:
            raise RuntimeError(f'{who} {op}: ' + answer['error'])
        return answer['result']

    def join(self, who, mobile=False):
        require(self.call(who, 'join')['protocol'] == 775, 'protocol mismatch')
        self.call(who, 'command', 'balance', '钱包：可用')
        ui = self.call(who, 'login', mobile)
        require('M1Test'+who in ui['name'] and '冻结' in ui['overview'], 'summary not rendered')
        self.lab.passed('login-'+who, width=ui['width'], protocol=775, wallet=ui['overview'])

    def api(self, who, path, body=None, code=None):
        r = self.call(who, 'api', '/api/' + path, body)
        if code:
            require(not r['ok'] and r['error'] == code, (path, code, r.get('error')))
        else:
            require(r['ok'], (path, r.get('error')))
        return r

    def bag(self, who):
        return {i['slot']:i for i in self.api(who, 'inventory')['slots']}

    def expect(self, who, slot, material, qty):
        def check():
            item = self.bag(who).get(slot)
            if not qty:
                return not item
            return item if item and item['material'] == material and item['amount'] == qty else None
        return until(check, f'{who} slot {slot}: {material} x{qty}', 5)

    def balance(self, who):
        summary = self.api(who, 'summary')
        cached = self.api(who, 'me')['balance']
        stored = self.lab.sql('SELECT balance_cents FROM players WHERE name=?', 'M1Test'+who)
        require(summary['availableCents'] == cached == stored, 'wallet/cache mismatch')
        return stored

    def set_slot(self, who, slot, material, qty=1):
        target = 'hotbar.'+str(slot) if slot < 9 else 'inventory.'+str(slot-9)
        self.lab.command(f'item replace entity M1Test{who} {target} with {material} {qty}')

    def two_step(self, who, module, **payload):
        confirm = self.api(who, module+'/preview', payload)['confirmToken']
        return self.api(who, module+'/execute', {**payload, 'confirmToken':confirm})

    def open_button(self, who, title, slot, material):
        def ready():
            w = self.call(who,'window')
            return w and title in w['title'] and len(w['items']) > slot and (w['items'][slot] or {}).get('type') == material
        until(ready, 'menu ' + title + ' / ' + material, 6)
        self.call(who,'click',slot)

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        if self.node.poll() is None:
            try:
                self.call('A', 'exit')
                self.node.wait(8)
            finally:
                if self.node.poll() is None:
                    self.node.kill()
                    self.node.wait()


def player(lab):
    lab.fresh('players')
    lab.start('players')
    with Clients(lab) as clients:
        clients.join('A')
        clients.join('B', True)
        result = clients.call('A','api','/api/summary')
        require(result['online'] and result['availableCents']==0, 'unexpected balance')
        clients.call('A','command','checkin','签到成功')
        buy = clients.call('A','shopUI')
        require(buy['ok'], 'failed browser purchase')
        until(lambda:lab.sql("SELECT COUNT(*) FROM delivery_receipts WHERE state='DONE'")==1,'browser delivery')
        clients.expect('A',0,'BREAD',1)
        require(clients.balance('A') == 1500, 'browser purchase price')
        lab.passed('browser-purchase',pending=buy['pendingId'],balance=1500,bread=1)
        visible=clients.call('A','displayedBalance')
        require(visible=='15.00 金币','post-purchase header expected 15.00, got '+visible)
        clients.set_slot('B',0,'bread',3)
        clients.expect('B',0,'BREAD',3)
        result=clients.call('B','mobileSale')
        require(result['ok'] and result['removed']==1,'mobile form')
        clients.expect('B',0,'BREAD',2)
        require(clients.balance('B')==300 and clients.call('B','displayedBalance')=='3.00 金币','mobile balance')
        lab.passed('desktop-and-touch',desktop=visible,mobile='3.00 金币',mobile_removed=1)
    lab.stop()


def opid():
    return str(uuid.uuid4())


def assets(lab):
    lab.fresh('assets')
    lab.change('checkin-reward: 20.00', 'checkin-reward: 6000.00')
    with ZipFile(lab.plugin) as jar:
        (lab.profile/'special-items.yml').write_bytes(jar.read('special-items.yml'))
    lab.change('limited: 3\n','limited: 1\n','special-items.yml')
    lab.change('chance-percent: 50','chance-percent: 100')
    lab.change('normal-max: 3','normal-max: 1')
    lab.start('assets')
    with Clients(lab) as c:
        for who in 'AB':
            c.join(who, who == 'B')
            c.call(who,'command','checkin','签到成功')
            require(c.balance(who)==600000, 'checkin')
        require(json.loads((lab.folder/'ops.json').read_text()) == [], 'test players must not be op')
        # Same unmodified plugin, each test account uses only its own authenticated UI.
        c.set_slot('A',0,'iron_ingot',6)
        c.set_slot('A',1,'iron_ingot[custom_name="M1Marked"]',6)
        c.set_slot('A',2,'iron_ingot',5)
        plain = c.expect('A',0,'IRON_INGOT',6)
        marked = c.expect('A',1,'IRON_INGOT',6)
        require(plain['sellable'] and not marked['sellable'], 'name protection')
        c.call('A','command','shop sell hand 0','数量无效')
        c.call('A','command','shop sell hand 7','数量无效')
        c.call('A','command','shop sell hand','已出售')
        c.expect('A',0,'IRON_INGOT',5)
        c.expect('A',1,'IRON_INGOT',6)
        c.expect('A',2,'IRON_INGOT',5)
        require(c.balance('A')==601200, 'default sell should take exactly one')
        c.call('A','slot',1)
        c.call('A','command','balance','钱包：可用')
        lab.command('data get entity M1TestA SelectedItem')
        require('M1Marked' in lab.wait('has the following entity data:'), 'hand switch not acknowledged')
        c.call('A','command','shop sell hand 2','附加属性')
        c.call('A','slot',0)
        c.call('A','command','balance','钱包：可用')
        original=c.bag('A')[0]
        sale=dict(slot=0,qty=2,version=original['version'],sellUnit=1200)
        for qty in (0,-1,513):
            c.api('A','shop/sell',dict(sale,operationId=opid(),qty=qty),'asset.invalid')
        c.set_slot('A',0,'iron_ingot[custom_name="M1Swap"]',5)
        until(lambda:not c.bag('A')[0]['sellable'],'swapped slot')
        c.api('A','shop/sell',dict(sale,operationId=opid()),'asset.changed')
        c.api('A','market/list',dict(sale,operationId=opid(),unitPrice='1.00'),'asset.changed')
        require(c.balance('A')==601200, 'swap or invalid input moved money')
        c.expect('A',0,'IRON_INGOT',5)
        lab.passed('one-slot-and-swap',amounts=[5,6,5],income=1200,invalid=[-1,0,7,513])
        c.set_slot('A',0,'iron_ingot',5)
        until(lambda:c.bag('A')[0]['sellable'],'restore plain stack')
        c.call('A','command','shop')
        c.open_button('A','分类',10,'bookshelf')
        c.open_button('A','矿物',49,'iron_ingot')
        c.expect('A',0,'IRON_INGOT',4)
        until(lambda:c.balance('A')==602400,'GUI credit')
        lab.passed('gui-sell',remaining=4,balance=602400)
        # Confirm the server kept real name, damage and enchantment through market serialization.
        c.set_slot('A',3,'iron_sword[custom_name="M1Sword",damage=7,enchantments={sharpness:2}]')
        sword=c.expect('A',3,'IRON_SWORD',1)
        require(not sword['sellable'], 'sword must not be sold to shop')
        listed=c.api('A','market/list',dict(operationId=opid(),slot=3,qty=1,version=sword['version'],unitPrice='10.00'))
        c.expect('A',3,'IRON_SWORD',0)
        c.call('B','command','market')
        c.open_button('B','玩家市场',0,'iron_sword')
        c.open_button('B','确认购买',11,'lime_concrete')
        received=c.expect('B',0,'IRON_SWORD',1)
        require(received['name']=='M1Sword', 'sword name')
        saved=until(lambda:next((i for i in c.call('B','items') if i and i['type']=='iron_sword'),None),'client sword')
        require({'custom_name','damage','enchantments'} <= set(saved['meta']), 'metadata missing on wire: '+str(saved))
        lab.command('data get entity M1TestB SelectedItem')
        detail=lab.wait('has the following entity data:')
        require('sharpness": 2' in detail and 'damage": 7' in detail, 'metadata values changed')
        c.call('B','command','market buy '+str(listed['id']),'已下架或已售出')
        require(c.balance('A')==606350 and c.balance('B')==602000, 'market totals including first trade task')
        lab.passed('list-gui-buy',price=1000,tax=50,net=950,task_each=3000,damage=7,sharpness=2,metadata=saved['meta'])
        before={who:c.balance(who) for who in 'AB'}
        requests=[[who,'/api/shop/buy',dict(operationId=opid(),item='dragon-egg-replica',qty=1,unitCents=500000)] for who in 'AB']
        outcomes=c.call('A','race',*requests)
        winners=[i for i,r in enumerate(outcomes) if r['ok']]
        require(len(winners)==1 and outcomes[1-winners[0]].get('error')=='special.sold-out','last item race')
        win,lose='AB'[winners[0]],'AB'[1-winners[0]]
        r=c.api(win,'shop/buy',requests[winners[0]][2])
        require(r['pendingId']==outcomes[winners[0]]['pendingId'] and c.balance(win)==before[win]-500000
                and c.balance(lose)==before[lose], 'duplicate charge')
        until(lambda:lab.sql("SELECT COUNT(*) FROM delivery_receipts WHERE reason='SHOP/SPECIAL' AND state='DONE'")==1,'special delivery')
        require(sum(i['amount'] for who in 'AB' for i in c.bag(who).values() if i['material']=='DRAGON_EGG' and i['hasPdc'])==1,'limited item count')
        require(lab.sql("SELECT sold FROM special_stock WHERE item_id='dragon-egg-replica'")==1,'limited stock')
        lab.passed('last-item-replay',wins=1,charges=1,pdc_eggs=1,loser=outcomes[1-winners[0]]['error'])
        lab.change('shopmarket: readwrite','shopmarket: readonly')
        lab.command('gadmin reload')
        lab.wait('配置与文案已重载')
        c.api('B','shop/buy',dict(operationId=opid(),item='BREAD',unitCents=500,qty=1),'readonly')
        require(not any(a['action']=='SHOP_BUY' for a in c.api('B','summary')['actions']),'read-only action exposed')
        lab.change('shopmarket: readonly','shopmarket: readwrite')
        lab.command('gadmin reload')
        lab.wait('配置与文案已重载')
        lab.passed('module-revocation')
        before=c.balance('A')
        lab.command('gadmin create M1Guild MG M1TestA')
        until(lambda:lab.sql('select count(*) from guilds')==1,'guild create')
        c.call('A','command','guild deposit 100')
        until(lambda:lab.sql('select fund_cents from guilds')==10000,'donation')
        c.two_step('A','land',action='rent',cx=100,cz=101,days=6,premium=False)
        require(lab.sql('select fund_cents from guilds')==7000,'rent cost')
        lab.change('normal-per-day: 5.00','normal-per-day: 10.00')
        lab.command('gadmin reload')
        lab.wait('配置与文案已重载')
        c.call('A','command','land unrent 100 101','退款')
        require(lab.sql('select fund_cents from guilds')==9500 and c.api('A','guild')['guild']['fund']==9500 and c.balance('A')==before-10000,'rent refund mismatch')
        lab.passed('rent-price-change',fund=9500,refund=2500)
        lab.command('time set midnight')
        lab.command('execute at M1TestA run summon minecraft:zombie ~ ~ ~1.5 {NoAI:1b,Silent:1b,Health:0.1f}')
        c.call('A','attack','zombie')
        until(lambda:lab.sql("select count(*) from wallet_ops where source='COMBAT'")==1,'combat reward')
        require(c.balance('A')==before-9900,'combat credit')
        lab.passed('combat-credit',cents=100)
    lab.stop()


def delivery(lab):
    lab.fresh('delivery')
    lab.change('checkin-reward: 20.00','checkin-reward: 500.00')
    lab.change('mail-capacity: 36','mail-capacity: 1')
    lab.install_probe()
    lab.start('delivery')
    with Clients(lab) as c:
        c.join('A')
        c.call('A','command','checkin','签到成功')
        for i in range(36):
            c.set_slot('A',i,'stone',64)
        until(lambda:len(c.bag('A'))==36,'fill every slot')
        order=dict(operationId=opid(),item='BREAD',qty=5,unitCents=500)
        bought=c.api('A','shop/buy',order)
        require(bought==c.api('A','shop/buy',order),'duplicate buy receipt')
        until(lambda:lab.sql('select quantity from mail_items')==5,'full bag -> mail')
        require(c.balance('A')==47500 and lab.sql('select count(*) from mail_items')==1,'single debit and mail')
        c.call('A','command','shop buy bread 2','已提交投递')
        until(lambda:lab.sql('select quantity from market_escrow')==2,'full mail -> escrow')
        require(c.balance('A')==46500,'second order cost')
        lab.passed('replay-full-bag',stacks=36,mail=5,escrow=2,debited=3500)
        mail=lab.sql('select id from mail_items')
        with sqlite3.connect(lab.db) as db:
            db.execute("""CREATE TRIGGER lab_reject BEFORE INSERT ON audit_log WHEN NEW.action='MAIL_CLAIM'
                          BEGIN SELECT RAISE(ABORT,'M1 lab claim audit'); END""")
        c.set_slot('A',0,'bread',62)
        c.expect('A',0,'BREAD',62)
        req=dict(operationId=opid(),id=mail)
        c.api('A','mail/claim',req,'error.internal')
        c.expect('A',0,'BREAD',62)
        require(lab.sql('select quantity from mail_items where id=?',mail)==5 and
                lab.sql("select count(*) from audit_log where action='MAIL_CLAIM'")==0,'audit rollback')
        with sqlite3.connect(lab.db) as db:
            db.execute('DROP TRIGGER lab_reject')
        lab.passed('claim-audit-failure',kept=5,bag=62,claims=0)
        reply=c.api('A','mail/claim',req)
        require((reply['claimed'],reply['remaining'])==(2,3),'partial delivery counts')
        c.expect('A',0,'BREAD',64)
        require(lab.sql('select quantity from mail_items')==3 and lab.sql('select quantity from market_escrow')==2,'partial refill')
        replay=c.api('A','mail/claim',req)
        require(replay['receipts']==reply['receipts'],'claim replay changed receipt')
        lab.passed('partial-mail-replay',actual=2,mail=3,escrow=2,bag=64)
        c.set_slot('A',1,'air')
        c.expect('A',1,'STONE',0)
        c.call('A','command','mail')
        c.open_button('A','邮箱',0,'bread')
        c.expect('A',1,'BREAD',3)
        until(lambda:lab.sql('select quantity from mail_items')==2 and lab.sql('select count(*) from market_escrow')==0,'escrow sweep')
        c.call('A','command','mail claim all','投递完成')
        c.expect('A',1,'BREAD',5)
        require(not c.api('A','mail')['items'],'mail empty after full claim')
        c.call('A','command','mail receipt '+req['operationId'],'已发 2')
        lab.passed('gui-escrow-all',bag=69,mail=0,escrow=0)
        # Gate the real write queue without holding a second SQLite writer or blocking the server tick.
        item=c.bag('A')[1]
        sale=dict(operationId=opid(),slot=1,qty=2,version=item['version'],sellUnit=300)
        lab.probe('hold')
        try:
            c.call('A','delayed','/api/shop/sell',sale)
            # Leave while SQL admission is delayed. A second main-thread query establishes a tick boundary.
            c.expect('A',1,'BREAD',5)
            c.call('A','leave')
            lab.wait('M1TestA left the game')
        finally:
            lab.probe('resume')
        answer=c.call('A','response')
        require(answer.get('error')=='asset.offline', 'offline sale: '+str(answer.get('error')))
        receipt=c.api('A','shop/receipt/'+sale['operationId'])['receipt']
        require(receipt['state']=='REJECTED' and receipt['removed']==0,'lost connection did not reject safely')
        require(c.balance('A')==46500,'offline paid')
        c.call('A','join')
        c.expect('A',1,'BREAD',5)
        lab.passed('disconnect-during-sale',removed=0,balance=46500,bag=5)
        sale['operationId']=opid()
        lab.probe('hold')
        try:
            c.call('A','delayed','/api/shop/sell',sale,300)
            aborted=c.call('A','response')
            require(aborted.get('aborted'),'browser timeout did not fire')
            c.expect('A',1,'BREAD',5)
        finally:
            lab.probe('resume')
        until(lambda:lab.sql('select state from trade_ops where op_id=?',sale['operationId'])=='DONE','late settlement')
        c.expect('A',1,'BREAD',3)
        require(c.balance('A')==47100,'late credit')
        require(c.api('A','shop/receipt/'+sale['operationId'])['receipt']['removed']==2,'late receipt')
        c.api('A','shop/sell',sale,'asset.changed')
        require(c.balance('A')==47100,'second credit after client timeout')
        lab.passed('browser-abort-late-settlement',removed=2,credits=1,balance=47100,bag=3)
        c.call('A','leave')
        lab.wait('M1TestA left the game')
    lab.stop()
    lab.start('reload-delivery')
    with Clients(lab) as c:
        c.join('A')
        c.expect('A',0,'BREAD',64)
        c.expect('A',1,'BREAD',3)
        require(c.balance('A')==47100 and not c.api('A','mail')['items'],'persistence')
        require(c.api('A','shop/buy',order)==bought,'restart buy replay')
        require(c.api('A','mail/claim',req)['receipts']==reply['receipts'],'restart claim replay')
        require(c.balance('A')==47100 and lab.sql('select count(*) from pending_deliveries')==0,'replayed purchase')
        require(lab.sql('select count(*) from delivery_receipts')==5,'replayed delivery')
        lab.passed('restart-and-replay',balance=47100,bread=67,mail=0,escrow=0,deliveries=5)
    lab.stop()


def recovery(lab):
    lab.fresh('recovery')
    lab.install_probe()
    lab.start('before-interruption')
    with Clients(lab) as c:
        c.join('A')
        c.call('A','command','checkin','签到成功')
        lab.probe('freeze')
        lab.probe('freeze')
        require(c.balance('A')==1300 and c.api('A','summary')['frozenCents']==700,'hold dedup')
        c.api('A','shop/buy',dict(operationId=opid(),item='BREAD',qty=3,unitCents=500),'wallet.insufficient')
        lab.passed('freeze-replay',available=1300,frozen=700)
        c.set_slot('A',0,'iron_ingot',5)
        item=c.expect('A',0,'IRON_INGOT',5)
        sale=dict(operationId=opid(),slot=0,qty=2,version=item['version'],sellUnit=1200)
        for action,error in [('deny','error.no-permission'),('swap','asset.changed')]:
            lab.probe('hold')
            try:
                sale['operationId']=opid()
                c.call('A','delayed','/api/shop/sell',sale)
                c.expect('A',0,'IRON_INGOT',5)
                if action=='deny':
                    lab.probe('deny')
                else:
                    c.set_slot('A',0,'iron_ingot[custom_name="Swapped"]',5)
                    until(lambda:not c.bag('A')[0]['sellable'],'late slot replacement')
            finally:
                lab.probe('resume')
            result=c.call('A','response')
            require(result.get('error')==error,'wrong rejection after '+action+': '+str(result.get('error')))
            if action=='deny':
                lab.probe('allow')
            receipt=c.api('A','shop/receipt/'+sale['operationId'])['receipt']
            require(receipt['state']=='REJECTED' and receipt['removed']==0,'must reject before slot write')
            require(c.balance('A')==1300,'unexpected credit')
            c.expect('A',0,'IRON_INGOT',5)
            lab.passed('delayed-'+action,removed=0,amount=5,code=error)
        # Fail both completion and the immediate fallback UPDATE, not reservation. A real item entered the bag.
        with sqlite3.connect(lab.db) as db:
            db.execute("""CREATE TRIGGER lab_final_fail BEFORE UPDATE ON delivery_receipts
                          BEGIN SELECT RAISE(ABORT,'M1 lab final write'); END""")
        order=dict(operationId=opid(),item='BREAD',qty=2,unitCents=500)
        bought=c.api('A','shop/buy',order)
        c.expect('A',1,'BREAD',2)
        lab.wait('投递批次失败')
        require(lab.sql('select state from delivery_receipts')=='APPLYING','must retain unconfirmed receipt')
        require(c.balance('A')==300,'debit mismatch')
        with sqlite3.connect(lab.db) as db:
            db.execute('DROP TRIGGER lab_final_fail')
        lab.command('save-all flush')
        lab.wait('Saved the game',30)
        lab.passed('uncertain-before-kill',state='APPLYING',bread=2,available=300,frozen=700)
        lab.interrupt_owned_server()
    lab.start('after-interruption')
    with Clients(lab) as c:
        c.join('A')
        require(c.balance('A')==300 and c.api('A','summary')['frozenCents']==700,'wallet after interrupt')
        c.expect('A',0,'IRON_INGOT',5)
        c.expect('A',1,'BREAD',2)
        require(lab.sql('select state from delivery_receipts')=='REVIEW','unknown not quarantined')
        require(lab.sql('select count(*) from pending_deliveries')==0 and not c.api('A','mail')['items'],'unexpected reissue')
        require(c.api('A','shop/buy',order)==bought,'same operation after restart')
        c.call('A','command','mail receipt pending:'+str(bought['pendingId']),'待核对')
        require(sum(i['amount'] for i in c.bag('A').values() if i['material']=='BREAD')==2,'duplicate item')
        require(lab.sql('select count(*) from delivery_receipts')==1,'duplicate receipt')
        lab.passed('quarantine-after-kill',state='REVIEW',bread=2,reissued=0)
        lab.probe('resolve') # Only after the server inventory, stored quantity, and absence of a second copy agree.
        require(lab.sql("select count(*) from delivery_receipts where state='DONE' and given=2 and quantity=2")==1,'resolution')
        require(lab.sql("select count(*) from audit_log where action='DELIVERY_RESOLVE'")==1,'resolution audit')
        lab.probe('release')
        require(c.balance('A')==1000 and c.api('A','summary')['frozenCents']==0,'release')
        lab.passed('verified-resolution',given=2,available=1000,frozen=0)
        c.call('A','leave')
        lab.wait('M1TestA left the game')
    lab.stop()
    before=sha(lab.db)
    source=lab.folder
    lab.folder=lab.work/'restored-copy'
    shutil.copytree(source,lab.folder)
    lab.profile=lab.folder/'plugins/McAgora/profiles/test'
    lab.db=lab.profile/'mcagora.db'
    require(sha(lab.db)==before,'incomplete copy')
    lab.start('restored-snapshot')
    with Clients(lab) as c:
        c.join('A')
        require(c.balance('A')==1000 and c.api('A','summary')['frozenCents']==0,'restored balance')
        require(c.expect('A',0,'IRON_INGOT',5)['name']=='Swapped','restored metadata')
        c.expect('A',1,'BREAD',2)
        require(lab.sql("select count(*) from delivery_receipts where state='DONE' and given=2")==1,'restored receipt')
        require(sha(source/'plugins/McAgora/profiles/test/mcagora.db')==before,'original changed')
        lab.passed('full-directory-restore',available=1000,frozen=0,bread=2,marked_ingots=5)
    lab.stop()


def rollback(lab):
    lab.fresh('rollback')
    lab.install_probe()
    lab.change('checkin-reward: 20.00','checkin-reward: 120.00')
    lab.start('rollback')
    with Clients(lab) as c:
        c.join('A')
        c.join('B',True)
        c.call('A','command','checkin','签到成功')
        c.call('B','command','checkin','签到成功')
        lab.command('gadmin create M1Guild MG M1TestA')
        until(lambda:lab.sql('select count(*) from guilds')==1,'guild creation')
        c.call('A','command','guild invite M1TestB','发出邀请')
        c.call('B','command','guild accept','欢迎加入')
        c.call('A','command','guild deposit 120','已向公会资金池存入')
        require(c.balance('A')==0,'leader before dissolution')
        with sqlite3.connect(lab.db) as db:
            db.execute("""CREATE TRIGGER lab_guild BEFORE UPDATE OF dissolved ON guilds
                          WHEN NEW.dissolved=1 BEGIN SELECT RAISE(ABORT,'M1 lab dissolve'); END""")
            db.execute("""CREATE TRIGGER lab_trade BEFORE INSERT ON audit_log WHEN NEW.action='TRADE_DONE'
                          BEGIN SELECT RAISE(ABORT,'M1 lab seller audit'); END""")
        c.call('A','command','guild dissolve','即将解散')
        c.call('A','command','guild dissolve confirm','内部错误')
        guild=c.api('A','guild')['guild']
        require(c.balance('A')==0 and guild['fund']==12000 and guild['memberCount']==2
                and lab.sql('select fund_cents from guilds where dissolved=0')==12000
                and lab.sql('select count(*) from guild_members')==2 and
                lab.sql("select count(*) from audit_log where action='GUILD_DISSOLVE_REFUND'")==0,'dissolution rollback')
        lab.passed('guild-rollback',available=0,cached=0,fund=12000,members=2)
        c.set_slot('A',0,'iron_ingot',7)
        c.expect('A',0,'IRON_INGOT',7)
        c.call('A','command','shop sell hand 3','原物已退')
        c.expect('A',0,'IRON_INGOT',4)
        require(c.balance('A')==0 and lab.sql('select quantity from mail_items')==3,'sell rollback')
        c.call('A','command','mail claim all','投递完成')
        c.expect('A',0,'IRON_INGOT',7)
        lab.passed('sale-rollback',original=7,removed=3,returned=3,final=7,credit=0)
        c.set_slot('A',1,'iron_sword[custom_name="Returned",damage=9,enchantments={sharpness:3}]')
        item=c.expect('A',1,'IRON_SWORD',1)
        c.api('A','market/list',dict(slot=1,version=item['version'],unitPrice='10.00',qty=1,operationId=opid()),'asset.returned')
        require(lab.sql('select count(*) from market_listings')==0 and not c.api('B','market')['listings'],'listing rollback')
        c.expect('A',1,'IRON_SWORD',0)
        c.call('A','command','mail claim all','投递完成')
        sword=c.expect('A',1,'IRON_SWORD',1)
        require(sword['version']==item['version'],'return template not preserved')
        require(lab.sql("select count(*) from trade_ops where state='RETURNED'")==2,'return receipts')
        lab.passed('listing-rollback',matched_original_version=True,active=0)
        with sqlite3.connect(lab.db) as db:
            db.execute('DROP TRIGGER lab_guild')
            db.execute('DROP TRIGGER lab_trade')
        c.call('A','command','market sell 2.30 3','已上架')
        c.expect('A',0,'IRON_INGOT',4)
        listing=lab.sql("select id from market_listings where status='ACTIVE'")
        c.call('A','command','market cancel '+str(listing),'挂单已取消')
        c.expect('A',0,'IRON_INGOT',7)
        c.call('A','command','market cancel '+str(listing),'已下架或已售出')
        require(lab.sql('select count(*) from market_receipts')==1,'duplicate cancellation')
        lab.passed('cancel-once',returned=3,final=7)
        for who in 'AB':
            c.call(who,'leave')
            lab.wait('M1Test'+who+' left the game')
        for _ in range(3):
            lab.probe('offline')
        require(lab.sql("select count(*) from audit_log where action='LEADER_AUTOTRANSFER'")==0 and
                lab.sql("select name from players where uuid=(select leader_uuid from guilds)")=='M1TestA','offline leadership')
        lab.passed('offline-both-injected-time',days=31,checks=3,transfers=0)
    # The helper is disabled first (depends on McAgora), releasing the gate only during shutdown.
    lab.probe('hold')
    lab.probe('drain')
    require(lab.sql("select count(*) from wallet_ops where source='LAB_DRAIN'")==0,'drain did not start blocked')
    lab.stop()
    require(lab.sql("select count(distinct op_id) from wallet_ops where source='LAB_DRAIN'")==16,'lost accepted transactions')
    require(lab.sql("select count(*) from audit_log where action='WALLET_FREEZE' and detail='LAB_DRAIN'")==16,'lost freeze audits')
    require(lab.sql("select count(*) from players where name='M1TestB' and balance_cents=11984 and frozen_cents=16")==1,'unbalanced holds')
    lab.passed('shutdown-drain',accepted=16,committed=16,available=11984,frozen=16)


def interrupted_sale(lab):
    lab.fresh('interrupted-sale')
    lab.install_probe()
    lab.start('before-sale-stop')
    with Clients(lab) as c:
        c.join('A')
        versions=lab.probe('database').split('PROBE_OK database ')[1].strip()
        lab.passed('runtime-storage',versions=versions)
        c.call('A','command','checkin','签到成功')
        c.set_slot('A',0,'iron_ingot',5)
        item=c.expect('A',0,'IRON_INGOT',5)
        with sqlite3.connect(lab.db) as db:
            db.execute("""CREATE TRIGGER lab_pending BEFORE INSERT ON delivery_receipts
                          BEGIN SELECT RAISE(ABORT,'M1 lab before reservation'); END""")
        purchase=dict(operationId=opid(),item='BREAD',qty=1,unitCents=500)
        pending=c.api('A','shop/buy',purchase)['pendingId']
        lab.wait('投递批次失败')
        require(lab.sql('select quantity from pending_deliveries where id=?',pending)==1,'queued purchase missing')
        with sqlite3.connect(lab.db) as db:
            db.execute("""CREATE TRIGGER lab_unconfirmed BEFORE UPDATE ON trade_ops WHEN OLD.kind='SELL'
                          BEGIN SELECT RAISE(ABORT,'M1 lab after removal'); END""")
        sale=dict(operationId=str(uuid.UUID(int=(1<<64)+1)),slot=0,version=item['version'],sellUnit=1200,qty=2)
        c.api('A','shop/sell',sale,'asset.review')
        c.expect('A',0,'IRON_INGOT',3)
        require(c.balance('A')==1500 and not c.api('A','mail')['items'],'unconfirmed sale auto-compensated')
        require(lab.sql("select state from trade_ops where kind='SELL'")=='APPLYING','missing intent')
        lab.command('save-all flush')
        lab.wait('Saved the game',30)
        lab.passed('unconfirmed-sale',before=5,after=3,available=1500,queued_bread=1)
        lab.interrupt_owned_server()
    with sqlite3.connect(lab.db) as db:
        db.execute('DROP TRIGGER lab_unconfirmed')
        db.execute('DROP TRIGGER lab_pending')
    lab.start('after-sale-stop')
    until(lambda:lab.sql("select state from delivery_receipts where source='PENDING' and source_id=?",pending)=='MAILED','offline pump')
    with Clients(lab) as c:
        c.join('A')
        c.expect('A',0,'IRON_INGOT',3)
        receipt=c.api('A','shop/receipt/'+sale['operationId'])['receipt']
        require(receipt['state']=='REVIEW' and receipt.get('removed') is None,'unknown removal must stay quarantined')
        mail=c.api('A','mail')['items']
        require(len(mail)==1 and mail[0]['qty']==1 and mail[0]['item']=='面包','only unstarted delivery should be mailed')
        require(c.balance('A')==1500,'unexpected sale credit')
        lab.passed('sale-quarantine-vs-queued',state='REVIEW',returned_ingots=0,offline_bread=1)
        lab.probe('resolve-sale')
        require(lab.sql("select count(*) from audit_log where action='TRADE_RESOLVE'")==1,'sale resolution audit')
        c.call('A','command','mail claim all','投递完成')
        c.expect('A',0,'IRON_INGOT',5)
        c.expect('A',1,'BREAD',1)
        until(lambda:lab.sql("select count(*) from delivery_receipts where state='DONE'")==2,'all delivery settlement')
        require(c.balance('A')==1500 and not c.api('A','mail')['items'],'incorrect resolution')
        require(c.api('A','shop/buy',purchase)['pendingId']==pending,'pending replay')
        lab.passed('sale-manual-resolution',returned=2,final=5,bread=1,available=1500)
    lab.stop()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--server', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--plugin', type=Path, default=ROOT/'target/McAgora-0.7.0-SNAPSHOT.jar')
    parser.add_argument('--eula-accepted', action='store_true', required=True,
                        help='only if you personally accepted https://www.minecraft.net/eula')
    cases = {'smoke':smoke, 'failures':failures, 'player':player, 'assets':assets, 'delivery':delivery,
             'recovery':recovery, 'rollback':rollback, 'interrupted-sale':interrupted_sale}
    parser.add_argument('--case', choices=cases, default='smoke')
    args = parser.parse_args()
    os.umask(0o077)
    lab = Lab(args)
    try:
        cases[args.case](lab)
    finally:
        lab.stop(check=False)


if __name__ == '__main__':
    main()
