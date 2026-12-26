"""No live endpoints. python -I -B tests/soak.py [--cycles 72] [--period 60]."""
import argparse
import concurrent.futures as cf
import json
import logging
import math
import os
from pathlib import Path
import secrets
import shutil
import sys
import tempfile
import threading
import time
from unittest.mock import patch


def run(root, cycles, period):
    for k in list(os.environ):
        if k.startswith(('HUB_', 'SHIYE_', 'HERMES_', 'INBOX_', 'LAN_AGENT_')):
            del os.environ[k]
    for d in ('accounts','browser','data','backups'):
        (root/d).mkdir()
    os.environ.update(HUB_DATA=str(root/'data'),HUB_BROWSER_DIR=str(root/'browser'),
                      HUB_ACCOUNTS_DIR=str(root/'accounts'),HUB_PRIMARY_USER='demo_owner',HUB_SCHEDULE='0')
    sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'server'))
    import hub, accounts, store, snapshots, offsite, hot_boards, feeds, service_metrics
    assert store.DATA==root/'data' and store.account_root()==root/'accounts'
    snapshots.BACKUPS=root/'backups'
    try:
        import psutil
        proc=psutil.Process()
    except ImportError:
        proc=None
    users=[]
    hot_boards.DEFAULT_SOURCES=()
    for i in range(8):
        who=f'synthetic{i}'
        assert accounts.create(who,secrets.token_urlsafe(26)) is None
        with store.use(who),store.db(True) as db:
            token=accounts.new_device(db,account_login=True)['token']
            sid=db.execute("INSERT INTO sources(name,url,category) VALUES(?,?,'subscription')",
                           (who,'https://example.org/'+who)).lastrowid
            db.executemany("""INSERT INTO items(id,source,native_id,title,body,url,image,kind,published,collected,updated,fingerprint)
                              VALUES(?,?,?,?,?,'','','article',?,?,0,'test')""",
                [(f'{j:032x}',sid,str(j),who,'A'*256,1700000000+j,1700000000+j) for j in range(64)])
        users.append((who,token))
    def read(i):
        who,token=users[i%8]
        tick=time.monotonic()
        with hub.app.test_client() as client:
            resp=client.get('/api/v1/items?filter=following',base_url='https://localhost',
                            headers={'Authorization':'Bearer '+token})
            if resp.status_code!=200:
                raise AssertionError(('HTTP error',resp.status_code))
            rows=resp.json['items']
            assert len(rows)==30 and all(row['title']==who for row in rows)
        return int(1000*(time.monotonic()-tick))
    def download(url,*args,**kwargs):
        who=store.space.get()
        assert url=='https://example.org/'+who
        if who=='synthetic0':
            time.sleep(.18)
        return (f'<rss><channel><item><title>{who}</title><guid>story{epoch}</guid>'
                f'<link>https://example.org/{who}/{epoch}</link><description>{who}</description>'
                '</item></channel></rss>').encode()
    def fetch(pair):
        with store.use(pair[0]):
            hub._run_batch(True,None,None)
    def snapshot():
        result=offsite.export()
        assert result['count']==9
        # Exports are fixture-only. Exercise staged recovery with an independent decision.
        dest=offsite.prepare(result['name'],result['guard_sha256'],result['manifest_sha256'])
        assert dest['count']==9
        for row in (dest,result):
            path=root/'backups'/row['name']
            assert path.resolve().parent==root/'backups'
            shutil.rmtree(path)
    began=time.monotonic()
    baseline=store.now()
    virtual=baseline
    times=[]
    peak=threads=0
    restores=0
    with patch.object(feeds,'download',new=download),cf.ThreadPoolExecutor(10) as clients,cf.ThreadPoolExecutor(9) as jobs:
        for cycle in range(cycles):
            tick=time.monotonic()
            epoch=cycle
            tasks=[jobs.submit(fetch,u) for u in users]
            daily=cycle%max(1,int(86400/period) if period else 24)==0
            if daily:
                tasks.append(jobs.submit(snapshot))
                restores+=1
            times.extend(clients.map(read,range(10 if period else 40)))
            for f in tasks:
                f.result(timeout=60)
            q=hub.fetch_pool.summary()
            assert not q['queued'] and not q['running']
            if daily:
                # Fast mode advances only the backup calendar. Network and SQLite timeouts use real time.
                virtual=baseline+cycle*3600 if not period else store.now()
                with patch.object(snapshots,'now',return_value=virtual):
                    for name in accounts.names():
                        with store.use(name):
                            snapshots.daily()
            metrics=service_metrics.summary(hub.fetch_pool)
            assert metrics['samples']<=512 and metrics['failures']==0
            peak=max(peak,round(proc.memory_info().rss/1048576,1) if proc else metrics['rss_mib'] or 0)
            threads=max(threads,threading.active_count())
            if cycle%12==0 or cycle+1==cycles:
                print(json.dumps(dict(cycles=cycle+1,seconds=round(time.monotonic()-began,1),
                    requests=len(times),p95_ms=sorted(times)[math.ceil(.95*len(times))-1],errors=0,
                    peak_mib=peak,threads=threads,restores=restores,queued=q['queued'],
                    db_mib=round(sum(p.stat().st_size for p in root.rglob('*.sqlite'))/1048576,2))),flush=True)
            if period and cycle+1<cycles:
                time.sleep(max(0,period-(time.monotonic()-tick)))
    for who,_ in users:
        with store.use(who),store.db() as db:
            assert db.execute('pragma integrity_check').fetchone()[0]=='ok'
            assert not db.execute('pragma foreign_key_check').fetchone()
            assert db.execute('select count(*) from items').fetchone()[0]>64
    print('PASS isolated mixed load, recovery and integrity',flush=True)


if __name__=='__main__':
    parser=argparse.ArgumentParser()
    parser.add_argument('--cycles',type=int,default=72)
    parser.add_argument('--period',type=int,default=0)
    args=parser.parse_args()
    if not 1<=args.cycles<=10000 or not 0<=args.period<=3600 or not __debug__:
        raise SystemExit('invalid test settings')
    with tempfile.TemporaryDirectory(prefix='shiye-soak-') as folder:
        with patch('socket.socket.connect',side_effect=AssertionError('external connection disabled')):
            run(Path(folder),args.cycles,args.period)
