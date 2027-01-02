# Windows PowerShell 5.1. Embedded by the Hub. Never put host state in the repack.
[CmdletBinding()]
param(
    [Parameter(Mandatory)][ValidateSet('Status','Start','Stop','Verify')][string]$Action,
    [Parameter(Mandatory)][string]$ServerRoot,
    [Parameter(Mandatory)][string]$ResultPath,
    [string]$OwnerSid='',
    [ValidateRange(1,65535)][int]$LoginPort=2106,
    [ValidateRange(1,65535)][int]$GamePort=7777,
    [ValidateRange(1,65535)][int]$ChatPort=10241,
    [ValidateRange(1,65535)][int]$WebPort=8091
)
$ErrorActionPreference='Stop'
$ProgressPreference='SilentlyContinue'
[Net.ServicePointManager]::SecurityProtocol=[Net.SecurityProtocolType]::Tls12
$utf8=[Text.UTF8Encoding]::new($false,$true)
$root=[IO.Path]::GetFullPath($ServerRoot).TrimEnd('\')
$hash=[Security.Cryptography.SHA256]::Create()
$id=([BitConverter]::ToString($hash.ComputeHash($utf8.GetBytes($root.ToLowerInvariant())))).Replace('-','').Substring(0,16)
$homeDir=Join-Path $env:LOCALAPPDATA 'Aetherfall\ShareServer'
$work=Join-Path $homeDir $id
$record=Join-Path $work 'state.json'
$taskName="Aetherfall-Share-$id"
$addressFile=Join-Path $root 'server-address.properties'
$settingsFile=Join-Path $root 'game-server\config\mygs.properties'
$ports=@($LoginPort,$GamePort,$ChatPort)
$securePort=8443
$changed=$false
$state=$null
$publicIp=''
$lanIp=''
$gateway=''
$manual=$false
$mutex=New-Object Threading.Mutex($false,'Local\Aetherfall-ShareServer')
$locked=$false

function Write-AtomicText($path,$value) {
    $tempPath=$path+'.'+[guid]::NewGuid().ToString('N')+'.tmp'
    [IO.File]::WriteAllText($tempPath,$value,$utf8)
    try {
        if ([IO.File]::Exists($path)) { [IO.File]::Replace($tempPath,$path,[NullString]::Value) }
        else { [IO.File]::Move($tempPath,$path) }
    } finally { if ([IO.File]::Exists($tempPath)) { [IO.File]::Delete($tempPath) } }
}

function Save-ShareState {
    Write-AtomicText $record ($state | ConvertTo-Json -Depth 6 -Compress)
}

function Write-Result([bool]$ok,[string]$message) {
    $active=[IO.File]::Exists($record)
    $result=@{ok=$ok; active=$active; changed=$script:changed; address=''; port=$LoginPort; message=$message}
    if ($active -and $state -and $ok -and $Action -eq 'Verify') { $result.address=$state.address; $result.port=$state.login }
    [IO.File]::WriteAllText($ResultPath,($result | ConvertTo-Json -Compress),$utf8)
}

function Get-GatewayUrl([uri]$url) {
    if ($url.Scheme -ne 'http' -or $url.Host -ne $gateway -or $url.UserInfo) { throw 'Router returned an unexpected UPnP address.' }
    return $url
}

function Invoke-LocalRouter([uri]$url,[string]$operation='', [string]$payload='') {
    $request=[Net.HttpWebRequest]::Create((Get-GatewayUrl $url))
    $request.Proxy=$null
    $request.AllowAutoRedirect=$false
    $request.Timeout=5000
    $request.ReadWriteTimeout=5000
    if ($operation) {
        $request.Method='POST'
        $request.ContentType='text/xml; charset="utf-8"'
        $request.Headers.Add('SOAPAction',('"'+$service+'#'+$operation+'"'))
        $data=$utf8.GetBytes($payload)
        $request.ContentLength=$data.Length
        $stream=$request.GetRequestStream()
        try { $stream.Write($data,0,$data.Length) } finally { $stream.Close() }
    }
    try { $reply=$request.GetResponse() }
    catch [Net.WebException] {
        $reply=$_.Exception.Response
        if (!$reply) { throw }
    }
    try {
        $options=New-Object Xml.XmlReaderSettings
        $options.DtdProcessing='Prohibit'
        $options.XmlResolver=$null
        $options.MaxCharactersInDocument=262144
        $reader=[Xml.XmlReader]::Create($reply.GetResponseStream(),$options)
        $doc=New-Object Xml.XmlDocument
        $doc.XmlResolver=$null
        $doc.Load($reader)
        return $doc
    } finally { $reply.Close() }
}

function Find-ShareGateway {
    $route=Get-NetRoute -AddressFamily IPv4 -DestinationPrefix '0.0.0.0/0' | Where-Object NextHop -ne '0.0.0.0' |
        Sort-Object { $_.RouteMetric + $_.InterfaceMetric } | Select-Object -First 1
    if (!$route) { throw 'No IPv4 gateway. Connect this PC to the router and retry.' }
    $script:gateway=$route.NextHop
    $script:lanIp=(Get-NetIPAddress -InterfaceIndex $route.InterfaceIndex -AddressFamily IPv4 |
        Where-Object { !$_.SkipAsSource -and $_.AddressState -eq 'Preferred' } | Select-Object -First 1).IPAddress
    if (!$lanIp) { throw 'No usable IPv4 address on the route to the router.' }
    $udp=New-Object Net.Sockets.UdpClient([Net.IPEndPoint]::new([ipaddress]$lanIp,0))
    $udp.Client.ReceiveTimeout=600
    $udp.Ttl=2
    $seen=@{}
    try {
        foreach ($target in 'urn:schemas-upnp-org:device:InternetGatewayDevice:1','urn:schemas-upnp-org:device:InternetGatewayDevice:2') {
            $lines=@('M-SEARCH * HTTP/1.1','HOST: 239.255.255.250:1900','MAN: "ssdp:discover"','MX: 1',"ST: $target",'','')
            $bytes=[Text.Encoding]::ASCII.GetBytes(($lines -join [Environment]::NewLine))
            [void]$udp.Send($bytes,$bytes.Length,'239.255.255.250',1900)
        }
        $end=[datetime]::UtcNow.AddSeconds(4)
        while ([datetime]::UtcNow -lt $end) {
            $source=[Net.IPEndPoint]::new([ipaddress]::Any,0)
            try { $packet=$udp.Receive([ref]$source) } catch [Net.Sockets.SocketException] { continue }
            if ($source.Address.ToString() -ne $gateway) { continue }
            $response=[Text.Encoding]::ASCII.GetString($packet)
            if ($response -notmatch '(?im)^location:\s*(\S+)') { continue }
            $url=Get-GatewayUrl $Matches[1]
            if ($seen[$url.AbsoluteUri]) { continue }
            $seen[$url.AbsoluteUri]=$true
            $doc=Invoke-LocalRouter $url
            foreach ($entry in $doc.SelectNodes("//*[local-name()='service']")) {
                if ($entry.serviceType -cmatch '^urn:schemas-upnp-org:service:WAN(IP|PPP)Connection:[12]$') {
                    $script:service=$entry.serviceType
                    $script:control=Get-GatewayUrl ([uri]::new($url,[string]$entry.controlURL))
                    return
                }
            }
        }
        $script:manual=$true
    } finally { $udp.Dispose() }
}

function Invoke-ShareGateway($operation,[Collections.IDictionary]$fields=@{}) {
    $argsXml=foreach ($key in $fields.Keys) {
        '<'+$key+'>'+[Security.SecurityElement]::Escape([string]$fields[$key])+'</'+$key+'>'
    }
    $body='<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:'+$operation+' xmlns:u="'+$service+'">'+($argsXml -join '')+'</u:'+$operation+'></s:Body></s:Envelope>'
    $doc=Invoke-LocalRouter $control $operation $body
    $failure=$doc.SelectSingleNode("//*[local-name()='errorCode']")
    if ($failure) {
        if ($operation -eq 'GetSpecificPortMappingEntry' -and $failure.InnerText -eq '714') { return $null }
        throw "Router rejected $operation for TCP $($fields.NewExternalPort) (UPnP $($failure.InnerText)). Check existing forwards and router permissions."
    }
    $reply=$doc.SelectSingleNode("//*[local-name()='$($operation)Response']")
    if (!$reply) { throw "Invalid UPnP reply for $operation." }
    return $reply
}

function Get-ShareAddress {
    $internet=([ipaddress](Invoke-RestMethod -Uri 'https://api.ipify.org' -TimeoutSec 10).Trim()).ToString()
    $ip=if ($manual) { [ipaddress]$internet } else { [ipaddress](Invoke-ShareGateway GetExternalIPAddress).NewExternalIPAddress }
    if ($ip.AddressFamily -ne 'InterNetwork' -or $ip.ToString() -match '^(0|10|127|169\.254|172\.(1[6-9]|2\d|3[01])|192\.168|100\.(6[4-9]|[7-9]\d|1[01]\d|12[0-7]))\.') {
        throw 'The router has no public IPv4. Ask your ISP for a public IPv4 or check for a second router.'
    }
    if ($ip.ToString() -ne $internet) { throw 'The router address differs from your internet address. Check double NAT, VPN or carrier NAT.' }
    return $ip.ToString()
}

function Get-MappingKey([int]$number) {
    return [ordered]@{NewRemoteHost=''; NewExternalPort=$number; NewProtocol='TCP'}
}

function Get-Mapping([int]$number) {
    return Invoke-ShareGateway GetSpecificPortMappingEntry (Get-MappingKey $number)
}

function Add-ShareMapping([int]$external,[int]$internal) {
    if ($manual) { return }
    $existing=Get-Mapping $external
    if ($existing) {
        if ($existing.NewInternalClient -ne $lanIp -or [int]$existing.NewInternalPort -ne $internal -or $existing.NewEnabled -notin '1','true') {
            throw "Router TCP $external is already in use. The existing mapping was preserved."
        }
        if ($existing.NewPortMappingDescription -ne $taskName) { $state.preexisting=@($state.preexisting)+$external }
        return
    }
    $fields=Get-MappingKey $external
    $fields.NewInternalPort=$internal
    $fields.NewInternalClient=$lanIp
    $fields.NewEnabled=1
    $fields.NewPortMappingDescription=$taskName
    $fields.NewLeaseDuration=0
    if ($external -notin @($state.owned)) {
        $state.owned=@($state.owned)+$external
        Save-ShareState
    }
    [void](Invoke-ShareGateway AddPortMapping $fields)
    $actual=Get-Mapping $external
    if (!$actual -or $actual.NewInternalClient -ne $lanIp -or [int]$actual.NewInternalPort -ne $internal -or $actual.NewPortMappingDescription -ne $taskName) {
        throw "The router did not confirm the Share Server mapping for TCP $external."
    }
}

function New-ShareIdentity {
    $directory=Join-Path $work $state.batch
    if ([IO.Directory]::Exists($directory)) { throw 'Sharing identity already exists.' }
    $acl=New-Object Security.AccessControl.DirectorySecurity
    $acl.SetAccessRuleProtection($true,$false)
    $user=[Security.Principal.WindowsIdentity]::GetCurrent().User
    $acl.AddAccessRule([Security.AccessControl.FileSystemAccessRule]::new($user,'FullControl','ContainerInherit, ObjectInherit','None','Allow'))
    [void][IO.Directory]::CreateDirectory($directory,$acl)
    $rsa=[Security.Cryptography.RSACng]::new(2048)
    $random=[Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $request=[Security.Cryptography.X509Certificates.CertificateRequest]::new("CN=$publicIp",$rsa,[Security.Cryptography.HashAlgorithmName]::SHA256,[Security.Cryptography.RSASignaturePadding]::Pkcs1)
        $san=[Security.Cryptography.X509Certificates.SubjectAlternativeNameBuilder]::new()
        $san.AddIpAddress([ipaddress]$publicIp)
        $request.CertificateExtensions.Add($san.Build()) | Out-Null
        $usage=[Security.Cryptography.OidCollection]::new()
        [void]$usage.Add([Security.Cryptography.Oid]::new('1.3.6.1.5.5.7.3.1'))
        [void]$request.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509EnhancedKeyUsageExtension]::new($usage,$true))
        [void]$request.CertificateExtensions.Add([Security.Cryptography.X509Certificates.X509BasicConstraintsExtension]::new($false,$false,0,$true))
        $now=[DateTimeOffset]::UtcNow
        $cert=$request.CreateSelfSigned($now.AddMinutes(-10),$now.AddYears(1))
        $bytes=[byte[]]::new(32)
        $random.GetBytes($bytes)
        $password=[Convert]::ToBase64String($bytes)
        [IO.File]::WriteAllBytes((Join-Path $directory 'identity.pfx'),$cert.Export([Security.Cryptography.X509Certificates.X509ContentType]::Pfx,$password))
        Write-AtomicText (Join-Path $directory 'identity.txt') $password
        $state.fingerprint=[BitConverter]::ToString($hash.ComputeHash($cert.RawData)).Replace('-','')
        Save-ShareState
    } finally {
        if ($cert) { $cert.Dispose() }
        $random.Dispose()
        $rsa.Dispose()
    }
}

