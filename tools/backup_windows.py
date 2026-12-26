"""Windows companion. Run with python -I in a private directory. See docs/部署与配对.md."""
import argparse
import ctypes as ct
from ctypes import wintypes as wt
import json
import os
from pathlib import Path
import re
import secrets
import shutil
import subprocess
import sys
import tarfile
import tempfile
from threading import Timer
import time

from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes

# The trusted host emits a header and a tar stream. Only the temporary sanitized export is sent.
REMOTE = b"""
import json, os, sys, tarfile, tempfile
import offsite, snapshots
os.umask(0o077)
with tempfile.TemporaryDirectory(dir=snapshots.BACKUPS) as tmp:
    snapshots.BACKUPS=snapshots.Path(tmp)
    record=offsite.export()
    folder=snapshots.BACKUPS/record['name']
    print(json.dumps(record),flush=True)
    with tarfile.open(fileobj=sys.stdout.buffer,mode='w|gz') as tar:
        for p in (folder/'guard.sqlite',*sorted((folder/'bundle').iterdir())):
            tar.add(p,arcname=p.relative_to(folder).as_posix(),recursive=False)
"""
NAME = r'offsite-[0-9]{9,12}-[a-f0-9]{12}'
BLOCK = 1024*1024
KEEP = 7


class Blob(ct.Structure):
    _fields_ = [('size',wt.DWORD),('data',ct.c_void_p)]


def protect(data, decrypt=False):
    """DPAPI current-user scope. No interactive prompt or machine-wide key."""
    win=ct.WinDLL('crypt32',use_last_error=True)
    fn=win.CryptUnprotectData if decrypt else win.CryptProtectData
    fn.argtypes=[ct.POINTER(Blob),ct.c_void_p,ct.c_void_p,ct.c_void_p,ct.c_void_p,wt.DWORD,ct.POINTER(Blob)]
    fn.restype=wt.BOOL
    buf=ct.create_string_buffer(data)
    src=Blob(len(data),ct.addressof(buf))
    dst=Blob()
    if not fn(ct.byref(src),None,None,None,None,1,ct.byref(dst)):
        raise ct.WinError(ct.get_last_error())
    try:
        return ct.string_at(dst.data,dst.size)
    finally:
        ct.memset(dst.data,0,dst.size)
        ct.windll.kernel32.LocalFree(ct.c_void_p(dst.data))


def header(meta):
    if not re.fullmatch(NAME,meta['name']) or not all(re.fullmatch('[a-f0-9]{64}',meta[k])
            for k in ('guard_sha256','manifest_sha256')) or type(meta['count']) is not int or meta['count']<1:
        raise ValueError('invalid receipt')
    return json.dumps(meta,sort_keys=True).encode()


def seal(stream, path):
    raw=stream.readline(2048)
    if not raw.endswith(b'\n'):
        raise ValueError('invalid export')
    meta=json.loads(raw)
    aad=header(meta)
    key,iv=secrets.token_bytes(32),secrets.token_bytes(12)
    enc=Cipher(algorithms.AES(key),modes.GCM(iv)).encryptor()
    enc.authenticate_additional_data(aad)
    with path.open('xb') as out:
        while chunk:=stream.read(BLOCK):
            out.write(enc.update(chunk))
        out.write(enc.finalize())
        out.flush()
        os.fsync(out.fileno())
        if not out.tell():
            raise ValueError('empty archive')
    return dict(meta=meta,key=key.hex(),iv=iv.hex(),tag=enc.tag.hex(),saved=int(time.time()))


def verify(path, record, target=None):
    if path.is_symlink():
        raise ValueError('unexpected link')
    key,iv,tag=(bytes.fromhex(record[s]) for s in ('key','iv','tag'))
    dec=Cipher(algorithms.AES(key),modes.GCM(iv,tag)).decryptor()
    dec.authenticate_additional_data(header(record['meta']))
    with path.open('rb') as src:
        while chunk:=src.read(BLOCK):
            block=dec.update(chunk)
            if target is not None:
                target.write(block)
        dec.finalize()


def records(index):
    if index.is_symlink():
        raise ValueError('invalid receipt path')
    if not index.exists():
        return []
    result=json.loads(protect(index.read_bytes(),True))
    for row in result:
        header(row['meta'])
    return result


def commit(temp, record, folder, index):
    history=records(index)
    verify(temp,record)
    name=record['meta']['name']
    final=folder/(name+'.sealed')
    if final.exists() or final.is_symlink():
        raise ValueError('duplicate')
    if history and int(name.split('-')[1])<=int(history[0]['meta']['name'].split('-')[1]):
        raise ValueError('old batch')
    current=[record]+history
    sealed=protect(json.dumps(current[:KEEP]).encode())
    if json.loads(protect(sealed,True))!=current[:KEEP]:
        raise ValueError('unreadable key record')
    with tempfile.TemporaryDirectory(dir=index.parent) as d:
        staging=Path(d)/'receipt'
        with staging.open('xb') as f:
            f.write(sealed)
            f.flush()
            os.fsync(f.fileno())
        temp.rename(final)
        try:
            staging.replace(index)
        except Exception:
            final.unlink()
            raise
    # Only rotate authenticated receipts in this private vault, never glob unrelated files.
    for old in current[KEEP:]:
        path=folder/(old['meta']['name']+'.sealed')
        if not path.is_symlink() and path.is_file():
            path.unlink()
    return final


