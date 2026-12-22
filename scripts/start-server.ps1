param([switch]$Foreground,[int]$ParentPid=0)
. "$PSScriptRoot/env.ps1"
Import-BidRoomSecrets
$jar = Join-Path $ProjectRoot 'server/target/server-1.4.0.jar'
if (!(Test-Path -LiteralPath $jar)) { throw 'Najpierw wykonaj ./mvnw.cmd package.' }
$argsList = @('-Xms64m','-Xmx256m','-Dfile.encoding=UTF-8','-jar',$jar)
if ($Foreground) { & "$env:JAVA_HOME/bin/java.exe" @argsList; exit $LASTEXITCODE }
New-Item -ItemType Directory -Force -Path $env:BIDROOM_DATA_DIR | Out-Null
$pidFile = Join-Path $env:BIDROOM_DATA_DIR 'server.pid'
if (Test-Path -LiteralPath $pidFile) {
    $existingId = [int](Get-Content -LiteralPath $pidFile)
    $existingProc = Get-Process -Id $existingId -ErrorAction SilentlyContinue
    if ($existingProc -and $existingProc.ProcessName -eq 'java') {
        $info = Get-CimInstance Win32_Process -Filter "ProcessId=$existingId" -ErrorAction SilentlyContinue
        if ($info -and $info.CommandLine -and $info.CommandLine.Contains($env:BIDROOM_DATA_DIR)) {
            throw 'Zapisany proces serwera nadal działa. Użyj stop-server.ps1.'
        }
    }
    Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue
}
Get-ChildItem -LiteralPath $env:BIDROOM_DATA_DIR -Filter 'server-*.jar' -ErrorAction SilentlyContinue |
    Remove-Item -Force -ErrorAction SilentlyContinue
$runtimeJar=Join-Path $env:BIDROOM_DATA_DIR ('server-'+[Guid]::NewGuid().ToString('N')+'.jar')
Copy-Item -LiteralPath $jar -Destination $runtimeJar
$parentArg = if ($ParentPid -gt 0) { "-Dbidroom.parentPid=$ParentPid " } else { '' }
$arguments = '-Xms64m -Xmx256m -Dfile.encoding=UTF-8 ' + $parentArg + '-jar "' + $runtimeJar + '"'
$consoleLog = Join-Path $env:BIDROOM_DATA_DIR 'console.log'
$errorLog = Join-Path $env:BIDROOM_DATA_DIR 'console-error.log'
$process = Start-Process -FilePath "$env:JAVA_HOME/bin/java.exe" -ArgumentList $arguments -WindowStyle Hidden -PassThru -RedirectStandardOutput $consoleLog -RedirectStandardError $errorLog
$process.Id | Set-Content -LiteralPath $pidFile
$deadline = (Get-Date).AddSeconds(30)
do {
    if ($process.HasExited) { throw 'Serwer zakończył działanie. Sprawdź console-error.log w USERPROFILE/BidRoomData/server.' }
    if ((Test-Path -LiteralPath $consoleLog) -and (Select-String -LiteralPath $consoleLog -Pattern BIDROOM_READY -Quiet)) {
        Write-Output "Serwer gotowy, PID $($process.Id)."
        return
    }
    Start-Sleep -Milliseconds 300
} while ((Get-Date) -lt $deadline)
throw 'Brak gotowości w 30 s. Proces pozostaje do diagnostyki; sprawdź log serwera.'
