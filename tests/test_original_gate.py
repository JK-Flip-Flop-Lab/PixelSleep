import os, sys, tempfile, json, urllib.request, urllib.error
from pathlib import Path
from datetime import datetime
from unittest.mock import patch
sys.path.insert(0, str(Path(__file__).resolve().parents[1]/'CameraWebServer_AI_VisionOnly'/'AI_Vision'))
import bedtime_capture_gate as g
import vision_bridge as b

def dt(h,m,s=0,day=11): return datetime(2026,12,day,h,m,s,tzinfo=g.TAIWAN)
for value, now, expected in [(None,dt(23,0),False),(-1,dt(23,0),False),(1380,dt(22,59,59),False),(1380,dt(23,0),True),(1380,dt(0,0,day=12),True),(1380,dt(6,59,59,12),True),(1380,dt(7,0,day=12),False),(0,dt(0,0),True),(0,dt(23,59),False)]:
    assert (g.window_start(value,now) is not None)==expected
print('PASS: 9 time window cases')
class UI:
    def __init__(self, bridge):
        self.bridge=bridge; self.auto=True; self.busy=False; self.timer=None; self.interval=30; self.calls=0; self.log=[]; self.root=self; self.status=self; self.button=self
    def start(self): self.calls+=1; self.busy=True; self.bridge.update(phase='capturing')
    def finish(self): self.busy=False
    def stop_auto(self): self.auto=False
    def tick(self): raise AssertionError('original tick')
    def poll(self): pass
    def after(self,ms,cb): assert ms==1000; return 1
    def set(self,text): self.text=text
    def configure(self,**kw): self.button_state=kw
    def append(self,x): self.log.append(x)
g.install(UI)
with tempfile.TemporaryDirectory() as tmp:
    os.environ['VISION_BEDTIME_FILE']=str(Path(tmp)/'bedtime.json')
    os.environ['VISION_ESP32_BIND']='127.0.0.1'; os.environ['VISION_ESP32_PORT']='0'
    bridge=b.VisionBridge('127.0.0.1',0)
    base,lan=['http://127.0.0.1:'+str(s.server_port) for s in bridge.servers]
    def req(url, data=None):
        try:
            with urllib.request.urlopen(url,data=data,timeout=2) as r: return r.status,r.read().decode(),r.headers
        except urllib.error.HTTPError as r: return r.code,r.read().decode(),r.headers
    def post(n): assert req(base+'/bedtime',str(n).encode())[0]==200
    def status(): return json.loads(req(base+'/status')[1])
    now=dt(22,59,59); mono=100.
    try:
        with patch.object(b,'window_start',side_effect=lambda n:g.window_start(n,now)), patch.object(g.time,'monotonic',side_effect=lambda:mono):
            ui=UI(bridge)
            ui.tick(); ui.start(); assert ui.calls==0 and not status()['capture_allowed']
            post(1380); ui.tick(); assert ui.calls==0 and req(lan+'/awake')[0]==503 and req(lan+'/awake')[2]['X-Sleep-Bedtime-Minutes']=='1380'
            now=dt(23,0); mono=101.; ui.tick(); assert ui.calls==1
            bridge.record_success('23:00:00','23:00:01','TRUE'); ui.finish(); assert req(lan+'/awake')[1]=='TRUE' and status()['awake'] is True
            mono=130.; ui.tick(); assert ui.calls==1
            mono=131.; ui.tick(); assert ui.calls==2
            post(-1); assert req(lan+'/awake')[0]==503 and status()['awake'] is None
            bridge.record_success('23:00:30','23:00:32','TRUE'); ui.finish(); assert status()['count']==1
            ui.tick(); ui.start(); assert ui.calls==2
            post(1380); mono=132.; ui.tick(); assert ui.calls==3
            bridge.record_success('23:00:32','23:00:33','FALSE'); ui.finish(); assert req(lan+'/awake')[1]=='FALSE'
            post(1380); assert req(lan+'/awake')[1]=='FALSE' # idempotent
            now=dt(7,0,day=12); mono=133.; ui.tick(); assert ui.calls==3 and req(lan+'/awake')[0]==503
            assert req(base+'/bedtime')[1]==req(lan+'/bedtime')[1]=='1380'
            assert status()['phase']=='waiting_bedtime'
        print('PASS: HTTP + fake UI: no capture before time, immediate at time, 30s cadence, disable, stale discard, resync, 8h end, header compatibility')
    finally: bridge.close()