function Test-WindowService {
    Add-Type -TypeDefinition @"
using System;
using System.IO;
using System.Net.Security;
using System.Net.Sockets;
using System.Security.Authentication;
using System.Security.Cryptography;
using System.Text;
public static class ShareServerCheck {
    public static bool Check(string address,string pin) {
        using (var socket=new TcpClient()) {
            socket.SendTimeout=socket.ReceiveTimeout=6000;
            socket.Connect("127.0.0.1",8443);
            using (var tls=new SslStream(socket.GetStream(),false,(sender,cert,chain,errors)=>{
                if (cert==null || (errors & ~SslPolicyErrors.RemoteCertificateChainErrors)!=0) return false;
                using (var sha=SHA256.Create())
                using (var leaf=new System.Security.Cryptography.X509Certificates.X509Certificate2(cert)) {
                    return DateTime.Now>=leaf.NotBefore && DateTime.Now<=leaf.NotAfter
                        && BitConverter.ToString(sha.ComputeHash(cert.GetRawCertData())).Replace("-","")==pin;
                }
            })) {
                tls.AuthenticateAsClient(address,null,SslProtocols.Tls12,false);
                byte[] bytes=Encoding.ASCII.GetBytes("GET /market HTTP/1.1\r\nHost: "+address+":8443\r\nConnection: close\r\n\r\n");
                tls.Write(bytes,0,bytes.Length);
                using (var reader=new StreamReader(tls)) {
                    string first=reader.ReadLine();
                    if(first==null || !first.StartsWith("HTTP/1.1 200 ")) return false;
                    char[] buf=new char[65536];
                    return new string(buf,0,reader.ReadBlock(buf,0,buf.Length)).Contains("Central Market");
                }
            }
        }
    }
}
"@
    return [ShareServerCheck]::Check($publicIp,$state.fingerprint)
}

