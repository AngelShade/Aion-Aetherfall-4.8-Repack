. (Join-Path $PSScriptRoot 'Database-Common.ps1')
if (-not (Test-Path -LiteralPath (Join-Path $DatabaseRoot 'ready.json'))) { throw 'Run 1 - Start Database.cmd first and wait for Database ready.' }
Assert-OwnDatabase
& (Join-Path $PSScriptRoot 'Initialize-PlayerbotPopulation.ps1')
& (Join-Path $PSScriptRoot 'Initialize-BrokerSellers.ps1')

function Read-PropertiesFile([string]$Path, [hashtable]$Target) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return }
    foreach ($raw in [IO.File]::ReadAllLines($Path, [Text.Encoding]::UTF8)) {
        $line = $raw.Trim()
        if ($line.Length -eq 0 -or $line.StartsWith('#') -or $line.StartsWith('!')) { continue }
        $sep = $line.IndexOf('=')
        if ($sep -lt 0) { $sep = $line.IndexOf(':') }
        if ($sep -le 0) { continue }
        $key = $line.Substring(0, $sep).Trim()
        $val = $line.Substring($sep + 1).Trim()
        if ($key.Length -gt 0) { $Target[$key] = $val }
    }
}

function Resolve-ConfiguredPort([hashtable]$Props, [string]$Key, [int]$DefaultPort, [string]$Label) {
    if (-not $Props.ContainsKey($Key) -or [string]::IsNullOrWhiteSpace([string]$Props[$Key])) { return $DefaultPort }
    $raw = ([string]$Props[$Key]).Trim()
    if ($raw -match '^\$\{(.+)\}$') {
        $refKey = $Matches[1].Trim()
        if ($Props.ContainsKey($refKey) -and -not [string]::IsNullOrWhiteSpace([string]$Props[$refKey])) {
            $raw = ([string]$Props[$refKey]).Trim()
        } else {
            return $DefaultPort
        }
    }
    $portText = $raw
    $colon = $raw.LastIndexOf(':')
    if ($colon -ge 0) { $portText = $raw.Substring($colon + 1).Trim() }
    $parsed = 0
    if (-not [int]::TryParse($portText, [ref]$parsed) -or $parsed -lt 1 -or $parsed -gt 65535) {
        throw "Invalid port '$raw' for $Label ($Key). Expected a number between 1 and 65535."
    }
    return $parsed
}

$serverRoot = Join-Path $RepackRoot 'Server'
$lsProps = @{}
Read-PropertiesFile (Join-Path $serverRoot 'login-server/config/network/network.properties') $lsProps
Read-PropertiesFile (Join-Path $serverRoot 'login-server/config/myls.properties') $lsProps

$gsProps = @{}
Read-PropertiesFile (Join-Path $serverRoot 'game-server/config/network/network.properties') $gsProps
Read-PropertiesFile (Join-Path $serverRoot 'game-server/config/main/gameserver.properties') $gsProps
Read-PropertiesFile (Join-Path $serverRoot 'game-server/config/mygs.properties') $gsProps
Read-PropertiesFile (Join-Path $serverRoot 'game-server/config/aetherfall-mods.properties') $gsProps

$csProps = @{}
Read-PropertiesFile (Join-Path $serverRoot 'chat-server/config/network/network.properties') $csProps
Read-PropertiesFile (Join-Path $serverRoot 'chat-server/config/mycs.properties') $csProps

$loginClientPort = Resolve-ConfiguredPort $lsProps 'loginserver.network.client.socket_address' 2106 'LoginServer client'
$loginGamePort   = Resolve-ConfiguredPort $lsProps 'loginserver.network.gameserver.socket_address' 9014 'LoginServer <-> GameServer bridge'
$gameLoginPort   = Resolve-ConfiguredPort $gsProps 'gameserver.network.login.address' 9014 'GameServer -> LoginServer bridge'
$chatClientPort  = Resolve-ConfiguredPort $csProps 'chatserver.network.client.socket_address' 10241 'ChatServer client'
$chatGamePort    = Resolve-ConfiguredPort $csProps 'chatserver.network.gameserver.socket_address' 9021 'ChatServer <-> GameServer bridge'
$gameChatPort    = Resolve-ConfiguredPort $gsProps 'gameserver.network.chat.address' 9021 'GameServer -> ChatServer bridge'
$gameClientPort  = Resolve-ConfiguredPort $gsProps 'gameserver.network.client.socket_address' 7777 'GameServer client'
$webHttpPort     = Resolve-ConfiguredPort $gsProps 'gameserver.marketplace.port' 8091 'GameServer Web/Market HTTP'

if ($loginGamePort -ne $gameLoginPort) {
    throw "Port mismatch: LoginServer bridge is $loginGamePort (myls.properties: loginserver.network.gameserver.socket_address) but GameServer connects to $gameLoginPort (mygs.properties: gameserver.network.login.address). Set both to the same port in Aetherfall Hub -> Config -> Server Ports."
}
if ($chatGamePort -ne $gameChatPort) {
    throw "Port mismatch: ChatServer bridge is $chatGamePort (mycs.properties: chatserver.network.gameserver.socket_address) but GameServer connects to $gameChatPort (mygs.properties: gameserver.network.chat.address). Set both to the same port in Aetherfall Hub -> Config -> Server Ports."
}

$portChecks = @(
    @{ Port = $loginClientPort; Name = 'LoginServer client';               Hint = 'myls.properties' },
    @{ Port = $loginGamePort;   Name = 'LoginServer <-> GameServer bridge'; Hint = 'myls.properties & mygs.properties' },
    @{ Port = $chatClientPort;  Name = 'ChatServer client';                Hint = 'mycs.properties' },
    @{ Port = $chatGamePort;    Name = 'ChatServer <-> GameServer bridge'; Hint = 'mycs.properties & mygs.properties' },
    @{ Port = $gameClientPort;  Name = 'GameServer client';                Hint = 'mygs.properties' },
    @{ Port = $webHttpPort;     Name = 'GameServer Web/Market HTTP';       Hint = 'mygs.properties' }
)

$seen = @{}
foreach ($entry in $portChecks) {
    if ($seen.ContainsKey($entry.Port)) {
        throw "Duplicate server port $($entry.Port) configured for both '$($seen[$entry.Port])' and '$($entry.Name)'. Assign distinct ports in Aetherfall Hub -> Config -> Server Ports."
    }
    $seen[$entry.Port] = $entry.Name
}

$listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners()
foreach ($entry in $portChecks) {
    if (@($listeners | Where-Object Port -eq $entry.Port).Count -gt 0) {
        throw "Port $($entry.Port) ($($entry.Name)) is already in use by another program. Close that program normally, or change the port in Aetherfall Hub -> Config -> Server Ports ($($entry.Hint))."
    }
}

foreach ($component in @('login-server','chat-server','game-server')) {
    $folder = Join-Path $serverRoot $component
    $launcher = Join-Path $folder 'start.bat'
    Start-Process -FilePath $env:ComSpec -ArgumentList @('/c',('""'+$launcher+'""')) -WorkingDirectory $folder -WindowStyle Normal
    Start-Sleep -Milliseconds 800
}
'Three server windows opened. Wait for GameServer startup to complete before starting the client.'
