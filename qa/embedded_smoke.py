#!/usr/bin/env python3
"""Optional isolated local PostgreSQL + packaged application QA launcher."""
import argparse
import base64
from contextlib import ExitStack
from pathlib import Path
import os
import secrets
import socket
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

try:
    import psycopg
    from psycopg import sql
except ImportError as e:
    raise SystemExit('Install psycopg[binary] into an isolated test runtime first.') from e

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('jar', type=Path, help='Existing Spring Boot JAR')
parser.add_argument('--pg-home', required=True, type=Path, help='PostgreSQL root containing bin/initdb, bin/postgres')
parser.add_argument('--java', default='java')
parser.add_argument('--json', type=Path, help='Optional JSON evidence destination')
parser.add_argument('--frontend', type=Path, help='Optional built Angular browser directory; runs API tests through same-origin local HTTP transport.')
parser.add_argument('--upgrade-ui', action='store_true', help='Run only the extended buyer/onboarding/finance Chromium checks.')
parser.add_argument('--browser-only', action='store_true', help='Skip HTTP assertions and only run the Chromium acceptance suite.')
parser.add_argument('--browser-e2e', action='store_true', help='Run the Playwright browser test against the built frontend after API smoke.')
parser.add_argument('--ui-json', type=Path, help='Optional separate Playwright evidence destination.')
parser.add_argument('--finance', action='store_true', help='Enable API smoke coverage for finance V14+.')
parser.add_argument('--operator-checks', action='store_true', help='Also verify the private operator console; install operator dependencies.')
parser.add_argument('--only-core', action='store_true')
args = parser.parse_args()
if (args.browser_e2e or args.browser_only or args.upgrade_ui) and not args.frontend:
    parser.error('--browser-e2e requires --frontend.')
jar, pg = args.jar.resolve(strict=True), args.pg_home.resolve(strict=True)
if not jar.is_file() or jar.suffix != '.jar' or not all((pg/'bin'/binary).is_file() for binary in ('initdb', 'postgres')):
    parser.error('Provide a packaged JAR and working PostgreSQL binaries.')

def port():
    with socket.socket() as s:
        s.bind(('127.0.0.1', 0))
        return s.getsockname()[1]

def stop(process):
    if process.poll() is None:
        process.terminate()
        try:
            process.wait(timeout=20)
        except subprocess.TimeoutExpired:
            process.kill()
            process.wait(timeout=5)

def wait_until(process, predicate, description, duration=80):
    until = time.monotonic() + duration
    while time.monotonic() < until and process.poll() is None:
        try:
            return predicate()
        except (psycopg.OperationalError, OSError, urllib.error.URLError):
            time.sleep(.35)
    raise RuntimeError(f'{description} did not become available; exit={process.poll()}')

