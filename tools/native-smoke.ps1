# Native smoke test for downloader.exe. Usage: powershell -File tools\native-smoke.ps1 -Exe app\build\native\nativeCompile\downloader.exe
# 1. headless download of a 64 MiB file through tools\server.js (Range, throttled), SHA-256 must match, file must be sparse-flagged
# 2. the exe in normal mode keeps a window alive for 5 s (runs last)
# 3. the same download with --limit 16384 (16 MiB/s) must take at least 3 s and still match the hash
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
    if (-not $w.HasExited) { Stop-Process -Id $w.Id -Force }
}
finally {
    if ($node -and -not $node.HasExited) { Stop-Process -Id $node.Id -Force }
    Remove-Item -Recurse -Force $work -ErrorAction SilentlyContinue
}
if ($failed) { exit 1 }
Write-Host "SMOKE OK" -ForegroundColor Green
exit 0
