#!/usr/bin/env python3
"""Rehearse a v11 -> current upgrade against a restored, synthetic PostgreSQL copy."""
import argparse, base64, json, os, secrets, socket, subprocess, sys, tempfile, time
from pathlib import Path
from contextlib import ExitStack
import urllib.request, urllib.error
import psycopg
from psycopg import sql

arg=argparse.ArgumentParser(description=__doc__)
arg.add_argument('--old-jar',type=Path,required=True)
arg.add_argument('--new-jar',type=Path,required=True)
arg.add_argument('--pg-home',type=Path,required=True)
arg.add_argument('--client-bin',type=Path,required=True)
arg.add_argument('--json',type=Path,required=True)
a=arg.parse_args()
pg=a.pg_home.resolve(strict=True)
client=a.client_bin.resolve(strict=True)
old=a.old_jar.resolve(strict=True)
new=a.new_jar.resolve(strict=True)
if old==new: raise SystemExit('Use independent baseline and release-candidate jars')
env=os.environ|{'LD_LIBRARY_PATH':str(pg/'lib')+':'+os.environ.get('LD_LIBRARY_PATH','')}
def port():
    with socket.socket() as s:
        s.bind(('127.0.0.1',0)); return s.getsockname()[1]
def stop(p):
    if p.poll() is None:
        p.terminate()
        try: p.wait(timeout=18)
        except subprocess.TimeoutExpired: p.kill(); p.wait(timeout=5)
def cmd(argv, **kw):
    return subprocess.run(argv, check=True,env=env,**kw)
def wait(proc, test, time_limit=80):
    end=time.monotonic()+time_limit
    while time.monotonic()<end and proc.poll() is None:
        try: return test()
        except (OSError,psycopg.OperationalError,urllib.error.URLError):
            time.sleep(.35)
    raise RuntimeError(f'Process did not become ready (exit {proc.poll()})')
pg_port=port()
admin=dict(host='127.0.0.1',port=pg_port,user='restore_admin',autocommit=True,connect_timeout=2)
base_names=('baseline_fixture','restored_fixture','rollback_fixture')
checks=[]
def admin_conn(db):
    return psycopg.connect(dbname=db,**admin)
def snapshot(db):
    projection={
        'products':'id,sku,selling_price,default_cost_price',
        'stock_balances':'id,quantity_on_hand,weighted_avg_cost',
        'stock_movements':'id,quantity_delta,balance_after',
        'wholesale_sales':'id,total_amount,paid_amount,returned_amount',
        'purchase_orders':'id,status',
        'purchase_invoices':'id,total_amount,paid_amount',
        'payments':'id,direction,amount',
        'payment_allocations':'id,target_type,allocated_amount',
    }
    with admin_conn(db) as connection:
        return {table:connection.execute(f'SELECT {columns} FROM {table} ORDER BY id').fetchall()
                for table,columns in projection.items()}
def assert_version(db,test):
    with admin_conn(db) as c:
        result=c.execute('SELECT max(version::int) FROM flyway_schema_history WHERE success').fetchone()[0]
    assert result==test,(db,result,test)
