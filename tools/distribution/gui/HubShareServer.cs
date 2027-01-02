using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Reflection;
using System.Security.AccessControl;
using System.Security.Principal;
using System.Text;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Controls;

namespace AetherfallSetup {
 public sealed class ShareServerResult {
  public bool ok, active, changed;
  public string address, message;
  public int port;
 }

 public sealed partial class SetupApp {
  bool shareControlBusy;
  bool shareStatusUncertain = true;
  string shareServerRoot, shareAddress;
  bool shareVerified;
  ShareServerResult shareServerResult;
  readonly string[] shareComponents = { "LoginServer", "ChatServer", "GameServer" };

  void InitializeShareServer() {
   Btn("ShareServerStartBtn").Click += async delegate { await ChangeServerSharing(true); };
   Btn("ShareServerStopBtn").Click += async delegate { await ChangeServerSharing(false); };
   Btn("ShareServerCheckBtn").Click += async delegate { await RefreshShareServerStatus(true); };
   Btn("ShareServerLocalBtn").Click += delegate {
    try {
     string endpoint;
     int port = ResolveEffectiveServerPorts().LoginClient;
     if (!ServerPortConfig.SyncLauncherPort(ResolveClientRootForPorts(), port, out endpoint, "127.0.0.1"))
      throw new InvalidOperationException(String.IsNullOrEmpty(endpoint) ? "Install the local client first." : endpoint);
     Text("ServerControlFeedback").Text = "Local launcher set to " + endpoint + ". Open the launcher and choose Play.";
    } catch (Exception ex) { Text("ServerControlFeedback").Text = "Could not set local login. " + ex.Message; }
   };
   Btn("ShareServerCopyBtn").Click += delegate {
    try {
     if (String.IsNullOrEmpty(shareAddress)) return;
     Clipboard.SetText(shareAddress);
     Text("ServerControlFeedback").Text = "Address copied. Friends: Aetherfall Launcher → Launch Settings → paste the address, then set login port "
      + shareServerResult.port + ". On this PC, choose Use Local Login.";
    } catch (Exception ex) { Text("ServerControlFeedback").Text = "Could not copy the address: " + ex.Message; }
   };
   RefreshShareServerControls();
  }

  bool ShareServerAvailable() {
   string serverRoot = ResolveServerRoot();
   return (original != null || IsInstalled()) && shareComponents.All(component =>
    File.Exists(Path.Combine(serverRoot, ShareComponentFolder(component), "start.bat")));
  }

  void RefreshShareServerControls() {
   if (Btn("ShareServerStartBtn") == null) return;
   string serverRoot = Path.GetFullPath(ResolveServerRoot());
   if (!String.Equals(shareServerRoot, serverRoot, StringComparison.OrdinalIgnoreCase)) {
    shareServerRoot = serverRoot; shareServerResult = null; shareAddress = null; shareStatusUncertain = true; shareVerified = false;
    Text("ShareServerStatus").Text = "Not checked";
    Find<TextBox>("ShareServerAddress").Text = "Share your server so friends can join from their launcher";
   }
   bool available = ShareServerAvailable();
   bool ready = available && !busy && !serverControlBusy && !modControlBusy && !shareControlBusy;
   Btn("ShareServerStartBtn").IsEnabled = ready && (shareStatusUncertain || shareServerResult == null || !shareServerResult.active);
   // A failed status read must never strand a previous setup without Stop.
   Btn("ShareServerStopBtn").IsEnabled = ready && (shareStatusUncertain || shareServerResult == null || shareServerResult.active);
   Btn("ShareServerCheckBtn").IsEnabled = ready;
   Btn("ShareServerCopyBtn").IsEnabled = ready && shareVerified && !String.IsNullOrEmpty(shareAddress);
   Btn("ShareServerLocalBtn").IsEnabled = ready && shareServerResult != null && shareServerResult.active;
   if (!available) {
    Text("ShareServerStatus").Text = "Full installation required";
    Find<TextBox>("ShareServerAddress").Text = "Install or select your full repack first";
   }
  }

