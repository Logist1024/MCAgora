"""Only create a new loopback lab. No existing server, world or account is used."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import sys

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True
sys.path.insert(0, str(HERE.parent / 'm1-live'))
sys.path.insert(0, str(HERE / 'pack'))
from lab import Lab, ROOT, require, sha
from pack_https import serve


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--server', type=Path, required=True)
    parser.add_argument('--plugin', type=Path, default=ROOT / 'target/McAgora-0.7.0-SNAPSHOT.jar')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--eula-accepted', action='store_true', required=True,
                        help='Only after accepting the Minecraft EULA for this test')
    args = parser.parse_args()
    os.umask(0o077)
    require(sha(args.server) == '95f871fd6d055ba10b5a058768ddad43b0be0286480c8eba435c835c95d5f19c',
            'expected official 26.1.2 BuildTools output')
    lab = Lab(args)
    with serve() as pack:
        lab.fresh('m2')
        lab.change("url: ''", f"url: '{pack.url}'")
        lab.change("sha1: ''", f"sha1: '{pack.sha1}'")
        # Bootstrap a non-OP test group via Bukkit's own permission file in this empty lab.
        (lab.folder / 'permissions.yml').write_text('''m2.lab:
  default: true
  children:
    mcagora.preview: true
''')
        client = ['node', str(HERE / 'live.cjs'), str(lab.mc), str(lab.http)]
        for phase in ['recommended', 'no-offer', 'no-permission']:
            if phase == 'no-offer':
                lab.change(f"url: '{pack.url}'", "url: ''")
                lab.change(f"sha1: '{pack.sha1}'", "sha1: ''")
            if phase == 'no-permission':
                (lab.folder / 'permissions.yml').write_text('')
            try:
                lab.start(phase)
                lab.command('difficulty peaceful')
                require(json.loads((lab.folder / 'ops.json').read_text()) == [], 'unexpected operator')
                subprocess.run([*client, pack.url, str(pack.ca), phase], cwd=lab.work, timeout=140, check=True)
                for check in json.loads((lab.work / f'{phase}.json').read_text()):
                    lab.passed(**check)
            finally:
                lab.stop()
            out = lab.last.read_text()
            require('Could not pass event' not in out and 'Unhandled exception' not in out
                    and 'generated an exception' not in out and '[McAgora] 启动失败' not in out, 'runtime exception')
            for table in ['trade_ops', 'wallet_ops', 'land_leases', 'pending_deliveries', 'mail_items']:
                require(lab.sql('SELECT count(*) FROM ' + table) == 0, table + ' modified')
            require(lab.sql('SELECT count(*) FROM players WHERE balance_cents=0 AND frozen_cents=0') == 3,
                    'test wallet changed')
            subprocess.run([*client, '-', '-', 'saves'], cwd=lab.work, timeout=20, check=True)
            lab.passed('assets-'+phase, unchanged_wallets=3, empty_player_saves=3,
                       trades=0, leases=0, deliveries=0, mail=0)
        require(pack.requests == [{'status': 200, 'bytes': 25048}], 'unexpected download count or size')
        lab.passed('tls', requests=pack.requests, sha1=pack.sha1)
    require(not pack.ca.exists(), 'temporary CA cleanup')
    lab.passed('complete', test_profile=True, operators=0)


if __name__ == '__main__':
    main()
