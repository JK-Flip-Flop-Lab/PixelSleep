"""Pull ESP32-CAM JPEGs and describe them with OpenAI Responses API."""
import argparse
import base64
import os
import sys
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime
from urllib.parse import urlsplit, urlunsplit

import requests
from openai import OpenAI, APIStatusError, AuthenticationError, PermissionDeniedError, NotFoundError

from sleep_logic import PROMPT, SCHEMA, SleepTracker, parse_cues

TRACKER = SleepTracker()
# Frame IDs for this user's installed ESP32 camera driver.
PROFILES = {"SVGA": (9, (800, 600)), "VGA": (8, (640, 480)), "HD": (11, (1280, 720))}


def jpeg_size(data):
    """Read actual JPEG SOF dimensions without adding dependencies."""
    i = 2
    sof = {0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf}
    while i + 3 < len(data):
        if data[i] != 0xff:
            break
        while i < len(data) and data[i] == 0xff:
            i += 1
        if i >= len(data):
            break
        marker = data[i]; i += 1
        if marker in (0xda, 0xd9):
            break
        if marker == 0x01 or 0xd0 <= marker <= 0xd7:
            continue
        if i + 2 > len(data):
            break
        length = int.from_bytes(data[i:i+2], 'big')
        if length < 2 or i + length > len(data):
            break
        if marker in sof and length >= 8:
            h = int.from_bytes(data[i+3:i+5], 'big')
            w = int.from_bytes(data[i+5:i+7], 'big')
            if w and h:
                return w, h
            break
        i += length
    raise ValueError('JPEG dimensions unavailable.')


def capture_precise(session, url):
    profile = os.environ.get('ESP32_VISION_RESOLUTION', 'HD').upper()
    if profile not in PROFILES:
        raise ValueError('Resolution must be SVGA, VGA or HD.')
    frame_id, expected = PROFILES[profile]
    p = urlsplit(url)
    base = urlunsplit((p.scheme, p.netloc, '', '', ''))
    with session.get(base + '/status', timeout=(3, 5), allow_redirects=False) as r:
        r.raise_for_status()
        state = r.json()
    changed = False
    for key, value in [('framesize', frame_id), ('quality', 10)]:
        if state.get(key) != value:
            with session.get(base + '/control', params={'var': key, 'val': value}, timeout=(3, 5), allow_redirects=False) as r:
                r.raise_for_status()
                if r.status_code != 200:
                    raise ValueError('Camera control rejected: ' + key)
            changed = True
    if changed:
        time.sleep(0.7)
        # Drain one potentially stale buffered frame after changing settings.
        capture(session, url)
    for _ in range(3):
        image = capture(session, url)
        actual = jpeg_size(image)
        if actual == expected:
            return image
        time.sleep(0.2)
    raise ValueError(f'Camera returned {actual[0]}x{actual[1]}, expected {expected[0]}x{expected[1]}. Try VGA or restart camera.')


def camera_url(value):
    value = value.strip()
    if '://' not in value:
        value = 'http://' + value
    p = urlsplit(value)
    if p.scheme not in ('http', 'https') or not p.hostname or p.username or p.password:
        raise argparse.ArgumentTypeError('Enter a camera IP or HTTP(S) URL.')
    path = p.path.rstrip('/')
    if path not in ('', '/capture'):
        raise argparse.ArgumentTypeError('Use the camera IP or /capture URL (not /stream).')
    return urlunsplit((p.scheme, p.netloc, '/capture', '', ''))


def stamp():
    return datetime.now().strftime('%H:%M:%S')


def capture(session, url):
    with session.get(url, timeout=(3, 8), stream=True, allow_redirects=False) as response:
        response.raise_for_status()
        if response.status_code != 200:
            raise ValueError(f'Unexpected HTTP status {response.status_code}')
        if 'image/jpeg' not in response.headers.get('Content-Type', '').lower():
            raise ValueError('Camera did not return image/jpeg. Check /capture URL.')
        data = bytearray()
        for chunk in response.iter_content(65536):
            data.extend(chunk)
            if len(data) > 5 * 1024 * 1024:
                raise ValueError('JPEG exceeds 5 MiB.')
    if len(data) < 4 or data[:2] != b'\xff\xd8' or data[-2:] != b'\xff\xd9':
        raise ValueError('Incomplete or invalid JPEG.')
    return bytes(data)


