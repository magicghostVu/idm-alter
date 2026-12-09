# Native smoke test for downloader.exe. Usage: powershell -File tools\native-smoke.ps1 -Exe app\build\native\nativeCompile\downloader.exe
# 1. headless download of a 64 MiB file through tools\server.js (Range, throttled), SHA-256 must match, file must be sparse-flagged
# 2. the exe in normal mode keeps a window alive for 5 s (runs last)
# 3. the same download with --limit 16384 (16 MiB/s) must take at least 3 s and still match the hash
# 4. (inside the window-mode run) the browser bridge on 127.0.0.1:49321: /ping 200 with the extension's Origin, 403 without, bad /add 400
# Exits non-zero on any mismatch.
param(
    [Parameter(Mandatory = $true)][string]$Exe,
    [int]$Port = 8099
)
$ErrorActionPreference = 'Stop'
$Exe = (Resolve-Path $Exe).Path
$root = Split-Path -Parent $PSScriptRoot
$work = Join-Path ([IO.Path]::GetTempPath()) ("downloader-smoke-" + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $work | Out-Null
$src = Join-Path $work 'source.bin'
$out = Join-Path $work 'out'
$result = Join-Path $work 'result.txt'
$node = $null
$failed = $false

function Fail($msg) { Write-Host "SMOKE FAIL: $msg" -ForegroundColor Red; $script:failed = $true }

# Chrome's rule: SHA-256 of the DER public key (the manifest `key`), first 16 bytes, each hex digit written as a..p.
function Get-ExtensionId($manifestPath) {
    $key = (Get-Content $manifestPath -Raw | ConvertFrom-Json).key
    $hash = [Security.Cryptography.SHA256]::Create().ComputeHash([Convert]::FromBase64String($key))
    -join ($hash[0..15] | ForEach-Object { "$([char](97 + ($_ -shr 4)))$([char](97 + ($_ -band 15)))" })
}

try {
    $bytes = New-Object byte[] (64MB)
    (New-Object Random 7).NextBytes($bytes)
    [IO.File]::WriteAllBytes($src, $bytes)
    $want = (Get-FileHash $src -Algorithm SHA256).Hash

    $node = Start-Process node -ArgumentList @((Join-Path $root 'tools\server.js'), $src, $Port, 20) -PassThru -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $work 'server.log')
    Start-Sleep -Seconds 2

    # --- 1. headless download
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $p = Start-Process $Exe -ArgumentList @('--download', "http://localhost:$Port/f", '--out', $out, '--result', $result) -PassThru -Wait
    $sw.Stop()
    if (-not (Test-Path $result)) { Fail "exe wrote no result file (exit code $($p.ExitCode))" }
    else {
        $line = (Get-Content $result -Raw).Trim()
        Write-Host "exe said: $line  (wall clock $($sw.ElapsedMilliseconds) ms, exit $($p.ExitCode))"
        if ($p.ExitCode -ne 0 -or -not $line.StartsWith('OK ')) { Fail "download did not succeed" }
    }
    $dest = Join-Path $out 'f'
    if (Test-Path $dest) {
        $got = (Get-FileHash $dest -Algorithm SHA256).Hash
        if ($got -ne $want) { Fail "SHA-256 mismatch: $got vs $want" } else { Write-Host "SHA-256 matches" }
        $flag = (& fsutil sparse queryflag $dest) -join ' '
        Write-Host "fsutil: $flag"
        if ($flag -notmatch 'is set as sparse') { Fail "downloaded file is not flagged sparse (SPARSE open option ignored in the exe?)" }
        # 64 MiB at 20 MB/s per connection over 4 connections is ~1 s; a zero-fill stall would add seconds
        if ($sw.ElapsedMilliseconds -gt 15000) { Fail "download took $($sw.ElapsedMilliseconds) ms: suspicious stall" }
    } else { Fail "no output file at $dest" }

    # --- 3. limited headless download: --limit is KB/s, so 16384 = 16 MiB/s and 64 MiB must take about 4 s (unlimited took ~1 s)
    $out3 = Join-Path $work 'out-limited'
    $result3 = Join-Path $work 'result-limited.txt'
    $sw = [Diagnostics.Stopwatch]::StartNew()
    $p = Start-Process $Exe -ArgumentList @('--download', "http://localhost:$Port/f", '--out', $out3, '--result', $result3, '--limit', '16384') -PassThru -Wait
    $sw.Stop()
    if (-not (Test-Path $result3)) { Fail "limited run wrote no result file (exit code $($p.ExitCode))" }
    else {
        $line = (Get-Content $result3 -Raw).Trim()
        Write-Host "limited exe said: $line  (wall clock $($sw.ElapsedMilliseconds) ms, exit $($p.ExitCode))"
        if ($p.ExitCode -ne 0 -or -not $line.StartsWith('OK ')) { Fail "limited download did not succeed" }
    }
    $dest3 = Join-Path $out3 'f'
    if (Test-Path $dest3) {
        if ((Get-FileHash $dest3 -Algorithm SHA256).Hash -ne $want) { Fail "limited download: SHA-256 mismatch" } else { Write-Host "limited SHA-256 matches" }
        if ($sw.ElapsedMilliseconds -lt 3000) { Fail "limited download took only $($sw.ElapsedMilliseconds) ms: the speed limit is not applied" }
        if ($sw.ElapsedMilliseconds -gt 15000) { Fail "limited download took $($sw.ElapsedMilliseconds) ms: far slower than the limit" }
    } else { Fail "no output file at $dest3" }

    # --- 2. window mode
    $w = Start-Process $Exe -PassThru
    Start-Sleep -Seconds 5
    $w.Refresh()
    if ($w.HasExited) { Fail "window mode exited early with code $($w.ExitCode)" }
    elseif ([string]::IsNullOrEmpty($w.MainWindowTitle)) { Fail "window mode is running but has no main window" }
    else { Write-Host "window mode alive, title '$($w.MainWindowTitle)'" }

    # --- 4. browser bridge (needs port 49321 free: close a running Downloader first). The extension id comes from the manifest key.
    if (-not $w.HasExited) {
        $extId = Get-ExtensionId (Join-Path $root 'extension\manifest.json')
        $origin = "chrome-extension://$extId"
        $bad = Join-Path $work 'bad-add.json'
        [IO.File]::WriteAllText($bad, '{"v":1,"url":"ftp://x/y"}')
        $ping = (& curl.exe -s -i -H "Origin: $origin" http://127.0.0.1:49321/ping) -join "`n"
        if ($ping -notmatch '^HTTP/1\.1 200' -or $ping -notmatch '"app":"downloader"') { Fail "bridge /ping with the right Origin: $ping" } else { Write-Host "bridge ping ok" }
        $noOrigin = (& curl.exe -s -o NUL -w '%{http_code}' http://127.0.0.1:49321/ping)
        if ($noOrigin -ne '403') { Fail "bridge /ping without Origin gave $noOrigin, wanted 403" } else { Write-Host "bridge refuses a request without Origin" }
        $badAdd = (& curl.exe -s -o NUL -w '%{http_code}' -X POST -H "Origin: $origin" -H 'Content-Type: application/json' --data-binary "@$bad" http://127.0.0.1:49321/add)
        if ($badAdd -ne '400') { Fail "bridge /add with an ftp:// url gave $badAdd, wanted 400" } else { Write-Host "bridge rejects a bad /add" }
    }
    if (-not $w.HasExited) { Stop-Process -Id $w.Id -Force }
}
finally {
    if ($node -and -not $node.HasExited) { Stop-Process -Id $node.Id -Force }
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
if ($failed) { exit 1 }
Write-Host "SMOKE OK" -ForegroundColor Green
exit 0
