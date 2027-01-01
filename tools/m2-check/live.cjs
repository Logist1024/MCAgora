// Requires the matching fresh local lab. No player credentials, raw packets or browser traces in reports.
const assert = require('node:assert/strict');
const {readFileSync, writeFileSync, readdirSync} = require('node:fs');
const {createHash} = require('node:crypto');
const https = require('node:https');
const {setTimeout: delay} = require('node:timers/promises');
const nbt = require('prismarine-nbt');
const data = require('minecraft-data')('26.1.2');
const {connect, login, command, handle, until, text} = require('../m1-live/client.cjs');
const fallback = require('../../assets/m2/fallback.json');
const origin = 'http://127.0.0.1:' + Number(process.argv[3]);
const phase = process.argv[6];
assert(['recommended','no-offer','no-permission','saves'].includes(phase));
const reports = [];
function pass(test, evidence) {
  reports.push({case:test, ...evidence});
  writeFileSync(phase+'.json', JSON.stringify(reports));
  console.log('OK', test);
}
const decode = tag => tag ? text(nbt.simplify(tag)).replace(/§./g, '') : '';
function cell(p, slot) {
  const item = p.window?.items[slot];
  if (!item?.itemCount) return null;
  const parts = Object.fromEntries(item.components.map(x=>[x.type,x.data]));
  return {name:decode(parts.custom_name), lore:(parts.lore||[]).map(decode),
    material:data.items[item.itemId].name, model:parts.item_model};
}
function check(p, slot, icon, value) {
  const c = cell(p,slot);
  assert(c,`missing slot ${slot}`);
  assert.equal(c.material,fallback[icon].toLowerCase());
  assert.equal(c.model,p.custom?'mcagora:'+icon:undefined);
  assert([c.name,...c.lore].some(x=>x.includes(value)),`slot ${slot} expected ${value}, got ${c.name} ${c.lore}`);
}
async function next(p, previous) {
  await until(()=>p.window?.id!==previous && p.window?.items.length>=54,'fresh 54 slots');
  assert(p.window.title.includes(p.custom?'图标':'原版'),p.window.title);
  for (let i=0;i<54;i++) {
    const c=cell(p,i);
    if (!c) continue;
    if (!p.custom) assert.equal(c.model,undefined);
    else {
      assert.match(c.model,/^mcagora:/);
      const key=c.model.split(':')[1];
      assert.equal(fallback[key].toLowerCase(),c.material);
      p.models.add(key);
    }
  }
}
function sendClick(p,slot,mode=0,mouseButton=0) {
  const {id,stateId}=p.window;
  p.c.write('window_click',{windowId:id,stateId,slot,mouseButton,mode,changedSlots:[],cursorItem:null});
}
async function click(p,...slots) {
  for(const i of slots){
    const id=p.window.id;
    sendClick(p,i);
    await next(p,id).catch(e=>{throw Error('click '+i+': '+e.message)});
  }
}
async function open(p) {
  const old=p.window?.id;
  command(p,'m2menu');
  await next(p,old);
}
async function close(p){
  sendClick(p,53);
  await until(()=>!p.window,'window closed');
}
async function download(offer) {
  assert.equal(offer.url,process.argv[4]);
  const target=new URL(offer.url);
  assert.equal(target.hostname,'pack.mcagora.test');
  const body=await new Promise((resolve,reject)=>{
    const req=https.get({host:'127.0.0.1',port:target.port,path:target.pathname,servername:target.hostname,
      headers:{Host:target.host},ca:readFileSync(process.argv[5])},res=>{
      if (res.statusCode!==200||!res.socket.authorized) return reject(Error('pack TLS or status'));
      const parts=[];
      res.on('data',part=>parts.push(part)).on('end',()=>resolve(Buffer.concat(parts))).on('error',reject);
    });
    req.on('error',reject);
  });
  assert.equal(createHash('sha1').update(body).digest('hex'),offer.hash);
  assert(body.equals(readFileSync(require.resolve('../../assets/m2/mcagora-26.1.2.zip'))));
}
function player(who){
  const p=connect('M1Test'+who);
  p.custom=false; p.models=new Set(); p.sounds=[];
  p.c.on('add_resource_pack',offer=>{p.offer=offer});
  p.c.on('sound_effect',sound=>{
    if(Math.abs(sound.volume-0.22)<0.001 && Math.abs(sound.pitch-1.2)<0.001) p.sounds.push(sound.sound);
  });
  return p;
}
async function join(who,mode) {
  const p=player(who);
  await until(()=>p.ready && p.offer && p.lines.some(s=>s.includes('打开冒险手册')),'join + link + offer',20000);
  const offer=p.offer;
  assert.equal(offer.forced,false);
  assert.equal(offer.url,process.argv[4]);
  assert.match(decode(offer.promptMessage),/推荐/);
  const reply=result=>p.c.write('resource_pack_receive',{uuid:offer.uuid,result});
  await open(p);
  check(p,10,'book','开始');
  if(mode==='loaded'){
    reply(3); // accepted; a real download, not a graphical client render
    await download(offer);
    reply(4); // downloaded, but not yet successfully loaded
    await click(p,12);
    check(p,10,'book','继续');
    const previous=p.window.id;
    p.custom=true;
    reply(0); // synthetic success event, only after checking the exact downloaded package
    await next(p,previous);
    check(p,10,'book','继续');
  }else{
    if(mode==='failed')reply(3);
    const previous=p.window.id;
    reply(mode==='declined'?1:2);
    await next(p,previous);
    assert(p.lines.some(s=>s.includes('原版图标')));
    check(p,10,'book','开始');
    await click(p,12);
  }
  pass('pack-'+mode,{prompt:true, protocol:data.version.version, initial:'vanilla', after:p.custom?'mcagora':'vanilla'});
  return p;
}
async function tour(p,mode){
  await click(p,10,10,40,45);
  check(p,33,'quest','已追踪');
  await click(p,48);
  assert.equal(cell(p,15),null);
  await click(p,45,51,12);
  check(p,22,'guild','申请人');
  await click(p,45,16);
  assert.equal(cell(p,14),null);
  await click(p,29,20,52);
  check(p,22,'bread','还差 10.00');
  await click(p,24,40,45);
  check(p,22,'bread','还差 14.00');
  await click(p,30);
  check(p,22,'bread','余 2.00');
  const id=p.window.id;
  sendClick(p,40);sendClick(p,40);
  await next(p,id);
  check(p,40,'wait','稍候');
  sendClick(p,40);
  await next(p,p.window.id);
  check(p,40,'selected','未发货');check(p,8,'wallet','可用 2.00');
  await click(p,45,52,46,31);
  check(p,22,'here','脚下 (-1, -1)');check(p,2,'disabled','主城保护区');
  await click(p,22,24);
  check(p,44,'disabled','连边');
  await click(p,23,17);
  check(p,22,'here','边线：北南西');check(p,35,'wallet','扩建 500 金币');
  check(p,8,'home','面积 768 格');
  await click(p,44);
  check(p,47,'star','未认领');
  await click(p,24);check(p,35,'wallet','扩建 150 金币');
  await close(p);await open(p);check(p,8,'home','已选 2 块');
  pass('tour-'+mode,{shortfall:[10,14],threeClicksRemaining:2,chunks:3,quote:500,afterUndo:150,
    reopenChunks:2,customModels:[...p.models].sort()});
}
async function controls(p){
  assert(p.sounds.length>0,'no click sound packets');
  const sound=p.sounds.at(-1);
  // registryEntryHolder decodes n-1. minecraft-data.sounds uses 1-based wire keys.
  const effect=sound.data?.soundName ?? data.sounds[sound.soundId+1]?.name;
  assert(['minecraft:ui.button.click','ui.button.click'].includes(effect),`unexpected sound ${JSON.stringify(sound)}`);
  const before=p.sounds.length;
  await click(p,49,46,48);
  assert.equal(p.sounds.length,before);
  await click(p,49);assert.equal(p.sounds.length,before+1);
  const id=p.window.id;
  sendClick(p,29,1);sendClick(p,29,2);
  sendClick(p,-999,5,0);sendClick(p,29,5,1);sendClick(p,-999,5,2);
  await delay(400);
  assert.equal(p.window?.id,id);
  await click(p,50);check(p,50,'compass','开');
  await close(p);
  const swap=async sequence=>{
    p.c.write('player_input',{inputs:{shift:true}});
    await delay(200);
    p.c.write('block_dig',{status:6,location:{x:0,y:0,z:0},face:0,sequence});
  };
  await swap(1);await next(p,undefined);check(p,50,'compass','开');
  await click(p,50);await close(p);await swap(2);await delay(400);
  assert.equal(p.window,null);
  pass('controls',{effect,mutedClicks:3,mutedPackets:0,restoredPackets:1,
    shiftNumberAndDrag:'no navigation',sneakSwap:[true,false]});
}
async function hub(p,mobile){
  const ui=await login(p,mobile);
  const pg=p.page;
  pg.setDefaultTimeout(8000);
  const errors=[];
  pg.on('pageerror',()=>errors.push('script'));
  const press=selector=>mobile?pg.locator(selector).tap():pg.locator(selector).click();
  await press('a[href="/hub/index.html"]');
  await pg.locator('.focus').waitFor();
  assert.equal(pg.url(),origin+'/hub/index.html');
  assert.match(await pg.locator('.amount').innerText(),/^0\s*金币可用/);
  assert.match(await pg.locator('.eyebrow').innerText(),/在线/);
  assert.equal(await pg.locator('select').count(),0);
  assert(await pg.evaluate(()=>document.documentElement.scrollWidth<=innerWidth));
  await pg.screenshot({path:mobile?'phone.png':'desktop.png'});
  if(mobile) for(const n of [2,3,1,0])await pg.locator('nav button').nth(n).tap();
  await press('.focus');await pg.locator('dialog[open]').waitFor();
  await press('dialog a');await pg.locator('[data-action="daily-checkin"]').waitFor();
  await press('a[href="/hub/index.html"]');
  await pg.locator('.mail').waitFor();await press('.mail');
  assert.match(await pg.locator('dialog').innerText(),/没有待领/);
  await press('dialog button');
  await press('header a');await pg.locator('#btn-logout').waitFor();await press('#btn-logout');
  await pg.locator('#btn-login').waitFor();
  await pg.goto(origin+'/hub/index.html');await pg.locator('.state p').waitFor();
  assert.match(await pg.locator('.state p').innerText(),/登录/);
  assert.equal(await pg.locator('.amount').count(),0);
  assert.deepEqual(errors,[]);
  pass(mobile?'mobile':'desktop',{width:ui.width,chromium:pg.context().browser().version(),
    realLogin:true,dailyReturn:true,emptyMail:true,logoutClears:true});
}
async function main(){
  if(phase==='saves'){
    const dir='m2/world/players/data/';
    const files=readdirSync(dir).filter(f=>f.endsWith('.dat'));
    assert.equal(files.length,3);
    for(const file of files){
      const player=nbt.simplify((await nbt.parse(readFileSync(dir+file))).parsed);
      assert.equal(player.Inventory.length,0);
      assert.equal(player.EnderItems.length,0);
    }
    return;
  }
  if(phase!=='recommended'){
    const p=player('A');
    await until(()=>p.ready,'join after restart',20000);
    command(p,'balance');
    await until(()=>p.lines.some(line=>line.includes('钱包：可用')),'active player');
    assert(!p.offer);
    if(phase==='no-permission'){
      assert(!p.lines.some(line=>line.includes('打开冒险手册')));
      command(p,'m2menu');command(p,'balance');
      await until(()=>p.lines.filter(line=>line.includes('钱包：可用')).length>=2,'command barrier');
      assert(!p.window);
      pass('denied',{menu:false,joinLink:false});
    }else{
      await open(p);check(p,10,'book','第一步');
      await click(p,12);await tour(p,'no-offer');
      await click(p,46,29,20,40);check(p,40,'wait','稍候');
      p.c.write('close_window',{windowId:p.window.id});p.window=null;
      await delay(1500);
      assert(!p.window,'late result reopened the menu');
      await open(p);check(p,40,'selected','未发货');check(p,8,'wallet','1234.00');
      assert(!p.offer);
      pass('close-while-waiting',{forcedReopen:false,receiptRecovered:true,simulationRemaining:1234});
    }
    return;
  }
  const a=await join('A','loaded');await tour(a,'loaded');await controls(a);
  assert.equal(a.models.size,Object.keys(fallback).length);
  await hub(a,false);
  const b=await join('B','declined');await tour(b,'declined');await hub(b,true);
  const c=await join('C','failed');await tour(c,'failed');
  for(const p of [a,b,c]){
    if(p.window)await close(p);
    assert(!p.ended && p.items.length>=46 && !p.items.some(i=>i?.itemCount),'unexpected physical item');
  }
  pass('inventory',{emptyInventories:3});
}
main().catch(e=>{
  // Never dump protocol frames, HTTP contents, or Playwright input into reports.
  console.error(e.name, e.message.split('\n')[0].replace(/[a-f0-9]{32,}/gi,'[redacted]'),e.stack.split('\n').find(l=>l.includes('live.cjs')));
  process.exitCode=1;
}).finally(async()=>{await handle({op:'exit'});process.exit(process.exitCode||0)});
