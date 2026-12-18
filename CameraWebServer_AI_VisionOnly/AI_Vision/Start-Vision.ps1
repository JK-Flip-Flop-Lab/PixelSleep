param(
    [string]$CameraIP,
    [ValidateRange(1,3600)][int]$Interval = 10,
    [string]$Model = 'gpt-5.4-nano',
    [switch]$Once,
    [switch]$CameraOnly,
    [switch]$ResetKey
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Vision-Common.ps1')
if (-not $CameraIP) { $CameraIP = Read-Host 'ESP32-CAM IP (example: 192.168.1.105)' }
if (-not $CameraIP.Trim()) { throw 'Camera IP is required.' }
$oldUtf8 = $env:PYTHONUTF8
$oldKey = $env:OPENAI_API_KEY
try {
    $env:PYTHONUTF8 = '1'
    $python = Initialize-VisionPython -Root $PSScriptRoot
    if (-not $CameraOnly) { $env:OPENAI_API_KEY = Get-VisionApiKey -Reset:$ResetKey }
    $visionArgs = @((Join-Path $PSScriptRoot 'esp32_vision.py'), '--camera', $CameraIP, '--interval', "$Interval", '--model', $Model)
    if ($Once) { $visionArgs += '--once' }
    if ($CameraOnly) { $visionArgs += '--camera-only' }
    & $python @visionArgs
    if ($LASTEXITCODE -ne 0) { throw "Vision exited with code $LASTEXITCODE." }
} finally {
    $env:OPENAI_API_KEY = $oldKey
    $env:PYTHONUTF8 = $oldUtf8
}
