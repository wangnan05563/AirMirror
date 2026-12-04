import urllib.request, re, time
body = ('<?xml version="1.0" encoding="utf-8"?>'
        '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">'
        '<s:Body><u:GetPositionInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">'
        '<InstanceID>0</InstanceID></u:GetPositionInfo></s:Body></s:Envelope>').encode()
h = {'Content-Type': 'text/xml; charset="utf-8"',
     'SOAPAction': '"urn:schemas-upnp-org:service:AVTransport:1#GetPositionInfo"'}
for _ in range(3):
    data = urllib.request.urlopen(urllib.request.Request(
        'http://127.0.0.1:57759/ctl/AVTransport', data=body, headers=h), timeout=10).read().decode()
    m = re.search(r'<RelTime>(.*?)</RelTime>', data)
    d = re.search(r'<TrackDuration>(.*?)</TrackDuration>', data)
    print('RelTime=' + (m.group(1) if m else '?') + ' TrackDuration=' + (d.group(1) if d else '?'))
    time.sleep(2)
