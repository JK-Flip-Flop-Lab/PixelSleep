"""Manual and scheduled capture UI with Android status bridge."""
import argparse
import os
import queue
import threading
import time
import tkinter as tk
from tkinter import ttk, messagebox
from tkinter.scrolledtext import ScrolledText

import requests
from openai import OpenAI, APIStatusError
from esp32_vision import camera_url, capture_precise, jpeg_size, describe, stamp, TRACKER
from vision_bridge import VisionBridge


def capture_and_describe(url, model, events):
    try:
        with requests.Session() as session:
            session.trust_env = False
            image = capture_precise(session, url)
        captured = stamp()
        captured_mono = time.monotonic()
        width, height = jpeg_size(image)
        events.put(('captured', captured, len(image), width, height))
        started = time.monotonic()
        with OpenAI(timeout=25.0, max_retries=0) as client:
            result = describe(client, model, image, captured_mono)
        events.put(('success', captured, stamp(), result, time.monotonic() - started))
    except (requests.RequestException, ValueError) as exc:
        TRACKER.reset()
        events.put(('error', f'處理失敗：{exc}', False))
    except APIStatusError as exc:
        TRACKER.reset()
        code = getattr(exc, 'code', None)
        fatal = exc.status_code in (400, 401, 403, 404) or code in ('insufficient_quota', 'billing_hard_limit_reached')
        events.put(('error', f'API 錯誤 HTTP {exc.status_code} / {code or "unknown"}。請檢查金鑰、額度或模型。', fatal))
    except Exception as exc:
        TRACKER.reset()
        events.put(('error', f'處理失敗：{type(exc).__name__}', False))


