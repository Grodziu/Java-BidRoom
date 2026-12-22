param([ValidateRange(1,65535)][int]$Port=5001,[string]$ExpectedVersion='',[string]$ServerHost='127.0.0.1',[int]$TimeoutMs=2500,[switch]$RequireDirectChat)
$ErrorActionPreference='Stop'
if ($ServerHost -notmatch '^[A-Za-z0-9.\-:\[\]]{1,253}$') { throw 'Nieprawidlowy adres hosta serwera.' }
# Check the actual BidRoom protocol, not merely an open TCP port.
$tcp=[Net.Sockets.TcpClient]::new()
try {
    $connect=$tcp.ConnectAsync($ServerHost,$Port)
    if(!$connect.Wait($TimeoutMs)) { throw 'Timeout' }
    $stream=$tcp.GetStream();$stream.ReadTimeout=$TimeoutMs;$stream.WriteTimeout=$TimeoutMs
    $requestId=[Guid]::NewGuid().ToString()
    $request=@{protocolVersion=2;kind='REQUEST';operation='HELLO';requestId=$requestId;payload=@{}} | ConvertTo-Json -Compress
    $bytes=[Text.Encoding]::UTF8.GetBytes($request)
    $size=[BitConverter]::GetBytes([Net.IPAddress]::HostToNetworkOrder([int]$bytes.Length))
    $stream.Write($size,0,4);$stream.Write($bytes,0,$bytes.Length)
    function Read-FrameBytes([int]$Count) {
        $buffer=New-Object byte[] $Count;$offset=0
        while($offset -lt $Count){$read=$stream.Read($buffer,$offset,$Count-$offset);if($read -eq 0){throw 'Koniec odpowiedzi'};$offset+=$read}
        return ,$buffer
    }
    $prefix=Read-FrameBytes 4
    $length=[Net.IPAddress]::NetworkToHostOrder([BitConverter]::ToInt32($prefix,0))
    if($length -lt 1 -or $length -gt 1048576){throw 'Nieprawidlowa ramka'}
    $response=[Text.Encoding]::UTF8.GetString((Read-FrameBytes $length)) | ConvertFrom-Json
    if($response.protocolVersion -ne 2 -or $response.requestId -ne $requestId -or $response.kind -ne 'RESPONSE' -or $response.ok -ne $true){throw 'Nieprawidlowa odpowiedz BidRoom'}
    if($ExpectedVersion -and $response.payload.serverVersion -ne $ExpectedVersion){throw "Inna wersja serwera: $($response.payload.serverVersion) (oczekiwano $ExpectedVersion)"}
    if($RequireDirectChat -and $response.payload.directChat -ne $true){throw 'Starsza kompilacja serwera bez obslugi czatu prywatnego'}
} catch {
    throw "Serwer BidRoom nie jest gotowy pod adresem ${ServerHost}:${Port} ($($_.Exception.Message)). Najpierw uruchom 1-Start-serwera.cmd i poczekaj na SERWER GOTOWY. Szczegoly awarii: USERPROFILE/BidRoomData/server/console-error.log."
} finally { $tcp.Dispose() }
