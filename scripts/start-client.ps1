param(
    [string]$Session='default',
    [ValidateRange(1,65535)][int]$Port=5001,
    [string]$ServerHost='127.0.0.1'
)
. "$PSScriptRoot/env.ps1"
if ($Session -notmatch '^[A-Za-z0-9_-]{1,40}$') { throw 'Nieprawidłowa nazwa sesji.' }
if ($ServerHost -notmatch '^[A-Za-z0-9.\-:\[\]]{1,253}$') { throw 'Nieprawidłowy adres hosta serwera.' }
$clientJar=Join-Path $ProjectRoot 'client/target/client-1.4.0.jar'
if (!(Test-Path -LiteralPath $clientJar)) { throw 'Brak zbudowanego klienta. Uruchom najpierw 0-Przygotuj-projekt.cmd (lub scripts/build-project.ps1).' }
$data=Join-Path $BidRoomHome "clients/$Session"
New-Item -ItemType Directory -Force -Path $data | Out-Null

# Replace any previous client window using the same session so a fresh build always opens cleanly.
$pidFile = Join-Path $data 'client.pid'
if (Test-Path -LiteralPath $pidFile) {
    $rawId = (Get-Content -LiteralPath $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1)
    if ($rawId -match '^\d+$') {
        $oldId = [int]$rawId
        $oldProc = Get-Process -Id $oldId -ErrorAction SilentlyContinue
        if ($oldProc -and ($oldProc.ProcessName -eq 'javaw' -or $oldProc.ProcessName -eq 'java')) {
            $info = Get-CimInstance Win32_Process -Filter "ProcessId=$oldId" -ErrorAction SilentlyContinue
            if ($info -and $info.CommandLine -and $info.CommandLine.Contains($data)) {
                [void]$oldProc.CloseMainWindow()
                Wait-Process -Id $oldId -Timeout 4 -ErrorAction SilentlyContinue
                if (Get-Process -Id $oldId -ErrorAction SilentlyContinue) {
                    Stop-Process -Id $oldId -Force -ErrorAction SilentlyContinue
                    Wait-Process -Id $oldId -Timeout 3 -ErrorAction SilentlyContinue
                }
            }
        }
    }
}
Get-ChildItem -LiteralPath $data -Directory -Filter 'run-*' -ErrorAction SilentlyContinue |
    Remove-Item -Recurse -Force -ErrorAction SilentlyContinue

$run=Join-Path $data ('run-'+[Guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $run,(Join-Path $run 'lib') | Out-Null
Copy-Item -LiteralPath $clientJar -Destination $run
Get-ChildItem -LiteralPath (Join-Path $ProjectRoot 'client/target/lib') -Filter '*.jar' | Copy-Item -Destination (Join-Path $run 'lib')
$jar=Join-Path $run 'client-1.4.0.jar'
$lib=Join-Path $run 'lib/*'
$arguments='-Xms32m -Xmx192m -Dfile.encoding=UTF-8 "-Dbidroom.dataDir='+$data+'" "-Dbidroom.host='+$ServerHost+'" -Dbidroom.port='+$Port+' -cp "'+$jar+';'+$lib+'" pl.edu.bidroom.client.Launcher'
# This is the interactive application window. Only background servers/helpers run hidden.
$process=Start-Process -FilePath "$env:JAVA_HOME/bin/javaw.exe" -ArgumentList $arguments -PassThru -WindowStyle Normal -RedirectStandardOutput (Join-Path $data 'console.log') -RedirectStandardError (Join-Path $data 'console-error.log')
Write-Output "Uruchomiono klienta: $Session (${ServerHost}:${Port}), PID $($process.Id)."
$process.Id | Set-Content -LiteralPath $pidFile
