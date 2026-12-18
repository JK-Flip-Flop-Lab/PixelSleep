# PixelSleep｜終止再滑五分鐘

國立臺灣科技大學電子工程系第八組專題。

透過 Android 手機、ESP32-CAM、ESP32 與 STM32 組成一套行程提醒及睡眠管理系統。使用者可設定行程與睡覺時間，系統在指定時間提醒使用者休息，並透過相機影像判斷使用者的狀態，連動手機專注介面及硬體顯示器。

## 專題功能

| 功能 | 實作方式 |
| --- | --- |
| 行程管理 | Android 儲存行程、設定精確鬧鐘、發送通知及顯示全螢幕提醒 |
| 睡覺時間 | Android 設定時間，睡前五分鐘提醒，透過 HTTP 同步至電腦及 ESP32 |
| 表情動畫 | Jetpack Compose 像素風介面、STM32 TFT 笑臉、提醒與生氣表情 |
| 語音提醒 | 六段 MP3，分別對應行程設定、睡覺時間設定、行程到點、睡前提醒、通知及睡眠專注 |
| AI 視覺辨識 | 到達睡覺時間後，每隔 30 秒由電腦向 ESP32-CAM 取圖，透過 OpenAI API 判斷影像 |
| 手機專注 | 收到有效的新 TRUE 事件後，顯示一分鐘全螢幕專注介面及倒數、播放語音 |
| 硬體提醒 | ESP32 依照時間及辨識結果，經 UART 控制 STM32 表情與七段顯示器 |
| 整合測試 | 5 秒行程提醒、30 秒模擬 TRUE、立即測試一分鐘專注介面 |

手機專注功能是 App 自行顯示的提醒介面，並非 Android 系統層級的不可解除鎖定。

## 系統架構

```mermaid
flowchart LR
    A["Android App"] -->|"HTTP：睡覺時間"| B["電腦 Python Server"]
    B -->|"HTTP GET /capture"| C["ESP32-CAM"]
    C -->|"JPEG"| B
    B <-->|"影像、JSON 觀察結果"| D["OpenAI API"]
    B -->|"HTTP /status"| A
    B -->|"HTTP /awake"| E["ESP32"]
    E -->|"UART"| F["STM32L053R8T6"]
    F --> G["TFT 表情"]
    F --> H["七段顯示器"]
```

ESP32-CAM 負責 Wi-Fi 相機及影像傳輸，不直接執行模型。電腦負責定時擷取、視覺 API、判斷規則與 HTTP 伺服器；Android、ESP32 各自讀取辨識結果。STM32 不需要連網，透過 UART 接收控制資訊。

## 專案目錄

| 路徑 | 內容 |
| --- | --- |
| [PixelSleepApp_AI_Link/PixelSleepApp](PixelSleepApp_AI_Link/PixelSleepApp) | Android Studio 工程、Kotlin、Compose、六段 MP3 |
| [CameraWebServer_AI_VisionOnly/CameraWebServer](CameraWebServer_AI_VisionOnly/CameraWebServer) | ESP32-CAM Arduino 相機 Web Server |
| [CameraWebServer_AI_VisionOnly/AI_Vision](CameraWebServer_AI_VisionOnly/AI_Vision) | Python 視覺介面、HTTP 伺服器與睡眠判斷 |
| [ESP32_BedtimeSync](ESP32_BedtimeSync) | ESP32 Wi-Fi、NTP 與 UART 控制程式 |
| [STM32/test](STM32/test) | STM32CubeIDE 原始工程、CubeMX 設定、HAL/CMSIS、TFT 圖像及七段顯示器程式 |
| [tests](tests) | Python 伺服器及拍攝時間測試 |

## 行程提醒流程

```mermaid
flowchart LR
    A["設定行程與時間"] --> B["AlarmManager 排程"]
    B --> C["時間到達"]
    C --> D["通知與 Pixel 音效"]
    D --> E["全螢幕提醒與語音"]
```

