import sys, time, re, json, urllib.request, os
from xml.sax.saxutils import escape

CTL = os.environ['CTL_URL']
MEDIA = sys.argv[1]
KIND = sys.argv[2] if len(sys.argv) > 2 else 'image'

def log(s): print(s, flush=True)

def fetch(url, body=None, headers=None, timeout=30):
    req = urllib.request.Request(url, data=body, headers=headers or {}, method='POST' if body else 'GET')
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status, r.read().decode('utf-8', 'replace')

def soap(action, inner):
    body = ('<?xml version="1.0" encoding="utf-8"?>'
            '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
            's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
            f'<s:Body><u:{action} xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">'
            f'{inner}</u:{action}></s:Body></s:Envelope>').encode('utf-8')
    headers = {'Content-Type': 'text/xml; charset="utf-8"',
               'SOAPAction': f'"urn:schemas-upnp-org:service:AVTransport:1#{action}"'}
    return fetch(CTL, body, headers)

upnp_class = 'object.item.imageItem.photo' if KIND == 'image' else 'object.item.videoItem'
mime = 'image/jpeg' if KIND == 'image' else 'video/mp4'
meta = ('<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" '
        'xmlns:dc="http://purl.org/dc/elements/1.1/" '
        'xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">'
        f'<item id="0" parentID="-1" restricted="1"><dc:title>AirMirror Test</dc:title>'
        f'<upnp:class>{upnp_class}</upnp:class>'
        f'<res protocolInfo="http-get:*:{mime}:*">{escape(MEDIA)}</res></item></DIDL-Lite>')

log('CTL=' + CTL)
log('MEDIA=' + MEDIA)
st, body = soap('SetAVTransportURI',
                f'<InstanceID>0</InstanceID><CurrentURI>{escape(MEDIA)}</CurrentURI>'
                f'<CurrentURIMetaData>{escape(meta)}</CurrentURIMetaData>')
log(f'SET_URI_STATUS={st}')
log('SET_URI_BODY=' + body.replace('\n', ' ')[:300])
time.sleep(1)
st, body = soap('Play', '<InstanceID>0</InstanceID><Speed>1</Speed>')
log(f'PLAY_STATUS={st}')
log('PLAY_BODY=' + body.replace('\n', ' ')[:300])
for i in range(8):
    time.sleep(1)
    st, body = soap('GetTransportInfo', '<InstanceID>0</InstanceID>')
    state = re.search(r'<CurrentTransportState>(.*?)</CurrentTransportState>', body)
    info = re.search(r'<CurrentTransportStatus>(.*?)</CurrentTransportStatus>', body)
    log(f'TRANSPORT[{i}] state={state.group(1) if state else "?"} status={info.group(1) if info else "?"}')