function Test-SharePorts {
    foreach ($number in ($ports+@($securePort))) {
        try {
            $answer=Invoke-RestMethod -Uri "https://portchecker.io/api/me/$number" -TimeoutSec 10 -Headers @{'Cache-Control'='no-cache'}
        } catch { throw 'The internet port check is unavailable. Use Check to retry.' }
        if ("$answer".Trim() -ne 'True' -and $state.manual) {
            throw "UPnP unavailable. Forward TCP $($ports -join ', '), 8443 to $($state.lan) on your router, then use Check. Do not forward the database or HTTP port."
        }
        if ("$answer".Trim() -ne 'True') { throw "TCP $number is not reachable from outside. Check server startup, firewall and router forwarding." }
    }
}

function Set-ShareProperty($path,$key,$value) {
    $data=''
    if (Test-Path -LiteralPath $path) { $data=$utf8.GetString([IO.File]::ReadAllBytes($path)) }
    $pattern='(?m)^[ \t]*'+[regex]::Escape($key)+'(?:[ \t]*[=:][ \t]*|[ \t]+)[^\r\n]*'
    $found=[regex]::Matches($data,$pattern)
    if ($found.Count -gt 1) { throw "Multiple entries for $key in $path. Keep a single setting before sharing." }
    $line=$key+' = '+$value
    if ($found.Count) { $next=[regex]::Replace($data,$pattern,$line) }
    else {
        $next=$data
        if ($next -and !$next.EndsWith([string][char]10)) { $next += [Environment]::NewLine }
        $next += $line+[Environment]::NewLine
    }
    if ($next -eq $data) { return }
    $name=[IO.Path]::GetFileName($path)
    $state.before[$name]=@{ key=$key; original=if($found.Count){$found[0].Value}else{$null}; line=$line; exists=[IO.File]::Exists($path) }
    if ([IO.File]::Exists($path)) { [IO.File]::Copy($path,(Join-Path $work ($name+'.'+$state.batch+'.bak'))) }
    Save-ShareState
    Write-AtomicText $path $next
    $script:changed=$true
}

