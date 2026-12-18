function Initialize-VisionPython {
    param([string]$Root)
    $venv = Join-Path $Root '.venv'
    $python = Join-Path $venv 'Scripts\python.exe'
    if (-not (Test-Path $python)) {
        if (Get-Command py -ErrorAction SilentlyContinue) {
            & py -3 -m venv $venv | Out-Host
        } elseif (Get-Command python -ErrorAction SilentlyContinue) {
            & python -m venv $venv | Out-Host
        } else { throw 'Python 3 is missing. Install Python 3.11+.' }
        if ($LASTEXITCODE -ne 0 -or -not (Test-Path $python)) { throw 'Cannot create virtual environment.' }
    }
    & $python -c 'import openai, requests'
    if ($LASTEXITCODE -ne 0) {
        & $python -m pip install -r (Join-Path $Root 'requirements.txt') | Out-Host
        if ($LASTEXITCODE -ne 0) { throw 'Dependency installation failed.' }
    }
    return $python
}

function Get-VisionApiKey {
    param([switch]$Reset)
    $dir = Join-Path $env:LOCALAPPDATA 'ESP32Vision'
    $file = Join-Path $dir 'openai-key.dpapi'
    $secure = $null
    try {
        if ((Test-Path $file) -and -not $Reset) {
            try {
                $secure = ConvertTo-SecureString -String (Get-Content -LiteralPath $file -Raw).Trim() -ErrorAction Stop
            } catch { throw 'Stored key cannot be decrypted. Run Start-VisionButton.ps1 -ResetKey.' }
        } else {
            $secure = Read-Host 'OpenAI API key (hidden; saved for this Windows user)' -AsSecureString
            if ($secure.Length -eq 0) { throw 'API key is required.' }
            New-Item -ItemType Directory -Path $dir -Force | Out-Null
            ConvertFrom-SecureString -SecureString $secure | Set-Content -LiteralPath $file -Encoding ASCII -ErrorAction Stop
        }
        $ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
        try { $key = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr).Trim() }
        finally { [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr) }
        if ([string]::IsNullOrWhiteSpace($key)) { throw 'API key is empty. Use -ResetKey.' }
        return $key
    } finally { if ($null -ne $secure) { $secure.Dispose() } }
}
