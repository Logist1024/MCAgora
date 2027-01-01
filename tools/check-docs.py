"""Check the current documentation, trace rows and (optionally) a built plugin. Python 3, stdlib only."""

import re
import sys
from pathlib import Path
from urllib.parse import unquote, urlsplit
from xml.etree import ElementTree
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
DOCS = ROOT / 'docs'
PROMPTS = ROOT / '开发提示词'


def text(path):
    return path.read_text(encoding='utf-8')


def check(condition, message):
    if not condition:
        raise SystemExit(message)


def trace():
    source = re.findall(r'^- Q(\d+) ', text(PROMPTS / 'BASELINE.md'), re.M)
    expected = [str(i) for i in range(1, 125)]
    rows = [line for line in text(DOCS / 'design/TRACE.md').splitlines() if line.startswith('| Q')]
    check(source == expected, 'Check BASELINE numbering')
    check([row.split('|')[1].strip() for row in rows] == ['Q' + i for i in expected],
          'Trace must contain Q1..Q124 exactly once, in order')
    for row in rows:
        cells = [s.strip() for s in row.strip('|').split('|')]
        check(len(cells) == 6 and all(cells) and '](' in cells[2]
              and re.fullmatch(r'M[0-8](/M[0-8])*', cells[3]), f'Incomplete row: {row}')
    print(f'{len(rows)} trace rows')


def links():
    # Current docs use inline links and explicit HTML anchors or source line ranges.
    pages = [ROOT / 'README.md', *DOCS.rglob('*.md'), *PROMPTS.glob('*.md')]
    count = 0
    for page in pages:
        for target in re.findall(r'\]\(([^)\n]+)\)', text(page)):
            url = urlsplit(target)
            if url.scheme or url.netloc:
                continue
            path = (page.parent / unquote(url.path)).resolve() if url.path else page
            error = f'{page.relative_to(ROOT)}: {target}'
            check(path.exists() and ROOT in path.parents, error)
            if url.fragment:
                fragment = unquote(url.fragment)
                lines = re.fullmatch(r'L(\d+)(?:-L(\d+))?', fragment)
                body = text(path)
                if lines:
                    first = int(lines[1])
                    check(1 <= first <= int(lines[2] or first) <= len(body.splitlines()), error)
                else:
                    check(body.count(f'<a id="{fragment}"></a>') == 1, error)
            count += 1
    print(f'{len(pages)} documents, {count} local links')


def artifact():
    version = ElementTree.parse(ROOT / 'pom.xml').findtext('{*}version')
    jar = ROOT / 'target' / f'McAgora-{version}.jar'
    resources = ROOT / 'src/main/resources'
    check(f'version: {version}' in text(resources / 'plugin.yml').splitlines(), 'plugin version')
    check(f'const VERSION = "v{version}";' in text(resources / 'web/app.js'), 'web version')
    check(version in text(ROOT / 'README.md').splitlines()[0], 'README version')
    with ZipFile(jar) as plugin:
        check(plugin.testzip() is None, 'ZIP integrity')
        names = set(plugin.namelist())
        check({'dev/mcagora/McAgoraPlugin.class', 'org/sqlite/JDBC.class'} <= names, 'missing classes')
        check(not any(n.startswith(('tools/', 'com/mcagora/', 'org/bukkit/', 'com/google/gson/'))
                      or n.endswith(('mock-server.mjs', 'real-ui-shot.mjs')) for n in names), 'unexpected files')
        meta = plugin.read('META-INF/maven/dev.mcagora/mcagora-plugin/pom.properties')
        check(f'version={version}'.encode() in meta.splitlines(), 'packaged version')
        for path in resources.rglob('*'):
            if path.is_file():
                check(plugin.read(path.relative_to(resources).as_posix()) == path.read_bytes(), str(path))
    print(f'{jar.name}: resources and metadata OK')


if __name__ == '__main__':
    check(sys.argv[1:] in ([], ['--jar']), 'usage: python3 tools/check-docs.py [--jar]')
    trace()
    links()
    if '--jar' in sys.argv:
        artifact()
