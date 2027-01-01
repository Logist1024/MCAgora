"""Independent offline HTTPS transport + delivered asset verification, Python 3.11+ and OpenSSL 3."""
from hashlib import sha1, sha256
from http.client import HTTPResponse
import io
import json
import platform
import re
import socket
import ssl
import struct
import sys
from urllib.parse import urlsplit
import zlib
from zipfile import ZipFile

sys.dont_write_bytecode = True
from pack_https import LOOPBACK, PACK, ROOT, serve


def check(ok, message):
    if not ok:
        raise AssertionError(message)


def get(url, ca, host=None):
    """Use the offered path, authority and port. Resolve this socket only to the loopback fixture."""
    target = urlsplit(url)
    ctx = ssl.create_default_context(cafile=ca)
    with socket.create_connection((LOOPBACK, target.port), timeout=6) as sock:
        with ctx.wrap_socket(sock, server_hostname=host or target.hostname) as secure:
            secure.sendall(f'GET {target.path} HTTP/1.1\r\nHost: {target.netloc}\r\nConnection: close\r\n\r\n'.encode())
            with HTTPResponse(secure) as response:
                response.begin()
                data = response.read()
                check(len(data) == int(response.getheader('Content-Length')), 'incomplete response')
                return response.status, response.getheader('Content-Type'), data, secure.version()


def png(data, size):
    """Decode the generator's strict non-interlaced RGBA8, filter-0 format, checking all CRCs."""
    stream = io.BytesIO(data)
    check(stream.read(8) == b'\x89PNG\r\n\x1a\n', 'PNG signature')

    def chunk(expected):
        length, name = struct.unpack('>I4s', stream.read(8))
        block = stream.read(length)
        crc, = struct.unpack('>I', stream.read(4))
        check(name == expected and zlib.crc32(name+block) == crc, 'PNG chunk/CRC')
        return block

    check(struct.unpack('>IIBBBBB', chunk(b'IHDR')) == (size, size, 8, 6, 0, 0, 0), 'PNG header')
    raw = zlib.decompress(chunk(b'IDAT'))
    check(not chunk(b'IEND') and stream.read() == b'', 'PNG trailer')
    stride = 4 * size + 1
    check(len(raw) == stride * size and not any(raw[::stride]), 'PNG rows or unexpected filter')
    rgba = b''.join(raw[i+1:i+stride] for i in range(0, len(raw), stride))
    check(any(rgba[3::4]) and len(set(rgba)) > 2, 'empty image')
    return rgba


def inspect(data):
    mapping = json.loads((PACK.parent/'fallback.json').read_bytes())
    source = (ROOT/'src/main/java/dev/mcagora/preview/Showcase.java').read_text(encoding='utf8')
    icons = source.split('enum Icon {', 1)[1].split(';', 1)[0]
    check(mapping == dict(re.findall(r'(\w+)\("([A-Z_]+)"\)', icons)) and len(mapping) == 24, 'fallback mismatch')
    with ZipFile(io.BytesIO(data)) as archive:
        check(archive.testzip() is None and len(archive.namelist()) == 75, 'ZIP contents or CRC')
        meta = json.loads(archive.read('pack.mcmeta'))['pack']
        check(meta['min_format'] == meta['max_format'] == [84, 0], 'wrong version')
        check(archive.read('LICENSE.txt').strip(), 'missing license')
        png(archive.read('pack.png'), 128)
        for key in mapping:
            entry = json.loads(archive.read(f'assets/mcagora/items/{key}.json'))['model']
            check(entry == {'type':'minecraft:model','model':'mcagora:item/'+key}, 'item: '+key)
            model = json.loads(archive.read(f'assets/mcagora/models/item/{key}.json'))
            check(model['parent'] == 'minecraft:item/generated' and model['textures']['layer0'] == entry['model'],
                  'model: '+key)
            pixels = png(archive.read(f'assets/mcagora/textures/item/{key}.png'), 48)
            source = png((PACK.parent/'icons'/(key+'.png')).read_bytes(), 24)
            for y in range(24):
                row = source[y*96:(y+1)*96]
                enlarged = b''.join(row[i:i+4]*2 for i in range(0, 96, 4))
                check(pixels[y*384:(y+1)*384] == enlarged*2, 'texture pixels: '+key)
    return {'format':'84.0', 'entries':75, 'decoded_png':25, 'models':24, 'fallback_matches':24,
            'pixels_match_2x_source':24}


def verify(data, expected):
    if sha1(data).hexdigest() != expected:
        raise ValueError('ZIP does not match the advertised SHA-1')
    return inspect(data)


def main():
    with serve() as pack:
        status, mime, body, version = get(pack.url, pack.ca)
        check(status == 200 and mime == 'application/zip' and body == PACK.read_bytes(), 'not the intended ZIP')
        checks = verify(body, pack.sha1)
        error, _, empty, _ = get(pack.missing_url, pack.ca)
        check(error == 404 and empty == b'', 'missing ZIP must not return an index or default pack')
        try:
            verify(body, '0'*40)
        except ValueError as e:
            check('advertised SHA-1' in str(e), 'unexpected verification error')
        else:
            raise AssertionError('stale SHA-1 accepted')
        try:
            get(pack.url, pack.ca, 'other.mcagora.test')
        except ssl.SSLCertVerificationError as e:
            check('hostname mismatch' in e.verify_message.lower(), 'unexpected TLS error')
        else:
            raise AssertionError('wrong hostname accepted')
        check(pack.requests == [{'status':200, 'bytes':len(body)}, {'status':404, 'bytes':0}], 'unexpected request')
    check(not pack.ca.exists(), 'temporary certificate retained')
    with socket.socket() as sock:
        check(sock.connect_ex((LOOPBACK, pack.port)) != 0, 'listener survived context exit')
    print(json.dumps({'scope':'loopback only; not Minecraft client loading or public hosting',
                      'python':platform.python_version(), 'openssl':ssl.OPENSSL_VERSION, 'transport':version,
                      'host':pack.host, 'requests':pack.requests, 'content_type':mime,
                      'sha1':pack.sha1, 'sha256':sha256(body).hexdigest(), 'verified':checks,
                      'wrong_hostname_rejected':True, 'wrong_hash_rejected':True,
                      'listener_closed':True, 'temporary_ca_removed':True}, indent=2))


if __name__ == '__main__':
    main()