Android 使用 SharedPreferences 儲存資料，AlarmManager 搭配 BroadcastReceiver 處理提醒。全螢幕 Activity 以通知的 full-screen intent 啟動，必要時可在鎖定畫面顯示。通知音效透過 PixelToneProvider 提供，顯示提醒或專注介面時由 VoicePlayer 管理播放與停止。

## 睡眠管理流程

```mermaid
flowchart TD
    A["Android 設定睡覺時間"] --> B["HTTP 同步時間"]
    B --> C["睡前五分鐘提醒"]
    C --> D["到達睡覺時間"]
    D --> E["每 30 秒取圖及辨識"]
    E --> F{"符合全部 TRUE 條件？"}
    F -->|"FALSE"| G["不啟動新的手機專注／持續監測"]
    G --> E
    F -->|"TRUE"| H["Android 一分鐘專注"]
    F -->|"TRUE"| I["ESP32 UART 傳送 1"]
    I --> J["STM32 生氣表情與倒數"]
    J --> K["倒數結束，ESP32 檢查最新結果"]
    K -->|"TRUE"| I
    K -->|"FALSE 或資料無效"| L["UART 傳送 0，恢復笑臉"]
    L --> E
```

睡覺時間轉換成自午夜起算的整數分鐘，例如 23:30 為 1410，停用為 -1。電腦在睡覺時間起算八小時內允許正常拍攝；ESP32 收到時間後，在到達目標分鐘時進入監測，直到重設或變更排程。

影像辨識輸出的四個欄位：

| 欄位 | TRUE 條件 |
| --- | --- |
| 畫面中有人 | 清楚可見單一人物 |
| 眼睛狀態 | 雙眼均確認睜開 |
| 是否躺在床上 | 確認未躺臥 |
| 畫面亮度 | 明亮或昏暗，但非全暗 |

四項同時成立才回傳 TRUE，其餘有效觀察結果回傳 FALSE。如果 HTTP 請求、影像擷取或模型回應失敗，結果屬於不可用，不以舊 TRUE 觸發新提醒。此規則判斷的是影像中可觀察的狀態，不能證明使用者正在使用手機，也不辨識人物身分。

## 硬體接線

### ESP32 與 STM32

UART 使用 115200 baud、8 data bits、no parity、1 stop bit，3.3 V 邏輯。TX 與 RX 交叉接線，兩塊板共地。

| ESP32 | STM32L053R8T6 |
| --- | --- |
| GPIO14（TX） | PA10（USART1 RX） |
| GPIO13（RX） | PA9（USART1 TX） |
| GND | GND |

### STM32 顯示器

| 功能 | STM32 腳位 |
| --- | --- |
| TFT CS | PB1 |
| TFT RST | PB0 |
| TFT DC | PB2 |
| TFT SDA/MOSI | PB5 |
| TFT CLK/SCK | PA5 |
| 七段顯示器位址選擇 | PC0–PC3 |
| 七段顯示器 a–g、dp | PC4–PC11 |

TFT 採軟體 SPI；七段顯示器採 TIM6 週期中斷掃描。ESP32-CAM 只需獨立穩定供電及 Wi-Fi，不必與 STM32 接 UART。使用板上適用的供電端，避免將 5 V 電源接到 3.3 V 訊號腳。

## 安裝與操作

### 1. 下載工程

```powershell
git clone https://github.com/JK-Flip-Flop-Lab/PixelSleep.git
cd PixelSleep
```

環境：Windows PowerShell 5.1、Python 3.11 以上、Arduino IDE（ESP32 Arduino 開發板套件）、Android Studio（JDK 17、Android SDK 36）、STM32CubeIDE。

手機、電腦、ESP32 與 ESP32-CAM 必須位於能互相連線的區域網路。以下範例使用電腦 IP `192.168.1.100`、相機 IP `192.168.1.101`，應依實際網路位址修改，不是固定 IP。

### 2. 燒錄 ESP32-CAM

使用 Arduino IDE 開啟：

