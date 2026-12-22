param([switch]$Quiet)
. "$PSScriptRoot/env.ps1"
Import-BidRoomSecrets
New-Item -ItemType Directory -Force -Path $env:BIDROOM_DATA_DIR | Out-Null

$pidFile = Join-Path $env:BIDROOM_DATA_DIR 'server.pid'
$stopFile = Join-Path $env:BIDROOM_DATA_DIR 'stop.signal'

$targetIds = New-Object System.Collections.Generic.HashSet[int]
if (Test-Path -LiteralPath $pidFile) {
    $rawId = (Get-Content -LiteralPath $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($rawId -match '^\d+$') {
        $savedId = [int]$rawId
        $proc = Get-Process -Id $savedId -ErrorAction SilentlyContinue
        if ($proc -and $proc.ProcessName -eq 'java') {
            $info = Get-CimInstance Win32_Process -Filter "ProcessId=$savedId" -ErrorAction SilentlyContinue
            if ($info -and $info.CommandLine -and $info.CommandLine.Contains($env:BIDROOM_DATA_DIR)) {
                [void]$targetIds.Add($savedId)
            }
        }
    }
}

$javaProcs = Get-CimInstance Win32_Process -Filter "Name='java.exe'" -ErrorAction SilentlyContinue
foreach ($p in $javaProcs) {
    if ($p.CommandLine -and $p.CommandLine.Contains($env:BIDROOM_DATA_DIR)) {
        [void]$targetIds.Add([int]$p.ProcessId)
    }
}

if ($targetIds.Count -gt 0) {
    New-Item -ItemType File -Force -Path $stopFile | Out-Null
    foreach ($id in $targetIds) {
        Wait-Process -Id $id -Timeout 12 -ErrorAction SilentlyContinue
        if (Get-Process -Id $id -ErrorAction SilentlyContinue) {
            Stop-Process -Id $id -Force -ErrorAction SilentlyContinue
            Wait-Process -Id $id -Timeout 5 -ErrorAction SilentlyContinue
        }
    }
    Write-Output 'Zatrzymano poprzedni proces serwera BidRoom.'
} elseif (!$Quiet) {
    Write-Output 'Serwer BidRoom nie byl uruchomiony.'
}

Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
Remove-Item -LiteralPath $stopFile -Force -ErrorAction SilentlyContinue
Get-ChildItem -LiteralPath $env:BIDROOM_DATA_DIR -Filter 'server-*.jar' -ErrorAction SilentlyContinue |
    Remove-Item -Force -ErrorAction SilentlyContinue