  void ShowShareServerResult(ShareServerResult result, bool verified) {
   shareStatusUncertain = false;
   shareServerResult = result;
   shareVerified = result.ok && verified && result.active;
   string host = (result.address ?? "").Trim();
   shareAddress = shareVerified && Uri.CheckHostName(host) != UriHostNameType.Unknown ? host : null;
   Text("ShareServerStatus").Text = !result.active ? "Not shared" : verified && result.ok ? "Ready for friends" : result.ok ? "Sharing configured" : "Needs attention";
   Text("ShareServerStatus").Foreground = Brush(result.active && result.ok ? "#A7DFC9" : "#E8CB91");
   Find<TextBox>("ShareServerAddress").Text = !String.IsNullOrEmpty(shareAddress)
    ? shareAddress + "   ·   Login port " + result.port
    : result.active ? "Use Check to verify this address before copying it."
    : "Share your server so friends can join from their launcher";
   Find<TextBox>("ShareServerAddress").ToolTip = "Friends: Aetherfall Launcher → Server → paste the copied address. Login port: "
    + result.port + ". Copy Address copies only the host. Keep this PC and its servers running.";
   Text("ServerControlFeedback").Text = String.IsNullOrWhiteSpace(result.message)
    ? (result.active ? "Sharing is configured. Use Check to verify connection and Market access." : "Your server is not shared. Share Server sets up access for friends.")
    : result.message;
   Text("ServerControlFeedback").ToolTip = Text("ServerControlFeedback").Text;
   RefreshShareServerControls();
  }

  async void RequestShareServerStatus() {
   if (!window.IsLoaded || shareControlBusy || serverControlBusy || modControlBusy || busy) return;
   await RefreshShareServerStatus(false);
  }

  async Task RefreshShareServerStatus(bool verify) {
   if (shareControlBusy || serverControlBusy || modControlBusy || busy || !ShareServerAvailable()) return;
   var disabled = BeginShareServerOperation();
   try {
    Text("ShareServerStatus").Text = verify ? "Checking…" : "Reading setup…";
    if (verify) Text("ServerControlFeedback").Text = "Checking your public address, game ports and secure Market connection…";
    var result = await InvokeShareServer("Status");
    if (verify && result.ok && result.active) result = await InvokeShareServer("Verify");
    ShowShareServerResult(result, verify);
   } catch (Exception ex) {
    shareStatusUncertain = true;
    shareVerified = false; shareAddress = null;
    Find<TextBox>("ShareServerAddress").Text = "Check failed. Verify the connection again before sharing your address.";
    Text("ShareServerStatus").Text = "Check failed";
    Text("ServerControlFeedback").Text = ex.Message + " Use Check to retry or Stop Sharing to remove the setup.";
   } finally { EndShareServerOperation(disabled); }
  }

  Dictionary<FrameworkElement, bool> BeginShareServerOperation() {
   shareControlBusy = true; serverControlBusy = true; modControlBusy = true;
   var disabled = new Dictionary<FrameworkElement, bool>();
   foreach (string name in new[] { "StartAllServerBtn", "StartDbOnlyBtn", "StartGsOnlyBtn", "StopAllServerBtn", "StopGsBtn", "StopLsBtn", "StopChatBtn", "PrimaryBtn", "UpdateNowBtn", "ApplyPatchFileBtn", "SelectArchiveBtn", "BrowseInstall", "UseExistingInstall", "VerifyFilesBtn", "ConfigTab", "PathsTab", "SavePathsBtn" }) {
    FrameworkElement control = Find<FrameworkElement>(name);
    if (control == null) continue;
    disabled[control] = control.IsEnabled; control.IsEnabled = false;
   }
   if (modsConfigWindow != null) { disabled[modsConfigWindow] = modsConfigWindow.IsEnabled; modsConfigWindow.IsEnabled = false; }
   RefreshMods(); RefreshShareServerControls();
   return disabled;
  }

  void EndShareServerOperation(Dictionary<FrameworkElement, bool> disabled) {
   shareControlBusy = false; serverControlBusy = false; modControlBusy = false;
   foreach (var item in disabled) item.Key.IsEnabled = item.Value;
   RefreshMods(); RefreshShareServerControls();
  }