```text
CameraWebServer_AI_VisionOnly/CameraWebServer/CameraWebServer.ino
```

選擇 AI Thinker ESP32-CAM（依實際板型調整），填入 Wi-Fi SSID 與密碼，燒錄後開啟 115200 baud Serial Monitor。待顯示 Camera Ready 及相機 IP，使用電腦檢查：

```powershell
Test-NetConnection 192.168.1.101 -Port 80
Invoke-RestMethod "http://192.168.1.101/status" -TimeoutSec 5
```

### 3. 開啟電腦視覺介面與 HTTP 伺服器

從工程根目錄開啟 PowerShell：

```powershell
cd .\CameraWebServer_AI_VisionOnly\AI_Vision
$env:VISION_DEMO_TEST = "0"
$env:VISION_ESP32_BIND = "192.168.1.100"
$env:VISION_ESP32_PORT = "8767"
powershell -ExecutionPolicy Bypass -File .\Start-VisionButton.ps1 -CameraIP 192.168.1.101 -BindAddress 192.168.1.100 -Port 8766 -Model gpt-5.4-mini -Resolution HD -Interval 30 -Auto
```

啟動腳本依需要建立 Python 環境、安裝相依套件並要求 OpenAI API 金鑰。金鑰儲存在本機，不應提交至 GitHub。模型需具有影像輸入能力且帳戶可使用。

如出現 WinError 10049，先用 `ipconfig` 確認目前電腦 Wi-Fi IPv4 位址，再修改 BindAddress、VISION_ESP32_BIND、Android 連線位址及 ESP32 的 AWAKE_URL。電腦防火牆需允許區域網路存取 TCP 8766、8767，不將服務公開至網際網路。

### 4. 燒錄 ESP32

Arduino IDE 開啟：

```text
ESP32_BedtimeSync/ESP32_BedtimeSync.ino
```

依實際 ESP32 板型選擇開發板，填入 Wi-Fi SSID、密碼及電腦的 `AWAKE_URL`。正常模式使用 `TEST_MODE 0`，倒數 300 秒；硬體測試可改成 `TEST_MODE 1`（倒數 10 秒、睡前一分鐘提醒）。

序列埠設定 115200 baud。若上傳時顯示 Wrong boot mode，依開發板的 BOOT/EN 操作進入下載模式，再進行燒錄。

### 5. 燒錄 STM32

使用 STM32CubeIDE 匯入 `STM32/test` 既有工程，保留 `test.ioc`，Build Project 後透過 ST-LINK 燒錄。目標 MCU 為 STM32L053R8T6。

`Core/Src/main.c` 的 TEST_MODE 必須與 ESP32 一致。此公開版兩側預設皆為 0（300 秒）；10 秒測試時須同時修改兩側並重新燒錄。

### 6. 安裝 Android App

Android Studio 開啟 `PixelSleepApp_AI_Link/PixelSleepApp`，等待 Gradle Sync，連接開啟 USB 偵錯的 Android 手機，執行 app。亦可在該目錄使用：

```powershell
.\gradlew.bat assembleDebug
```

APK 位於 `app/build/outputs/apk/debug/app-debug.apk`。App 最低支援 Android 8.0（API 26）。依手機系統版本開啟通知、精確鬧鐘、全螢幕通知等必要權限；部分廠牌的背景限制可能需要額外設定。使用 App 的 AI 視覺區輸入電腦位址 `http://192.168.1.100:8766`，連線並啟用監測。

## HTTP 與 UART 通訊

| 端點 | 用途 |
| --- | --- |
| ESP32-CAM `GET /status` | 相機參數 |
| ESP32-CAM `GET /capture` | JPEG 影像 |
| 電腦 `:8766/status` | Android 讀取 JSON 辨識結果、狀態及事件 |
| 電腦 `:8766/bedtime` | 查詢或設定睡覺時間 |
| 電腦 `:8766/demo/true` | POST 送出 30 秒模擬測試請求 |
| 電腦 `:8767/awake` | ESP32 讀取純文字 TRUE/FALSE |