class VisionApp:
    def __init__(self, root, camera, model, bridge, interval=30, auto=False):
        self.root = root
        self.model = model
        self.bridge = bridge
        self.events = queue.Queue()
        self.busy = False
        self.count = 0
        self.last_url = None
        self.interval = interval
        self.auto = False
        self.timer = None
        self.bridge.update(interval_seconds=interval)
        root.title('ESP32-CAM | AI 視覺回報')
        root.geometry('720x620')
        root.minsize(560, 430)
        root.protocol('WM_DELETE_WINDOW', self.close)
        outer = ttk.Frame(root, padding=20)
        outer.pack(fill='both', expand=True)
        ttk.Label(outer, text='ESP32-CAM AI 視覺辨識', font=('Microsoft JhengHei', 19, 'bold')).pack(anchor='w')
        ttk.Label(outer, text='支援手動拍攝與定時自動拍攝，辨識文字同步至 Android。').pack(anchor='w', pady=(5, 15))
        config = ttk.Frame(outer)
        config.pack(fill='x')
        ttk.Label(config, text='相機 IP / URL').pack(side='left')
        self.camera = tk.StringVar(value=camera)
        self.entry = ttk.Entry(config, textvariable=self.camera)
        self.entry.pack(side='left', fill='x', expand=True, padx=(10, 0))
        ttk.Label(outer, text=f'AI 模型：{model}').pack(anchor='w', pady=(8, 12))
        self.button = ttk.Button(outer, text='拍照並進行 AI 辨識', command=self.start)
        self.button.pack(fill='x', ipady=10)
        self.auto_button = ttk.Button(outer, text=f'開始每 {interval} 秒自動拍攝', command=self.toggle_auto)
        self.auto_button.pack(fill='x', ipady=8, pady=(8, 0))
        self.status = tk.StringVar(value='就緒：按下按鈕開始拍照')
        ttk.Label(outer, textvariable=self.status, wraplength=510).pack(anchor='w', pady=10)
        ttk.Label(outer, text='文字回報紀錄').pack(anchor='w')
        self.log = ScrolledText(outer, wrap='word', font=('Microsoft JhengHei', 11), height=10, state='disabled')
        self.log.pack(fill='both', expand=True, pady=(5, 8))
        ttk.Label(outer, text='影像會傳至 OpenAI；此程式不儲存照片。').pack(anchor='w')
        root.after(80, self.poll)
        if auto:
            self.enable_auto()

    def enable_auto(self):
        if self.auto:
            return
        self.auto = True
        self.bridge.update(auto_enabled=True)
        self.auto_button.configure(text='停止自動拍攝')
        self.tick()

    def stop_auto(self):
        self.auto = False
        if self.timer is not None:
            self.root.after_cancel(self.timer)
            self.timer = None
        self.bridge.update(auto_enabled=False)
        self.auto_button.configure(text=f'開始每 {self.interval} 秒自動拍攝')
        if not self.busy:
            self.status.set('自動拍攝已停止；仍可手動拍攝。')

    def toggle_auto(self):
        if self.auto:
            self.stop_auto()
        else:
            self.enable_auto()

    def tick(self):
        self.timer = None
        if not self.auto:
            return
        self.timer = self.root.after(self.interval * 1000, self.tick)
        if not self.busy:
            self.start()
        else:
            self.append(f'[{stamp()}] 上一次辨識尚未完成，略過本次定時拍攝。')

    def append(self, text):
        self.log.configure(state='normal')
        self.log.insert('end', text + '\n\n')
        self.log.see('end')
        self.log.configure(state='disabled')

    def start(self):
        if self.busy:
            return
        try:
            url = camera_url(self.camera.get())
        except (argparse.ArgumentTypeError, ValueError) as exc:
            self.bridge.update(phase='error', error='相機 IP / URL 格式錯誤')
            self.stop_auto()
            self.status.set(str(exc))
            return
        if self.last_url != url:
            TRACKER.reset()
            self.last_url = url
        self.busy = True
        self.button.configure(state='disabled')
        self.entry.configure(state='disabled')
        self.status.set('正在拍照…')
        self.bridge.update(phase='capturing', error='')
        threading.Thread(target=capture_and_describe, args=(url, self.model, self.events), daemon=True).start()

    def finish(self):
        self.busy = False
        self.entry.configure(state='normal')
        self.button.configure(state='normal')

    def poll(self):
        try:
            while True:
                event = self.events.get_nowait()
                if event[0] == 'captured':
                    self.status.set(f'已拍攝（{event[3]}×{event[4]}，{event[2]} bytes），AI 辨識中…')
                    print(f'[{event[1]}] JPEG {event[3]}x{event[4]} | {event[2]} bytes', flush=True)
                    self.bridge.update(phase='recognizing', error='')
                elif event[0] == 'success':
                    _, captured, returned, result, elapsed = event
                    self.count = self.bridge.record_success(captured, returned, result)
                    message = f'第 {self.count} 次｜{captured} 拍攝 / {returned} 回報\nAI 耗時：{elapsed:.1f} 秒\n{result}'
                    self.append(message)
                    print(message, flush=True)
                    self.status.set(f'辨識完成；自動拍攝每 {self.interval} 秒一次。' if self.auto else '辨識完成，可再次按下按鈕。')
                    self.finish()
                elif event[0] == 'error':
                    self.append(f'[{stamp()}] {event[1]}')
                    self.bridge.update(phase='error', error=event[1])
                    if event[2]:
                        self.stop_auto()
                    self.status.set('發生錯誤；下次自動重試。' if self.auto else '發生錯誤，可修正後再試。')
                    self.finish()
        except queue.Empty:
            pass
        self.root.after(80, self.poll)

    def close(self):
        self.stop_auto()
        if self.busy:
            messagebox.showinfo('辨識中', '請等本次辨識完成後再關閉；已送出的 API 請求無法保證取消。')
            return
        self.root.destroy()


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--camera', default='192.168.1.101')
    p.add_argument('--model', default='gpt-5.4-mini')
    p.add_argument('--bind', default='127.0.0.1')
    p.add_argument('--interval', type=int, default=30)
    p.add_argument('--auto', action='store_true')
    p.add_argument('--port', type=int, default=8765)
    args = p.parse_args()
    if not 1 <= args.interval <= 3600:
        p.error('--interval must be 1..3600 seconds')
    if not os.environ.get('OPENAI_API_KEY', '').strip():
        p.error('OPENAI_API_KEY is missing. Launch through Start-VisionButton.ps1.')
    try:
        bridge = VisionBridge(args.bind, args.port)
    except OSError as exc:
        p.error(f'Cannot start Android status server: {exc}')
    print(f'Android status server: {args.bind}:{args.port}/status', flush=True)
    try:
        root = tk.Tk()
        VisionApp(root, args.camera, args.model, bridge, args.interval, args.auto)
        root.mainloop()
    finally:
        bridge.close()


# PIXELSLEEP_BEDTIME_CAPTURE_GATE_V1
from bedtime_capture_gate import install as install_bedtime_capture_gate
install_bedtime_capture_gate(VisionApp)

if __name__ == '__main__':
    main()
