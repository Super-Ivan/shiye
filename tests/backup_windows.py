"""Run with python -I -B tests/backup_windows.py on the receiver."""
import io
import os
from pathlib import Path
import json
import sqlite3
import subprocess
import sys
import tempfile
from contextlib import closing
from cryptography.exceptions import InvalidTag

base=Path(__file__).resolve().parents[1]
sys.path.insert(0,str(base/'tools'))
import backup_windows as backup

def run(root):
    vault=root/'vault'
    vault.mkdir()
    receipts=root/'receipts'
    receipts.mkdir()
    index=receipts/'journal.dpapi'
    empty=root/'accounts'
    empty.mkdir()
    source=root/'data'
    source.mkdir()
    export=root/'out'
    export.mkdir()
    env={k:v for k,v in os.environ.items() if not k.startswith(('HUB_','HERMES_','SHIYE_','INBOX_'))}
    env.update(HUB_ACCOUNTS_DIR=str(empty),HUB_DATA=str(source),HUB_PRIMARY_USER='oldreader')
    script=b"""
import sys,os
from pathlib import Path
sys.path.insert(0,sys.argv[1])
import store,accounts,hot_boards,snapshots
snapshots.BACKUPS=Path(sys.argv[2])
store.init()
hot_boards.DEFAULT_SOURCES=()
assert accounts.create('sample','abc12-test-Login') is None
with store.use('sample'),store.db(True) as db:
    accounts.new_device(db,account_login=True)
    db.execute("INSERT INTO sources(name,url,category) VALUES('private-title','https://example.org/','subscription')")
"""+backup.REMOTE
    data=subprocess.check_output([sys.executable,'-I','-B','-c',script.decode(),str(base/'server'),str(export)],env=env)
    assert not list(export.iterdir())
    def save(data):
        path=root/'new'
        record=backup.seal(io.BytesIO(data),path)
        return backup.commit(path,record,vault,index)
    saved=save(data)
    record=backup.records(index)[0]
    assert b'private-title' not in saved.read_bytes()
    assert record['key'].encode() not in index.read_bytes()
    def refuse(primary,errors):
        try:backup.stage(vault,record,root/'bad',base/'server',primary)
        except errors:pass
        else:raise AssertionError('unexpected acceptance')
        assert not (root/'bad').exists()
    refuse('wrongreader',subprocess.CalledProcessError)
    orig=saved.read_bytes()
    saved.write_bytes(orig[:-1])
    refuse('oldreader',InvalidTag)
    saved.write_bytes(orig)
    backup.stage(vault,record,root/'newsite',base/'server','oldreader')
    assert (root/'newsite/accounts/recovery/guard.sqlite').is_file()
    with closing(sqlite3.connect(root/'newsite/accounts/sample.sqlite')) as c:
        assert c.execute('SELECT name FROM sources').fetchone()==('private-title',)
        assert c.execute('SELECT enabled,password FROM profile').fetchone()==(0,'')
        assert not c.execute('SELECT 1 FROM devices').fetchone()
    old=record['meta']['name']
    stamp=int(old.split('-')[1])
    other=vault/'unrelated.sealed'
    other.write_text('test')
    for i in range(1,backup.KEEP+1):
        name=old.replace(str(stamp),str(stamp+i),1)
        save(data.replace(old.encode(),name.encode(),1))
    assert not saved.exists() and other.read_text()=='test'
    assert len(backup.records(index))==backup.KEEP
    assert len(list(vault.glob('offsite-*.sealed')))==backup.KEEP
    print('PASS DPAPI, encrypted export, identity mismatch, truncation, isolated restore and rotation')


if __name__=='__main__':
    with tempfile.TemporaryDirectory() as folder:
        run(Path(folder))