with tempfile.TemporaryDirectory(prefix='dafqora-upgrade-') as d, ExitStack() as stack:
    root=Path(d); data=root/'pgdata'
    init=[pg/'bin'/'initdb','-U','restore_admin','--locale=C','--encoding=UTF8','--auth=trust','-D',data]
    if (pg/'share'/'postgresql'/'postgres.bki').exists(): init+=['-L',pg/'share'/'postgresql']
    cmd(init,stdout=subprocess.DEVNULL)
    migrate,runtime=secrets.token_urlsafe(32),secrets.token_urlsafe(32)
    (data/'pg_hba.conf').write_text(
        'host all businessos_app 127.0.0.1/32 scram-sha-256\n'
        'host all businessos_migration 127.0.0.1/32 scram-sha-256\n'
        'host all restore_admin 127.0.0.1/32 trust\n',encoding='ascii')
    log=stack.enter_context((root/'postgres.log').open('w+'))
    process=subprocess.Popen([pg/'bin'/'postgres','-D',data,'-h','127.0.0.1','-p',str(pg_port),
        '-c','unix_socket_directories='],env=env,stdout=log,stderr=subprocess.STDOUT)
    stack.callback(stop,process)
    with wait(process,lambda:admin_conn('postgres')) as c:
        for user,password,rls in [('businessos_migration',migrate,'BYPASSRLS'),('businessos_app',runtime,'NOBYPASSRLS')]:
            c.execute(sql.SQL('CREATE ROLE {} WITH LOGIN PASSWORD {} NOSUPERUSER '+rls).format(sql.Identifier(user),sql.Literal(password)))
        for name in base_names: c.execute(sql.SQL('CREATE DATABASE {}').format(sql.Identifier(name)))
    with admin_conn(base_names[0]) as c:
        c.execute('GRANT CREATE,USAGE ON SCHEMA public TO businessos_migration')
        c.execute('GRANT USAGE ON SCHEMA public TO businessos_app')
    secret=base64.b64encode(secrets.token_bytes(48)).decode()
    def launch(jar,db,tag,prod=False):
        ap=port()
        while ap==pg_port: ap=port()
        web=stack.enter_context((root/(tag+'.log')).open('w+'))
        e=env|{'PORT':str(ap),'SERVER_ADDRESS':'127.0.0.1',
            'DB_URL':f'jdbc:postgresql://127.0.0.1:{pg_port}/{db}','DB_APP_USERNAME':'businessos_app','DB_APP_PASSWORD':runtime,
            'FLYWAY_ENABLED':'false' if prod else 'true','JWT_SECRET':secret}
        if prod: e['SPRING_PROFILES_ACTIVE']='prod'
        else: e.update(DB_MIGRATION_USERNAME='businessos_migration',DB_MIGRATION_PASSWORD=migrate)
        process=subprocess.Popen(['java','-jar',jar],env=e,stdout=web,stderr=subprocess.STDOUT)
        stack.callback(stop,process)
        base=f'http://127.0.0.1:{ap}'
        def ready():
            with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(base+'/actuator/health/readiness',timeout=3) as r:return r.status
        try: wait(process,ready)
        except RuntimeError:
            web.seek(0)
            for row in web.read().splitlines()[-18:]: print(row.replace(migrate,'[redacted]').replace(runtime,'[redacted]').replace(secret,'[redacted]'),file=sys.stderr)
            raise
        return process,base
    original,base=launch(old,base_names[0],'v11')
    cmd([sys.executable,Path(__file__).with_name('smoke.py'),'--base-url',base,'--i-am-using-a-disposable-db'])
    assert_version(base_names[0],11)
    state=snapshot(base_names[0])
    assert len(state['wholesale_sales']) and len(state['stock_movements'])
    stop(original)
    dump=root/'snapshot.dump'
    flags=['-h','127.0.0.1','-p',str(pg_port),'-U','restore_admin']
    cmd([client/'pg_dump',*flags,'-Fc','-f',dump,base_names[0]])
    assert dump.stat().st_size>1000
    for db in base_names[1:]:
        cmd([client/'pg_restore',*flags,'--exit-on-error','-d',db,dump])
        assert_version(db,11)
        assert snapshot(db)==state
    checks.append('v11 custom-format backup restored twice with exact records')
    upgraded,_=launch(new,base_names[1],'v17-migrate')
    assert_version(base_names[1],17)
    assert snapshot(base_names[1])==state
    stop(upgraded)
    checks.append('v11 to v17 migrations preserved stock, sales, collections and purchasing records')
    served,_=launch(new,base_names[1],'v17-prod',True)
    assert snapshot(base_names[1])==state
    stop(served)
    rollback,_=launch(old,base_names[2],'rollback-v11')
    assert snapshot(base_names[2])==state
    stop(rollback)
    checks.append('v17 production profile readied without migration credentials; untouched v11 clone also booted')
    a.json.write_text(json.dumps({'status':'PASS','synthetic':True,'tables':{k:len(v) for k,v in state.items()},'checks':checks},indent=2)+'\n')
    print('PASS:',*checks,sep='\n- ')
