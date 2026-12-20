"""官方 Atom 暂时不可用时，只取该频道公开「视频」页的最近上传。"""
import json
import re
from xml.etree import ElementTree as ET

class PreviewFeed(bytes):
    """仅进程内标记，普通 XML 无法把自己声明为临时视频列表。"""


def _text(value):
    if not isinstance(value,str):
        return ''
    return ''.join(ch for ch in value if ord(ch)>=32 and ord(ch) not in (65534,65535))[:500].strip()


def public_videos(raw,channel):
    if not re.fullmatch(r'UC[A-Za-z0-9_-]{22}',channel):
        raise ValueError('invalid_identifier')
    try:
        html=raw.decode('utf8')
        marker=re.search(r'var ytInitialData\s*=\s*',html)
        if not marker:
            raise ValueError()
        data,_=json.JSONDecoder().raw_decode(html,marker.end())
        meta=data['metadata']['channelMetadataRenderer']
        if meta['externalId']!=channel:
            raise ValueError()
        tabs=data['contents']['twoColumnBrowseResultsRenderer']['tabs']
        tab,=(t['tabRenderer'] for t in tabs if t.get('tabRenderer',{}).get('selected') is True)
        if not tab['endpoint']['commandMetadata']['webCommandMetadata']['url'].rstrip('/').endswith('/videos'):
            raise ValueError()
        rows=tab['content']['richGridRenderer']['contents']
        root=ET.Element('feed',xmlns='http://www.w3.org/2005/Atom')
        ET.SubElement(root,'title').text=_text(meta.get('title'))
        seen=set()
        for row in rows[:50]:
            video=row.get('richItemRenderer',{}).get('content',{}).get('lockupViewModel',{})
            if video.get('contentType')!='LOCKUP_CONTENT_TYPE_VIDEO':
                continue
            key=video.get('contentId','')
            if not re.fullmatch(r'[A-Za-z0-9_-]{11}',key) or key in seen:
                continue
            command=video['rendererContext']['commandContext']['onTap']['innertubeCommand']
            if command.get('watchEndpoint',{}).get('videoId')!=key:
                continue
            title=_text(video['metadata']['lockupMetadataViewModel']['title']['content'])
            if not title:
                continue
            seen.add(key)
            entry=ET.SubElement(root,'entry')
            ET.SubElement(entry,'title').text=title
            ET.SubElement(entry,'id').text='yt:video:'+key
            ET.SubElement(entry,'videoId').text=key
            ET.SubElement(entry,'link',href='https://www.youtube.com/watch?v='+key)
            ET.SubElement(entry,'thumbnail',url='https://i.ytimg.com/vi/'+key+'/hqdefault.jpg')
            if len(seen)>=15:
                break
        if not seen:
            raise ValueError()
        return PreviewFeed(ET.tostring(root,encoding='utf-8'))
    except (ValueError, KeyError, TypeError, AttributeError, RecursionError, UnicodeError):
        raise ValueError('not_feed') from None
