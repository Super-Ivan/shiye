"""邮件备用与最小告警。只处理明确指定的独立邮箱文件夹。"""
import argparse
import email.policy
from email.message import EmailMessage
from email.parser import BytesParser
from email.utils import parseaddr
import hmac
import imaplib
import os
from pathlib import Path
import re
import smtplib
import ssl
import sys
import time
import agent_sender
import inbox_protocol as wire

SUBJECT='[Shiye-Inbox-v1]'
SIZE=900000


def address(value):
    wire.require(isinstance(value,str) and re.fullmatch(r'[a-zA-Z0-9_+.-]+@[a-zA-Z0-9.-]+',value))
    return value.lower()


def mail_proof(secret,source,target,stamp,packet):
    context=['inbox-mail-v1',address(source),address(target),stamp,packet]
    return hmac.digest(bytes.fromhex(secret),wire.encode(context),'sha256').hex()


def backup(packet,secret,source,target):
    wire.validate(packet)
    stamp=int(time.time())
    message=EmailMessage(policy=email.policy.SMTP)
    message['From']=address(source)
    message['To']=address(target)
    message['Subject']=SUBJECT
    message['Message-ID']='<'+wire.receipt_id(packet)+'@'+source.split('@')[1]+'>'
    message.set_content('Signed Shiye report. Import only the JSON attachment.')
    proof=mail_proof(secret,source,target,stamp,packet)
    message.add_attachment(wire.encode(dict(packet=packet,sent=stamp,proof=proof)),
                           maintype='application',subtype='json',filename='inbox-v1.json')
    wire.require(len(message.as_bytes())<=SIZE)
    return message


def read(raw,policy,recipient):
    wire.require(len(raw)<=SIZE)
    message=BytesParser(policy=email.policy.default).parsebytes(raw)
    wire.require(not message.defects and message.get_content_type()=='multipart/mixed')
    for field in ['Subject','From','To']:
        wire.require(len(message.get_all(field,[]))==1)
    wire.require(str(message['Subject'])==SUBJECT)
    source=address(parseaddr(str(message['From']))[1])
    target=address(parseaddr(str(message['To']))[1])
    wire.require(target==address(recipient))
    parts=list(message.iter_parts())
    wire.require(len(parts)==2 and parts[0].get_content_type()=='text/plain')
    part=parts[1]
    wire.require(part.get_content_type()=='application/json' and part.get_filename()=='inbox-v1.json'
                 and part.get_content_disposition()=='attachment' and part['Content-Transfer-Encoding']=='base64')
    content=part.get_payload(decode=True)
    wire.require(not part.defects and len(content)<=wire.LIMIT+1024)
    envelope=wire.loads(content)
    wire.require(set(envelope)=={'packet','sent','proof'})
    packet,stamp=envelope['packet'],envelope['sent']
    published=wire.validate(packet)
    wire.require(type(stamp) is int and -300<=int(time.time())-stamp<=172800)
    entry=policy[packet['agent_id']]
    task=entry['tasks'][packet['task_id']]
    wire.require(entry.get('enabled') is True and task.get('mail') is True
                 and source==address(entry['mail_from']) and wire.KEY.fullmatch(envelope['proof']))
    wire.require(hmac.compare_digest(envelope['proof'],mail_proof(entry['key'],source,target,stamp,packet)))
    return packet,task,published


def send(profile,message):
    with smtplib.SMTP_SSL('smtp.qq.com',465,context=ssl.create_default_context(),timeout=20) as client:
        client.login(address(profile['account']),profile['authorization'])
        wire.require(not client.send_message(message))


def notify(db,identity,profile,deliver=send):
    wire.require(profile.get('approved') is True and profile['agent_id']==identity['agent_id'])
    tasks=profile['mail_tasks']
    wire.require(isinstance(tasks,list) and all(isinstance(t,str) and wire.ID.fullmatch(t) for t in tasks))
    wire.require(wire.ID.fullmatch(identity['agent_id']) and wire.KEY.fullmatch(identity['key']))
    agent_sender.bind(db,'mail',[identity['agent_id'],address(profile['account']),
                                 address(profile['recipient']),address(profile['alert'])])
    db.execute('CREATE TABLE IF NOT EXISTS notices(id TEXT,kind TEXT,sent INTEGER,PRIMARY KEY(id,kind))')
    failed=False
    candidates=db.execute("""SELECT id FROM outbox WHERE state='review'
        OR (state='pending' AND attempts-retry_base>=3 AND until_ts<=?)""",(int(time.time()),)).fetchall()
    for (key,) in candidates:
        raw,attempts,state=db.execute('SELECT payload,attempts,state FROM outbox WHERE id=?',(key,)).fetchone()
        packet=wire.loads(raw)
        if packet['agent_id']!=identity['agent_id']:
            continue
        for kind in ('alert','backup'):
            if kind=='backup' and (state!='pending' or packet['task_id'] not in tasks):
                continue
            now=int(time.time())
            with db:
                db.execute('BEGIN IMMEDIATE')
                if not db.execute("SELECT 1 FROM outbox WHERE id=? AND state=? AND until_ts<=? AND (state='review' OR attempts-retry_base>=3)",
                                  (key,state,now)).fetchone() or state=='sent':
                    continue
                db.execute('DELETE FROM notices WHERE id=? AND kind=? AND sent<0 AND sent>=?',(key,kind,-now))
                if not db.execute('INSERT OR IGNORE INTO notices VALUES(?,?,?)',(key,kind,-now-180)).rowcount:
                    continue
            if kind=='backup':
                message=backup(packet,identity['key'],profile['account'],profile['recipient'])
            else:
                message=EmailMessage()
                message['From']=address(profile['account'])
                message['To']=address(profile['alert'])
                message['Subject']='[Shiye] Delivery needs attention'
                message.set_content(f'Batch fingerprint {key[:12]}, state {state}, attempts {attempts}.')
            try:
                deliver(profile,message)
            except (OSError,smtplib.SMTPException):
                failed=True
                continue
            with db:
                db.execute('UPDATE notices SET sent=? WHERE id=? AND kind=? AND sent=?',
                           (int(time.time()),key,kind,-now-180))
    if failed:
        raise OSError('mail unavailable')
    return dict(db.execute('SELECT kind,count(*) FROM notices WHERE sent>0 GROUP BY kind'))


