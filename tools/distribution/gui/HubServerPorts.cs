using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net.NetworkInformation;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace AetherfallSetup {
 public sealed class ServerPortSet {
  public const int DefaultLoginClient = 2106;
  public const int DefaultLoginGame = 9014;
  public const int DefaultGameClient = 7777;
  public const int DefaultChatClient = 10241;
  public const int DefaultChatGame = 9021;
  public const int DefaultWebHttp = 8091;

  public int LoginClient = DefaultLoginClient;
  public int LoginGame = DefaultLoginGame;
  public int GameClient = DefaultGameClient;
  public int ChatClient = DefaultChatClient;
  public int ChatGame = DefaultChatGame;
  public int WebHttp = DefaultWebHttp;
  public int DatabasePort = 33306;

  // Bridge ports reported on the GameServer side when they differ from LoginServer/ChatServer.
  public int GameLoginBridge = DefaultLoginGame;
  public int GameChatBridge = DefaultChatGame;

  public bool LoginGameMismatch { get { return LoginGame != GameLoginBridge; } }
  public bool ChatGameMismatch { get { return ChatGame != GameChatBridge; } }

  public ServerPortSet Clone() {
   return new ServerPortSet {
    LoginClient = LoginClient,
    LoginGame = LoginGame,
    GameClient = GameClient,
    ChatClient = ChatClient,
    ChatGame = ChatGame,
    WebHttp = WebHttp,
    DatabasePort = DatabasePort,
    GameLoginBridge = GameLoginBridge,
    GameChatBridge = GameChatBridge
   };
  }

  public bool SamePorts(ServerPortSet other) {
   if (other == null) return false;
   return LoginClient == other.LoginClient
    && LoginGame == other.LoginGame
    && GameClient == other.GameClient
    && ChatClient == other.ChatClient
    && ChatGame == other.ChatGame
    && WebHttp == other.WebHttp;
  }
 }

 public static class ServerPortConfig {
  public static readonly string[] GameServerPortKeys = {
   "gameserver.network.client.socket_address",
   "gameserver.network.client.connect_address",
   "gameserver.network.login.address",
   "gameserver.network.chat.address",
   "gameserver.marketplace.port"
  };

  static void LoadProperties(string path, Dictionary<string, string> target) {
   if (!File.Exists(path)) return;
   foreach (string raw in File.ReadAllLines(path, Encoding.UTF8)) {
    string line = raw.Trim();
    if (line.Length == 0 || line.StartsWith("#") || line.StartsWith("!")) continue;
    int sep = line.IndexOf('=');
    if (sep < 0) sep = line.IndexOf(':');
    if (sep <= 0) continue;
    string key = line.Substring(0, sep).Trim();
    string val = line.Substring(sep + 1).Trim();
    if (key.Length > 0) target[key] = val;
   }
  }

  static int ParsePortFromProps(Dictionary<string, string> props, string key, int fallback) {
   string raw;
   if (!props.TryGetValue(key, out raw) || String.IsNullOrWhiteSpace(raw)) return fallback;
   raw = raw.Trim();
   var refMatch = Regex.Match(raw, @"^\$\{(.+)\}$");
   if (refMatch.Success) {
    string refKey = refMatch.Groups[1].Value.Trim();
    if (props.TryGetValue(refKey, out raw) && !String.IsNullOrWhiteSpace(raw)) raw = raw.Trim();
    else return fallback;
   }
   string portText = raw;
   int colon = raw.LastIndexOf(':');
   if (colon >= 0) portText = raw.Substring(colon + 1).Trim();
   int parsed;
   if (Int32.TryParse(portText, NumberStyles.Integer, CultureInfo.InvariantCulture, out parsed) && parsed >= 1 && parsed <= 65535)
    return parsed;
   return fallback;
  }

  static int ReadRepackDatabasePort(string serverRoot, int fallback) {
   try {
    string credPath = Path.Combine(serverRoot, "database", "credentials.json");
    if (!File.Exists(credPath)) return fallback;
    var parsed = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(File.ReadAllText(credPath, Encoding.UTF8));
    object portObj;
    if (parsed != null && parsed.TryGetValue("port", out portObj) && portObj != null) {
     int p;
     if (Int32.TryParse(Convert.ToString(portObj, CultureInfo.InvariantCulture), NumberStyles.Integer, CultureInfo.InvariantCulture, out p) && p >= 1 && p <= 65535)
      return p;
    }
   } catch {}
   return fallback;
  }

  public static ServerPortSet ReadEffective(string serverRoot, int fallbackDbPort, int fallbackLogin, int fallbackGame, int fallbackChat) {
   var result = new ServerPortSet {
    LoginClient = fallbackLogin > 0 ? fallbackLogin : ServerPortSet.DefaultLoginClient,
    LoginGame = ServerPortSet.DefaultLoginGame,
    GameClient = fallbackGame > 0 ? fallbackGame : ServerPortSet.DefaultGameClient,
    ChatClient = fallbackChat > 0 ? fallbackChat : ServerPortSet.DefaultChatClient,
    ChatGame = ServerPortSet.DefaultChatGame,
    WebHttp = ServerPortSet.DefaultWebHttp,
    DatabasePort = fallbackDbPort > 0 ? fallbackDbPort : 33306
   };
   if (String.IsNullOrWhiteSpace(serverRoot) || !Directory.Exists(serverRoot)) return result;

   result.DatabasePort = ReadRepackDatabasePort(serverRoot, result.DatabasePort);

   var lsProps = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
   LoadProperties(Path.Combine(serverRoot, "login-server", "config", "network", "network.properties"), lsProps);
   LoadProperties(Path.Combine(serverRoot, "login-server", "config", "myls.properties"), lsProps);

   var gsProps = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
   LoadProperties(Path.Combine(serverRoot, "game-server", "config", "network", "network.properties"), gsProps);
   LoadProperties(Path.Combine(serverRoot, "game-server", "config", "main", "gameserver.properties"), gsProps);
   LoadProperties(Path.Combine(serverRoot, "game-server", "config", "mygs.properties"), gsProps);
   LoadProperties(Path.Combine(serverRoot, "game-server", "config", "aetherfall-mods.properties"), gsProps);

   var csProps = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
   LoadProperties(Path.Combine(serverRoot, "chat-server", "config", "network", "network.properties"), csProps);
   LoadProperties(Path.Combine(serverRoot, "chat-server", "config", "mycs.properties"), csProps);

   result.LoginClient = ParsePortFromProps(lsProps, "loginserver.network.client.socket_address", result.LoginClient);
   result.LoginGame = ParsePortFromProps(lsProps, "loginserver.network.gameserver.socket_address", ServerPortSet.DefaultLoginGame);
   result.GameLoginBridge = ParsePortFromProps(gsProps, "gameserver.network.login.address", ServerPortSet.DefaultLoginGame);
   result.GameClient = ParsePortFromProps(gsProps, "gameserver.network.client.socket_address", result.GameClient);
   result.ChatClient = ParsePortFromProps(csProps, "chatserver.network.client.socket_address", result.ChatClient);
   result.ChatGame = ParsePortFromProps(csProps, "chatserver.network.gameserver.socket_address", ServerPortSet.DefaultChatGame);
   result.GameChatBridge = ParsePortFromProps(gsProps, "gameserver.network.chat.address", ServerPortSet.DefaultChatGame);
   result.WebHttp = ParsePortFromProps(gsProps, "gameserver.marketplace.port", ServerPortSet.DefaultWebHttp);
   return result;
  }

  public static string Validate(ServerPortSet ports) {
   var items = new[] {
    Tuple.Create("Login Server (Client)", ports.LoginClient),
    Tuple.Create("Login <-> Game Bridge", ports.LoginGame),
    Tuple.Create("Game Server (Client)", ports.GameClient),
    Tuple.Create("Chat Server (Client)", ports.ChatClient),
    Tuple.Create("Chat <-> Game Bridge", ports.ChatGame),
    Tuple.Create("Web UI / Market HTTP", ports.WebHttp)
   };
   var seen = new Dictionary<int, string>();
   foreach (var item in items) {
    if (item.Item2 < 1 || item.Item2 > 65535)
     return item.Item1 + " port must be a whole number between 1 and 65535.";
    string existing;
    if (seen.TryGetValue(item.Item2, out existing))
     return item.Item1 + " and " + existing + " cannot use the same port (" + item.Item2 + ").";
    if (ports.DatabasePort > 0 && item.Item2 == ports.DatabasePort)
     return item.Item1 + " cannot use the database port (" + ports.DatabasePort + ").";
    seen[item.Item2] = item.Item1;
   }
   return null;
  }

  public static bool ReadLauncherConnection(string clientRoot, out string host, out int port) {
   host = "127.0.0.1";
   port = ServerPortSet.DefaultLoginClient;
   if (String.IsNullOrWhiteSpace(clientRoot)) return false;
   string path = Path.Combine(clientRoot, "Mods", "Launcher", "connection.json");
   if (!File.Exists(path)) return false;
   try {
    var values = new JavaScriptSerializer().Deserialize<Dictionary<string, object>>(File.ReadAllText(path, Encoding.UTF8));
    object argsObj;
    if (values == null || !values.TryGetValue("Arguments", out argsObj) || argsObj == null) return false;
    string args = Convert.ToString(argsObj, CultureInfo.InvariantCulture) ?? "";
    var ipMatch = Regex.Match(args, @"(?i)(?:^|\s)-ip:([^\s]+)");
    if (ipMatch.Success) host = ipMatch.Groups[1].Value;
    var portMatch = Regex.Match(args, @"(?i)(?:^|\s)-port:(\d+)");
    int parsed;
    if (portMatch.Success && Int32.TryParse(portMatch.Groups[1].Value, NumberStyles.Integer, CultureInfo.InvariantCulture, out parsed) && parsed >= 1 && parsed <= 65535)
     port = parsed;
    return true;
   } catch {
    return false;
   }
  }

  public static bool SyncLauncherPort(string clientRoot, int loginPort, out string note, string address = null) {
   note = "";
   if (String.IsNullOrWhiteSpace(clientRoot)) return false;
   string path = Path.Combine(clientRoot, "Mods", "Launcher", "connection.json");
   if (!File.Exists(path)) { note = "Launcher connection.json not found."; return false; }
   var serializer = new JavaScriptSerializer();
   var values = serializer.Deserialize<Dictionary<string, object>>(File.ReadAllText(path, Encoding.UTF8));
   if (values == null || !values.ContainsKey("Arguments")) {
    note = "Launcher connection.json is missing Arguments.";
    return false;
   }
   string args = Convert.ToString(values["Arguments"], CultureInfo.InvariantCulture) ?? "";
   string host = "127.0.0.1";
   var ipMatch = Regex.Match(args, @"(?i)(?:^|\s)-ip:([^\s]+)");
   if (ipMatch.Success) host = ipMatch.Groups[1].Value;
   if (address != null) host = address;
   string cleaned = Regex.Replace(args, @"(?i)(?:^|\s)-ip:[^\s]+|(?:^|\s)-port:[^\s]+", "").Trim();
   values["Arguments"] = cleaned + " -ip:" + host + " -port:" + loginPort.ToString(CultureInfo.InvariantCulture);
   WriteAtomic(path, serializer.Serialize(values));
   note = host + ":" + loginPort.ToString(CultureInfo.InvariantCulture);
   return true;
  }

  static void WriteAtomic(string path, string content) {
   string dir = Path.GetDirectoryName(path);
   if (!String.IsNullOrEmpty(dir) && !Directory.Exists(dir)) Directory.CreateDirectory(dir);
   string tmp = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
   try {
    File.WriteAllText(tmp, content, new UTF8Encoding(false));
    if (File.Exists(path)) File.Replace(tmp, path, null);
    else File.Move(tmp, path);
   } finally {
    if (File.Exists(tmp)) File.Delete(tmp);
   }
  }

  static string ExtractHost(string raw, string fallbackHost) {
   if (String.IsNullOrWhiteSpace(raw)) return fallbackHost;
   raw = raw.Trim();
   if (raw.StartsWith("${", StringComparison.Ordinal)) return fallbackHost;
   int colon = raw.LastIndexOf(':');
   if (colon <= 0) return fallbackHost;
   string host = raw.Substring(0, colon).Trim();
   return host.Length > 0 ? host : fallbackHost;
  }

  sealed class PropertyPortEdit {
   public readonly string Key;
   public readonly int Port;
   public readonly bool IsHostPort;
   public readonly bool OnlyIfLiteralExisting;
   public readonly string DefaultHost;
   public PropertyPortEdit(string key, int port, bool isHostPort, bool onlyIfLiteralExisting, string defaultHost) {
    Key = key; Port = port; IsHostPort = isHostPort; OnlyIfLiteralExisting = onlyIfLiteralExisting; DefaultHost = defaultHost;
   }
  }

  static void UpdatePropertiesFile(string path, string fileHeaderComment, IList<PropertyPortEdit> edits) {
   string newline = "\r\n";
   var lines = new List<string>();
   if (File.Exists(path)) {
    string rawText = File.ReadAllText(path, Encoding.UTF8);
    if (!rawText.Contains("\r\n") && rawText.Contains("\n")) newline = "\n";
    using (var reader = new StringReader(rawText)) {
     string line;
     while ((line = reader.ReadLine()) != null) lines.Add(line);
    }
   } else {
    lines.Add(fileHeaderComment);
   }

   var updatedKeys = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
   for (int i = 0; i < lines.Count; i++) {
    string trimmed = lines[i].Trim();
    if (trimmed.Length == 0 || trimmed.StartsWith("#") || trimmed.StartsWith("!")) continue;
    int sep = trimmed.IndexOf('=');
    if (sep < 0) sep = trimmed.IndexOf(':');
    if (sep <= 0) continue;
    string key = trimmed.Substring(0, sep).Trim();
    string existingVal = trimmed.Substring(sep + 1).Trim();
    PropertyPortEdit match = null;
    for (int e = 0; e < edits.Count; e++) {
     if (String.Equals(edits[e].Key, key, StringComparison.OrdinalIgnoreCase)) { match = edits[e]; break; }
    }
    if (match == null) continue;
    if (match.OnlyIfLiteralExisting && existingVal.StartsWith("${", StringComparison.Ordinal)) {
     updatedKeys.Add(match.Key);
     continue;
    }
    string nextVal = match.IsHostPort
     ? ExtractHost(existingVal, match.DefaultHost) + ":" + match.Port.ToString(CultureInfo.InvariantCulture)
     : match.Port.ToString(CultureInfo.InvariantCulture);
    lines[i] = match.Key + " = " + nextVal;
    updatedKeys.Add(match.Key);
   }

   var missing = edits.Where(e => !e.OnlyIfLiteralExisting && !updatedKeys.Contains(e.Key)).ToList();
   if (missing.Count > 0) {
    if (lines.Count > 0 && !String.IsNullOrWhiteSpace(lines[lines.Count - 1])) lines.Add("");
    bool hasHeader = lines.Any(l => l.IndexOf("Custom server ports", StringComparison.OrdinalIgnoreCase) >= 0);
    if (!hasHeader) lines.Add("# Custom server ports (managed by Aetherfall Hub)");
    foreach (var edit in missing) {
     string nextVal = edit.IsHostPort
      ? edit.DefaultHost + ":" + edit.Port.ToString(CultureInfo.InvariantCulture)
      : edit.Port.ToString(CultureInfo.InvariantCulture);
     lines.Add(edit.Key + " = " + nextVal);
    }
   }

   WriteAtomic(path, String.Join(newline, lines.ToArray()) + newline);
  }

  static void StripShadowingPortKeysFromModsFile(string modsFile) {
   if (!File.Exists(modsFile)) return;
   string rawText = File.ReadAllText(modsFile, Encoding.UTF8);
   string newline = (!rawText.Contains("\r\n") && rawText.Contains("\n")) ? "\n" : "\r\n";
   var lines = new List<string>();
   bool changed = false;
   using (var reader = new StringReader(rawText)) {
    string line;
    while ((line = reader.ReadLine()) != null) {
     string trimmed = line.Trim();
     bool drop = false;
     if (trimmed.Length > 0 && !trimmed.StartsWith("#") && !trimmed.StartsWith("!")) {
      int sep = trimmed.IndexOf('=');
      if (sep < 0) sep = trimmed.IndexOf(':');
      if (sep > 0) {
       string key = trimmed.Substring(0, sep).Trim();
       if (GameServerPortKeys.Any(k => String.Equals(k, key, StringComparison.OrdinalIgnoreCase))) {
        drop = true;
        changed = true;
       }
      }
     }
     if (!drop) lines.Add(line);
    }
   }
   if (changed) WriteAtomic(modsFile, String.Join(newline, lines.ToArray()) + newline);
  }

  public static void Save(string serverRoot, string clientRoot, ServerPortSet desired, bool syncClientLauncher, out bool launcherSynced, out string launcherNote) {
   launcherSynced = false;
   launcherNote = "";
   string error = Validate(desired);
   if (error != null) throw new InvalidOperationException(error);
   if (String.IsNullOrWhiteSpace(serverRoot) || !Directory.Exists(serverRoot))
    throw new DirectoryNotFoundException("Server folder was not found: " + serverRoot);

   // Read default hosts from network.properties so new override lines preserve existing bind host.
   var lsBase = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
   LoadProperties(Path.Combine(serverRoot, "login-server", "config", "network", "network.properties"), lsBase);
   var gsBase = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
   LoadProperties(Path.Combine(serverRoot, "game-server", "config", "network", "network.properties"), gsBase);
   var csBase = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
   LoadProperties(Path.Combine(serverRoot, "chat-server", "config", "network", "network.properties"), csBase);

   string lsClientHost = ExtractHost(lsBase.ContainsKey("loginserver.network.client.socket_address") ? lsBase["loginserver.network.client.socket_address"] : "", "127.0.0.1");
   string lsGameHost = ExtractHost(lsBase.ContainsKey("loginserver.network.gameserver.socket_address") ? lsBase["loginserver.network.gameserver.socket_address"] : "", "127.0.0.1");
   string gsClientHost = ExtractHost(gsBase.ContainsKey("gameserver.network.client.socket_address") ? gsBase["gameserver.network.client.socket_address"] : "", "127.0.0.1");
   string gsLoginHost = ExtractHost(gsBase.ContainsKey("gameserver.network.login.address") ? gsBase["gameserver.network.login.address"] : "", "127.0.0.1");
   string gsChatHost = ExtractHost(gsBase.ContainsKey("gameserver.network.chat.address") ? gsBase["gameserver.network.chat.address"] : "", "127.0.0.1");
   string csClientHost = ExtractHost(csBase.ContainsKey("chatserver.network.client.socket_address") ? csBase["chatserver.network.client.socket_address"] : "", "127.0.0.1");
   string csGameHost = ExtractHost(csBase.ContainsKey("chatserver.network.gameserver.socket_address") ? csBase["chatserver.network.gameserver.socket_address"] : "", "127.0.0.1");

   UpdatePropertiesFile(
    Path.Combine(serverRoot, "login-server", "config", "myls.properties"),
    "# Custom overrides for Login Server",
    new List<PropertyPortEdit> {
     new PropertyPortEdit("loginserver.network.client.socket_address", desired.LoginClient, true, false, lsClientHost),
     new PropertyPortEdit("loginserver.network.gameserver.socket_address", desired.LoginGame, true, false, lsGameHost)
    });

   UpdatePropertiesFile(
    Path.Combine(serverRoot, "game-server", "config", "mygs.properties"),
    "# Custom overrides for Game Server",
    new List<PropertyPortEdit> {
     new PropertyPortEdit("gameserver.network.client.socket_address", desired.GameClient, true, false, gsClientHost),
     new PropertyPortEdit("gameserver.network.client.connect_address", desired.GameClient, true, true, gsClientHost),
     new PropertyPortEdit("gameserver.network.login.address", desired.LoginGame, true, false, gsLoginHost),
     new PropertyPortEdit("gameserver.network.chat.address", desired.ChatGame, true, false, gsChatHost),
     new PropertyPortEdit("gameserver.marketplace.port", desired.WebHttp, false, false, "")
    });

   UpdatePropertiesFile(
    Path.Combine(serverRoot, "chat-server", "config", "mycs.properties"),
    "# Custom overrides for Chat Server",
    new List<PropertyPortEdit> {
     new PropertyPortEdit("chatserver.network.client.socket_address", desired.ChatClient, true, false, csClientHost),
     new PropertyPortEdit("chatserver.network.client.connect_address", desired.ChatClient, true, true, csClientHost),
     new PropertyPortEdit("chatserver.network.gameserver.socket_address", desired.ChatGame, true, false, csGameHost)
    });

   StripShadowingPortKeysFromModsFile(Path.Combine(serverRoot, "game-server", "config", "aetherfall-mods.properties"));

   if (syncClientLauncher) {
    launcherSynced = SyncLauncherPort(clientRoot, desired.LoginClient, out launcherNote);
   }
  }
 }

 public sealed partial class SetupApp {
  sealed class PortFieldSpec {
   public readonly string Id, Label, Hint, Files;
   public readonly int DefaultPort;
   public readonly Func<ServerPortSet, int> Getter;
   public readonly Action<ServerPortSet, int> Setter;
   public PortFieldSpec(string id, string label, string hint, string files, int defaultPort, Func<ServerPortSet, int> getter, Action<ServerPortSet, int> setter) {
    Id = id; Label = label; Hint = hint; Files = files; DefaultPort = defaultPort; Getter = getter; Setter = setter;
   }
  }

  static readonly PortFieldSpec[] ServerPortSpecs = {
   new PortFieldSpec("LoginClient", "Login Server (Client Port)", "Port Aion & Launcher connect to (default 2106).", "myls.properties (+ Launcher)", ServerPortSet.DefaultLoginClient, p => p.LoginClient, (p, v) => p.LoginClient = v),
   new PortFieldSpec("LoginGame", "Login <-> Game Bridge", "Internal link. Change (e.g. 9015) if Armoury Crate uses 9014.", "myls.properties + mygs.properties", ServerPortSet.DefaultLoginGame, p => p.LoginGame, (p, v) => { p.LoginGame = v; p.GameLoginBridge = v; }),
   new PortFieldSpec("GameClient", "Game Server (Client Port)", "Main gameplay port advertised to clients (default 7777).", "mygs.properties", ServerPortSet.DefaultGameClient, p => p.GameClient, (p, v) => p.GameClient = v),
   new PortFieldSpec("ChatClient", "Chat Server (Client Port)", "In-game chat port advertised to clients (default 10241).", "mycs.properties", ServerPortSet.DefaultChatClient, p => p.ChatClient, (p, v) => p.ChatClient = v),
   new PortFieldSpec("ChatGame", "Chat <-> Game Bridge", "Internal link between ChatServer & GameServer (default 9021).", "mycs.properties + mygs.properties", ServerPortSet.DefaultChatGame, p => p.ChatGame, (p, v) => { p.ChatGame = v; p.GameChatBridge = v; }),
   new PortFieldSpec("WebHttp", "Web UI / Market HTTP Port", "In-game Market, Shop, Pass & Companions (default 8091).", "mygs.properties", ServerPortSet.DefaultWebHttp, p => p.WebHttp, (p, v) => p.WebHttp = v)
  };

  ServerPortSet portsLoaded = new ServerPortSet();
  readonly Dictionary<string, string> portWorkingText = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
  readonly Dictionary<string, Border> portCards = new Dictionary<string, Border>(StringComparer.OrdinalIgnoreCase);
  bool syncLauncherPortChecked = true;
  bool portsDirty = false;

  string ResolveServerRoot() {
   if (original != null) return original.ServerRoot;
   return Path.Combine(ResolveInstallPath(), "Server");
  }

  string ResolveClientRootForPorts() {
   if (original != null) return original.ClientRoot;
   return Path.Combine(ResolveInstallPath(), "Client");
  }

  ServerPortSet ResolveEffectiveServerPorts() {
   int dbFallback = original != null ? original.DatabasePort : 33306;
   int loginFallback = original != null ? original.LoginPort : ServerPortSet.DefaultLoginClient;
   int gameFallback = original != null ? original.GamePort : ServerPortSet.DefaultGameClient;
   int chatFallback = original != null ? original.ChatPort : ServerPortSet.DefaultChatClient;
   return ServerPortConfig.ReadEffective(ResolveServerRoot(), dbFallback, loginFallback, gameFallback, chatFallback);
  }

  void ReloadServerPorts() {
   portsLoaded = ResolveEffectiveServerPorts();
   portWorkingText.Clear();
   foreach (var spec in ServerPortSpecs) {
    portWorkingText[spec.Id] = spec.Getter(portsLoaded).ToString(CultureInfo.InvariantCulture);
   }
   string lHost;
   int lPort;
   syncLauncherPortChecked = ServerPortConfig.ReadLauncherConnection(ResolveClientRootForPorts(), out lHost, out lPort);
   portsDirty = false;
  }

  bool TryParseWorkingPorts(out ServerPortSet parsed, out string error) {
   parsed = portsLoaded.Clone();
   foreach (var spec in ServerPortSpecs) {
    string raw;
    if (!portWorkingText.TryGetValue(spec.Id, out raw)) raw = spec.DefaultPort.ToString(CultureInfo.InvariantCulture);
    int n;
    if (!Int32.TryParse((raw ?? "").Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out n) || n < 1 || n > 65535) {
     error = spec.Label + " must be a whole number between 1 and 65535.";
     return false;
    }
    spec.Setter(parsed, n);
   }
   error = ServerPortConfig.Validate(parsed);
   return error == null;
  }

  void UpdatePortCardStyle(PortFieldSpec spec) {
   Border card;
   if (!portCards.TryGetValue(spec.Id, out card)) return;
   string raw;
   portWorkingText.TryGetValue(spec.Id, out raw);
   int n;
   bool valid = Int32.TryParse((raw ?? "").Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out n) && n >= 1 && n <= 65535;
   bool changed = valid && n != spec.Getter(portsLoaded);
   bool nonDefault = valid && n != spec.DefaultPort;
   card.BorderBrush = Brush(!valid ? "#D97575" : (changed || nonDefault ? "#D6B878" : "#36546D"));
   card.Background = Brush(changed ? "#B01A243A" : "#990F182B");
  }

  void BuildServerPortsGrid() {
   var host = Find<Grid>("ConfigFieldsGrid");
   if (host == null) return;
   host.Children.Clear();
   host.RowDefinitions.Clear();
   modFieldControls.Clear();
   modFieldCards.Clear();
   portCards.Clear();

   bool available = Directory.Exists(ResolveServerRoot());
   var activeListeners = new HashSet<int>();
   try {
    foreach (var ep in IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners()) activeListeners.Add(ep.Port);
   } catch {}

   int rowOffset = 0;
   if (portsLoaded.LoginGameMismatch || portsLoaded.ChatGameMismatch) {
    host.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
    var warnParts = new List<string>();
    if (portsLoaded.LoginGameMismatch) warnParts.Add("Login bridge mismatch: myls=" + portsLoaded.LoginGame + " vs mygs=" + portsLoaded.GameLoginBridge);
    if (portsLoaded.ChatGameMismatch) warnParts.Add("Chat bridge mismatch: mycs=" + portsLoaded.ChatGame + " vs mygs=" + portsLoaded.GameChatBridge);
    var warnCard = new Border {
     Background = Brush("#AA381A1A"),
     BorderBrush = Brush("#D97575"),
     BorderThickness = new Thickness(1),
     CornerRadius = new CornerRadius(3),
     Padding = new Thickness(10, 6, 10, 6),
     Margin = new Thickness(0, 0, 0, 6)
    };
    warnCard.Child = new TextBlock {
     Text = "Bridge mismatch detected (" + String.Join("; ", warnParts.ToArray()) + "). Click Save Ports to synchronize both config files.",
     FontSize = 11,
     Foreground = Brush("#FFD9D9"),
     TextWrapping = TextWrapping.Wrap
    };
    Grid.SetRow(warnCard, 0);
    Grid.SetColumnSpan(warnCard, 3);
    host.Children.Add(warnCard);
    rowOffset = 1;
   }

   int pairRows = (ServerPortSpecs.Length + 1) / 2;
   for (int r = 0; r < pairRows + 1; r++) host.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });

   for (int i = 0; i < ServerPortSpecs.Length; i++) {
    var spec = ServerPortSpecs[i];
    int row = rowOffset + (i / 2), col = (i % 2) * 2;
    string current;
    if (!portWorkingText.TryGetValue(spec.Id, out current)) current = spec.Getter(portsLoaded).ToString(CultureInfo.InvariantCulture);

    int currentNum;
    bool isListening = Int32.TryParse(current, NumberStyles.Integer, CultureInfo.InvariantCulture, out currentNum) && activeListeners.Contains(currentNum);

    var card = new Border {
     Background = Brush("#990F182B"),
     BorderBrush = Brush("#36546D"),
     BorderThickness = new Thickness(1),
     CornerRadius = new CornerRadius(3),
     Padding = new Thickness(10, 5, 10, 5),
     Margin = new Thickness(0, 0, 0, 5),
     ToolTip = spec.Hint + "\nConfig: " + spec.Files + "\nDefault: " + spec.DefaultPort
    };
    var rowGrid = new Grid();
    rowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
    rowGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

    var textCol = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Margin = new Thickness(0, 0, 8, 0) };
    var titleLine = new StackPanel { Orientation = Orientation.Horizontal };
    titleLine.Children.Add(new TextBlock { Text = spec.Label, FontSize = 11.5, FontWeight = FontWeights.SemiBold, Foreground = Brush("#F2ECE0"), TextTrimming = TextTrimming.CharacterEllipsis });
    titleLine.Children.Add(new TextBlock {
     Text = isListening ? "  · In use" : "  · Free",
     FontSize = 10,
     Foreground = Brush(isListening ? "#E8CB91" : "#9CDEC3"),
     VerticalAlignment = VerticalAlignment.Center
    });
    textCol.Children.Add(titleLine);
    textCol.Children.Add(new TextBlock { Text = spec.Hint, FontSize = 10, Foreground = Brush("#9AB0C2"), TextTrimming = TextTrimming.CharacterEllipsis, Margin = new Thickness(0, 1, 0, 0) });
    Grid.SetColumn(textCol, 0);
    rowGrid.Children.Add(textCol);

    var tb = new TextBox {
     Text = current,
     Width = 68,
     Height = 24,
     MaxLength = 5,
     Background = Brush("#070D16"),
     Foreground = Brush("#EEF4F5"),
     BorderBrush = Brush("#36546D"),
     Padding = new Thickness(5, 2, 5, 2),
     FontSize = 11.5,
     HorizontalContentAlignment = HorizontalAlignment.Right,
     VerticalContentAlignment = VerticalAlignment.Center,
     IsEnabled = available
    };
    var captured = spec;
    tb.TextChanged += delegate {
     portWorkingText[captured.Id] = tb.Text.Trim();
     portsDirty = true;
     UpdatePortCardStyle(captured);
     UpdateServerPortsStatus(null);
    };
    Grid.SetColumn(tb, 1);
    rowGrid.Children.Add(tb);

    card.Child = rowGrid;
    Grid.SetRow(card, row);
    Grid.SetColumn(card, col);
    host.Children.Add(card);
    portCards[spec.Id] = card;
    UpdatePortCardStyle(spec);
   }

   // Footer card: Client Launcher sync + Reset Ports to Defaults + DB port info.
   string launcherHost;
   int launcherPort;
   bool hasLauncherConn = ServerPortConfig.ReadLauncherConnection(ResolveClientRootForPorts(), out launcherHost, out launcherPort);

   var footerCard = new Border {
    Background = Brush("#880E1828"),
    BorderBrush = Brush("#36546D"),
    BorderThickness = new Thickness(1),
    CornerRadius = new CornerRadius(3),
    Padding = new Thickness(10, 6, 10, 6),
    Margin = new Thickness(0, 1, 0, 0)
   };
   var footerGrid = new Grid();
   footerGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
   footerGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });

   var leftStack = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
   var syncCb = new CheckBox {
    IsChecked = hasLauncherConn && syncLauncherPortChecked,
    IsEnabled = available && hasLauncherConn,
    Content = hasLauncherConn
     ? "Sync Client Launcher login port (currently " + launcherHost + ":" + launcherPort + " in Mods\\Launcher\\connection.json)"
     : "Client Launcher connection.json not detected (edit login port in Launcher Settings if needed)",
    Foreground = Brush(hasLauncherConn ? "#DFE9F0" : "#93ABBC"),
    FontSize = 11
   };
   syncCb.Click += delegate {
    syncLauncherPortChecked = syncCb.IsChecked == true;
    portsDirty = true;
   };
   leftStack.Children.Add(syncCb);
   leftStack.Children.Add(new TextBlock {
    Text = "Defaults stay unchanged (2106 / 9014 / 7777 / 10241 / 9021 / 8091; DB " + portsLoaded.DatabasePort + "). Presets do not change custom ports.",
    FontSize = 10,
    Foreground = Brush("#9AB0C2"),
    Margin = new Thickness(0, 4, 0, 0),
    TextTrimming = TextTrimming.CharacterEllipsis
   });
   Grid.SetColumn(leftStack, 0);
   footerGrid.Children.Add(leftStack);

   var resetPortsBtn = new Button {
    Content = "Reset Ports to Defaults",
    Padding = new Thickness(10, 4, 10, 4),
    FontSize = 11,
    VerticalAlignment = VerticalAlignment.Center,
    Margin = new Thickness(10, 0, 0, 0),
    IsEnabled = available,
    ToolTip = "Fill standard defaults (2106, 9014, 7777, 10241, 9021, 8091). Click Save Ports to write."
   };
   resetPortsBtn.Click += delegate {
    foreach (var spec in ServerPortSpecs) portWorkingText[spec.Id] = spec.DefaultPort.ToString(CultureInfo.InvariantCulture);
    portsDirty = true;
    BuildServerPortsGrid();
    UpdateServerPortsStatus("Loaded default ports (2106, 9014, 7777, 10241, 9021, 8091) — click Save Ports to apply.");
   };
   Grid.SetColumn(resetPortsBtn, 1);
   footerGrid.Children.Add(resetPortsBtn);

   footerCard.Child = footerGrid;
   Grid.SetRow(footerCard, rowOffset + pairRows);
   Grid.SetColumnSpan(footerCard, 3);
   host.Children.Add(footerCard);
  }

  void UpdateServerPortsStatus(string explicitMessage) {
   var feedback = Text("ConfigFeedback");
   if (feedback == null) return;
   if (!String.IsNullOrEmpty(explicitMessage)) {
    feedback.Text = explicitMessage;
    return;
   }
   ServerPortSet parsed;
   string err;
   if (!TryParseWorkingPorts(out parsed, out err)) {
    feedback.Text = "Port validation: " + err;
    return;
   }
   bool anyRunning = OriginalInstallation.Listening(portsLoaded.LoginClient)
    || OriginalInstallation.Listening(portsLoaded.GameClient)
    || OriginalInstallation.Listening(portsLoaded.ChatClient);
   feedback.Text = "Writes myls, mygs & mycs.properties (bridges stay synced)"
    + (anyRunning ? " · restart servers to apply." : " · applies on next start.");
  }

  bool SaveServerPortsFromUi(out string summary) {
   summary = "";
   ServerPortSet desired;
   string err;
   if (!TryParseWorkingPorts(out desired, out err)) {
    UpdateServerPortsStatus("Validation error: " + err);
    return false;
   }
   try {
    bool launcherSynced;
    string launcherNote;
    ServerPortConfig.Save(ResolveServerRoot(), ResolveClientRootForPorts(), desired, syncLauncherPortChecked, out launcherSynced, out launcherNote);
    foreach (string k in ServerPortConfig.GameServerPortKeys) modExtraOverrides.Remove(k);
    portsLoaded = ResolveEffectiveServerPorts();
    portsDirty = false;
    if (String.Equals(activeModCategory, "Ports", StringComparison.OrdinalIgnoreCase)) BuildServerPortsGrid();
    var _ = PollPorts();
    bool anyRunning = OriginalInstallation.Listening(desired.LoginClient)
     || OriginalInstallation.Listening(desired.GameClient)
     || OriginalInstallation.Listening(desired.ChatClient);
    summary = "Saved server ports (" + desired.LoginClient + " / " + desired.LoginGame + " / " + desired.GameClient + " / " + desired.ChatClient + " / " + desired.ChatGame + " / " + desired.WebHttp + ")"
     + (launcherSynced ? " and synced Launcher (" + launcherNote + ")" : "")
     + "." + (anyRunning ? " Restart LoginServer, ChatServer & GameServer to apply." : " Ready for next server start.");
    UpdateServerPortsStatus(summary);
    return true;
   } catch (Exception ex) {
    UpdateServerPortsStatus("Port save failed: " + ex.Message);
    return false;
   }
  }
 }
}