with tempfile.TemporaryDirectory(prefix='dafqora-qa-') as temporary, ExitStack() as cleanup:
    sandbox = Path(temporary)
    pg_port, app_port = port(), port()
    while pg_port == app_port:
        app_port = port()
    env = os.environ.copy()
    env['LD_LIBRARY_PATH'] = str(pg/'lib') + (':' + env['LD_LIBRARY_PATH'] if env.get('LD_LIBRARY_PATH') else '')
    data = sandbox/'pgdata'
    init_args = [str(pg/'bin'/'initdb'), '-D', str(data), '-U', 'qa_admin', '--encoding=UTF8', '--locale=C',
                 '--auth-local=trust', '--auth-host=trust']
    shared = pg/'share'/'postgresql'
    if (shared/'postgres.bki').exists():
        init_args += ['-L', str(shared)]
    subprocess.run(init_args, check=True, env=env, stdout=subprocess.DEVNULL)
    (data/'pg_hba.conf').write_text(
        'host all businessos_app 127.0.0.1/32 scram-sha-256\n'
        'host all businessos_migration 127.0.0.1/32 scram-sha-256\n'
        'host all qa_admin 127.0.0.1/32 trust\n'
        'host all businessos_operator 127.0.0.1/32 scram-sha-256\n', encoding='utf8')
    pg_log = cleanup.enter_context((sandbox/'postgres.log').open('w+', encoding='utf8'))
    app_log = cleanup.enter_context((sandbox/'server.log').open('w+', encoding='utf8'))
    server = subprocess.Popen([str(pg/'bin'/'postgres'), '-D', str(data), '-h', '127.0.0.1', '-p', str(pg_port),
                              '-c', 'unix_socket_directories=', '-c', 'fsync=off'],
                             env=env, stdout=pg_log, stderr=subprocess.STDOUT)
    cleanup.callback(stop, server)
    migrate, runtime = secrets.token_urlsafe(30), secrets.token_urlsafe(30)
    db = 'dafqora_qa'
    cfg = dict(host='127.0.0.1', port=pg_port, user='qa_admin', connect_timeout=2)
    try:
        with wait_until(server, lambda: psycopg.connect(dbname='postgres', autocommit=True, **cfg), 'PostgreSQL') as conn:
            conn.execute(sql.SQL('CREATE ROLE businessos_migration LOGIN PASSWORD {} NOSUPERUSER BYPASSRLS').format(sql.Literal(migrate)))
            conn.execute(sql.SQL('CREATE ROLE businessos_app LOGIN PASSWORD {} NOSUPERUSER NOBYPASSRLS').format(sql.Literal(runtime)))
            conn.execute('CREATE DATABASE dafqora_qa')
        with psycopg.connect(dbname=db, autocommit=True, **cfg) as conn:
            conn.execute('GRANT CREATE,USAGE ON SCHEMA public TO businessos_migration')
            conn.execute('GRANT USAGE ON SCHEMA public TO businessos_app')
        app_env = env | {
            'PORT': str(app_port), 'SERVER_ADDRESS': '127.0.0.1', 'DB_PORT': str(pg_port), 'DB_HOST': '127.0.0.1',
            'DB_NAME': db, 'DB_URL': f'jdbc:postgresql://127.0.0.1:{pg_port}/{db}',
            'DB_APP_USERNAME': 'businessos_app', 'DB_APP_PASSWORD': runtime,
            'DB_MIGRATION_USERNAME': 'businessos_migration', 'DB_MIGRATION_PASSWORD': migrate,
            'FLYWAY_ENABLED': 'true', 'JWT_SECRET': base64.b64encode(secrets.token_bytes(48)).decode(),
        }
        app = subprocess.Popen([args.java, '-jar', str(jar)], env=app_env, stdout=app_log, stderr=subprocess.STDOUT)
        cleanup.callback(stop, app)
        base = f'http://127.0.0.1:{app_port}'
        def probe():
            opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
            with opener.open(base+'/actuator/health/readiness', timeout=3) as response:
                return response.read()
        wait_until(app, probe, 'BusinessOS readiness')
        if args.frontend:
            from frontend_http import preview, validate_frontend
            httpd = preview(args.frontend, app_port)
            cleanup.callback(httpd.server_close)
            cleanup.callback(httpd.shutdown)
            base = f'http://127.0.0.1:{httpd.server_port}'
            n = validate_frontend(base)
            print(f'PASS built Angular index and {n} linked assets served from same origin', flush=True)
        cmd = [sys.executable, str(Path(__file__).with_name('smoke.py')), '--base-url', base,
               '--i-am-using-a-disposable-db']
        if args.finance:
            cmd.append('--finance')
        if args.only_core:
            cmd.append('--only-core')
        if args.json:
            cmd.extend(('--json', str(args.json)))
        code = 0 if args.browser_only or args.upgrade_ui else subprocess.call(cmd)
        if args.browser_e2e or args.browser_only:
            ui = ['node', str(Path(__file__).with_name('ui-smoke.cjs')), base]
            if args.ui_json:
                ui.append(str(args.ui_json))
            code = max(code, subprocess.call(ui, env=os.environ | {'DAFQORA_DISPOSABLE_QA':'1'}))
        if args.upgrade_ui:
            extended = ['node', str(Path(__file__).with_name('ui-upgrade.cjs')), base]
            if args.ui_json:
                extended.append(str(args.ui_json))
            code = max(code, subprocess.call(extended, env=os.environ | {'DAFQORA_DISPOSABLE_QA':'1'}))
        if args.operator_checks:
            from operator_checks import run as run_operator
            from psycopg.conninfo import make_conninfo
            operator_password = secrets.token_urlsafe(30)
            with psycopg.connect(dbname=db, autocommit=True, **cfg) as conn:
                conn.execute(sql.SQL("CREATE ROLE businessos_operator LOGIN PASSWORD {} NOSUPERUSER NOBYPASSRLS")
                    .format(sql.Literal(operator_password)))
                conn.execute((Path(__file__).resolve().parents[1] / "infra" / "operator-grants.sql").read_text())
            def admin():
                return psycopg.connect(dbname=db, **cfg)
            def scoped(user, password):
                return make_conninfo(host="127.0.0.1", port=pg_port, dbname=db, user=user, password=password)
            evidence = run_operator(base, scoped("businessos_operator", operator_password),
                                    scoped("businessos_app", runtime), admin)
            print(f"PASS {len(evidence)} operator acceptance checks", flush=True)
        sys.exit(code)
    except (RuntimeError, psycopg.Error, ValueError, OSError) as exc:
        # Report diagnostics without displaying any generated secrets.
        print(str(exc), file=sys.stderr)
        for f in (pg_log, app_log):
            f.seek(0)
            lines = f.read().splitlines()[-55:]
            for line in lines:
                print(line.replace(migrate, '[redacted]').replace(runtime, '[redacted]'), file=sys.stderr)
        sys.exit(1)
