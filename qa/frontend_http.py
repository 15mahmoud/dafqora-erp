"""Loopback-only transport for checking a built frontend and same-origin API."""
from functools import partial
from html.parser import HTMLParser
import http.client
from http.server import SimpleHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from threading import Thread
from urllib.parse import urljoin, urlsplit
from urllib.request import ProxyHandler, build_opener

class WorkspaceHandler(SimpleHTTPRequestHandler):
    def __init__(self, *args, directory, upstream):
        self.upstream = upstream
        super().__init__(*args, directory=directory)

    def log_message(self, fmt, *args):
        pass

    def list_directory(self, path):
        self.send_error(404)
        return None

    def do_GET(self):
        if self.path.startswith('/api/'):
            self.proxy()
        else:
            super().do_GET()

    def do_POST(self):
        self.proxy()

    do_PUT = do_POST
    do_PATCH = do_POST
    do_DELETE = do_POST

    def proxy(self):
        if not self.path.startswith('/api/'):
            self.send_error(404)
            return
        size = int(self.headers.get('Content-Length', '0'))
        if not (0 <= size <= 4 * 1024 * 1024):
            self.send_error(413)
            return
        body = self.rfile.read(size) if size else None
        keep = ('Authorization', 'Content-Type', 'Accept', 'X-Idempotency-Key')
        headers = {h: self.headers[h] for h in keep if h in self.headers}
        conn = http.client.HTTPConnection('127.0.0.1', self.upstream, timeout=15)
        try:
            conn.request(self.command, self.path, body, headers=headers)
            res = conn.getresponse()
            payload = res.read()
            self.send_response(res.status)
            self.send_header('Content-Type', res.getheader('Content-Type', 'application/json'))
            self.send_header('Content-Length', str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
        finally:
            conn.close()

class PreviewServer(ThreadingHTTPServer):
    def handle_error(self, request, client_address):
        import sys
        if not isinstance(sys.exc_info()[1], (BrokenPipeError, ConnectionResetError)):
            super().handle_error(request, client_address)

class EntryAssets(HTMLParser):
    def __init__(self):
        super().__init__()
        self.assets = {}
    def handle_starttag(self, tag, attrs):
        props = dict(attrs)
        if tag == 'script' and props.get('src'):
            self.assets[props['src']] = 'script'
        if tag == 'link' and props.get('rel') in ('stylesheet', 'icon') and props.get('href'):
            self.assets[props['href']] = props['rel']

def preview(frontend, api_port):
    root = Path(frontend).resolve(strict=True)
    if not (root/'index.html').is_file():
        raise ValueError('Frontend distribution is missing index.html')
    handler = partial(WorkspaceHandler, directory=str(root), upstream=api_port)
    httpd = PreviewServer(('127.0.0.1', 0), handler)
    Thread(target=httpd.serve_forever, daemon=True).start()
    return httpd

def validate_frontend(base):
    opener = build_opener(ProxyHandler({}))
    with opener.open(base+'/', timeout=5) as response:
        html = response.read().decode('utf-8')
    if '<app-root' not in html or 'Dafqora' not in html:
        raise ValueError('Frontend page did not contain the expected app root and identity.')
    assets = EntryAssets()
    assets.feed(html)
    if {'script','stylesheet','icon'} - set(assets.assets.values()):
        raise ValueError('Missing frontend script, stylesheet, or brand icon reference.')
    for url, kind in assets.assets.items():
        target = urljoin(base+'/', url)
        if urlsplit(target).netloc != urlsplit(base).netloc:
            raise ValueError('Frontend entry page requires an unexpected external asset.')
        with opener.open(target, timeout=5) as response:
            if not response.read():
                raise ValueError(f'Empty frontend {kind} asset.')
    return len(assets.assets)