function Restore-ShareProperty($path) {
    $name=[IO.Path]::GetFileName($path)
    $entry=$state.before.$name
    if (!$entry -or !(Test-Path -LiteralPath $path)) { return }
    $data=$utf8.GetString([IO.File]::ReadAllBytes($path))
    $pattern='(?m)^'+[regex]::Escape($entry.line)+'(?=\r?$)'
    if (![regex]::IsMatch($data,$pattern)) { return }
    if ($null -eq $entry.original) { $next=[regex]::Replace($data,$pattern+'(?:\r?\n)?','') }
    else { $next=[regex]::Replace($data,$pattern,([string]$entry.original).Replace('$','$$')) }
    if (!$entry.exists -and $next -eq '') { [IO.File]::Delete($path) }
    else { Write-AtomicText $path $next }
    $script:changed=$true
}

function Remove-ShareSetup {
    $failures=@()
    # Local cleanup must still run if the router is offline or was replaced.
    foreach ($suffix in 'Game','Web') {
        try {
            $rule=Get-NetFirewallRule -Name "$taskName-$suffix" -ErrorAction SilentlyContinue
            if ($rule -and $rule.Group -eq $taskName) { $rule | Remove-NetFirewallRule }
        } catch { $failures+="Firewall: $($_.Exception.Message)" }
    }
    foreach ($path in $addressFile,$settingsFile) {
        try { Restore-ShareProperty $path }
        catch { $failures+="Config: $($_.Exception.Message)" }
    }
    if (@($state.owned).Count) {
        try {
            if (!$control) { Find-ShareGateway }
            if (!$control -or $gateway -ne $state.gateway) { throw 'Reconnect to the original router to remove its forwards.' }
            foreach ($port in $state.owned) {
                $entry=Get-Mapping ([int]$port)
                if (!$entry -or $entry.NewPortMappingDescription -ne $taskName -or $entry.NewInternalClient -ne $state.lan) { continue }
                $internal=$port
                if ([int]$entry.NewInternalPort -ne $internal) { continue }
                [void](Invoke-ShareGateway DeletePortMapping (Get-MappingKey $port))
                if (Get-Mapping $port) { throw "Router retained TCP $port. Check port forwarding." }
            }
        } catch { $failures+="Router: $($_.Exception.Message)" }
    }
    if ($failures.Count) { throw (($failures -join ' ')+' Retry Stop Sharing.') }
    if ($state.batch -cmatch '^[a-f0-9]{32}$') {
        $directory=Join-Path $work $state.batch
        if ([IO.Directory]::Exists($directory) -and !((Get-Item -LiteralPath $directory).Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            foreach ($name in 'identity.pfx','identity.txt') { [IO.File]::Delete((Join-Path $directory $name)) }
        }
    }
    [IO.File]::Delete($record)
}

function Start-ShareSetup {
    if ($state) { throw 'Sharing is already configured. Check the connection or use Stop Sharing before you start again.' }
    if (@(($ports+@($securePort,$WebPort)) | Sort-Object -Unique).Count -ne 5) {
        throw 'Give the three game ports and the internal web port distinct numbers. Sharing reserves 8443.'
    }
    foreach ($component in 'login-server','game-server','chat-server') {
        if (![IO.File]::Exists((Join-Path $root "$component\start.bat"))) { throw 'Select an installed Aetherfall server first.' }
    }
    if ($ports | Where-Object { $_ -in 3306,33306,9014,9021 }) { throw 'The game ports overlap internal server ports. Check your port settings first.' }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $jar=[IO.Compression.ZipFile]::OpenRead((Join-Path $root 'game-server\libs\game-server-4.8-SNAPSHOT.jar'))
    try {
        if (!$jar.GetEntry('com/aionemu/gameserver/services/SharedWindows.class')) { throw 'Update the full server to 0.98.32 or newer before sharing.' }
    } finally { $jar.Dispose() }
    $java=Join-Path $root 'runtime\java\bin\java.exe'
    if (![IO.File]::Exists($java)) {
        $profileFile=Join-Path (Split-Path -Parent $root) 'OriginalHub.json'
        $original=[IO.File]::ReadAllText($profileFile) | ConvertFrom-Json
        $java=Join-Path $original.JavaHome 'bin\java.exe'
        if (![IO.Path]::IsPathRooted($java)) { $java=Join-Path (Split-Path -Parent $root) $java }
    }
    $java=(Resolve-Path -LiteralPath $java).Path
    $modsFile=Join-Path $root 'game-server\config\aetherfall-mods.properties'
    if ((Test-Path -LiteralPath $modsFile) -and [IO.File]::ReadAllText($modsFile) -match '(?m)^\s*gameserver\.web\.public_url\s*[:=]') {
        throw 'A custom public URL in aetherfall-mods.properties takes precedence. Remove the override before using Share Server.'
    }
    Find-ShareGateway
    $script:publicIp=Get-ShareAddress
    if (Get-NetTCPConnection -LocalPort $securePort -State Listen -ErrorAction SilentlyContinue) { throw "Local port $securePort is already in use." }
    if (Get-NetFirewallRule -Name "$taskName-*" -ErrorAction SilentlyContinue) { throw 'A previous sharing task or firewall rule already exists. Check the previous installation.' }
    foreach ($listener in Get-NetTCPConnection -State Listen -LocalPort ($ports+@($WebPort)) -ErrorAction SilentlyContinue) {
        if ((Get-Process -Id $listener.OwningProcess).Path -ne $java) { throw "TCP $($listener.LocalPort) belongs to another process." }
    }
    if (!$manual -and (Get-Mapping $WebPort)) { throw "Remove the plain HTTP forward on TCP $WebPort before using Share Server." }
    [IO.Directory]::CreateDirectory($work) | Out-Null
    $script:state=@{ address=$publicIp; login=$LoginPort; manual=$manual; ports=$ports; web=$WebPort; lan=$lanIp; gateway=$gateway
        batch=[guid]::NewGuid().ToString('N'); before=@{}; owned=@(); preexisting=@(); fingerprint=''; ready=$false }
    Save-ShareState
    try {
        $ruleArgs=@{Group=$taskName;Direction='Inbound';Action='Allow';Protocol='TCP';LocalAddress=$lanIp;Profile='Any'}
        New-NetFirewallRule @ruleArgs -Name "$taskName-Web" -DisplayName 'Aetherfall - shared HTTPS' -Program $java -LocalPort $securePort | Out-Null
        New-ShareIdentity
        Add-ShareMapping $securePort $securePort
        Set-ShareProperty $settingsFile 'gameserver.web.share' "$id/$($state.batch)"
        Set-ShareProperty $addressFile 'server.address' $publicIp
        New-NetFirewallRule @ruleArgs -Name "$taskName-Game" -DisplayName 'Aetherfall - shared game' -Program $java -LocalPort $ports | Out-Null
        foreach ($number in $ports) { Add-ShareMapping $number $number }
        $state.ready=$true
        Save-ShareState
    } catch {
        $reason=$_.Exception.Message
        try { Remove-ShareSetup }
        catch { throw "$reason Cleanup: $($_.Exception.Message)" }
        throw $reason
    }
}

# Main entry point
try {
    try { $locked=$mutex.WaitOne(0) } catch [Threading.AbandonedMutexException] { $locked=$true }
    if ($OwnerSid -and $OwnerSid -ne [Security.Principal.WindowsIdentity]::GetCurrent().User.Value) { throw 'Use the same Windows administrator account for the Hub and the elevation prompt.' }
    if (!$locked) { throw 'A sharing operation is already running. Try again when it finishes.' }
    if ([IO.File]::Exists($record)) { $state=[IO.File]::ReadAllText($record) | ConvertFrom-Json }
    if ($Action -in 'Start','Stop') {
        $principal=[Security.Principal.WindowsPrincipal]::new([Security.Principal.WindowsIdentity]::GetCurrent())
        if (!$principal.IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Approve the Windows prompt to change sharing.' }
    }
    switch ($Action) {
        'Status' {
            if (!$state) { Write-Result $true 'Share this server with friends over the internet.' }
            elseif (!$state.ready) { Write-Result $false 'Sharing was interrupted. Select Stop Sharing to clean up.' }
            else { Write-Result $true 'Sharing configured. Use Check to verify game and window connections.' }
        }
        'Start' {
            Start-ShareSetup
            Write-Result $true 'Sharing configured. Check the server after startup.'
        }
        'Stop' {
            if ($state) { Remove-ShareSetup }
            if ($state.manual) { Write-Result $true 'Sharing stopped. Remove any manual router forwards separately.' }
            elseif ($state -and @($state.preexisting).Count) { Write-Result $true "Hub sharing stopped. Earlier router forwards for TCP $($state.preexisting -join ', ') still exist." }
            else { Write-Result $true 'Sharing stopped. Previous server settings restored.' }
        }
        'Verify' {
            if (!$state.ready) { throw 'Select Share Server to start sharing.' }
            $publicIp=$state.address
            if (($state.ports -join ',') -ne ($ports -join ',') -or $state.web -ne $WebPort) {
                throw 'Server ports have changed. Stop sharing and start it again.'
            }
            if ((Invoke-RestMethod -Uri 'https://api.ipify.org' -TimeoutSec 8).Trim() -ne $publicIp) {
                throw 'Your public address changed. Stop sharing, start again, and send friends the new address.'
            }
            Test-SharePorts
            if (!(Test-WindowService)) { throw 'Central Market HTTPS is unreachable. Check GameServer and the TCP 8443 forward.' }
            Write-Result $true 'All four public ports are reachable. Central Market answered over verified HTTPS.'
        }
    }
} catch {
    Write-Result $false $_.Exception.Message
} finally {
    if ($locked) { $mutex.ReleaseMutex() }
    $mutex.Dispose()
}