def poll(client,folder,account,policy):
    """仅读取指定文件夹的候选邮件。无标记、删除或移动操作。"""
    import inbox
    import store
    wire.require(re.fullmatch(r'Shiye-[A-Za-z0-9_-]{1,42}',folder))
    wire.require(client.select(folder,readonly=True)[0]=='OK')
    validity=client.response('UIDVALIDITY')[1][0]
    wire.require(validity and validity.isdigit())
    scope=wire.digest(wire.encode([account,folder,validity.decode()]))
    with store.db(True) as c:
        c.execute('CREATE TABLE IF NOT EXISTS inbox_mail(scope TEXT,uid TEXT,status TEXT,PRIMARY KEY(scope,uid))')
    counts=dict(accepted=0,duplicate=0,quarantine=0)
    status,results=client.uid('SEARCH',None,'HEADER','Subject','"'+SUBJECT+'"','SMALLER',str(SIZE+1))
    wire.require(status=='OK')
    processed=0
    for uid in results[0].split():
        wire.require(uid.isdigit())
        with store.db() as c:
            if c.execute('SELECT 1 FROM inbox_mail WHERE scope=? AND uid=?',(scope,uid)).fetchone():
                continue
        if processed>=50:
            break
        status,rows=client.uid('FETCH',uid,'(BODY.PEEK[]<0.900001>)')
        wire.require(status=='OK' and isinstance(rows[0],tuple))
        current=policy()
        try:
            packet,task,published=read(rows[0][1],current,account)
            _,code=inbox.receive(packet,task,published)
            state='accepted' if code==201 else 'duplicate'
        except (KeyError,ValueError,TypeError,OverflowError,RecursionError,inbox.Conflict):
            state='quarantine'
        with store.db(True) as c:
            c.execute('INSERT OR IGNORE INTO inbox_mail VALUES(?,?,?)',(scope,uid,state))
        counts[state]+=1
        processed+=1
    return counts


if __name__=='__main__':
    os.umask(0o077)
    p=argparse.ArgumentParser()
    p.add_argument('--profile',type=Path,required=True)
    p.add_argument('--enable-mail',action='store_true',required=True)
    tasks=p.add_subparsers(dest='mode',required=True)
    outbound=tasks.add_parser('notify')
    outbound.add_argument('--identity',type=Path,required=True)
    outbound.add_argument('--queue',type=Path,required=True)
    incoming=tasks.add_parser('poll')
    incoming.add_argument('--policy',type=Path,required=True)
    incoming.add_argument('--data',type=Path,required=True)
    args=p.parse_args()
    try:
        config=agent_sender.private_json(args.profile)
        wire.require(config.get('approved') is True)
        if args.mode=='notify':
            wire.require(args.queue.is_file())
            with agent_sender.queue(args.queue) as db:
                identity=agent_sender.private_json(args.identity)
                wire.require('origin' not in identity)
                wire.require(isinstance(config.get('host'),str) and config['host']!='loopback')
                expected=wire.digest(wire.encode([identity['agent_id'],config['host']]))
                wire.require(db.execute("SELECT 1 FROM destinations WHERE channel='submit' AND fingerprint=?",
                                        (expected,)).fetchone())
                print(notify(db,identity,config))
        else:
            import inbox,store
            store.DATA=args.data
            wire.require((store.DATA/'hub.sqlite').is_file())
            account=address(config['account'])
            with imaplib.IMAP4_SSL('imap.qq.com',993,ssl_context=ssl.create_default_context(),timeout=20) as client:
                client.login(account,config['authorization'])
                print(poll(client,config['folder'],account,lambda:inbox.configuration(args.policy)))
    except Exception:
        sys.exit('邮件通道未完成，请检查授权、专用文件夹、网络和队列。')