ESP32 的 HTTP 回應需為 200 且包含 `X-Vision-Event` 才視為有效事件；無有效辨識時 HTTP 503 回傳 UNAVAILABLE。睡覺時間透過 `X-Sleep-Bedtime-Minutes` Header 同步，包含在 200 與 503 回應中。ESP32 使用 NTP 取得臺灣時間，並定期更新 STM32 時鐘。

| UART 資料 | STM32 行為 |
| --- | --- |
| `TIME HH:MM` | 更新時間 |
| `0` | 笑臉、正常時鐘 |
| `1` | 生氣表情、開始倒數 |
| `2` | 睡前提醒表情 |

UART 資料不附換行，依獨立傳輸框送出。STM32 使用 USART1 Receive-to-Idle DMA 接收。

## 實機測試

### 行程通知

1. 開啟 App 並授權通知及全螢幕提醒。
2. 按「5 秒後測試全螢幕行程提醒」，鎖定螢幕等待約五秒。
3. 確認通知、Pixel 音效、行程提醒介面及對應語音。

### ESP32-CAM 辨識

1. 確認相機 Web Server、Python 視覺介面、ESP32、STM32 與 Android 都已啟動。
2. 設定稍後的睡覺時間，確認 ESP32 顯示 BEDTIME SYNC。
3. 睡覺時間前確認視覺介面顯示等待；到達時間後觀察每 30 秒辨識紀錄。
4. 測試單人雙眼睜開且未躺床，以及閉眼或躺床的情況，確認 TRUE/FALSE。
5. TRUE 時確認 Android 跳出專注介面，ESP32 顯示 PHONE: TRUE 並透過 UART 觸發 STM32 倒數。
6. 後續 FALSE 時不觸發新的手機專注；STM32 當前倒數結束後依最新有效狀態回復正常或開始新一輪。

### 30 秒模擬 TRUE

關閉原本視覺介面，重新執行第 3 步的啟動指令，僅將：

```powershell
$env:VISION_DEMO_TEST = "1"
```

設定於啟動前。Android 連線後按「30 秒後模擬 TRUE（整合測試）」，電腦等待 30 秒並產生模擬事件，TRUE 維持約 60 秒；此結果不代表相機辨識。此模式可以在正常睡眠時段外測試 Android 專注介面及 ESP32/STM32 硬體倒數。ESP32 依 X-Vision-Demo Header 辨識模擬事件，每個事件只啟動一輪倒數；測試前應先確認未有其他倒數正在執行。

切回實際相機辨識：關閉介面，將 VISION_DEMO_TEST 改回 0，再依原指令啟動。

### 檢查 HTTP

```powershell
Invoke-RestMethod "http://192.168.1.100:8766/status" -TimeoutSec 5 | ConvertTo-Json -Depth 5
Test-NetConnection 192.168.1.100 -Port 8767
Invoke-WebRequest "http://192.168.1.100:8767/awake" -UseBasicParsing -TimeoutSec 5
```

尚未取得辨識時，最後一條指令回傳 HTTP 503 屬正常狀態。

### Python 自動測試

從工程根目錄執行：

```powershell
python -m pip install -r .\CameraWebServer_AI_VisionOnly\AI_Vision\requirements.txt
python .\tests\test_demo.py
python .\tests\test_original_gate.py
```

## 使用範圍與注意事項

本專題為教學原型。相機影像會傳至 OpenAI API 取得觀察結果，程式預設不保存拍攝照片；使用前須取得被拍攝者同意。區域網路 HTTP 端點未設身份驗證或 TLS，只適合受信任的測試網路。Android 全螢幕通知、背景運行及音效受系統權限與手機設定影響。

公開版保留原始程式與必要資源，不包含個人 Wi-Fi 密碼、API 金鑰、IDE 本機路徑及編譯產物。STM32 HAL、CMSIS 與 ESP32 相機伺服器的原有第三方授權文件隨工程保留。
