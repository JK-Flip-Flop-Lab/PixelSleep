$ErrorActionPreference = 'Stop'
Set-Location $PSScriptRoot
$folder = Join-Path $PSScriptRoot 'gradle\wrapper'
$jar = Join-Path $folder 'gradle-wrapper.jar'
if (-not (Test-Path $jar)) {
    New-Item -ItemType Directory -Force $folder | Out-Null
    Write-Host 'Downloading official Gradle 8.13 wrapper jar ...'
    $url = 'https://raw.githubusercontent.com/gradle/gradle/v8.13.0/gradle/wrapper/gradle-wrapper.jar'
    Invoke-WebRequest -Uri $url -OutFile $jar
}
if (-not (Test-Path $jar)) { throw 'Gradle wrapper download failed.' }
Write-Host 'Gradle wrapper is ready. Open PixelSleepApp folder in Android Studio.' -ForegroundColor Green