  async Task ChangeServerSharing(bool start) {
   if (shareControlBusy || serverControlBusy || modControlBusy || busy || !ShareServerAvailable()) return;
   string confirmation = start
    ? "Share this server publicly so friends can join with their Aetherfall Launcher?\n\n"
     + "This opens Windows Firewall rules and asks your router to forward the required ports using UPnP. The Hub creates a private identity for this host so Market and other game windows connect securely on TCP 8443. Friends' game clients verify that identity through their game session. No account or domain is needed.\n\n"
     + "If your router does not support UPnP, the Hub shows the exact ports to forward manually.\n\n"
     + "The Hub uses ipify to check your public IPv4 address and portchecker.io to check the connections. It sends no player or account data to these services.\n\n"
     + "Accounts follow this server's settings, including automatic account registration when enabled. Server connection settings are backed up. Changed settings require a safe restart of the game, chat and login servers, disconnecting players while they save. If all servers are stopped, the database and servers will be started.\n\n"
     + "Your address is shown here for you to copy. No address or message is sent to anyone automatically. Use Stop Sharing to remove this setup and restore saved connection settings.\n\nContinue?"
    : "Stop sharing this server?\n\nThis removes the sharing setup and restores its saved server connection settings. Running game, chat and login servers restart safely if their settings change, disconnecting players while they save. The database stays running.\n\nContinue?";
   if (MessageBox.Show(window, confirmation, start ? "Share Server — public access" : "Stop Sharing", MessageBoxButton.YesNo, MessageBoxImage.Warning, MessageBoxResult.No) != MessageBoxResult.Yes) return;
   var disabled = BeginShareServerOperation();
   try {
    string serverRoot = Path.GetFullPath(ResolveServerRoot());
    string javaHome = original != null ? original.JavaHome : Path.Combine(serverRoot, "runtime", "java");
    var running = await Task.Run(() => shareComponents.Where(component => ServerControl.RunningOriginal(javaHome, component)).ToArray());
    Text("ShareServerStatus").Text = start ? "Setting up…" : "Stopping sharing…";
    Text("ServerControlFeedback").Text = "Approve the Windows administrator prompt to " + (start ? "set up sharing." : "remove sharing.") + " This may take a few minutes.";
    var result = await InvokeShareServer(start ? "Start" : "Stop");
    ShowShareServerResult(result, false);
    if (result.changed || (start && result.ok && running.Length == 0)) {
     await RestartShareServerComponents(serverRoot, javaHome, running, result.changed, start && result.ok && running.Length == 0);
    }
    await PollPorts();
    if (start && result.ok && result.active) {
     ShowShareServerResult(await VerifyShareServerAfterBoot(running.Length == 0 || running.Length == shareComponents.Length), true);
    } else {
     ShowShareServerResult(result, false);
    }
   } catch (Exception ex) {
    shareStatusUncertain = true;
    shareVerified = false; shareAddress = null;
    Find<TextBox>("ShareServerAddress").Text = "Verify the connection with Check before sharing your address.";
    Text("ShareServerStatus").Text = "Needs attention";
    Text("ServerControlFeedback").Text = ex.Message + " Use Check or Stop Sharing. If a server is stopped, start it after resolving the error.";
   } finally { EndShareServerOperation(disabled); }
  }

  async Task RestartShareServerComponents(string serverRoot, string javaHome, string[] running, bool changed, bool startAll) {
   bool stopped = !changed;
   try {
    if (changed) {
     Text("ServerControlFeedback").Text = "Connection settings changed. Saving players and restarting the affected servers safely…";
     foreach (string component in new[] { "GameServer", "ChatServer", "LoginServer" }) {
      await Task.Run(() => ServerControl.StopOriginal(serverRoot, javaHome, component,
       line => window.Dispatcher.BeginInvoke(new Action(() => Text("ServerControlFeedback").Text = line))));
     }
     stopped = true;
    }
   } finally {
    // If a shutdown fails, restore only the original services that have really
    // exited. Never start a second copy of a service still saving or running.
    if (!stopped || !startAll) {
     foreach (string component in running) StartShareServerComponent(serverRoot, javaHome, component);
    }
   }
   if (startAll) {
    Text("ServerControlFeedback").Text = "Starting the database and servers for your friends…";
    if (original != null) { await original.StartDatabase(); await original.StartServers(); }
    else { await RunShareStartupStage("Start-Database.ps1"); await RunShareStartupStage("Start-Servers.ps1"); }
   }
  }

