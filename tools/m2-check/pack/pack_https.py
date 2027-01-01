"""Loopback-only TLS fixture for the M2 pack. The authority exists only in this test."""
from contextlib import contextmanager
from hashlib import sha1
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import ssl
import subprocess
import tempfile
from threading import Thread
from types import SimpleNamespace

ROOT = Path(__file__).resolve().parents[3]
PACK = ROOT / 'assets/m2/mcagora-26.1.2.zip'
HOST = 'pack.mcagora.test'
LOOPBACK = '127.0.0.1'


def tls(folder):
    def openssl(*args):
        subprocess.run(['openssl', *args], cwd=folder, check=True, stdout=subprocess.DEVNULL,
                       stderr=subprocess.PIPE)

    # Neither the CA nor its leaf is installed in any trust store. No shared filenames.
    openssl('req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-days', '1',
            '-subj', '/CN=McAgora M2 temporary test CA', '-keyout', 'ca.key', '-out', 'ca.pem',
            '-addext', 'basicConstraints=critical,CA:TRUE,pathlen:0',
            '-addext', 'keyUsage=critical,keyCertSign,cRLSign', '-addext', 'subjectKeyIdentifier=hash')
    openssl('req', '-new', '-newkey', 'rsa:2048', '-nodes', '-subj', '/CN=' + HOST,
            '-keyout', 'server.key', '-out', 'server.csr')
    (folder/'extensions').write_text(f'''basicConstraints=critical,CA:FALSE
keyUsage=critical,digitalSignature,keyEncipherment
extendedKeyUsage=serverAuth
subjectAltName=DNS:{HOST}
subjectKeyIdentifier=hash
authorityKeyIdentifier=keyid
''')
    openssl('x509', '-req', '-days', '1', '-in', 'server.csr', '-CA', 'ca.pem', '-CAkey', 'ca.key',
            '-out', 'server.pem', '-extfile', 'extensions')
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(folder/'server.pem', folder/'server.key')
    return context


@contextmanager
def serve():
    """Yield url, host, port, ca (PEM Path), sha1, missing_url and a sanitized request list."""
    payload = PACK.read_bytes()
    requests = []

    class Handler(BaseHTTPRequestHandler):
        timeout = 6

        def log_message(self, *args):
            pass  # Do not persist any headers, raw request targets or client information.

        def handle(self):
            try:
                super().handle()
            except ssl.SSLError as exc:
                # The explicit wrong-host test aborts the TLS handshake before any HTTP request.
                if exc.reason != 'SSLV3_ALERT_BAD_CERTIFICATE':
                    raise

        def do_GET(self):
            ok = self.path == '/' + PACK.name
            body = payload if ok else b''
            status = 200 if ok else 404
            requests.append({'status': status, 'bytes': len(body)})
            self.send_response(status)
            self.send_header('Content-Type', 'application/zip' if ok else 'text/plain')
            self.send_header('Content-Length', str(len(body)))
            self.send_header('Cache-Control', 'no-store')
            self.end_headers()
            self.wfile.write(body)

    with tempfile.TemporaryDirectory(prefix='mcagora-m2-pack-') as directory:
        folder = Path(directory)
        context = tls(folder)
        with ThreadingHTTPServer((LOOPBACK, 0), Handler) as server:
            server.socket = context.wrap_socket(server.socket, server_side=True, do_handshake_on_connect=False)
            port = server.server_port
            base = f'https://{HOST}:{port}/'
            thread = Thread(target=server.serve_forever, args=(0.1,), daemon=True)
            thread.start()
            try:
                yield SimpleNamespace(host=HOST, port=port, url=base+PACK.name, ca=folder/'ca.pem',
                                      missing_url=base+'missing.zip', sha1=sha1(payload).hexdigest(),
                                      requests=requests)
            finally:
                server.shutdown()
                thread.join()
