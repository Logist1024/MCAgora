"""Build or verify all M2 art locally. No network access or external libraries."""
import argparse
import hashlib
import io
import json
from pathlib import Path
import re
import sys
from zipfile import ZipFile, ZipInfo

sys.dont_write_bytecode = True
from horizon import panorama
from icons import atlas, icon
from pixels import Image

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
PACK = 'mcagora-26.1.2.zip'
FORMAT = [84, 0]
CLIENT_SHA1 = '4e618f09a0c649dde3fdf829df443ce0b8831e65'


def require(ok, message):
    if not ok:
        raise SystemExit(message)


def check_client(path):
    require(hashlib.sha1(path.read_bytes()).hexdigest() == CLIENT_SHA1, 'Not the expected 26.1.2 client.')
    with ZipFile(path) as client:
        version = json.loads(client.read('version.json'))
        pv = version['pack_version']
        require(version['id'] == '26.1.2' and FORMAT == [pv['resource_major'],pv['resource_minor']],
                'Wrong resource format.')
        sources = json.loads(client.read('assets/minecraft/atlases/items.json'))['sources']
        require({'type':'minecraft:directory','source':'item','prefix':'item/'} in sources,
                'Expected item atlas not found.')
        require('assets/minecraft/models/item/generated.json' in client.namelist(), 'Missing parent model.')
        print('client: 26.1.2, resource 84.0, item/ atlas, generated model OK')


def load_icons():
    mapping = json.loads((HERE/'fallback.json').read_bytes())
    # Keep a single contract for creative assets, renderings and the Java menu.
    source = ROOT/'src/main/java/dev/mcagora/preview/Showcase.java'
    java = source.read_text(encoding='utf-8').split('enum Icon {',1)[1].split(';',1)[0]
    actual = dict(re.findall(r'(\w+)\("([A-Z_]+)"\)',java))
    require(mapping == actual and len(mapping)==24, 'fallback.json vs Showcase.Icon mismatch')
    return {key:icon(key) for key in mapping}


def as_json(obj):
    return json.dumps(obj, ensure_ascii=False, indent=2).encode('utf-8') + b'\n'


def make_pack(icons):
    cover = Image(128,128,'101820')
    cover.stamp(icons['crest'],4,4,5)
    data = {
        'LICENSE.txt': (ROOT/'LICENSE').read_bytes().replace(b'\r\n', b'\n'),
        'pack.png': cover.png(),
        'pack.mcmeta': as_json({'pack':{'min_format':FORMAT, 'max_format':FORMAT,
                                         'description':'McAgora · 星针镇徽与冒险手册 | 26.1.2'}})
    }
    for key, im in icons.items():
        model_id = 'mcagora:item/' + key
        root = 'assets/mcagora/'
        data[root+'items/'+key+'.json'] = as_json({'model':{'type':'minecraft:model','model':model_id}})
        data[root+'models/item/'+key+'.json'] = as_json({'parent':'minecraft:item/generated',
                                                        'textures':{'layer0':model_id}})
        # Keep the 24 px source grid exact, and the texture a multiple of 16.
        texture = Image(48,48)
        texture.stamp(im,0,0,2)
        data[root+'textures/item/'+key+'.png'] = texture.png()
    output = io.BytesIO()
    with ZipFile(output,'w') as archive:
        for name, content in sorted(data.items()):
            info = ZipInfo(name, date_time=(2000,1,1,0,0,0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            archive.writestr(info,content)
    return output.getvalue()


def check_pack(payload, icons):
    with ZipFile(io.BytesIO(payload)) as archive:
        require(archive.testzip() is None, 'Bad pack CRC')
        meta = json.loads(archive.read('pack.mcmeta'))['pack']
        require(meta['min_format'] == meta['max_format'] == [84,0], 'Expected 84.0 only')
        require(len(archive.namelist()) == 3 + 3*len(icons), 'Unexpected file count')
        for key in icons:
            entry = json.loads(archive.read(f'assets/mcagora/items/{key}.json'))['model']
            require(entry['type']=='minecraft:model', 'Bad item definition: '+key)
            ns, model = entry['model'].split(':')
            ref = json.loads(archive.read(f'assets/{ns}/models/{model}.json'))
            require(ref['parent']=='minecraft:item/generated', 'Bad model parent: '+key)
            texture = ref['textures']['layer0']
            require(texture == entry['model'] == f'mcagora:item/{key}', 'Misdirected texture: '+key)
            png = archive.read(f'assets/{ns}/textures/{model}.png')
            require(png[16:24]==b'\0\0\0\x30'*2, 'Bad texture size: '+key)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--check',action='store_true',help='read only; reject stale or missing outputs')
    parser.add_argument('--client-jar',type=Path,help='also check metadata of a local vanilla client')
    args = parser.parse_args()
    if args.client_jar:
        check_client(args.client_jar)
    icons = load_icons()
    files = {f'icons/{key}.png':im.png() for key,im in icons.items()}
    files['atlas.png'] = atlas(icons).png()
    files['horizon.png'] = panorama().png()
    files[PACK] = make_pack(icons)
    if not args.check:
        (HERE/'icons').mkdir(exist_ok=True)
        for name,data in files.items():
            (HERE/name).write_bytes(data)
    for name, data in files.items():
        path = HERE/name
        require(path.is_file() and path.read_bytes()==data, 'Missing or stale: '+name)
    require({p.stem for p in (HERE/'icons').glob('*.png')} == set(icons), 'Unexpected exported icon')
    payload = (HERE/PACK).read_bytes()
    check_pack(payload, icons)
    print(f'OK: 24 models + fallbacks, atlas, horizon, {PACK} (84.0, {len(payload)} bytes)')
    print('preview-pack.sha1:',hashlib.sha1(payload).hexdigest())
    print('SHA-256:',hashlib.sha256(payload).hexdigest())


if __name__ == '__main__':
    main()
