"""Android status + optional LAN boolean-only endpoint; no images or keys."""
import json
import os
import threading
import time
import uuid
import re
import math
from pathlib import Path
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from bedtime_capture_gate import window_start


class VisionBridge:
    def __init__(self, host='127.0.0.1', port=8765):
        self.lock = threading.Lock()
        # None means no Android schedule has ever been received; -1 means disabled.
        self.bedtime_file = Path(os.getenv('VISION_BEDTIME_FILE') or
                                 Path(__file__).with_name('bedtime_sync.json'))
        self.bedtime_minutes = None
        try:
            saved = json.loads(self.bedtime_file.read_text(encoding='utf-8'))
            if type(saved) is int and -1 <= saved <= 1439:
                self.bedtime_minutes = saved
        except (OSError, ValueError):
            pass
        self.state = dict(session=uuid.uuid4().hex, count=0, captured_at='', completed_at='', description='', phase='idle', error='', auto_enabled=False, interval_seconds=30)
        self.decision = None
        self.decision_time = None
        self.schedule_revision = 0
        self.capture_token = None
        self.decision_token = None
        self.demo_enabled = os.getenv('VISION_DEMO_TEST', '') == '1'
        self.demo = None
        self.demo_timer = None
        self.servers = []
        self.threads = []
        bridge = self

        class Handler(BaseHTTPRequestHandler):
            def do_GET(self):
                if self.path == '/bedtime':
                    self.get_bedtime()
                    return
                if self.path != '/status':
                    self.send_error(404)
                    return
                with bridge.lock:
                    snapshot = dict(bridge.state)
                    demo = bridge._demo_state_locked()
                    snapshot.update(demo_enabled=bridge.demo_enabled,
                                    demo_state=demo['state'], demo_remaining=demo['remaining'],
                                    demo_id=demo['id'])
                    snapshot['bedtime_minutes'] = bridge.bedtime_minutes
                    token = bridge._window_token()
                    snapshot['capture_allowed'] = token is not None
                    if token is None:
                        snapshot['phase'] = 'waiting_bedtime'
                    age = (int((time.monotonic() - bridge.decision_time) * 1000)
                           if bridge.decision_time is not None else None)
                    valid = (token is not None and bridge.decision_token == token
                             and bridge.decision in ('TRUE', 'FALSE') and age is not None
                             and 0 <= age <= 60000 and snapshot['phase'] == 'success')
                    snapshot['awake'] = (bridge.decision == 'TRUE') if valid else None
                    snapshot['decision_age_ms'] = age if valid else None
                    if demo['state'] in ('pending', 'active'):
                        snapshot.update(phase='demo_pending', awake=None, decision_age_ms=None,
                                        capture_allowed=False, description='DEMO: waiting for simulated TRUE')
                        if demo['state'] == 'active':
                            snapshot.update(session=demo['id'], count=1, phase='success',
                                            awake=True, decision_age_ms=demo['age'],
                                            description='DEMO TEST (not AI/camera)\nTRUE',
                                            captured_at='', completed_at=demo['completed'],
                                            decision_source='demo')
                    body = json.dumps(snapshot).encode('utf-8')
                self.reply(200, body, 'application/json; charset=utf-8')

            def get_bedtime(self):
                with bridge.lock:
                    value = bridge.bedtime_minutes
                self.reply(200 if value is not None else 503,
                           str(value).encode('ascii') if value is not None else b'UNSET',
                           'text/plain; charset=utf-8')

            def do_POST(self):
                if self.path == '/demo/true':
                    if not bridge.demo_enabled:
                        self.reply(403, b'DEMO DISABLED', 'text/plain; charset=utf-8')
                        return
                    # Explicit opt-in on private LAN; strict body and content type.
                    try:
                        self.connection.settimeout(3)
                        if self.headers.get('Content-Type', '').split(';')[0].strip() != 'text/plain':
                            raise ValueError('content type')
                        length = int(self.headers.get('Content-Length', '0'))
                        if length != 32:
                            raise ValueError('length')
                        request_id = self.rfile.read(length).decode('ascii')
                        if not re.fullmatch(r'[0-9a-f]{32}', request_id):
                            raise ValueError('id')
                    except (ValueError, OSError):
                        self.reply(400, b'INVALID DEMO REQUEST', 'text/plain; charset=utf-8')
                        return
                    accepted = bridge.arm_demo(request_id)
                    self.reply(202 if accepted else 409, request_id.encode('ascii') if accepted else b'DEMO BUSY', 'text/plain; charset=utf-8')
                    return
                if self.path != '/bedtime':
                    self.send_error(404)
                    return
                try:
                    length = int(self.headers.get('Content-Length', '0'))
                    if not 1 <= length <= 16:
                        raise ValueError('invalid body length')
                    self.connection.settimeout(3)
                    raw = self.rfile.read(length).decode('ascii').strip()
                    if not re.fullmatch(r'-?\d{1,4}', raw):
                        raise ValueError('expected integer')
                    value = int(raw)
                    if not -1 <= value <= 1439:
                        raise ValueError('out of range')
                except (ValueError, OSError):
                    self.reply(400, b'INVALID BEDTIME', 'text/plain; charset=utf-8')
                    return
                with bridge.lock:
                    if value != bridge.bedtime_minutes:
                        try:
                            tmp = bridge.bedtime_file.with_suffix('.tmp')
                            tmp.write_text(json.dumps(value), encoding='utf-8')
                            os.replace(tmp, bridge.bedtime_file)
                        except OSError:
                            self.reply(500, b'BEDTIME SAVE FAILED', 'text/plain; charset=utf-8')
                            return
                        bridge.bedtime_minutes = value
                        bridge.schedule_revision += 1
                        bridge.decision = bridge.decision_time = bridge.decision_token = None
                        bridge.state.update(phase='waiting_bedtime', error='')
                        print(f'BEDTIME UPDATED: {value}', flush=True)
                self.reply(200, str(value).encode('ascii'), 'text/plain; charset=utf-8')

            def reply(self, code, body, content_type, event_id=None, bedtime=None, demo=False):
                self.send_response(code)
                self.send_header('Content-Type', content_type)
                self.send_header('Cache-Control', 'no-store')
                self.send_header('Content-Length', str(len(body)))
                if event_id:
                    self.send_header('X-Vision-Event', event_id)
                if demo:
                    self.send_header('X-Vision-Demo', '1')
                if bedtime is not None:
                    self.send_header('X-Sleep-Bedtime-Minutes', str(bedtime))
                self.end_headers()
                try:
                    self.wfile.write(body)
                except (BrokenPipeError, ConnectionResetError):
                    pass

            def log_message(self, *args):
                pass

        class AwakeHandler(Handler):
            def do_POST(self):
                self.send_error(405)

            def do_GET(self):
                if self.path == '/bedtime':
                    self.get_bedtime()
                    return
                if self.path != '/awake':
                    self.send_error(404)
                    return
                with bridge.lock:
                    token = bridge._window_token()
                    valid = (token is not None and bridge.decision_token == token
                             and bridge.decision in ('TRUE', 'FALSE') and bridge.decision_time is not None
                             and time.monotonic() - bridge.decision_time <= 60
                             and bridge.state['phase'] != 'error')
                    decision = bridge.decision if valid else 'UNAVAILABLE'
                    event_id = f"{bridge.state['session']}:{bridge.state['count']}" if valid else None
                    bedtime = bridge.bedtime_minutes
                    demo = bridge._demo_state_locked()
                    is_demo = demo['state'] == 'active'
                    if demo['state'] == 'pending':
                        valid, decision, event_id = False, 'UNAVAILABLE', None
                    elif is_demo:
                        valid, decision, event_id = True, 'TRUE', demo['id'] + ':1'
                self.reply(200 if valid else 503, decision.encode('ascii'), 'text/plain; charset=utf-8', event_id, bedtime, is_demo)

        try:
            self.server = ThreadingHTTPServer((host, port), Handler)
            self.servers.append(self.server)
            lan_host = os.getenv('VISION_ESP32_BIND', '').strip()
            if lan_host:
                lan_port = int(os.getenv('VISION_ESP32_PORT', '8767'))
                self.servers.append(ThreadingHTTPServer((lan_host, lan_port), AwakeHandler))
            for server in self.servers:
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                self.threads.append(thread)
            if lan_host:
                print(f'ESP32 awake server: http://{lan_host}:{lan_port}/awake', flush=True)
        except Exception:
            for server, thread in zip(self.servers, self.threads):
                server.shutdown()
                thread.join(timeout=2)
            for server in self.servers:
                server.server_close()
            raise

    def arm_demo(self, request_id):
        with self.lock:
            current = self._demo_state_locked()
            if self.demo and self.demo['id'] == request_id:
                return current['state'] in ('pending', 'active')  # idempotent while alive
            if current['state'] in ('pending', 'active'):
                return False
            if not self.demo_enabled:
                return False
            self.demo = dict(id=request_id, due=time.monotonic()+30, completed='', announced=False)
            self.capture_token = None
            self.decision = self.decision_time = self.decision_token = None
            self.state.update(phase='idle', error='')
            self.demo_timer = threading.Timer(30, self._announce_demo)
            self.demo_timer.daemon = True
            self.demo_timer.start()
            print(f'DEMO PENDING: {request_id} | TRUE in 30 seconds', flush=True)
            return True

    def _announce_demo(self):
        with self.lock:
            self._demo_state_locked()

    def _demo_state_locked(self):
        if not self.demo:
            return dict(state='idle', remaining=0, id='', age=0, completed='')
        now = time.monotonic()
        d = self.demo
        age = now - d['due']
        if age < 0:
            state = 'pending'
        elif age < 60:
            state = 'active'
            if not d['announced']:
                d['announced'] = True
                d['completed'] = time.strftime('%H:%M:%S')
                print(f'DEMO TRUE: {d["id"]}:1 (simulated, not AI)', flush=True)
        else:
            state = 'expired'
        return dict(state=state, remaining=max(0, math.ceil(-age)), id=d['id'],
                    age=max(0, int(age*1000)), completed=d['completed'])

    def demo_status(self):
        with self.lock:
            return self._demo_state_locked()

    def _window_token(self):
        if self._demo_state_locked()['state'] in ('pending', 'active'):
            return None
        start = window_start(self.bedtime_minutes)
        return (self.schedule_revision, start) if start is not None else None

    def capture_schedule(self):
        with self.lock:
            return self.bedtime_minutes, self._window_token()

    def begin_capture(self):
        with self.lock:
            self.capture_token = self._window_token()
            return self.capture_token is not None

    def capture_is_current(self):
        with self.lock:
            return self.capture_token is not None and self.capture_token == self._window_token()

    def mark_waiting(self):
        with self.lock:
            if self._window_token() is None:
                self.decision = self.decision_time = self.decision_token = None
                self.state.update(phase='waiting_bedtime', error='')

    def update(self, **changes):
        with self.lock:
            self.state.update(changes)
            if changes.get('phase') == 'error':
                self.decision = self.decision_time = self.decision_token = None

    def record_success(self, captured_at, completed_at, description):
        with self.lock:
            if self.capture_token is None or self.capture_token != self._window_token():
                self.decision = self.decision_time = self.decision_token = None
                self.state.update(phase='waiting_bedtime' if self._window_token() is None else 'idle', error='')
                print('STALE CAPTURE DISCARDED: schedule changed or ended', flush=True)
                return self.state['count']
            self.state['count'] += 1
            self.state['captured_at'] = captured_at
            self.state['completed_at'] = completed_at
            self.state.update(description=description, phase='success', error='')
            lines = description.strip().splitlines()
            final = lines[-1].strip() if lines else ''
            self.decision = final if final in ('TRUE', 'FALSE') else None
            self.decision_time = time.monotonic() if self.decision else None
            self.decision_token = self.capture_token if self.decision else None
            return self.state['count']

    def close(self):
        if self.demo_timer is not None:
            self.demo_timer.cancel()
        for server in self.servers:
            server.shutdown()
            server.server_close()
        for thread in self.threads:
            thread.join(timeout=2)
