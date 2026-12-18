"""Daily Taiwan bedtime camera gate. No camera/API requests while waiting."""
from datetime import datetime, timedelta, timezone
import time

TAIWAN = timezone(timedelta(hours=8))
NIGHT_HOURS = 8  # matches Android SleepGate


def window_start(minutes, now=None):
    if type(minutes) is not int or not 0 <= minutes <= 1439:
        return None
    now = datetime.now(TAIWAN) if now is None else now.astimezone(TAIWAN)
    start = now.replace(hour=minutes // 60, minute=minutes % 60, second=0, microsecond=0)
    if start > now:
        start -= timedelta(days=1)
    return start if now < start + timedelta(hours=NIGHT_HOURS) else None


def wait_text(minutes):
    if minutes is None:
        return '等待 Android 同步睡覺時間（尚未拍攝）'
    if minutes == -1:
        return '睡覺排程已關閉（不拍攝）'
    return f'等待睡覺時間 {minutes // 60:02d}:{minutes % 60:02d}（尚未拍攝）'


def install(app_class):
    """Keep the installed UI, capture worker, resolution and model unchanged."""
    original_start = app_class.start
    original_finish = app_class.finish
    original_stop = app_class.stop_auto
    original_poll = app_class.poll

    def waiting(self):
        minutes, token = self.bridge.capture_schedule()
        if token is None:
            self.bridge.mark_waiting()
            if not self.busy:
                self.status.set(wait_text(minutes))
                self.button.configure(state='disabled')
            return True
        if not self.busy:
            self.button.configure(state='normal')
        return False

    def start(self, *args, **kwargs):
        if self.busy:
            return
        if not self.bridge.begin_capture():
            waiting(self)
            return
        original_start(self, *args, **kwargs)
        if self.busy:
            self._bedtime_next_due = time.monotonic() + self.interval

    def tick(self):
        self.timer = None
        if not self.auto:
            return
        # Check the gate each second; schedule image capture only every interval.
        self.timer = self.root.after(1000, self.tick)
        _, token = self.bridge.capture_schedule()
        if token != getattr(self, '_bedtime_window', None):
            self._bedtime_window = token
            self._bedtime_next_due = 0.0
        if waiting(self):
            return
        now = time.monotonic()
        if now >= getattr(self, '_bedtime_next_due', 0.0):
            self._bedtime_next_due = now + self.interval
            if not self.busy:
                self.start()
            else:
                # If a changed schedule is now active, start as soon as the old worker finishes.
                if not self.bridge.capture_is_current():
                    self._bedtime_next_due = now + 1
                else:
                    self.append('上一次辨識尚未完成，略過本次定時拍攝。')

    def finish(self, *args, **kwargs):
        original_finish(self, *args, **kwargs)
        waiting(self)

    def stop_auto(self, *args, **kwargs):
        original_stop(self, *args, **kwargs)
        self._bedtime_window = None
        self._bedtime_next_due = 0.0
        waiting(self)

    def poll(self):
        original_poll(self)
        demo = self.bridge.demo_status()
        state = demo['state']
        marker = (demo['id'], state)
        if state in ('pending', 'active'):
            self.button.configure(state='disabled')
            self.status.set(f"DEMO 測試：{demo['remaining']} 秒後發送 TRUE" if state == 'pending'
                            else 'DEMO 測試：TRUE（模擬訊號，非 AI 辨識）')
            if marker != getattr(self, '_demo_marker', None):
                self.append('DEMO TEST: scheduled 30s' if state == 'pending' else
                            'DEMO TEST: TRUE → Android / ESP32 (not AI)')
        elif state == 'expired' and marker != getattr(self, '_demo_marker', None):
            self.append('DEMO TEST: expired; normal schedule restored')
            if not self.busy:
                self.button.configure(state='normal')
                if not waiting(self):
                    self.status.set('測試已結束，恢復正常監測')
        self._demo_marker = marker

    app_class.poll = poll
    app_class.start = start
    app_class.tick = tick
    app_class.finish = finish
    app_class.stop_auto = stop_auto
