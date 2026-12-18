param(
    [string]$CameraIP = '192.168.1.101',
    [string]$Model = 'gpt-5.4-mini',
    [ValidateSet('SVGA','VGA','HD')][string]$Resolution = 'HD',
    [string]$BindAddress = '127.0.0.1',
    [int]$Port = 8765,
    [ValidateRange(1,3600)][int]$Interval = 30,
    [switch]$Auto,
    [switch]$ResetKey
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'Vision-Common.ps1')
$oldKey = $env:OPENAI_API_KEY
$oldUtf8 = $env:PYTHONUTF8
$oldResolution = $env:ESP32_VISION_RESOLUTION
try {
    $env:PYTHONUTF8 = '1'
    $env:ESP32_VISION_RESOLUTION = $Resolution
    $python = Initialize-VisionPython -Root $PSScriptRoot
    $env:OPENAI_API_KEY = Get-VisionApiKey -Reset:$ResetKey
    $visionArgs = @((Join-Path $PSScriptRoot 'esp32_vision_button.py'), '--camera', $CameraIP, '--model', $Model, '--bind', $BindAddress, '--port', "$Port", '--interval', "$Interval")
    if ($Auto) { $visionArgs += '--auto' }
    & $python @visionArgs
    if ($LASTEXITCODE -ne 0) { throw "Vision exited with code $LASTEXITCODE." }
} finally {
    $env:OPENAI_API_KEY = $oldKey
    $env:PYTHONUTF8 = $oldUtf8
    $env:ESP32_VISION_RESOLUTION = $oldResolution
}
