"""Check 26.1.2 Chinese glyphs in actual Showcase frames. Offline by default; no game launch."""
import argparse
import hashlib
import json
import math
import re
import subprocess
import sys
import urllib.request
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
VERSION = '895e3cb889ec35a202e0ff6aa20e909154895a35'
CLIENT = '4e618f09a0c649dde3fdf829df443ce0b8831e65'
INDEX = '7c9bc21cef31bd38eff99957e18e957fb491f38e'


def require(ok, label):
    if not ok:
        sys.exit(label)


def assets(cache, download):
    def checked(name, digest, url):
        path = cache / name
        if not path.exists() and download:
            require(not cache.is_relative_to(ROOT), 'keep the client files outside the working tree')
            cache.mkdir(parents=True, exist_ok=True)
            with urllib.request.urlopen(url, timeout=90) as stream:
                blob = stream.read()
            require(hashlib.sha1(blob).hexdigest() == digest, 'download mismatch: ' + name)
            with path.open('xb') as f:
                f.write(blob)
        require(path.is_file() and hashlib.sha1(path.read_bytes()).hexdigest() == digest,
                'missing or incorrect asset: ' + name)
        return path

    metadata = 'https://piston-meta.mojang.com/v1/packages/'
    version = json.loads(checked('version.json', VERSION, metadata + VERSION + '/26.1.2.json').read_bytes())
    require(version['downloads']['client']['sha1'] == CLIENT and version['assetIndex']['sha1'] == INDEX, 'wrong version')
    client = checked('client.jar', CLIENT, version['downloads']['client']['url'])
    index = json.loads(checked('30.json', INDEX, version['assetIndex']['url']).read_bytes())['objects']

    def font(key):
        digest = index['minecraft/font/' + key]['hash']
        return checked(Path(key).name, digest, 'https://resources.download.minecraft.net/' + digest[:2] + '/' + digest)

    return client, json.loads(font('include/unifont.json').read_bytes()), font('unifont.zip')


def sample(client, classes):
    # The prefix is a formatting marker; include both visible adapter suffixes in the check.
    adapter = (ROOT / 'src/main/java/dev/mcagora/preview/PreviewMenus.java').read_text(encoding='utf-8')
    match = re.search(r'frame.title\(\) \+ \(custom \? "([^"]+)" : "([^"]+)"\)', adapter)
    require(match, 'verify changing title suffixes before checking')
    suffixes = match.groups()
    bitmap = []
    with zipfile.ZipFile(client) as jar:
        def providers(key):
            return json.loads(jar.read('assets/minecraft/font/' + key + '.json'))['providers']

        require([item['id'] for item in providers('default')] == [
            'minecraft:include/space', 'minecraft:include/default', 'minecraft:include/unifont'], 'font priority')
        advances = providers('include/space')[0]['advances']
        for provider in providers('include/default'):
            chars = provider['chars']
            file = 'assets/minecraft/textures/' + provider['file'].split(':')[1]
            queries = [f'{ord(c)}:{x}:{y}' for y, row in enumerate(chars) for x, c in enumerate(row) if c != '\0']
            bitmap.append(' '.join([file, str(len(chars[0])), str(len(chars)), str(provider.get('height', 8)), *queries]))
    cmd = ['java', '-Djava.awt.headless=true', '-Dstdout.encoding=UTF-8', '-cp', str(classes),
           str(Path(__file__).with_name('Layout.java')), str(client), *suffixes]
    result = subprocess.run(cmd, input='\n'.join(bitmap), capture_output=True, encoding='utf-8')
    require(result.returncode == 0, result.stderr)
    titles, cells, frames = set(), [], 0
    for row in result.stdout.splitlines():
        kind, key, *values = row.split('\t')
        if kind == 'cell':
            titles.update(key + suffix for suffix in suffixes)
            slot, *lines = values
            require(0 <= int(slot) < 54 and len(lines) <= 9 and len(lines[0]) <= 18 and
                    all(len(line) <= 20 for line in lines[1:]), 'invalid cell: ' + row)
            cells.append((key, int(slot), lines))
        elif kind == 'glyph':
            advances.setdefault(chr(int(key)), int(values[0]))
        elif kind == 'frames':
            frames = int(key)
    require(frames > 0 and len(titles) == 16 and all(any(line in lines for _, _, lines in cells)
            for line in ('扩建 17900 金币', '购买 指南针 × 64', '正在预演，请稍候', '预演完成 · 未发货')),
            'expected all eight screens and boundary states')
    return frames, titles, cells, advances


