import json, os, sys, tempfile, unittest, uuid, urllib.request, urllib.error
from pathlib import Path
from unittest.mock import patch
from datetime import datetime
sys.path.insert(0,str(Path(__file__).resolve().parents[1]/'CameraWebServer_AI_VisionOnly'/'AI_Vision'))
import vision_bridge as vb
class DemoTest(unittest.TestCase):
    def setUp(self):
        self.tmp=tempfile.TemporaryDirectory(); self.addCleanup(self.tmp.cleanup)
        self.env=patch.dict(os.environ, {'VISION_DEMO_TEST':'1','VISION_BEDTIME_FILE':str(Path(self.tmp.name)/'bedtime.json'),'VISION_ESP32_BIND':'127.0.0.1','VISION_ESP32_PORT':'0'})
        self.env.start();self.addCleanup(self.env.stop)
        self.b=vb.VisionBridge('127.0.0.1',0);self.addCleanup(self.b.close)
        self.android='http://127.0.0.1:'+str(self.b.servers[0].server_port)
        self.esp='http://127.0.0.1:'+str(self.b.servers[1].server_port)
        self.now=100.0
        self.clock=patch.object(vb.time,'monotonic',lambda:self.now);self.clock.start();self.addCleanup(self.clock.stop)
        self.id=uuid.uuid4().hex
    def req(self, url, data=None):
        r=urllib.request.Request(url,data=data,headers={'Content-Type':'text/plain'})
        try: res=urllib.request.urlopen(r,timeout=2)
        except urllib.error.HTTPError as e: res=e
        with res: return res.code,res.read().decode(),dict(res.headers)
    def status(self):return json.loads(self.req(self.android+'/status')[1])
    def arm(self):return self.req(self.android+'/demo/true',self.id.encode())
    def test_disabled(self):
        self.b.demo_enabled=False
        self.assertEqual(self.arm()[0],403)
    def test_invalid(self):
        self.assertEqual(self.req(self.android+'/demo/true',b'TRUE')[0],400)
        self.assertEqual(self.req(self.esp+'/demo/true',self.id.encode())[0],405)
    def test_complete_flow(self):
        self.assertEqual(self.req(self.android+'/bedtime',b'-1')[0],200)
        self.assertEqual(self.arm()[0],202)
        self.assertEqual(self.arm()[0],202)
        self.assertEqual(self.req(self.android+'/demo/true',uuid.uuid4().hex.encode())[0],409)
        self.assertEqual(self.status()['demo_remaining'],30)
        self.assertIsNone(self.status()['awake']); self.assertFalse(self.b.begin_capture())
        self.now=129.999
        self.assertEqual(self.req(self.esp+'/awake')[0],503)
        self.now=130
        s=self.status(); self.assertEqual(s['decision_source'],'demo');self.assertTrue(s['awake']);self.assertEqual(s['session'],self.id)
        c,body,h=self.req(self.esp+'/awake'); self.assertEqual((c,body),(200,'TRUE'));self.assertEqual(h['X-Vision-Event'],self.id+':1');self.assertEqual(h['X-Vision-Demo'],'1');self.assertEqual(h['X-Sleep-Bedtime-Minutes'],'-1')
        self.b.update(phase='error',error='old worker');self.assertTrue(self.status()['awake'])
        self.assertEqual(self.status()['bedtime_minutes'],-1)
        self.now=190
        self.assertEqual(self.status()['demo_state'],'expired');self.assertIsNone(self.status()['awake']);self.assertEqual(self.req(self.esp+'/awake')[0],503)
        self.assertEqual(self.arm()[0],409)
    def test_normal_resume(self):
        minute=datetime.now(vb.window_start.__globals__['TAIWAN']).hour*60+datetime.now(vb.window_start.__globals__['TAIWAN']).minute
        self.req(self.android+'/bedtime',str(minute).encode())
        self.assertTrue(self.b.begin_capture()); self.b.record_success('a','b','TRUE')
        self.assertTrue(self.status()['awake']); self.arm(); self.assertIsNone(self.status()['awake']);self.assertFalse(self.b.capture_is_current())
        self.now=190; self.assertIsNone(self.status()['awake']);self.assertTrue(self.b.begin_capture());self.b.record_success('c','d','FALSE');self.assertFalse(self.status()['awake'])
        self.assertNotIn('X-Vision-Demo',self.req(self.esp+'/awake')[2])
if __name__=='__main__':unittest.main(verbosity=2)