def describe(client, model, image, captured_mono=None):
    encoded = base64.b64encode(image).decode('ascii')
    kwargs = dict(model=model, store=False, max_output_tokens=1200, text={'format': {'type': 'json_schema', 'name': 'sleep_observations', 'strict': True, 'schema': SCHEMA}}, input=[{
        'role': 'user', 'content': [
            {'type': 'input_text', 'text': PROMPT},
            {'type': 'input_image', 'image_url': 'data:image/jpeg;base64,' + encoded, 'detail': 'high'},
        ],
    }])
    if model.startswith('gpt-5.4'):
        kwargs['reasoning'] = {'effort': 'low' if model in ('gpt-5.4-mini', 'gpt-5.4') else 'none'}
    response = client.responses.create(**kwargs)
    if getattr(response, 'status', None) == 'incomplete':
        raise ValueError('AI response incomplete; try again.')
    cues = parse_cues(response.output_text)
    return TRACKER.evaluate(cues, captured_mono)


def report(client, model, image, captured_at, stop, captured_mono=None):
    started = time.monotonic()
    try:
        result = describe(client, model, image, captured_mono)
        print(f'[{captured_at} 拍攝 / {stamp()} 回報] AI 耗時 {time.monotonic()-started:.1f}s\n{result}', flush=True)
        return True
    except (AuthenticationError, PermissionDeniedError, NotFoundError) as exc:
        print(f'[{stamp()}] API 無法使用：{type(exc).__name__}，請檢查金鑰或模型權限。', flush=True)
        stop.set()
    except APIStatusError as exc:
        code = getattr(exc, 'code', None)
        print(f'[{stamp()}] API 失敗：HTTP {exc.status_code} / {code or "unknown"}', flush=True)
        if code in ('insufficient_quota', 'billing_hard_limit_reached') or exc.status_code == 400:
            print('請檢查 API 帳單、額度或模型設定。已停止。', flush=True)
            stop.set()
    except Exception as exc:
        print(f'[{stamp()}] AI 回報失敗：{type(exc).__name__}', flush=True)
    TRACKER.reset()
    return False


def main():
    p = argparse.ArgumentParser()
    p.add_argument('--camera', required=True, type=camera_url)
    p.add_argument('--interval', type=float, default=10)
    p.add_argument('--model', default='gpt-5.4-mini')
    p.add_argument('--once', action='store_true')
    p.add_argument('--camera-only', action='store_true')
    args = p.parse_args()
    if not 1 <= args.interval <= 3600:
        p.error('--interval must be 1..3600 seconds')
    if not args.camera_only and not os.environ.get('OPENAI_API_KEY', '').strip():
        p.error('OPENAI_API_KEY is missing.')

    stop = threading.Event()
    with requests.Session() as session:
        # Keep LAN camera requests out of any environment-configured proxy.
        session.trust_env = False
        if args.camera_only:
            try:
                image = capture(session, args.camera)
                print(f'[{stamp()}] Camera OK: {len(image)} bytes JPEG. No AI request.', flush=True)
                return 0
            except (requests.RequestException, ValueError) as exc:
                print(f'Camera failed: {exc}', flush=True)
                return 1
        with OpenAI(timeout=25.0, max_retries=0) as client:
            print(f'Camera: {args.camera} | Model: {args.model} | Interval: {args.interval:g}s', flush=True)
            print('Press Ctrl+C to stop. Images are sent to OpenAI; no local image files are saved.', flush=True)
            if args.once:
                try:
                    image = capture_precise(session, args.camera)
                except (requests.RequestException, ValueError) as exc:
                    print(f'Camera failed: {exc}', flush=True)
                    return 1
                return 0 if report(client, args.model, image, stamp(), stop, time.monotonic()) else 1

            # Independent capture cadence and one in-flight API request. Never queue stale images.
            with ThreadPoolExecutor(max_workers=1) as executor:
                pending = None
                next_tick = time.monotonic()
                try:
                    while not stop.is_set():
                        if stop.wait(max(0, next_tick - time.monotonic())):
                            break
                        next_tick += args.interval
                        try:
                            image = capture_precise(session, args.camera)
                            captured_at = stamp()
                            if stop.is_set():
                                break
                            if pending is not None and not pending.done():
                                print(f'[{captured_at}] 已拍攝，但上次 AI 尚未完成；略過本次辨識。', flush=True)
                            else:
                                pending = executor.submit(report, client, args.model, image, captured_at, stop, time.monotonic())
                        except (requests.RequestException, ValueError) as exc:
                            TRACKER.reset()
                            print(f'[{stamp()}] 相機拍攝失敗：{exc}', flush=True)
                        now = time.monotonic()
                        while next_tick < now:
                            next_tick += args.interval
                except KeyboardInterrupt:
                    print('\nStopping (waiting for any in-flight API request)...', flush=True)
                    stop.set()
    return 0


if __name__ == '__main__':
    if hasattr(sys.stdout, 'reconfigure'):
        sys.stdout.reconfigure(encoding='utf-8', errors='replace')
    sys.exit(main())