def measure(client, unifont, archive, classes):
    frames, titles, cells, metrics = sample(client, classes)
    texts = titles | {line for _, _, lines in cells for line in lines}
    chars = set(''.join(texts))
    need = chars - metrics.keys()
    provider, = [p for p in unifont['providers'] if p.get('hex_file') == 'minecraft:font/unifont.zip']
    with zipfile.ZipFile(archive) as z:
        name, = [s for s in z.namelist() if s.endswith('.hex')]
        for row in z.read(name).splitlines():
            key, bits = row.split(b':')
            char = chr(int(key, 16))
            if char not in need or int(bits, 16) == 0:
                continue
            # 16 scanlines. Use a conservative ceiling for any odd source widths.
            step = len(bits) // 16
            mask = 0
            for offset in range(0, len(bits), step):
                mask |= int(bits[offset:offset + step], 16)
            width = mask.bit_length() - (mask & -mask).bit_length() + 1
            for item in provider['size_overrides']:
                if item['from'] <= char <= item['to']:
                    width = item['right'] - item['left'] + 1
            metrics[char] = math.ceil(width / 2) + 1
    missing = sorted(chars - metrics.keys())
    require(not missing, 'missing glyphs: ' + str(missing))

    def width(line):
        return sum(metrics[c] for c in line)

    title_px, widest_title = max((width(t), t) for t in titles)
    line_px, widest_line = max((width(l), l) for _, _, lines in cells for l in lines)
    line_count = max(len(lines) for _, _, lines in cells)
    require(title_px <= 160, 'title too wide')
    require(line_count * 10 + 16 < 240, 'tooltip too tall')
    # Conservative: at any pointer x, the wider side has at least half the screen.
    # Include 12 px cursor offset, 8 px padding and 4 px shadow/italic contingency.
    scales = []
    for screen_w, screen_h in [(1280, 720), (1920, 1080)]:
        max_scale = min(screen_w // 320, screen_h // 240)
        for scale in range(2, max_scale + 1):
            w, h = math.ceil(screen_w / scale), math.ceil(screen_h / scale)
            margin = w // 2 - line_px - 24
            require(margin >= 0 and h >= 222, 'not enough space')
            scales.append({'screen': f'{screen_w}x{screen_h}', 'scale': scale, 'max_by_320x240': scale == max_scale,
                           'gui': [w, h], 'vertical_spare': h - 222, 'tip_horizontal_spare': margin})
    return {'version': '26.1.2', 'locale': 'zh_CN', 'kind': 'font metrics estimate, not gameplay',
            'frames': frames, 'distinct_tooltips_by_slot': len(cells), 'titles': len(titles),
            'strings': len(texts), 'characters': len(chars), 'unicode_fallback': len(need), 'missing': missing,
            'widest_title': [widest_title, title_px], 'widest_tooltip_line': [widest_line, line_px],
            'tooltip_lines_max': line_count, 'scales': scales}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--cache', type=Path, required=True, help='private, local assets directory outside repository')
    parser.add_argument('--download', action='store_true', help='retrieve missing files from version-pinned official endpoints')
    parser.add_argument('--classes', type=Path, default=ROOT / 'target/classes')
    args = parser.parse_args()
    result = measure(*assets(args.cache.resolve(), args.download), args.classes)
    print(json.dumps(result, ensure_ascii=False, indent=2))