  async Task RunShareStartupStage(string script) {
   string firstError = null;
   int code = await RunPowerShell(Path.Combine(ResolveInstallPath(), "Control", script), "",
    line => { if (!String.IsNullOrWhiteSpace(line)) Text("ServerControlFeedback").Text = line; },
    line => { if (firstError == null && !String.IsNullOrWhiteSpace(line)) firstError = line; });
   if (code != 0) throw new InvalidOperationException(firstError ?? script + " did not finish. Check the server consoles.");
  }

  static string ShareComponentFolder(string component) {
   return component == "GameServer" ? "game-server" : component == "LoginServer" ? "login-server" : "chat-server";
  }

  void StartShareServerComponent(string serverRoot, string javaHome, string component) {
   if (ServerControl.RunningOriginal(javaHome, component)) return;
   string launcher = Path.Combine(serverRoot, ShareComponentFolder(component), "start.bat");
   var info = new ProcessStartInfo(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), "cmd.exe"), "/d /c \"\"" + launcher + "\"\"") {
    WorkingDirectory = Path.GetDirectoryName(launcher), UseShellExecute = false, CreateNoWindow = false, WindowStyle = ProcessWindowStyle.Normal
   };
   info.EnvironmentVariables["JAVA_HOME"] = javaHome;
   info.EnvironmentVariables["PATH"] = Path.Combine(javaHome, "bin") + ";" + Environment.GetEnvironmentVariable("PATH");
   info.EnvironmentVariables["WT_SESSION"] = "AetherfallHub";
   Process.Start(info);
  }

  async Task<ShareServerResult> VerifyShareServerAfterBoot(bool waitForStartup) {
   var ports = ResolveEffectiveServerPorts();
   DateTime deadline = DateTime.UtcNow.AddMinutes(6);
   while (waitForStartup && DateTime.UtcNow < deadline) {
    bool ready = await Task.Run(() => OriginalInstallation.Listening(ports.LoginClient)
     && OriginalInstallation.Listening(ports.GameClient) && OriginalInstallation.Listening(ports.ChatClient)
     && OriginalInstallation.Listening(ports.WebHttp));
    if (ready) break;
    Text("ServerControlFeedback").Text = "Sharing is configured. Waiting for game, login, chat and Market startup before checking access…";
    await Task.Delay(2000);
   }
   ShareServerResult result = null;
   for (int attempt = 0; attempt < 3; attempt++) {
    Text("ServerControlFeedback").Text = "Checking public access and the secure Market connection…";
    result = await InvokeShareServer("Verify");
    if (result.ok) return result;
    if (attempt < 2) await Task.Delay(3000);
   }
   result.message = (result.message ?? "Sharing verification failed.") + " Sharing remains configured. Use Check to retry, or Stop Sharing to restore the previous settings.";
   return result;
  }

  Task<ShareServerResult> InvokeShareServer(string action) {
   string serverRoot = Path.GetFullPath(ResolveServerRoot()).TrimEnd(Path.DirectorySeparatorChar);
   var ports = ResolveEffectiveServerPorts();
   string ownerSid = WindowsIdentity.GetCurrent().User.Value;
   return Task.Run(() => {
    string operationRoot = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "Aetherfall", "Hub", "Sharing", Guid.NewGuid().ToString("N"));
    var security = new DirectorySecurity();
    security.SetAccessRuleProtection(true, false);
    foreach (SecurityIdentifier sid in new[] { WindowsIdentity.GetCurrent().User, new SecurityIdentifier(WellKnownSidType.BuiltinAdministratorsSid, null), new SecurityIdentifier(WellKnownSidType.LocalSystemSid, null) })
     security.AddAccessRule(new FileSystemAccessRule(sid, FileSystemRights.FullControl, InheritanceFlags.ContainerInherit | InheritanceFlags.ObjectInherit, PropagationFlags.None, AccessControlType.Allow));
    Directory.CreateDirectory(operationRoot, security);
    string script = Path.Combine(operationRoot, "ShareServer.ps1"), resultFile = Path.Combine(operationRoot, "result.json");
    try {
     using (Stream resource = Assembly.GetExecutingAssembly().GetManifestResourceStream("Aetherfall.ShareServer.ps1")) {
      if (resource == null) throw new InvalidOperationException("Sharing support is missing. Update the Aetherfall Hub and retry.");
      using (var destination = new FileStream(script, FileMode.CreateNew, FileAccess.Write, FileShare.None)) resource.CopyTo(destination);
     }
     string powershell = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.System), "WindowsPowerShell", "v1.0", "powershell.exe");
     string arguments = "-NoLogo -NoProfile -NonInteractive -ExecutionPolicy RemoteSigned -File " + Quote(script)
      + " -Action " + action + " -ServerRoot " + Quote(serverRoot) + " -ResultPath " + Quote(resultFile)
      + " -OwnerSid " + Quote(ownerSid)
      + " -LoginPort " + ports.LoginClient + " -GamePort " + ports.GameClient + " -ChatPort " + ports.ChatClient + " -WebPort " + ports.WebHttp;
     bool elevate = action == "Start" || action == "Stop";
     var info = new ProcessStartInfo(powershell, arguments) {
      WorkingDirectory = operationRoot, UseShellExecute = elevate, CreateNoWindow = true,
      WindowStyle = ProcessWindowStyle.Hidden, RedirectStandardOutput = !elevate, RedirectStandardError = !elevate
     };
     if (elevate) info.Verb = "runas";
     string error = "";
     int exitCode;
     using (var process = new Process { StartInfo = info }) {
      if (!elevate) {
       process.OutputDataReceived += delegate { };
       process.ErrorDataReceived += (sender, e) => { if (!String.IsNullOrWhiteSpace(e.Data)) lock (info) { if (error.Length < 4096) error += e.Data + " "; } };
      }
      try { process.Start(); }
      catch (Win32Exception ex) {
       if (ex.NativeErrorCode == 1223) throw new InvalidOperationException("Windows administrator approval was cancelled. No sharing command was run; you can retry.");
       throw;
      }
      if (!elevate) { process.BeginOutputReadLine(); process.BeginErrorReadLine(); }
      DateTime readDeadline = DateTime.UtcNow.AddSeconds(150);
      while (!process.WaitForExit(250)) {
       if (!elevate && DateTime.UtcNow > readDeadline) {
        process.Kill(); process.WaitForExit(5000);
        throw new TimeoutException("The sharing check did not answer within 150 seconds. No sharing settings were changed. Use Check to retry.");
       }
      }
      if (!elevate) process.WaitForExit();
      exitCode = process.ExitCode;
     }
     if (!File.Exists(resultFile)) throw new InvalidOperationException("The sharing command did not return a result (exit " + exitCode + "). " + error.Trim() + " Use Check to recover the current setup, then retry.");
     if (new FileInfo(resultFile).Length > 262144) throw new InvalidDataException("The sharing result was too large. Use Check to retry.");
     var result = new JavaScriptSerializer().Deserialize<ShareServerResult>(File.ReadAllText(resultFile, Encoding.UTF8));
     if (result == null || result.port < 1 || result.port > 65535) throw new InvalidDataException("The sharing command returned an invalid result. Use Check to recover the setup.");
     if (exitCode != 0) {
      result.ok = false;
      if (String.IsNullOrWhiteSpace(result.message)) result.message = "The sharing command stopped with exit code " + exitCode + ". Use Check or Stop Sharing.";
     }
     return result;
    } finally {
     try { if (File.Exists(resultFile)) File.Delete(resultFile); } catch { }
     try { if (File.Exists(script)) File.Delete(script); } catch { }
     try { Directory.Delete(operationRoot, false); } catch { }
    }
   });
  }
 }
}
