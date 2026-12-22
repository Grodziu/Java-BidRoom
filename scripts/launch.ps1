param([ValidateSet('Start','Server','Client','Stop')][string]$Action='Start',[switch]$Interactive)
$ErrorActionPreference='Stop'
. "$PSScriptRoot/env.ps1"

function Get-LanIpv4Addresses {
    $ips = @()
    foreach ($nic in [Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces()) {
        if ($nic.OperationalStatus -ne [Net.NetworkInformation.OperationalStatus]::Up) { continue }
        if ($nic.NetworkInterfaceType -eq [Net.NetworkInformation.NetworkInterfaceType]::Loopback) { continue }
        if ($nic.Name -match 'vEthernet|WSL|Hyper-V|Virtual|Loopback|Bluetooth') { continue }
        foreach ($ua in $nic.GetIPProperties().UnicastAddresses) {
            if ($ua.Address.AddressFamily -eq [Net.Sockets.AddressFamily]::InterNetwork) {
                $ip = $ua.Address.IPAddressToString
                if ($ip -notlike '169.254.*' -and $ip -ne '127.0.0.1') { $ips += $ip }
            }
        }
    }
    return $ips | Select-Object -Unique
}

if($Action -eq 'Client') {
    $targetHost = '127.0.0.1'
    $targetPort = 5001
    $localReady = $false
    try {
        & "$PSScriptRoot/assert-server.ps1" -ServerHost '127.0.0.1' -Port 5001 -TimeoutMs 500
        $localReady = $true
    } catch { }
    if (!$localReady) {
        Write-Output 'Brak serwera na tym komputerze — szukam serwera BidRoom w sieci lokalnej (Wi-Fi/LAN/hotspot)...'
        $libPath = Join-Path $ProjectRoot 'client/target/lib/*'
        if (!(Test-Path -LiteralPath (Join-Path $ProjectRoot 'client/target/client-1.4.0.jar'))) {
            throw 'Brak zbudowanego klienta. Uruchom najpierw 0-Przygotuj-projekt.cmd (lub scripts/build-project.ps1).'
        }
        $discovered = (& "$env:JAVA_HOME/bin/java.exe" -cp $libPath pl.edu.bidroom.common.LanDiscovery 1800 | Select-Object -First 1)
        if ($discovered -and $discovered -match '^([A-Za-z0-9.\-]+):(\d{1,5})$') {
            $targetHost = $Matches[1]
            $targetPort = [int]$Matches[2]
            if ($targetPort -lt 1 -or $targetPort -gt 65535) { throw 'Wykryty serwer zglosil nieprawidlowy port.' }
            Write-Output "Wykryto serwer BidRoom w sieci lokalnej: ${targetHost}:${targetPort}"
            & "$PSScriptRoot/assert-server.ps1" -ServerHost $targetHost -Port $targetPort -TimeoutMs 2500
        } else {
            Write-Output 'Nie wykryto serwera automatycznie (router lub hotspot moze blokowac broadcast UDP).'
            $manual = Read-Host 'Wpisz adres IP komputera z serwerem (np. 192.168.1.25) lub nacisnij Enter, aby przerwac'
            if ([string]::IsNullOrWhiteSpace($manual)) {
                throw 'Nie znaleziono serwera BidRoom. Uruchom 1-Start-serwera.cmd na jednym z komputerow w tej samej sieci.'
            }
            $trimmed = $manual.Trim()
            if ($trimmed -match '^([A-Za-z0-9.\-]+):(\d{1,5})$') {
                $targetHost = $Matches[1]
                $targetPort = [int]$Matches[2]
            } else {
                $targetHost = $trimmed
            }
            if ($targetHost -notmatch '^[A-Za-z0-9.\-:\[\]]{1,253}$') {
                throw 'Nieprawidlowy adres IP lub nazwa hosta serwera.'
            }
            if ($targetPort -lt 1 -or $targetPort -gt 65535) {
                throw 'Nieprawidlowy numer portu serwera (1-65535).'
            }
            & "$PSScriptRoot/assert-server.ps1" -ServerHost $targetHost -Port $targetPort -TimeoutMs 3000
        }
    }
    & "$PSScriptRoot/start-client.ps1" -ServerHost $targetHost -Port $targetPort
    return
}
if($Action -eq 'Stop') {
    & "$PSScriptRoot/stop-server.ps1"
    & "$PSScriptRoot/stop-db.ps1"
    Write-Output 'Zatrzymano uslugi BidRoom. Okno klienta mozna zamknac osobno.'
    return
}

& "$PSScriptRoot/start-db.ps1"
Import-BidRoomSecrets
if ([string]::IsNullOrWhiteSpace($env:BIDROOM_BIND_HOST)) { $env:BIDROOM_BIND_HOST = '0.0.0.0' }

# Always cleanly stop any previous BidRoom server before starting a fresh instance.
& "$PSScriptRoot/stop-server.ps1" -Quiet

if ($Interactive -and $Action -eq 'Server') {
    & "$PSScriptRoot/start-server.ps1" -ParentPid $PID
    & "$PSScriptRoot/assert-server.ps1" -ExpectedVersion '1.4.0' -RequireDirectChat
    $pidFile = Join-Path $env:BIDROOM_DATA_DIR 'server.pid'
    $serverPid = [int](Get-Content -LiteralPath $pidFile | Select-Object -First 1)
    $lanIps = Get-LanIpv4Addresses
    Write-Output ''
    Write-Output '===================================================================='
    Write-Output "SERWER BIDROOM GOTOWY (1.4.0)  |  PID: $serverPid"
    Write-Output 'Lokalnie: 127.0.0.1:5001'
    if ($lanIps.Count -gt 0) {
        Write-Output ('Siec lokalna (Wi-Fi/LAN/hotspot): ' + (($lanIps | ForEach-Object { "${_}:5001" }) -join ', '))
        Write-Output 'Automatyczne wykrywanie w sieci: WLACZONE'
    }
    if ($env:BIDROOM_PROFILE -eq 'local' -and $env:BIDROOM_BOOTSTRAP_ADMIN_LOGIN) {
        Write-Output "Konto admina: login '$env:BIDROOM_BOOTSTRAP_ADMIN_LOGIN' | haslo '$env:BIDROOM_BOOTSTRAP_ADMIN_PASSWORD'"
    }
    Write-Output '===================================================================='
    Write-Output 'Mozesz teraz uruchomic 2-Start-klienta.cmd na tym lub innym komputerze.'
    Write-Output ''
    Write-Output 'Aby ZATRZYMAC serwer:'
    Write-Output '  - zamknij to okno [X], LUB'
    Write-Output '  - nacisnij klawisz Q albo Ctrl+C w tym oknie'
    Write-Output '===================================================================='
    $stopRequested = $false
    try {
        while (Get-Process -Id $serverPid -ErrorAction SilentlyContinue) {
            if (![Console]::IsInputRedirected -and [Console]::KeyAvailable) {
                $key = [Console]::ReadKey($true)
                if ($key.Key -eq [ConsoleKey]::Q -or $key.Key -eq [ConsoleKey]::Escape) {
                    $stopRequested = $true
                    break
                }
            }
            Start-Sleep -Milliseconds 200
        }
    } finally {
        if (Get-Process -Id $serverPid -ErrorAction SilentlyContinue) {
            Write-Output ''
            Write-Output 'Zatrzymywanie serwera BidRoom...'
            $stopFile = Join-Path $env:BIDROOM_DATA_DIR 'stop.signal'
            New-Item -ItemType File -Force -Path $stopFile | Out-Null
            Wait-Process -Id $serverPid -Timeout 10 -ErrorAction SilentlyContinue
            if (Get-Process -Id $serverPid -ErrorAction SilentlyContinue) {
                Stop-Process -Id $serverPid -Force -ErrorAction SilentlyContinue
            }
            Remove-Item -LiteralPath $stopFile -Force -ErrorAction SilentlyContinue
            $saved = Get-Content -LiteralPath $pidFile -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($saved -eq "$serverPid") { Remove-Item -LiteralPath $pidFile -Force -ErrorAction SilentlyContinue }
            Write-Output 'Serwer BidRoom zostal zatrzymany.'
        } elseif (!$stopRequested) {
            Write-Output ''
            Write-Output 'Serwer BidRoom zostal zatrzymany.'
        }
    }
    return
}

& "$PSScriptRoot/start-server.ps1"
& "$PSScriptRoot/assert-server.ps1" -ExpectedVersion '1.4.0' -RequireDirectChat
$lanIps = Get-LanIpv4Addresses
Write-Output 'SERWER GOTOWY (1.4.0). PostgreSQL i serwer BidRoom dzialaja.'
Write-Output 'Lokalnie: 127.0.0.1:5001'
if ($lanIps.Count -gt 0) {
    Write-Output ('Siec lokalna (Wi-Fi/LAN/hotspot): ' + (($lanIps | ForEach-Object { "${_}:5001" }) -join ', ') + ' (automatyczne wykrywanie wlaczone)')
}
if ($env:BIDROOM_PROFILE -eq 'local' -and $env:BIDROOM_BOOTSTRAP_ADMIN_LOGIN) {
    Write-Output "Konto admina: login '$env:BIDROOM_BOOTSTRAP_ADMIN_LOGIN' | haslo '$env:BIDROOM_BOOTSTRAP_ADMIN_PASSWORD'"
}
Write-Output 'Mozesz teraz uruchomic 2-Start-klienta.cmd na tym lub na innym komputerze w tej samej sieci.'
if($Action -eq 'Server'){return}
& "$PSScriptRoot/start-client.ps1"