def pull(host, directory, folder, index):
    if not re.fullmatch(r'[A-Za-z0-9_][A-Za-z0-9_.@-]*',host):
        raise ValueError('invalid SSH alias')
    if not re.fullmatch(r'[A-Za-z0-9_.][A-Za-z0-9_./-]*',directory) or '..' in directory.split('/'):
        raise ValueError('invalid directory')
    ssh=Path(os.environ['SystemRoot'])/'System32/OpenSSH/ssh.exe'
    command=[str(ssh),'-T','-o','BatchMode=yes','-o','StrictHostKeyChecking=yes','-o','ConnectTimeout=12',
             '-o','ServerAliveInterval=20','-o','ServerAliveCountMax=3',host,
             'cd '+directory+' && exec docker compose exec -T hub python -B -']
    with tempfile.TemporaryDirectory(dir=folder) as work:
        path=Path(work)/'snapshot.partial'
        with subprocess.Popen(command,stdin=subprocess.PIPE,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL) as proc:
            watchdog=Timer(1500,proc.kill)
            watchdog.start()
            try:
                proc.stdin.write(REMOTE)
                proc.stdin.close()
                record=seal(proc.stdout,path)
                if proc.wait(timeout=60)!=0:
                    raise RuntimeError('remote export failed')
            finally:
                watchdog.cancel()
                if proc.poll() is None:
                    proc.kill()
        commit(path,record,folder,index)
        return record

def stage(folder,record,dest,server,primary):
    """Isolated only. Authenticate before accessing any compressed data or opening SQLite."""
    if dest.exists() or dest.is_symlink():
        raise ValueError('destination occupied')
    meta=record['meta']
    header(meta)
    with tempfile.TemporaryDirectory(dir=dest.parent) as d:
        work=Path(d)
        source=work/meta['name']
        (source/'bundle').mkdir(parents=True)
        with tempfile.TemporaryFile(dir=d) as plain:
            verify(folder/(meta['name']+'.sealed'),record,plain)
            plain.seek(0)
            with tarfile.open(fileobj=plain,mode='r|gz') as archive:
                for member in archive:
                    if not member.isfile() or not re.fullmatch(
                            r'guard\.sqlite|bundle/(manifest\.json|[a-z][a-z0-9_]{2,23}\.sqlite)',member.name):
                        raise ValueError('unexpected archive member')
                    with (source/member.name).open('xb') as f:
                        shutil.copyfileobj(archive.extractfile(member),f)
        env={k:v for k,v in os.environ.items() if not k.startswith(('HUB_','HERMES_','SHIYE_','INBOX_'))}
        (work/'empty').mkdir()
        env.update(HUB_ACCOUNTS_DIR=str(work/'empty'),HUB_DATA=str(work/'unused'),HUB_PRIMARY_USER=primary)
        # A clean interpreter avoids reusing production paths from imported Hub modules.
        code="""from pathlib import Path
import sys
sys.path.insert(0,sys.argv[1])
import offsite,snapshots
snapshots.BACKUPS=Path(sys.argv[2])
result=offsite.prepare(*sys.argv[3:6])
if result['count']!=int(sys.argv[6]): raise ValueError('incomplete restore')
"""
        subprocess.run([sys.executable,'-I','-B','-c',code,str(server.resolve()),str(work),
                        meta['name'],meta['guard_sha256'],meta['manifest_sha256'],str(meta['count'])],
                       env=env,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL,check=True,timeout=1800)
        (work/('staged-'+meta['name'])).rename(dest)


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('action',choices=['pull','verify','stage'])
    parser.add_argument('--vault',type=Path,required=True)
    parser.add_argument('--keys',type=Path,required=True)
    parser.add_argument('--host')
    parser.add_argument('--min-age',type=int,default=0)
    parser.add_argument('--directory',default='information-hub')
    parser.add_argument('--primary',default='')
    parser.add_argument('--server',type=Path,default=Path(__file__).resolve().parents[1]/'server')
    parser.add_argument('--dest',type=Path)
    args=parser.parse_args()
    folder=args.vault.resolve(strict=True)
    keys=args.keys.resolve(strict=True)
    if folder.is_relative_to(keys) or keys.is_relative_to(folder):
        raise ValueError('separate directories required')
    index=keys/'journal.dpapi'
    import msvcrt
    with (keys/'pull.lock').open('a+b') as lock:
        msvcrt.locking(lock.fileno(),msvcrt.LK_NBLCK,1)
        if args.action=='pull':
            previous=records(index)
            if not previous and any(folder.glob('offsite-*.sealed')):
                raise ValueError('missing receipt journal')
            if previous and 0<=time.time()-previous[0]['saved']<args.min_age:
                verify(folder/(previous[0]['meta']['name']+'.sealed'),previous[0])
                print('Verified recent backup')
                return
            latest=pull(args.host,args.directory,folder,index)
        else:
            latest=records(index)[0]
            if args.action=='stage':
                stage(folder,latest,args.dest.resolve(),args.server,args.primary)
            else:
                verify(folder/(latest['meta']['name']+'.sealed'),latest)
        print('OK',args.action,latest['meta']['name'],'databases',latest['meta']['count'],
              'age_seconds',max(0,int(time.time())-latest['saved']))


if __name__=='__main__':
    try:
        main()
    except Exception as exc:
        sys.exit('Backup operation failed: '+type(exc).__name__)
