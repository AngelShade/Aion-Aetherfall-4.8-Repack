using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.Diagnostics;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.NetworkInformation;
using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Animation;
using System.Windows.Media.Imaging;
using System.Windows.Shapes;
using System.Windows.Threading;
using Microsoft.Win32;
using AetherfallUpdate;

[assembly: AssemblyVersion("0.91.0.0")]
[assembly: AssemblyFileVersion("0.91.101.2")]

namespace AetherfallSetup {
 public sealed class SetupSettings {
  public string MirrorsUrl = SetupApp.DefaultMirrorsUrl;
  public string UpdateUrl = "";
  public string Mode = "Auto";
  public string DownloadDirectory = "Downloads";
  public string InstallDirectory = "Games";
  public string InstalledPath = "";
  public bool DeleteArchiveAfter = false;
 }
 public sealed class ReleaseFile { public string name, sha256; public long bytes; }
 public sealed class ReleaseManifest {
  public int schema = 1;
  public string product, version = "0.98.14", installFolder = "Aetherfall-0.98.14", torrentFolder = "", torrentFile = "Aetherfall-0.98.14.torrent", torrentSha256, infoHash, packageFilesIndexSha256;
  public long archiveBytes, installedBytes;
  public List<ReleaseFile> files = new List<ReleaseFile>();
 }
 public sealed class MirrorConfig {
  public int schema = 1;
  public string release = "0.98.14";
  public List<string> WebSeeds = new List<string>();
  public Dictionary<string, List<string>> Files = new Dictionary<string, List<string>>();
  public List<string> SharePages = new List<string>();
 }
 public sealed class ReleaseJson { public string Product, Version; }
 public sealed class LatestUpdateManifest {
  public int schema = 1;
  public string version, patchFile, patchSha256, patchUrl, patchFormat, setupExeUrl, setupExeSha256, setupVersion;
  public long patchBytes, setupExeBytes;
  public string downloaderUrl, downloaderSha256;
  public long downloaderBytes;
 }

 public sealed partial class SetupApp {
  const string DefaultUpdateUrl="https://raw.githubusercontent.com/AngelShade/Aion-Aetherfall-4.8-Repack/main/latest-update.json";
  internal const string DefaultMirrorsUrl="https://raw.githubusercontent.com/AngelShade/Aion-Aetherfall-4.8-Repack/main/mirrors.json";
  const string BaseArchiveName="Aetherfall-0.98.14.7z";
  const long BaseArchiveBytes=40395288956L;
  const string BaseArchiveSha256="b06ba5653e4a30aeffb4af8839ac93f295432ede92c1e5f71231660caa8c9eca";
  Window window; Grid scene;
  string root, customArchivePath;
  bool busy, closed, preview, serverControlBusy;
  CancellationTokenSource downloadCts;
  SetupSettings settings = new SetupSettings();
  readonly ArchiveMirrorRouting archiveMirrors = new ArchiveMirrorRouting();
  OriginalInstallation original;
  ReleaseManifest manifest = new ReleaseManifest();
  DispatcherTimer timer;
  Storyboard aether;
  readonly List<Ellipse> particles = new List<Ellipse>();
  readonly Random random = new Random(86);
  int ticks;

  T Find<T>(string name) where T : class { return window.FindName(name) as T; }
  TextBlock Text(string name) { return Find<TextBlock>(name); }
  Button Btn(string name) { return Find<Button>(name); }
  static SolidColorBrush Brush(string color) { return (SolidColorBrush)new BrushConverter().ConvertFromString(color); }
  static string Quote(string v) { return "\"" + v.Replace("\"", "\\\"") + "\""; }

  [STAThread]
  public static int Main(string[] args) {
   try {
    ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
    ServicePointManager.DefaultConnectionLimit = 32;
    Application app = new Application { ShutdownMode = ShutdownMode.OnMainWindowClose };
    SetupApp setup = new SetupApp();
    setup.Initialize(args);
    if (setup.preview) { setup.RenderPreview(args); return 0; }
    app.Run(setup.window);
    return 0;
   } catch (Exception ex) {
    MessageBox.Show("Aetherfall Setup encountered an error:\n\n" + ex.Message, "Aion Aetherfall", MessageBoxButton.OK, MessageBoxImage.Error);
    return 1;
   }
  }

  void Initialize(string[] args) {
   root = AppDomain.CurrentDomain.BaseDirectory.TrimEnd(System.IO.Path.DirectorySeparatorChar);
   original = OriginalInstallation.Load(root);
   // Organized owner/player bundles keep the clickable EXE above its support
   // folder. Legacy bundles and installed Hub copies keep their original root.
   foreach (string support in original==null ? new [] { "Setup", "Aetherfall-Downloader" } : new string[0]) {
    if (File.Exists(System.IO.Path.Combine(root,support,"settings.json")) &&
        File.Exists(System.IO.Path.Combine(root,support,"release-manifest.json"))) {
     root = System.IO.Path.Combine(root,support);
     break;
    }
   }
   // Earlier Hubs relaunch without arguments after swapping themselves.
   bool legacyReplacement = false;
   try {
    string self = Process.GetCurrentProcess().MainModule.FileName;
    string oldSelf = self + ".old";
    if (File.Exists(oldSelf)) {
     Version oldVersion, currentVersion;
     legacyReplacement = Version.TryParse(FileVersionInfo.GetVersionInfo(oldSelf).FileVersion, out oldVersion)
      && Version.TryParse(FileVersionInfo.GetVersionInfo(self).FileVersion, out currentVersion)
      && oldVersion < currentVersion;
     File.Delete(oldSelf);
    }
   } catch {}
   preview = args.Contains("--preview");
   using (Stream s = Assembly.GetExecutingAssembly().GetManifestResourceStream("Aetherfall.SetupWindow.xaml"))
    window = (Window)XamlReader.Load(s);
   Aetherfall.LanguageSelector.Theme(window);
   scene = Find<Grid>("Scene");
   using (Stream icon = Assembly.GetExecutingAssembly().GetManifestResourceStream("Aetherfall.HubIcon.ico"))
    window.Icon = new IconBitmapDecoder(icon, BitmapCreateOptions.PreservePixelFormat, BitmapCacheOption.OnLoad).Frames.OrderBy(frame=>frame.PixelWidth).Last();
   Find<Image>("Hero").Source = LoadResourceImage("Aetherfall.atreia.png");
   Find<Image>("Frame").Source = LoadResourceImage("Aetherfall.frame.png");
   Find<Image>("AionLogo").Source = new CroppedBitmap(LoadResourceImage("Aetherfall.aion-native-atlas.png"), new Int32Rect(0, 272, 624, 162));
   Find<Image>("AetherfallLogo").Source = new CroppedBitmap(LoadResourceImage("Aetherfall.aetherfall-logo.png"), new Int32Rect(0, 146, 2048, 460));

   double availableW = SystemParameters.WorkArea.Width - 35, availableH = SystemParameters.WorkArea.Height - 35;
   double rawScale = Math.Min(1, Math.Min(availableW / 1180, availableH / 744));
   double scale = (double.IsNaN(rawScale) || double.IsInfinity(rawScale) || rawScale <= 0) ? 1 : rawScale;
   double targetW = 1180 * scale, targetH = 744 * scale;
   window.MinWidth = window.MaxWidth = targetW; window.MinHeight = window.MaxHeight = targetH;
   window.Width = targetW; window.Height = targetH;
   bool restoringSize = false;
   window.StateChanged += delegate {
    if (restoringSize || window.WindowState != WindowState.Normal) return;
    if (double.IsNaN(targetW) || double.IsNaN(targetH) || targetW <= 0 || targetH <= 0) return;
    if (Math.Abs(window.Width - targetW) <= 0.5 && Math.Abs(window.Height - targetH) <= 0.5 &&
        Math.Abs(window.ActualWidth - targetW) <= 0.5 && Math.Abs(window.ActualHeight - targetH) <= 0.5) return;
    restoringSize = true;
    try {
     window.MinWidth = window.MaxWidth = targetW; window.MinHeight = window.MaxHeight = targetH;
     window.Width = targetW; window.Height = targetH;
    } finally { restoringSize = false; }
   };

   LoadConfig();
   Find<Border>("DragArea").MouseLeftButtonDown += delegate { if (Mouse.LeftButton == MouseButtonState.Pressed) window.DragMove(); };
   Btn("Minimize").Click += delegate { window.WindowState = WindowState.Minimized; };
   Btn("Exit").Click += delegate {
    if (downloadCts != null) { try { downloadCts.Cancel(); } catch {} }
    window.Close();
   };
   Btn("HubTab").Click += delegate { SwitchTab("Hub"); };
   Btn("ServersTab").Click += delegate { SwitchTab("Servers"); };
   Btn("PathsTab").Click += delegate { SwitchTab("Paths"); };
   InitializeMods();
   InitializeModsConfig();
   InitializeLanguages();
   InitializeVerify();
   InitializeShareServer();
   Btn("OpenInstallFolder").Click += delegate { OpenFolder(ResolveInstallPath()); };
   Btn("BrowseInstall").Click += delegate { PickInstallFolder(); };
   Btn("UseExistingInstall").Click += delegate { PickExistingInstallation(); };
   Btn("SelectArchiveBtn").Click += delegate { PickLocalArchive(); };
   Btn("UpdateNowBtn").Click += async delegate { await RunUpdate(null); };
   Btn("ApplyPatchFileBtn").Click += async delegate { await PickAndApplyPatch(); };
   Btn("SavePathsBtn").Click += delegate { SaveSettingsFromUi(); };
   Find<RadioButton>("ModeAuto").Click += delegate { SaveSettingsFromUi(); };
   Find<RadioButton>("ModeTorrent").Click += delegate { SaveSettingsFromUi(); };
   Find<RadioButton>("ModeHttp").Click += delegate { SaveSettingsFromUi(); };
   Btn("PrimaryBtn").Click += async delegate { await OnPrimaryAction(); };
   Btn("StartAllServerBtn").Click += async delegate { await RunServerControl("StartAll"); };
   Btn("StartDbOnlyBtn").Click += async delegate { await RunServerControl("StartDb"); };
   Btn("StartGsOnlyBtn").Click += async delegate { await RunServerControl("StartGs"); };
   Btn("StopAllServerBtn").Click += async delegate { await RunServerControl("StopDb"); };
   Btn("StopGsBtn").Click += async delegate { await RunServerControl("GameServer"); };
   Btn("StopLsBtn").Click += async delegate { await RunServerControl("LoginServer"); };
   Btn("StopChatBtn").Click += async delegate { await RunServerControl("ChatServer"); };
   if(original!=null) {
    Btn("OpenLogsBtn").Click += delegate { OpenFolder(System.IO.Path.Combine(original.ServerRoot,"game-server","log")); };
    Btn("OpenConfigBtn").Click += delegate { OpenFolder(System.IO.Path.Combine(original.ServerRoot,"game-server","config")); };
    Btn("OpenBackupsBtn").Click += delegate { OpenFolder(original.BackupsRoot); };
    Btn("OpenClientBtn").Click += delegate { OpenFolder(original.ClientRoot); };
    Btn("OpenWebsiteBtn").Click += delegate { OpenWebsite(); };
    SwitchTab("Servers");
   }

   if(original==null&&args.Contains("--languages"))SwitchTab("Languages");
   window.Loaded += async delegate {
    RefreshState();
    if (!preview) await RefreshShareServerStatus(false);
    if (!preview && original == null && (legacyReplacement || args.Contains("--continue-update")))
     await RunUpdate(null);
   };
   window.Closing += delegate(object sender, System.ComponentModel.CancelEventArgs e) {
    if(shareControlBusy || (serverControlBusy && !ServerControl.WaitingForExit) || modControlBusy) {
     e.Cancel=true;
     if(languageCancel!=null) { languageCancel.Cancel();Text("LanguageFeedback").Text="Pausing the transfer. Wait for verification or installation to finish before closing."; }
     else if(shareControlBusy)Text("ServerControlFeedback").Text="Wait for the sharing operation and safe server restart to finish before closing the Hub.";
     else if(modControlBusy)Text("ModsFeedback").Text="Wait for this operation to finish before closing the Hub.";
     else Text("ServerControlFeedback").Text="Wait for the server operation to finish before closing Setup.";
    }
   };
   window.Closed += delegate {
    closed = true;
    if (downloadCts != null) { try { downloadCts.Cancel(); } catch {} }
    CleanStaleLocksAndProcesses(null, false);
    if (timer != null) timer.Stop();
   };
   // The original Hub stays on the owner's PC: its ambience is a few cached
   // lights animated on the compositor, and the timer only polls ports.
   string effects = original != null ? original.Effects : "classic";
   if (effects == "classic") { AddParticles(); StartGlow(); }
   else if (effects == "aether") StartAether();
   RefreshState();
   if (effects == "classic") {
    timer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(50) };
    timer.Tick += async delegate { Animate(); if (++ticks % 60 == 1) await PollPorts(); };
   } else {
    timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(3) };
    timer.Tick += async delegate { if (window.WindowState != WindowState.Minimized) await PollPorts(); };
    window.Loaded += async delegate { await PollPorts(); };
   }
   if (!preview) timer.Start();
  }

  static BitmapImage LoadResourceImage(string resourceName) {
   using (Stream stream = Assembly.GetExecutingAssembly().GetManifestResourceStream(resourceName)) {
    BitmapImage img = new BitmapImage();
    img.BeginInit();
    img.CacheOption = BitmapCacheOption.OnLoad;
    img.StreamSource = stream;
    img.EndInit();
    img.Freeze();
    return img;
   }
  }

  void LoadConfig() {
   if(original!=null)return;
   JavaScriptSerializer js = new JavaScriptSerializer();
   string settingsPath = System.IO.Path.Combine(root, "settings.json");
   if (File.Exists(settingsPath)) {
    try { settings = js.Deserialize<SetupSettings>(File.ReadAllText(settingsPath)) ?? settings; } catch {}
   }
   string manifestPath = System.IO.Path.Combine(root, "release-manifest.json");
   if (File.Exists(manifestPath)) {
    try { manifest = js.Deserialize<ReleaseManifest>(File.ReadAllText(manifestPath)) ?? manifest; } catch {}
   }
   settings.MirrorsUrl=ResolveMirrorsUrl(settings.MirrorsUrl);
   settings.UpdateUrl=ResolveUpdateChannel(settings.UpdateUrl,System.IO.Path.Combine(ResolveInstallPath(),"Client","Mods","Launcher","update.json"));
   Find<CheckBox>("DeleteArchiveAfter").IsChecked = settings.DeleteArchiveAfter;
   Find<RadioButton>("ModeAuto").IsChecked = settings.Mode == "Auto";
   Find<RadioButton>("ModeTorrent").IsChecked = settings.Mode == "Torrent";
   Find<RadioButton>("ModeHttp").IsChecked = settings.Mode == "Http";
   Find<TextBox>("UpdateUrlBox").Text = settings.UpdateUrl ?? "";
  }

  static string ResolveUpdateChannel(string configured,string clientConfig) {
   string channel=configured;
   if(String.IsNullOrWhiteSpace(channel) && File.Exists(clientConfig)) {
    var values=new JavaScriptSerializer().Deserialize<Dictionary<string,object>>(File.ReadAllText(clientConfig));
    object saved;
    if(values!=null && values.TryGetValue("UpdateUrl",out saved))channel=Convert.ToString(saved);
   }
   if(String.IsNullOrWhiteSpace(channel))channel=DefaultUpdateUrl;
   Uri uri;
   if(!Uri.TryCreate(channel.Trim(),UriKind.Absolute,out uri) || uri.Scheme!=Uri.UriSchemeHttps)
    throw new InvalidOperationException("The update channel must be an absolute HTTPS URL.");
   return uri.AbsoluteUri;
  }

  void SaveSettingsFromUi() {
   if (Find<RadioButton>("ModeTorrent").IsChecked == true) settings.Mode = "Torrent";
   else if (Find<RadioButton>("ModeHttp").IsChecked == true) settings.Mode = "Http";
   else settings.Mode = "Auto";
   settings.DeleteArchiveAfter = Find<CheckBox>("DeleteArchiveAfter").IsChecked == true;
   try {
    settings.UpdateUrl = ResolveUpdateChannel(Find<TextBox>("UpdateUrlBox").Text,System.IO.Path.Combine(ResolveInstallPath(),"Client","Mods","Launcher","update.json"));
    File.WriteAllText(System.IO.Path.Combine(root, "settings.json"), new JavaScriptSerializer().Serialize(settings));
    string pkg = ResolveInstallPath();
    string launcherUpdate = System.IO.Path.Combine(pkg, "Client", "Mods", "Launcher", "update.json");
    if (Directory.Exists(System.IO.Path.GetDirectoryName(launcherUpdate)))
     File.WriteAllText(launcherUpdate, new JavaScriptSerializer().Serialize(new { UpdateUrl = settings.UpdateUrl }));
    Text("PathsFeedback").Text = "Settings saved (" + settings.Mode + " mode active).";
   } catch (Exception ex) {
    Text("PathsFeedback").Text = ex.Message;
   }
   RefreshState();
  }

  string ResolveDownloadDir() {
   return System.IO.Path.IsPathRooted(settings.DownloadDirectory)
    ? System.IO.Path.GetFullPath(settings.DownloadDirectory)
    : System.IO.Path.GetFullPath(System.IO.Path.Combine(root, settings.DownloadDirectory));
  }

  string ResolveInstallPath() {
   if(original!=null)return original.ServerRoot;
   if (HasInstalledPayload(settings.InstalledPath)) return settings.InstalledPath;
   if (HasInstalledPayload(root)) return root;
   string parent = Directory.GetParent(root) != null ? Directory.GetParent(root).FullName : root;
   if (HasInstalledPayload(parent)) return parent;
   string baseRoot = RepackInstallation.IsPatchPayload(root) && Directory.GetParent(parent) != null
    ? Directory.GetParent(parent).FullName : root;
   string installBase = System.IO.Path.IsPathRooted(settings.InstallDirectory)
    ? System.IO.Path.GetFullPath(settings.InstallDirectory)
    : System.IO.Path.GetFullPath(System.IO.Path.Combine(baseRoot, settings.InstallDirectory));
   if (HasInstalledPayload(installBase)) return installBase;
   string expected = System.IO.Path.Combine(installBase, manifest.installFolder ?? "Aetherfall-0.98.14");
   if (HasInstalledPayload(expected)) return expected;
   if (Directory.Exists(installBase)) {
    string[] existing = Directory.GetDirectories(installBase, "Aetherfall-*").Where(HasInstalledPayload).ToArray();
    if (existing.Length == 1) return existing[0];
   }
   if (!String.IsNullOrWhiteSpace(settings.InstalledPath) && !RepackInstallation.IsPatchPayload(settings.InstalledPath)) return settings.InstalledPath;
   if (File.Exists(System.IO.Path.Combine(root, "REPACK.json")) && !RepackInstallation.IsPatchPayload(root)) return root;
   if (File.Exists(System.IO.Path.Combine(parent, "REPACK.json")) && !RepackInstallation.IsPatchPayload(parent)) return parent;
   return expected;
  }

  static bool HasInstalledPayload(string pkg) {
   return RepackInstallation.IsComplete(pkg);
  }

  bool IsInstalled() {
   if(original!=null)return true; // Explicit profile was validated at startup.
   string pkg = ResolveInstallPath();
   return !File.Exists(System.IO.Path.Combine(pkg, ".aetherfall-extracting")) &&
          HasInstalledPayload(pkg);
  }

  string InstalledVersion() {
   string pkg = ResolveInstallPath();
   string rel = original!=null?original.ReleaseFile:System.IO.Path.Combine(pkg, "release.json");
   if (File.Exists(rel)) {
    try {
     ReleaseJson r = new JavaScriptSerializer().Deserialize<ReleaseJson>(File.ReadAllText(rel));
     if (r != null && !String.IsNullOrWhiteSpace(r.Version)) return r.Version;
    } catch {}
   }
   return manifest.version ?? "0.98.14";
  }

  string FindCompleteLocalArchive() {
   if (!String.IsNullOrEmpty(customArchivePath) && File.Exists(customArchivePath)) return customArchivePath;
   ReleaseFile rf = (manifest.files != null && manifest.files.Count > 0) ? manifest.files[0] : null;
   string archiveName = rf != null ? rf.name : ("Aetherfall-" + (manifest.version ?? "0.98.14") + ".7z");
   long expectedBytes = rf != null ? rf.bytes : 40395288956L;
   string dlRoot = ResolveDownloadDir();
   foreach (string dir in new[] { dlRoot, root }) {
    string candidate = System.IO.Path.Combine(dir, archiveName);
    string partmap = candidate + ".partmap";
    string ariaCtrl = candidate + ".aria2";
    if (File.Exists(candidate) && !File.Exists(partmap) && !File.Exists(ariaCtrl) && new FileInfo(candidate).Length == expectedBytes)
     return candidate;
   }
   return null;
  }

  bool GetPartialDownloadProgress(out long doneBytes, out long totalBytes, out double pct) {
   doneBytes = 0;
   ReleaseFile rf = (manifest.files != null && manifest.files.Count > 0) ? manifest.files[0] : null;
   totalBytes = rf != null ? rf.bytes : 40395288956L;
   pct = 0;
   string archiveName = rf != null ? rf.name : ("Aetherfall-" + (manifest.version ?? "0.98.14") + ".7z");
   const int chunkSize = 8 * 1024 * 1024;
   int totalChunks = (int)((totalBytes + chunkSize - 1) / chunkSize);

   foreach (string dir in new[] { ResolveDownloadDir(), root }) {
    string arc = System.IO.Path.Combine(dir, archiveName);
    string map = arc + ".partmap";
    if (File.Exists(arc) && File.Exists(map)) {
     try {
      byte[] flags = File.ReadAllBytes(map);
      if (flags.Length == totalChunks) {
       for (int i = 0; i < totalChunks; i++) {
        if (flags[i] == 1) {
         doneBytes += Math.Min((long)chunkSize, totalBytes - (long)i * chunkSize);
        }
       }
       if (doneBytes > 0 && doneBytes < totalBytes) {
        pct = (doneBytes * 100.0) / totalBytes;
        return true;
       }
      }
     } catch {}
    }
   }
   return false;
  }

  void RefreshState(bool preserveStatus = false) {
   RefreshShareServerControls();
   RefreshMods();
   RefreshModsConfig();
   string pkg = ResolveInstallPath();
   string ver = InstalledVersion();
   bool installed = IsInstalled();
   Text("InstallPathLabel").Text = pkg;
   if(original!=null) {
    // Single dashboard: status, server control, quick links and PLAY.
    Text("ReleaseLabel").Text="  DEVELOPMENT HUB  ·  "+ver;
    Text("StatusListLabel").Text="SERVER STATUS";
    Text("PrimaryLabel").Text="PLAY";
    Text("LaunchCaption").Text="ORIGINAL CLIENT";
    Text("ServersEyebrow").Text="ORIGINAL INSTALLATION";
    Text("ServersTitle").Text="Dashboard";
    foreach(string name in new[]{"HubTab","ServersTab","PathsTab","OpenInstallFolder","UpdateNowBtn","VerifyFilesBtn","SelectArchiveBtn","BrowseInstall","UseExistingInstall"})Btn(name).Visibility=Visibility.Collapsed;
    foreach(string name in new[]{"HubPanel","ServersSubtitle","StatusBlock"})Find<FrameworkElement>(name).Visibility=Visibility.Collapsed;
    ((FrameworkElement)Find<Ellipse>("InstallDot").Parent).Visibility=Visibility.Collapsed;
    foreach(string name in new[]{"GameDotRow","ChatDotRow","QuickLinks"})Find<FrameworkElement>(name).Visibility=Visibility.Visible;
    Button websiteBtn=Btn("OpenWebsiteBtn");
    string websiteScript=original.WebsiteScriptPath();
    if(!String.IsNullOrWhiteSpace(websiteScript) && File.Exists(websiteScript)) {
     websiteBtn.ToolTip="Open Aetherfall Website ("+websiteScript+").";
     websiteBtn.Visibility=Visibility.Visible;
    } else {
     websiteBtn.ToolTip=null;
     websiteBtn.Visibility=Visibility.Collapsed;
    }
    return;
   }
   Text("ReleaseLabel").Text = "  REPACK HUB & AUTO-UPDATER  ·  " + ver;
   string localArc = FindCompleteLocalArchive();
   long partDone, partTotal; double partPct;
   bool hasPartial = GetPartialDownloadProgress(out partDone, out partTotal, out partPct);
   bool interruptedExtract = File.Exists(System.IO.Path.Combine(pkg, ".aetherfall-extracting"));

   if (installed) {
    Find<Ellipse>("InstallDot").Fill = Brush("#9CDEC3");
    Text("InstallBadge").Text = "Installed (v" + ver + ")";
    Text("PrimaryLabel").Text = "PLAY";
    Text("LaunchCaption").Text = "OPEN AETHERFALL GAME LAUNCHER";
    Text("HeroHeadline").Text = "Aetherfall " + ver + " is Installed.";
    Text("ArchiveSourceLabel").Text = "Click Update Repack to download required update packages while keeping your characters.";
    if (!busy && !preserveStatus) {
     Text("StatusBanner").Text = "READY TO PLAY";
     Text("StatusTitle").Text = "Ready for Atreia.";
     Text("StatusDetail").Text = "Use Server Control to start MariaDB & GameServer, or click PLAY to open the game launcher.";
    }
   } else {
    Find<Ellipse>("InstallDot").Fill = Brush("#E0B580");
    if (!busy) {
     if (localArc != null && interruptedExtract) {
      Text("InstallBadge").Text = "Extraction paused";
      Text("PrimaryLabel").Text = "RESUME";
      Text("LaunchCaption").Text = "RESUME UNPACKING REPACK (" + ver + ")";
      Text("ArchiveSourceLabel").Text = "Complete archive verified: " + localArc;
      if (!preserveStatus) {
       Text("StatusTitle").Text = "Extraction paused — Ready to resume.";
       Text("StatusDetail").Text = "Click RESUME to finish unpacking " + System.IO.Path.GetFileName(localArc) + " (no re-download needed).";
      }
     } else if (hasPartial) {
      string pctStr = partPct.ToString("0.0") + "%  (" + FormatGb(partDone) + " / " + FormatGb(partTotal) + ")";
      Text("InstallBadge").Text = "Paused (" + partPct.ToString("0.0") + "%)";
      Text("PrimaryLabel").Text = "RESUME";
      Text("LaunchCaption").Text = "RESUME DOWNLOAD WHERE YOU LEFT OFF";
      Text("ArchiveSourceLabel").Text = "Saved progress: " + FormatGb(partDone) + " of " + FormatGb(partTotal) + " on disk  ·  Mirrors: MEGA + Google Drive + Torrent";
      if (!preserveStatus) {
       Text("StatusTitle").Text = "Download paused at " + partPct.ToString("0.0") + "%";
       Text("StatusDetail").Text = "Click RESUME to continue downloading from " + FormatGb(partDone) + " / " + FormatGb(partTotal) + ".";
       SetProgress(partDone / (double)partTotal, pctStr, "⏸ Paused · Progress saved");
      }
     } else if (localArc != null) {
      Text("InstallBadge").Text = "Archive ready";
      Text("PrimaryLabel").Text = "INSTALL";
      Text("LaunchCaption").Text = "VERIFY & EXTRACT REPACK (" + ver + ")";
      Text("ArchiveSourceLabel").Text = "Complete archive ready: " + localArc;
      if (!preserveStatus) {
       Text("StatusTitle").Text = "Archive found — Ready to extract.";
       Text("StatusDetail").Text = "Click INSTALL to verify and extract " + System.IO.Path.GetFileName(localArc) + " into " + pkg;
      }
     } else {
      Text("InstallBadge").Text = "Not installed yet";
      Text("PrimaryLabel").Text = "INSTALL";
      Text("LaunchCaption").Text = "DOWNLOAD & EXTRACT REPACK (" + ver + ")";
      Text("ArchiveSourceLabel").Text = "Auto: Multi-Stream MEGA + Google Drive CDN + BitTorrent P2P";
      if (!preserveStatus) {
       Text("StatusTitle").Text = "Ready to download & install.";
       Text("StatusDetail").Text = "Click INSTALL to download Aetherfall " + ver + " (36.35 GB) with live speed & auto-resume.";
      }
     }
    }
   }
   if (!installed && !busy && !preserveStatus &&
       (RepackInstallation.IsPatchPayload(root) || File.Exists(System.IO.Path.Combine(pkg,"REPACK.json")))) {
    Text("InstallBadge").Text = RepackInstallation.IsPatchPayload(root) ? "Full base required" : "Installation incomplete";
    Text("HeroHeadline").Text = "Install or select the full repack.";
    Text("StatusBanner").Text = "FULL BASE REQUIRED";
    Text("StatusTitle").Text = "The full repack must be installed first.";
    Text("StatusDetail").Text = RepackInstallation.Problem(RepackInstallation.IsPatchPayload(root) ? root : pkg);
   }
  }

  void SwitchTab(string tab) {
   if(original!=null&&tab=="Languages")tab="Servers";
   if(tab=="Config") {
    OpenModsConfigWindow();
    return;
   }
   foreach (string name in new[] { "Hub", "Servers", "Config", "Mods", "Languages", "Paths" }) {
    Find<FrameworkElement>(name + "Panel").Visibility = name == tab ? Visibility.Visible : Visibility.Collapsed;
    Btn(name + "Tab").Background = Brush(name == tab ? "#B8252C4E" : "#00000000");
    Btn(name + "Tab").BorderBrush = Brush(name == tab ? "#749B8E6E" : "#00000000");
   }
   if(tab=="Mods")RefreshMods();
   if(tab=="Languages")RefreshLanguagePage();
   if(tab=="Servers" && !preview) RequestShareServerStatus();
  }

  void PickInstallFolder() {
   if (busy) return;
   var dlg = new SaveFileDialog {
    Title = "Choose where to place the Aetherfall folder",
    FileName = manifest.installFolder ?? "Aetherfall-0.98.14",
    Filter = "Folder|*.folder",
    CheckPathExists = true
   };
   if (dlg.ShowDialog() == true) {
    string parent = System.IO.Path.GetDirectoryName(dlg.FileName);
    if (!String.IsNullOrEmpty(parent)) {
     settings.InstallDirectory = parent;
     settings.InstalledPath = System.IO.Path.Combine(parent, manifest.installFolder ?? "Aetherfall-0.98.14");
     SaveSettingsFromUi();
    }
   }
  }

  void PickExistingInstallation() {
   if (busy || serverControlBusy || modControlBusy) return;
   var picker = new OpenFileDialog { Title="Select REPACK.json in your complete Aetherfall repack folder", Filter="Aetherfall repack (REPACK.json)|REPACK.json", CheckFileExists=true };
   if (picker.ShowDialog(window) != true) return;
   string package = System.IO.Path.GetDirectoryName(picker.FileName);
   string problem = RepackInstallation.Problem(package);
   if (problem != null) { SetBusy(false,"FULL BASE REQUIRED","Select a complete repack",problem);return; }
   settings.InstalledPath = package;
   SaveSettingsFromUi();
  }

  void PickLocalArchive() {
   if (busy) return;
   var dlg = new OpenFileDialog {
    Title = "Select downloaded Aetherfall .7z archive",
    Filter = "7-Zip Archive (*.7z;*.7z.001)|*.7z;*.7z.001|All Files (*.*)|*.*"
   };
   if (dlg.ShowDialog() == true) {
    customArchivePath = dlg.FileName;
    RefreshState();
   }
  }

  async Task PickAndApplyPatch() {
   if (busy || serverControlBusy || modControlBusy) return;
   var dlg = new OpenFileDialog {
    Title = "Select an Aetherfall update manifest or patch ZIP",
    Filter = "Aetherfall update (*.json;*.zip)|Aetherfall-Patch-*.json;Aetherfall-Patch-*.zip"
   };
   if (dlg.ShowDialog() == true) {
    await RunUpdate(dlg.FileName);
   }
  }

  async Task OnPrimaryAction() {
   if(serverControlBusy || modControlBusy)return;
   if(original!=null) {
    if(serverControlBusy)return;
    string launcher=System.IO.Path.Combine(original.ClientRoot,"Aetherfall Launcher.exe");
    Process.Start(new ProcessStartInfo(launcher){WorkingDirectory=original.ClientRoot,UseShellExecute=true});
    return;
   }
   if (busy) {
    if (downloadCts != null) {
     Text("StatusDetail").Text = "Pausing and saving exact resume position…";
     downloadCts.Cancel();
    }
    return;
   }
   if (IsInstalled()) {
    string launcherExe = System.IO.Path.Combine(ResolveInstallPath(), "Client", "Aetherfall Launcher.exe");
    if (File.Exists(launcherExe)) {
     Process.Start(new ProcessStartInfo(launcherExe) { WorkingDirectory = System.IO.Path.GetDirectoryName(launcherExe), UseShellExecute = true });
     return;
    }
   }
   await RunInstall();
  }

  void SetBusy(bool value, string banner, string title, string detail, bool allowPause = false) {
   busy = value;
   if (value) Text("UpdateTransferDetail").Visibility = Visibility.Collapsed;
   RefreshMods();
   RefreshShareServerControls();
   Btn("PrimaryBtn").IsEnabled = !value || allowPause;
   if (value && allowPause) {
    Text("PrimaryLabel").Text = "PAUSE";
   }
   Btn("UpdateNowBtn").IsEnabled = !value;
   Btn("VerifyFilesBtn").IsEnabled = !value;
   if (value && verifyCancel == null) ResetRepair();
   Btn("SelectArchiveBtn").IsEnabled = !value;
   Btn("BrowseInstall").IsEnabled = !value;
   Btn("UseExistingInstall").IsEnabled = !value;
   Text("StatusBanner").Text = banner;
   Text("StatusTitle").Text = title;
   Text("StatusDetail").Text = detail;
   if (!value) {
    Text("StageCount").Text = "";
   }
  }

  void SetProgress(double ratio, string percentText = null, string speedText = null) {
   double trackW = Find<Grid>("ProgressTrack").ActualWidth;
   if (trackW <= 10) trackW = 635;
   double clamped = Math.Max(0, Math.Min(1.0, ratio));
   double target = clamped * trackW;
   Border fill = Find<Border>("ProgressFill");
   fill.BeginAnimation(FrameworkElement.WidthProperty, null);
   fill.Width = target;
   if (percentText != null) Text("ProgressPercentLabel").Text = percentText;
   if (speedText != null) Text("StageCount").Text = speedText;
  }

  static string FormatGb(long bytes) {
   return (bytes / (1024.0 * 1024.0 * 1024.0)).ToString("0.00") + " GB";
  }

  static string FormatEta(double seconds) {
   if (double.IsNaN(seconds) || double.IsInfinity(seconds) || seconds <= 0 || seconds > 86400 * 3) return "calculating…";
   TimeSpan ts = TimeSpan.FromSeconds(seconds);
   if (ts.TotalHours >= 1) return string.Format("{0}h {1:00}m", (int)ts.TotalHours, ts.Minutes);
   return string.Format("{0:00}m {1:00}s", ts.Minutes, ts.Seconds);
  }

  static string FormatUpdateBytes(long bytes) {
   string[] units = { "B", "KB", "MB", "GB", "TB", "PB" };
   double value = Math.Max(0, bytes); int unit = 0;
   while (value >= 1024 && unit < units.Length - 1) { value /= 1024; unit++; }
   return value.ToString(unit == 0 ? "0" : "0.0") + " " + units[unit];
  }

  bool ApplyUpdaterLine(string line) {
   if (!line.StartsWith(UpdateTransfer.Prefix, StringComparison.Ordinal)) return false;
   UpdateProgress value;
   if (UpdateTransfer.TryParse(line, out value)) ApplyUpdaterProgress(value);
   return true;
  }

  void ApplyUpdaterProgress(UpdateProgress value) {
   string banner, title, counter = "";
   bool download = value.phase == "download" || value.phase == "setup" || value.phase == "manifest";
   switch (value.phase) {
    case "setup": banner = "UPDATING SETUP"; title = "Downloading the latest Setup…"; break;
    case "manifest": banner = "CHECKING FOR UPDATES"; title = "Downloading update information…"; break;
    case "checking": banner = "CHECKING INSTALLED FILES"; title = "Finding the files you need…"; break;
    case "checking-file": banner = "CHECKING FILE"; title = "Checking an installed file…"; break;
    case "cache": banner = "CHECKING SAVED DOWNLOADS"; title = "Reusing completed update packages…"; break;
    case "download": banner = "DOWNLOADING UPDATE"; title = value.total > 0 ? "Downloading required packages…" : "All required packages are available locally."; break;
    case "assemble": banner = "PREPARING UPDATE"; title = "Preparing updated files…"; break;
    case "extract": banner = "PREPARING UPDATE"; title = "Extracting the legacy patch…"; break;
    case "verify": banner = "VERIFYING UPDATE"; title = "Checking prepared files…"; break;
    case "backup": banner = "BACKING UP FILE"; title = "Saving the previous file…"; break;
    case "install": banner = "INSTALLING UPDATE"; title = "Installing updated files…"; break;
    case "remove": banner = "FINISHING UPDATE"; title = "Removing retired files…"; break;
    default: banner = "UPDATING REPACK"; title = "Updating files…"; break;
   }
   double ratio = value.total > 0 ? Math.Min(1.0, value.completed / (double)value.total) : 0;
   string percent = value.total > 0 ? (ratio * 100).ToString("0.0") + "%" : (value.phase == "download" ? "No download needed" : "Checking…");
   if (value.phase == "checking-file" || value.phase == "backup") percent += " of file";
   if (value.items > 0) counter = (value.phase == "download" || value.phase == "cache" || value.phase == "setup" || value.phase == "manifest" ? "Package " : "File ") + Math.Min(value.item, value.items) + " / " + value.items;
   Text("StatusBanner").Text = banner; Text("StatusTitle").Text = title;
   Text("StatusDetail").Text = download ? "Completed packages are saved for retry." : (String.IsNullOrEmpty(value.current) ? title : value.current);
   SetProgress(ratio, percent, counter);
   TextBlock stats = Text("UpdateTransferDetail");
   stats.Visibility = value.unit == "bytes" ? Visibility.Visible : Visibility.Collapsed;
   long remaining = Math.Max(0, value.total - value.completed);
   string detail = FormatUpdateBytes(value.completed) + " / " + FormatUpdateBytes(value.total);
   if (download) {
    double rate = Math.Max(0, value.bytesPerSecond);
    detail += "  ·  " + FormatUpdateBytes((long)Math.Min(rate, long.MaxValue)) + "/s  ·  " + FormatUpdateBytes(remaining) + " left";
    detail += "  ·  ETA " + (remaining == 0 ? "0s" : (rate > 0 ? FormatEta(remaining / rate) : "calculating…"));
   }
   stats.Text = detail;
  }

  void CleanStaleLocksAndProcesses(string archivePath, bool removeAria2Control) {
   try {
    string ariaPath = System.IO.Path.Combine(root, "bin", "aria2c.exe");
    foreach (var p in Process.GetProcessesByName("aria2c")) {
     try {
      string pFile = p.MainModule != null ? p.MainModule.FileName : "";
      if (String.IsNullOrEmpty(pFile) || pFile.Equals(ariaPath, StringComparison.OrdinalIgnoreCase)) {
       p.Kill();
       p.WaitForExit(1500);
      }
     } catch {
      try { p.Kill(); } catch {}
     }
    }
   } catch {}
   try {
    string lockFile = System.IO.Path.Combine(root, ".download.lock");
    if (File.Exists(lockFile)) File.Delete(lockFile);
   } catch {}
   if (removeAria2Control && !String.IsNullOrEmpty(archivePath)) {
    try {
     string ariaCtrl = archivePath + ".aria2";
     if (File.Exists(ariaCtrl)) File.Delete(ariaCtrl);
    } catch {}
   }
  }

  static string ResolveMirrorsUrl(string configured) {
   return String.IsNullOrWhiteSpace(configured) ? DefaultMirrorsUrl : configured.Trim();
  }

  static List<string> GetArchiveMirrors(ReleaseFile fileInfo, MirrorConfig mirrors) {
   var urls = new List<string>();
   if (mirrors.Files != null && mirrors.Files.ContainsKey(fileInfo.name) && mirrors.Files[fileInfo.name] != null) {
    foreach (string url in mirrors.Files[fileInfo.name]) {
     if (!String.IsNullOrWhiteSpace(url) && !urls.Contains(url.Trim())) urls.Add(url.Trim());
    }
   }
   if (mirrors.SharePages != null) {
    foreach (string url in mirrors.SharePages) {
     if (!String.IsNullOrWhiteSpace(url) && url.IndexOf("mega.nz", StringComparison.OrdinalIgnoreCase) >= 0 && !urls.Contains(url.Trim()))
      urls.Add(url.Trim());
    }
   }
   // Legacy 0.86 MEGA/Google Drive mirrors were removed; new installs use the 0.98.14 archive on the website.
   return urls;
  }

  MirrorConfig LoadMirrors() {
   JavaScriptSerializer js = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
   MirrorConfig cfg = new MirrorConfig();
   string localPath = System.IO.Path.Combine(root, "mirrors.json");
   if (File.Exists(localPath)) {
    try { cfg = js.Deserialize<MirrorConfig>(File.ReadAllText(localPath)) ?? cfg; } catch {}
   }
   try {
    using (var wc = new WebClient { Encoding = Encoding.UTF8 }) {
     wc.Headers.Add("User-Agent", "Mozilla/5.0");
     string raw = wc.DownloadString(ResolveMirrorsUrl(settings.MirrorsUrl));
     var remote = js.Deserialize<MirrorConfig>(raw);
     if (remote != null && remote.schema == 1 && remote.release == manifest.version) cfg = remote;
    }
   } catch {}
   return cfg;
  }

  static string ArchiveMirrorName(string url) {
   Uri uri;
   if (!Uri.TryCreate(url, UriKind.Absolute, out uri)) return "Download source";
   if (uri.Host.EndsWith("mega.nz", StringComparison.OrdinalIgnoreCase)) return "MEGA";
   if (uri.Host.IndexOf("google", StringComparison.OrdinalIgnoreCase) >= 0 || uri.Host == "drive.google.com") return "Google Drive";
   return uri.Host;
  }

  // Shared by every range worker and retained when the user clicks Resume.
  sealed class ArchiveMirrorRouting {
   readonly object sync = new object();
   readonly Dictionary<string, DateTime> blocked = new Dictionary<string, DateTime>();
   readonly Dictionary<string, string> errors = new Dictionary<string, string>();
   string preferred;
   public string Select(List<string> urls) {
    lock (sync) {
     var available = urls.Where(u => !blocked.ContainsKey(u) || blocked[u] <= DateTime.UtcNow).ToList();
     if (available.Contains(preferred)) return preferred;
     return available.FirstOrDefault();
    }
   }
   public void Succeeded(string url) {
    lock (sync) {
     if (!blocked.ContainsKey(url) || blocked[url] <= DateTime.UtcNow) { preferred = url; errors.Remove(url); }
    }
   }
   public void Failed(string url, string reason) {
    lock (sync) {
     blocked[url] = DateTime.UtcNow.AddMinutes(2);
     errors[url] = reason;
     if (preferred == url) preferred = null;
    }
   }
   public string Failure(List<string> urls) {
    lock (sync) return "No download source is available. " + String.Join("; ", urls.Select(u =>
     ArchiveMirrorName(u) + ": " + (errors.ContainsKey(u) ? errors[u] : "unavailable"))) +
     ". Progress saved. Wait two minutes before RESUME, or try Torrent mode.";
   }
  }

  sealed class MegaMirrorSpec {
   public string Handle;
   public byte[] AesKey;
   public byte[] Nonce;
   public string DirectUrl;
   public DateTime ResolvedAtUtc;
   public readonly object Sync = new object();
  }

  static MegaMirrorSpec ParseMegaUrl(string url) {
   if (String.IsNullOrWhiteSpace(url)) return null;
   Match m = Regex.Match(url, @"mega\.nz/(?:file/|#!)([A-Za-z0-9_-]+)[#!]([A-Za-z0-9_-]+)");
   if (!m.Success) return null;
   string handle = m.Groups[1].Value;
   string keyB64 = m.Groups[2].Value.Replace('-', '+').Replace('_', '/');
   switch (keyB64.Length % 4) {
    case 2: keyB64 += "=="; break;
    case 3: keyB64 += "="; break;
   }
   byte[] raw = Convert.FromBase64String(keyB64);
   if (raw.Length < 32) return null;
   byte[] aesKey = new byte[16];
   for (int i = 0; i < 16; i++) aesKey[i] = (byte)(raw[i] ^ raw[i + 16]);
   byte[] nonce = new byte[8];
   Buffer.BlockCopy(raw, 16, nonce, 0, 8);
   return new MegaMirrorSpec { Handle = handle, AesKey = aesKey, Nonce = nonce };
  }

  static string ResolveMegaDirectUrl(MegaMirrorSpec spec, bool forceRefresh) {
   lock (spec.Sync) {
    if (!forceRefresh && !String.IsNullOrEmpty(spec.DirectUrl) && (DateTime.UtcNow - spec.ResolvedAtUtc).TotalMinutes < 25)
     return spec.DirectUrl;
    using (var wc = new WebClient { Encoding = Encoding.UTF8 }) {
     wc.Headers.Add("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64)");
     string body = "[{\"a\":\"g\",\"g\":1,\"p\":\"" + spec.Handle + "\"}]";
     string resp = wc.UploadString("https://g.api.mega.co.nz/cs?id=" + Environment.TickCount, body);
     Match gm = Regex.Match(resp, "\"g\"\\s*:\\s*\"([^\"]+)\"");
     if (!gm.Success) {
      if (resp.Contains("-18") || resp.Contains("-17") || resp.Contains("-4"))
       throw new IOException("MEGA mirror temporarily rate-limited.");
      throw new IOException("MEGA API did not return a download URL.");
     }
     spec.DirectUrl = gm.Groups[1].Value.Replace("\\/", "/");
     spec.ResolvedAtUtc = DateTime.UtcNow;
     return spec.DirectUrl;
    }
   }
  }

  static void DecryptMegaChunkInPlace(byte[] buf, int len, byte[] aesKey, byte[] nonce, long byteOffset) {
   ulong blockCounter = (ulong)(byteOffset / 16);
   using (Aes aes = Aes.Create()) {
    aes.Mode = CipherMode.ECB;
    aes.Padding = PaddingMode.None;
    aes.Key = aesKey;
    using (ICryptoTransform enc = aes.CreateEncryptor()) {
     byte[] ctrBuf = new byte[65536];
     int offset = 0;
     while (offset < len) {
      int batch = Math.Min(65536, ((len - offset + 15) / 16) * 16);
      int blocks = batch / 16;
      for (int b = 0; b < blocks; b++) {
       int pos = b * 16;
       Buffer.BlockCopy(nonce, 0, ctrBuf, pos, 8);
       ulong c = blockCounter++;
       ctrBuf[pos + 8]  = (byte)(c >> 56);
       ctrBuf[pos + 9]  = (byte)(c >> 48);
       ctrBuf[pos + 10] = (byte)(c >> 40);
       ctrBuf[pos + 11] = (byte)(c >> 32);
       ctrBuf[pos + 12] = (byte)(c >> 24);
       ctrBuf[pos + 13] = (byte)(c >> 16);
       ctrBuf[pos + 14] = (byte)(c >> 8);
       ctrBuf[pos + 15] = (byte)c;
      }
      enc.TransformBlock(ctrBuf, 0, batch, ctrBuf, 0);
      int xorLen = Math.Min(batch, len - offset);
      for (int i = 0; i < xorLen; i++) {
       buf[offset + i] ^= ctrBuf[i];
      }
      offset += xorLen;
     }
    }
   }
  }

  async Task<string> DownloadArchiveBoundedRangesAsync(ReleaseFile fileInfo, List<string> rawMirrors, string destDir, CancellationToken ct) {
   Directory.CreateDirectory(destDir);
   string archivePath = System.IO.Path.Combine(destDir, fileInfo.name);
   string mapPath = archivePath + ".partmap";
   CleanStaleLocksAndProcesses(archivePath, true);

   long totalBytes = fileInfo.bytes;
   const int chunkSize = 8 * 1024 * 1024; // 8 MB per verified block
   int totalChunks = (int)((totalBytes + chunkSize - 1) / chunkSize);

   byte[] completed = new byte[totalChunks];
   if (File.Exists(archivePath) && File.Exists(mapPath)) {
    byte[] saved = File.ReadAllBytes(mapPath);
    if (saved.Length == totalChunks) {
     Array.Copy(saved, completed, totalChunks);
    } else {
     Array.Copy(saved, completed, Math.Min(saved.Length, totalChunks));
     File.WriteAllBytes(mapPath, completed);
    }
    using (var fs = new FileStream(archivePath, FileMode.OpenOrCreate, FileAccess.Write, FileShare.ReadWrite)) {
     if (fs.Length != totalBytes) fs.SetLength(totalBytes);
    }
   } else if (File.Exists(archivePath) && new FileInfo(archivePath).Length == totalBytes && !File.Exists(mapPath)) {
    return archivePath;
   } else {
    using (var fs = new FileStream(archivePath, FileMode.Create, FileAccess.Write, FileShare.ReadWrite)) {
     fs.SetLength(totalBytes);
    }
    File.WriteAllBytes(mapPath, completed);
   }

   var pending = new ConcurrentQueue<int>();
   long completedBytes = 0;
   for (int i = 0; i < totalChunks; i++) {
    long cLen = Math.Min((long)chunkSize, totalBytes - (long)i * chunkSize);
    if (completed[i] == 1) completedBytes += cLen;
    else pending.Enqueue(i);
   }

   if (pending.IsEmpty) {
    if (File.Exists(mapPath)) File.Delete(mapPath);
    return archivePath;
   }

   var mirrors = rawMirrors.Where(m => !String.IsNullOrWhiteSpace(m)).Select(m => m.Trim()).Distinct().ToList();
   var megaSpecs = new Dictionary<string, MegaMirrorSpec>(StringComparer.OrdinalIgnoreCase);
   foreach (string m in mirrors) {
    MegaMirrorSpec spec = ParseMegaUrl(m);
    if (spec != null) megaSpecs[m] = spec;
   }

   object diskLock = new object();
   long sessionBytes = 0;
   Stopwatch sw = Stopwatch.StartNew();
   long lastSampleBytes = 0;
   double lastSampleSec = 0;
   double smoothedMbps = 0;
   string activeMirrorName = "available sources";

   using (var uiTimer = new Timer(_ => {
    double nowSec = sw.Elapsed.TotalSeconds;
    long curSession = Interlocked.Read(ref sessionBytes);
    long curTotal = Interlocked.Read(ref completedBytes);
    double dt = nowSec - lastSampleSec;
    if (dt >= 0.45) {
     double instMbps = ((curSession - lastSampleBytes) / (1024.0 * 1024.0)) / dt;
     smoothedMbps = smoothedMbps <= 0.01 ? instMbps : (smoothedMbps * 0.65 + instMbps * 0.35);
     lastSampleBytes = curSession;
     lastSampleSec = nowSec;
    }
    double pct = (curTotal * 100.0) / totalBytes;
    long remain = Math.Max(0, totalBytes - curTotal);
    double etaSec = smoothedMbps > 0.05 ? (remain / (1024.0 * 1024.0)) / smoothedMbps : double.NaN;

    window.Dispatcher.BeginInvoke(new Action(() => {
     if (closed || !busy) return;
     string pctStr = pct.ToString("0.0") + "%  (" + FormatGb(curTotal) + " / " + FormatGb(totalBytes) + ")";
     string spdStr = "⚡ " + smoothedMbps.ToString("0.0") + " MB/s   ·   ETA " + FormatEta(etaSec);
     Text("InstallBadge").Text = "Downloading (" + pct.ToString("0.0") + "%)";
     Text("StatusTitle").Text = "Downloading Aetherfall " + manifest.version + " — " + pct.ToString("0.0") + "%";
     Text("StatusDetail").Text = "Downloaded " + FormatGb(curTotal) + " of " + FormatGb(totalBytes) + " via " + activeMirrorName + "  ·  Safe auto-resume active";
     SetProgress(curTotal / (double)totalBytes, pctStr, spdStr);
    }));
   }, null, 100, 250)) {

    int workers = 6;
    var tasks = new List<Task>();
    for (int w = 0; w < workers; w++) {
     int workerId = w;
     tasks.Add(Task.Run(async () => {
      byte[] chunkBuf = new byte[chunkSize];
      int chunkIdx;
      while (!ct.IsCancellationRequested && pending.TryDequeue(out chunkIdx)) {
       long start = (long)chunkIdx * chunkSize;
       long end = Math.Min(totalBytes - 1, start + chunkSize - 1);
       int expectedLen = (int)(end - start + 1);
       bool ok = false;

       for (int attempt = 0; attempt < mirrors.Count * 4 && !ct.IsCancellationRequested && !ok; attempt++) {
        string mirrorUrl = archiveMirrors.Select(mirrors);
        if (mirrorUrl == null) break;
        MegaMirrorSpec mega = megaSpecs.ContainsKey(mirrorUrl) ? megaSpecs[mirrorUrl] : null;
        int readInAttempt = 0;
        try {
         activeMirrorName = ArchiveMirrorName(mirrorUrl) + " (connecting)";
         HttpWebRequest req;
         if (mega != null) {
          string dlBase = ResolveMegaDirectUrl(mega, attempt >= mirrors.Count);
          req = (HttpWebRequest)WebRequest.Create(dlBase + "/" + start + "-" + end);
         } else {
          req = (HttpWebRequest)WebRequest.Create(mirrorUrl);
          req.AddRange(start, end);
         }
         req.UserAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36";
         req.Timeout = 30000;
         req.ReadWriteTimeout = 30000;

         using (var requestTimeout = CancellationTokenSource.CreateLinkedTokenSource(ct)) {
         requestTimeout.CancelAfter(30000);
         using (requestTimeout.Token.Register(() => { try { req.Abort(); } catch {} }))
         using (HttpWebResponse resp = (HttpWebResponse)await req.GetResponseAsync()) {
          if (resp.StatusCode != HttpStatusCode.PartialContent && resp.StatusCode != HttpStatusCode.OK)
           throw new IOException("HTTP " + (int)resp.StatusCode);
          if (resp.ContentType != null && resp.ContentType.IndexOf("text/html", StringComparison.OrdinalIgnoreCase) >= 0)
           throw new IOException("Quota or confirmation page returned instead of archive data");

          if (resp.ContentLength != expectedLen || (mega == null &&
              (resp.StatusCode != HttpStatusCode.PartialContent ||
               resp.Headers["Content-Range"] != "bytes " + start + "-" + end + "/" + totalBytes)))
           throw new IOException("Source did not return the requested archive range");

          activeMirrorName = ArchiveMirrorName(mirrorUrl);
          using (Stream netStream = resp.GetResponseStream()) {
           while (readInAttempt < expectedLen) {
            int r = await netStream.ReadAsync(chunkBuf, readInAttempt, expectedLen - readInAttempt, ct);
            if (r <= 0) break;
            readInAttempt += r;
            Interlocked.Add(ref completedBytes, r);
            Interlocked.Add(ref sessionBytes, r);
           }
          }
         }
         }
         if (readInAttempt != expectedLen)
          throw new IOException("Incomplete chunk stream.");

         if (mega != null) {
          DecryptMegaChunkInPlace(chunkBuf, expectedLen, mega.AesKey, mega.Nonce, start);
         }

         lock (diskLock) {
          using (FileStream afs = new FileStream(archivePath, FileMode.Open, FileAccess.Write, FileShare.ReadWrite)) {
           afs.Position = start;
           afs.Write(chunkBuf, 0, expectedLen);
           afs.Flush();
          }
          using (FileStream mfs = new FileStream(mapPath, FileMode.Open, FileAccess.Write, FileShare.ReadWrite)) {
           mfs.Position = chunkIdx;
           mfs.WriteByte(1);
           mfs.Flush(true);
          }
          completed[chunkIdx] = 1;
         }
         archiveMirrors.Succeeded(mirrorUrl);
         ok = true;
        } catch (Exception ex) {
         if (readInAttempt > 0) {
          Interlocked.Add(ref completedBytes, -readInAttempt);
          Interlocked.Add(ref sessionBytes, -readInAttempt);
         }
         if (ct.IsCancellationRequested) throw new OperationCanceledException(ct);
         var webError = ex as WebException;
         var errorResponse = webError == null ? null : webError.Response as HttpWebResponse;
         string reason = errorResponse == null ? ex.Message : "HTTP " + (int)errorResponse.StatusCode;
         if (errorResponse != null) errorResponse.Close();
         archiveMirrors.Failed(mirrorUrl, reason);
         activeMirrorName = "alternate sources (previous source failed)";
        }
        if (!ok) {
         await Task.Delay(600 * ((attempt / Math.Max(1, mirrors.Count)) + 1), ct);
        }
       }
       if (!ok) {
        pending.Enqueue(chunkIdx);
        throw new IOException(archiveMirrors.Failure(mirrors));
       }
      }
     }, ct));
    }
    await Task.WhenAll(tasks);
   }

   if (File.Exists(mapPath)) File.Delete(mapPath);
   return archivePath;
  }

  async Task<string> DownloadArchiveTorrentAsync(ReleaseFile fileInfo, MirrorConfig mirrors, string destDir, CancellationToken ct) {
   Directory.CreateDirectory(destDir);
   string archivePath = System.IO.Path.Combine(destDir, fileInfo.name);
   CleanStaleLocksAndProcesses(archivePath, false);

   string aria = System.IO.Path.Combine(root, "bin", "aria2c.exe");
   string torrent = System.IO.Path.Combine(root, manifest.torrentFile ?? "Aetherfall-0.98.14.torrent");
   if (!File.Exists(aria)) throw new FileNotFoundException("bin\\aria2c.exe is missing.");
   if (!File.Exists(torrent)) throw new FileNotFoundException("Torrent file is missing: " + torrent);

   string dhtFile = System.IO.Path.Combine(root, "dht.dat");
   if (!File.Exists(dhtFile)) {
    byte[] dhtBytes = new byte[56];
    dhtBytes[0] = 0xA1; dhtBytes[1] = 0xA2; dhtBytes[2] = 0x02; dhtBytes[7] = 0x03;
    using (var rng = RandomNumberGenerator.Create()) {
     byte[] nodeId = new byte[20];
     rng.GetBytes(nodeId);
     Array.Copy(nodeId, 0, dhtBytes, 24, 20);
    }
    File.WriteAllBytes(dhtFile, dhtBytes);
   }

   var args = new List<string> {
    "--no-conf=true",
    "--continue=true",
    "--allow-overwrite=true",
    "--auto-file-renaming=false",
    "--file-allocation=none",
    "--enable-dht=true",
    Quote("--dht-file-path=" + dhtFile),
    "--dht-entry-point=router.bittorrent.com:6881",
    "--enable-peer-exchange=true",
    "--bt-enable-lpd=true",
    "--seed-time=0",
    "--summary-interval=1",
    Quote("--dir=" + destDir),
    Quote("--torrent-file=" + torrent)
   };

   var psi = new ProcessStartInfo(aria, String.Join(" ", args)) {
    WorkingDirectory = root,
    UseShellExecute = false,
    CreateNoWindow = true,
    WindowStyle = ProcessWindowStyle.Hidden,
    RedirectStandardOutput = true,
    RedirectStandardError = true
   };

   using (var proc = new Process { StartInfo = psi }) {
    using (ct.Register(() => { try { if (!proc.HasExited) proc.Kill(); } catch {} })) {
     Action<string> parseLine = line => {
      if (String.IsNullOrWhiteSpace(line)) return;
      Match m = Regex.Match(line, @"\((\d{1,3})%\).*?CN:(\d+).*?(?:DL:([0-9.]+[KMG]i?B))?");
      if (m.Success) {
       int pct = 0; int.TryParse(m.Groups[1].Value, out pct);
       string cn = m.Groups[2].Value;
       string dl = m.Groups[3].Success && !String.IsNullOrEmpty(m.Groups[3].Value) ? (m.Groups[3].Value + "/s") : "0.0 MB/s";
       long approxBytes = (long)((pct / 100.0) * fileInfo.bytes);
       window.Dispatcher.BeginInvoke(new Action(() => {
        if (closed || !busy) return;
        string pctStr = pct + "%  (" + FormatGb(approxBytes) + " / " + FormatGb(fileInfo.bytes) + ")";
        Text("InstallBadge").Text = "Torrent (" + pct + "%)";
        Text("StatusTitle").Text = "Downloading via BitTorrent Swarm — " + pct + "%";
        Text("StatusDetail").Text = "Connected peers: " + cn + "  ·  Tip: Auto / Direct HTTPS mode uses MEGA + Google Drive CDN";
        SetProgress(Math.Max(0.01, pct / 100.0), pctStr, "⚡ " + dl + "  ·  Peers: " + cn);
       }));
      }
     };
     proc.OutputDataReceived += (s, e) => parseLine(e.Data);
     proc.ErrorDataReceived += (s, e) => parseLine(e.Data);
     proc.Start();
     proc.BeginOutputReadLine();
     proc.BeginErrorReadLine();
     await Task.Run(() => proc.WaitForExit());
     if (ct.IsCancellationRequested) throw new OperationCanceledException(ct);
     if (proc.ExitCode != 0) throw new IOException("BitTorrent download paused or no active seeders found. Switch to Auto / Direct HTTPS to download from MEGA.");
    }
   }
   return archivePath;
  }

  async Task VerifyArchiveSha256Async(string archivePath, string expectedHex, CancellationToken ct) {
   FileInfo fi = new FileInfo(archivePath);
   long total = fi.Length;
   string stampPath = archivePath + ".verified";
   string stampValue = total + ":" + fi.LastWriteTimeUtc.Ticks + ":" + expectedHex.ToLowerInvariant();
   if (File.Exists(stampPath)) {
    try {
     if (File.ReadAllText(stampPath).Trim() == stampValue) return;
    } catch {}
   }

   long processed = 0;
   Stopwatch sw = Stopwatch.StartNew();

   await Task.Run(() => {
    using (var sha = SHA256.Create())
    using (var fs = new FileStream(archivePath, FileMode.Open, FileAccess.Read, FileShare.Read, 4 * 1024 * 1024)) {
     byte[] buf = new byte[4 * 1024 * 1024];
     int read;
     long lastTick = 0;
     while ((read = fs.Read(buf, 0, buf.Length)) > 0) {
      ct.ThrowIfCancellationRequested();
      sha.TransformBlock(buf, 0, read, null, 0);
      processed += read;
      if (sw.ElapsedMilliseconds - lastTick >= 200 || processed == total) {
       lastTick = sw.ElapsedMilliseconds;
       double pct = (processed * 100.0) / total;
       double mbps = (processed / (1024.0 * 1024.0)) / Math.Max(0.1, sw.Elapsed.TotalSeconds);
       long pCopy = processed;
       window.Dispatcher.BeginInvoke(new Action(() => {
        Text("StatusTitle").Text = "Verifying SHA-256 Checksum — " + pct.ToString("0.0") + "%";
        Text("StatusDetail").Text = "Verified " + FormatGb(pCopy) + " of " + FormatGb(total);
        SetProgress(pCopy / (double)total, pct.ToString("0.0") + "%  (" + FormatGb(pCopy) + " / " + FormatGb(total) + ")", "🔍 " + mbps.ToString("0") + " MB/s");
       }));
      }
     }
     sha.TransformFinalBlock(new byte[0], 0, 0);
     string actual = BitConverter.ToString(sha.Hash).Replace("-", "").ToLowerInvariant();
     if (!String.Equals(actual, expectedHex.ToLowerInvariant(), StringComparison.OrdinalIgnoreCase))
      throw new InvalidDataException("SHA-256 mismatch on downloaded archive: expected " + expectedHex + ", got " + actual);
     try { File.WriteAllText(stampPath, stampValue); } catch {}
    }
   }, ct);
  }

  async Task ExtractArchiveWithProgressAsync(string archivePath, string installDir, CancellationToken ct) {
   string sevenZip = System.IO.Path.Combine(root, "bin", "7za.exe");
   if (!File.Exists(sevenZip)) throw new FileNotFoundException("bin\\7za.exe is missing.");
   Directory.CreateDirectory(installDir);
   string marker = System.IO.Path.Combine(installDir, ".aetherfall-extracting");
   File.WriteAllText(marker, DateTime.UtcNow.ToString("O"));

   var psi = new ProcessStartInfo(sevenZip, "x " + Quote(archivePath) + " -o" + Quote(installDir) + " -y -aoa -bsp1") {
    WorkingDirectory = root,
    UseShellExecute = false,
    CreateNoWindow = true,
    WindowStyle = ProcessWindowStyle.Hidden,
    RedirectStandardOutput = true,
    RedirectStandardError = true
   };

   Stopwatch sw = Stopwatch.StartNew();
   using (var proc = new Process { StartInfo = psi }) {
    using (ct.Register(() => { try { if (!proc.HasExited) proc.Kill(); } catch {} })) {
     proc.OutputDataReceived += (s, e) => {
      if (String.IsNullOrWhiteSpace(e.Data)) return;
      Match m = Regex.Match(e.Data, @"(\d{1,3})%");
      if (m.Success) {
       int p;
       if (int.TryParse(m.Groups[1].Value, out p)) {
        window.Dispatcher.BeginInvoke(new Action(() => {
         Text("StatusTitle").Text = "Extracting Aion Aetherfall — " + p + "%";
         Text("StatusDetail").Text = "Unpacking 197,739 files into " + installDir;
         SetProgress(p / 100.0, p + "% Extracted", "📦 Extracting (" + (int)sw.Elapsed.TotalSeconds + "s)");
        }));
       }
      }
     };
     proc.Start();
     proc.BeginOutputReadLine();
     proc.BeginErrorReadLine();
     await Task.Run(() => proc.WaitForExit());
     if (ct.IsCancellationRequested) throw new OperationCanceledException(ct);
     if (proc.ExitCode != 0) throw new InvalidOperationException("7-Zip extraction stopped with exit code " + proc.ExitCode);
    }
   }
   if (!HasInstalledPayload(installDir)) throw new InvalidDataException("The full base extraction is incomplete. Keep the archive and click RESUME. " + RepackInstallation.Problem(installDir));
   if (File.Exists(marker)) File.Delete(marker);
  }

  async Task RunInstall() {
   if (IsInstalled()) { RefreshState(); return; }
   SaveSettingsFromUi();
   string pkg = ResolveInstallPath();
   // Never unpack an old base over a player's partial/newer installation or DB.
   // Only this installer's own interrupted extraction can resume in place.
   if (RepackInstallation.IsPatchPayload(pkg) ||
       (Directory.Exists(pkg) && Directory.EnumerateFileSystemEntries(pkg).Any() &&
        !File.Exists(System.IO.Path.Combine(pkg,".aetherfall-extracting")))) {
    SetBusy(false,"CHOOSE INSTALL FOLDER","Your existing files have been kept",
     "Choose an empty folder with Change Folder, or select a complete installation with Use Existing Repack. The full base cannot be unpacked over this folder.");
    SwitchTab("Hub");
    return;
   }
   ReleaseFile rf = (manifest.files != null && manifest.files.Count > 0) ? manifest.files[0] : new ReleaseFile {
    name = BaseArchiveName,
    bytes = BaseArchiveBytes,
    sha256 = BaseArchiveSha256
   };
   string partialArchive = System.IO.Path.Combine(ResolveDownloadDir(), rf.name);
   long archiveOnDisk = File.Exists(partialArchive) ? new FileInfo(partialArchive).Length : 0;
   long missingArchive = FindCompleteLocalArchive() != null ? 0 : Math.Max(0, rf.bytes - archiveOnDisk);
   SpacePlan space = InstallSpace.Plan(InstallSpace.Read(ResolveDownloadDir()), InstallSpace.Read(pkg), missingArchive, archiveOnDisk > 0, Math.Max(manifest.installedBytes, rf.bytes));
   if (space.Problem != null) {
    SetBusy(false, "NOT ENOUGH SPACE", "Choose a drive with more room", space.Problem);
    SwitchTab("Hub");
    return;
   }
   if (space.MoveDownloads) {
    settings.DownloadDirectory = System.IO.Path.Combine(System.IO.Path.GetDirectoryName(pkg) ?? pkg, "Downloads");
    File.WriteAllText(System.IO.Path.Combine(root, "settings.json"), new JavaScriptSerializer().Serialize(settings));
   }
   string dlDir = ResolveDownloadDir();

   downloadCts = new CancellationTokenSource();
   long partDone, partTotal; double partPct;
   if (GetPartialDownloadProgress(out partDone, out partTotal, out partPct)) {
    SetBusy(true, "RESUMING AETHERFALL", "Resuming from " + partPct.ToString("0.0") + "%…", "Connecting to high-speed mirror at " + FormatGb(partDone) + " / " + FormatGb(partTotal) + "…", true);
    SetProgress(partDone / (double)partTotal, partPct.ToString("0.0") + "%  (" + FormatGb(partDone) + " / " + FormatGb(partTotal) + ")", "Connecting…");
   } else {
    SetBusy(true, "INSTALLING AETHERFALL", "Preparing download…", "Connecting to mirror…", true);
    SetProgress(0.01, "0.0%  (0.00 GB / " + FormatGb(rf.bytes) + ")", "Connecting…");
   }

   try {
    await EnsureInstallToolsAsync(downloadCts.Token);
    string archivePath = FindCompleteLocalArchive();
    if (archivePath == null) {
     MirrorConfig mirrors = await Task.Run(() => LoadMirrors());
     var mirrorList = GetArchiveMirrors(rf, mirrors);

     if (settings.Mode != "Torrent" && mirrorList.Count > 0) {
      archivePath = await DownloadArchiveBoundedRangesAsync(rf, mirrorList, dlDir, downloadCts.Token);
     } else {
      archivePath = await DownloadArchiveTorrentAsync(rf, mirrors, dlDir, downloadCts.Token);
     }
    }

    if (!IsInstalled()) {
     await VerifyArchiveSha256Async(archivePath, rf.sha256, downloadCts.Token);
     await ExtractArchiveWithProgressAsync(archivePath, pkg, downloadCts.Token);
    }
    if (!IsInstalled()) throw new InvalidDataException("Extraction ended but required base files are missing. The archive has been kept; choose Resume to finish extraction. " + RepackInstallation.Problem(pkg));
    settings.InstalledPath = pkg;
    File.WriteAllText(System.IO.Path.Combine(root, "settings.json"),new JavaScriptSerializer().Serialize(settings));

    try {
     string selfExe = Process.GetCurrentProcess().MainModule.FileName;
     File.Copy(selfExe, System.IO.Path.Combine(pkg, "Aetherfall Hub.exe"), true);
     string updScript = System.IO.Path.Combine(root, "bin", "Update-Repack.ps1");
     if (File.Exists(updScript)) File.Copy(updScript, System.IO.Path.Combine(pkg, "Control", "Update-Repack.ps1"), true);
    } catch {}

    if (Find<CheckBox>("DeleteArchiveAfter").IsChecked == true && archivePath != null && File.Exists(archivePath)) {
     try { File.Delete(archivePath); } catch {}
    }

    SetBusy(false, "BASE INSTALLED", "Checking the installed base for updates...", "The Hub will now apply the current cumulative update.");
    RefreshState();
    await RunUpdate(null);
   } catch (OperationCanceledException) {
    SetBusy(false, "DOWNLOAD PAUSED", "Download paused — Progress saved.", "Click RESUME anytime to continue from the exact chunk where you left off.");
    RefreshState();
   } catch (Exception ex) {
    SetBusy(false, "ACTION NEEDED", "Download paused", ex.Message);
    RefreshState(true);
   } finally {
    downloadCts = null;
   }
  }

  static string ComputeFileSha256(string path) {
   using (var sha = SHA256.Create())
   using (var fs = File.OpenRead(path)) {
    return BitConverter.ToString(sha.ComputeHash(fs)).Replace("-", "").ToLowerInvariant();
   }
  }

  async Task EnsureInstallToolsAsync(CancellationToken cancel) {
   if (File.Exists(System.IO.Path.Combine(root,"bin","7za.exe")) &&
       (settings.Mode != "Torrent" || File.Exists(System.IO.Path.Combine(root,"bin","aria2c.exe")))) return;
   SetBusy(true,"PREPARING FULL INSTALL","Preparing the complete installer…",
    "Downloading verified setup tools. Your existing repack files are kept.",true);
   Action<UpdateProgress> progress = value => window.Dispatcher.BeginInvoke(new Action(() => ApplyUpdaterProgress(value)));
   UpdateTransfer.ProgressChanged += progress;
   try {
    await Task.Run(() => {
     LatestUpdateManifest latest;
     using (var web = new WebClient { Encoding=Encoding.UTF8 })
      latest = new JavaScriptSerializer().Deserialize<LatestUpdateManifest>(web.DownloadString(settings.UpdateUrl));
     if (latest == null || latest.schema != 1 || String.IsNullOrWhiteSpace(latest.downloaderSha256) ||
         !Regex.IsMatch(latest.downloaderSha256,@"\A[0-9a-fA-F]{64}\z") || latest.downloaderBytes <= 0 || latest.downloaderBytes > 64L*1024*1024)
      throw new InvalidDataException("Download Aetherfall 0.98.14 Full Repack from https://aetherfall-website.vercel.app/download, extract it with 7-Zip, and run Aetherfall Hub.exe / Setup.exe -> Update Repack.");
     string cache = System.IO.Path.Combine(ResolveDownloadDir(),"Setup-"+latest.downloaderSha256.ToLowerInvariant()+".zip");
     Directory.CreateDirectory(System.IO.Path.GetDirectoryName(cache));
     UpdateTransfer.DownloadResumable(latest.downloaderUrl,cache,latest.downloaderBytes,latest.downloaderSha256,cancel);
     using (var zip = System.IO.Compression.ZipFile.OpenRead(cache)) {
      // Copy only pinned installer support. Never import settings, game data or EXEs.
      foreach (string name in new[]{"bin/7za.exe","bin/aria2c.exe","bin/SHA256.json","release-manifest.json","mirrors.json"}) {
       cancel.ThrowIfCancellationRequested();
       var entry = zip.GetEntry(name);
       if (entry == null) throw new InvalidDataException("The complete installer is missing " + name);
       string destination = System.IO.Path.Combine(root,name);
       if (File.Exists(destination)) continue;
       Directory.CreateDirectory(System.IO.Path.GetDirectoryName(destination));
       string temporary=destination+".new";
       using(var input=entry.Open()) using(var output=new FileStream(temporary,FileMode.Create)) input.CopyTo(output);
       File.Move(temporary,destination);
      }
      // Retain redistribution notices alongside the tools, including the torrent.
      var pinned = new JavaScriptSerializer().Deserialize<ReleaseManifest>(File.ReadAllText(System.IO.Path.Combine(root,"release-manifest.json")));
      foreach (var entry in zip.Entries.Where(e=>e.FullName.StartsWith("licenses/",StringComparison.Ordinal) || e.FullName==pinned.torrentFile)) {
       if (entry.FullName.EndsWith("/",StringComparison.Ordinal)) continue;
       string destination=System.IO.Path.GetFullPath(System.IO.Path.Combine(root,entry.FullName));
       if (!destination.StartsWith(root+System.IO.Path.DirectorySeparatorChar,StringComparison.OrdinalIgnoreCase)) throw new InvalidDataException("Invalid installer support path.");
       if (File.Exists(destination)) continue;
       Directory.CreateDirectory(System.IO.Path.GetDirectoryName(destination));
       string temporary=destination+".new";
       using(var input=entry.Open()) using(var output=new FileStream(temporary,FileMode.Create)) input.CopyTo(output);
       File.Move(temporary,destination);
      }
     }
    },cancel);
   } finally { UpdateTransfer.ProgressChanged -= progress; }
  }

  async Task<bool> CheckAndApplyLauncherSelfUpdateAsync() {
   if (String.IsNullOrWhiteSpace(settings.UpdateUrl)) return false;
   return await Task.Run(() => {
    try {
     JavaScriptSerializer js = new JavaScriptSerializer { MaxJsonLength = int.MaxValue };
     using (var wc = new WebClient { Encoding = Encoding.UTF8 }) {
      wc.Headers.Add("User-Agent", "Mozilla/5.0");
      if (!String.IsNullOrWhiteSpace(settings.MirrorsUrl)) {
       try {
        string mRaw = wc.DownloadString(settings.MirrorsUrl + "?t=" + Environment.TickCount);
        var remoteM = js.Deserialize<MirrorConfig>(mRaw);
        if (remoteM != null && remoteM.schema == 1) {
         File.WriteAllText(System.IO.Path.Combine(root, "mirrors.json"), mRaw, new UTF8Encoding(false));
        }
       } catch {}
      }
      string raw = wc.DownloadString(settings.UpdateUrl + "?t=" + Environment.TickCount);
      var latest = js.Deserialize<LatestUpdateManifest>(raw);
      if (latest == null || latest.schema != 1) throw new InvalidDataException("Unsupported update channel.");
      if (String.IsNullOrWhiteSpace(latest.setupExeUrl) || String.IsNullOrWhiteSpace(latest.setupExeSha256)) {
       if (latest.patchFormat == "chunked-v1") throw new InvalidDataException("The update channel is missing the launcher upgrade required for this patch.");
       return false; // Preserve older private channels using legacy ZIP patches.
      }
      string selfExe = Process.GetCurrentProcess().MainModule.FileName;
      string currentSha = ComputeFileSha256(selfExe);
      if (String.Equals(currentSha, latest.setupExeSha256.Trim(), StringComparison.OrdinalIgnoreCase))
       return false;
      Version currentVersion = new Version(FileVersionInfo.GetVersionInfo(selfExe).FileVersion);
      Version offeredVersion = null;
      // Older private channels can omit the build version; verify the EXE below.
      if (!String.IsNullOrWhiteSpace(latest.setupVersion) && !Version.TryParse(latest.setupVersion, out offeredVersion))
       throw new InvalidDataException("Invalid published launcher build version.");
      if (offeredVersion != null && offeredVersion <= currentVersion) return false;

      string tempNew = selfExe + ".new";
      string tempOld = selfExe + ".old";
      if (File.Exists(tempNew)) File.Delete(tempNew);
      Action<UpdateProgress> progress = value => window.Dispatcher.BeginInvoke(new Action(() => ApplyUpdaterProgress(value)));
      UpdateTransfer.ProgressChanged += progress;
      try { UpdateTransfer.Download(latest.setupExeUrl, tempNew, latest.setupExeBytes, latest.setupExeSha256, "setup", 0, latest.setupExeBytes, 1, 1); }
      finally { UpdateTransfer.ProgressChanged -= progress; }
      string downloadedSha = ComputeFileSha256(tempNew);
      if (!String.Equals(downloadedSha, latest.setupExeSha256.Trim(), StringComparison.OrdinalIgnoreCase)) {
       File.Delete(tempNew);
       throw new InvalidDataException("Downloaded launcher update checksum mismatch.");
      }
      Version downloadedVersion;
      if (!Version.TryParse(FileVersionInfo.GetVersionInfo(tempNew).FileVersion, out downloadedVersion)
          || downloadedVersion <= currentVersion || (offeredVersion != null && downloadedVersion != offeredVersion)) {
       File.Delete(tempNew);
       throw new InvalidDataException("The downloaded launcher build differs from its update channel.");
      }
      if (File.Exists(tempOld)) File.Delete(tempOld);
      File.Move(selfExe, tempOld);
      try { File.Move(tempNew, selfExe); }
      catch { File.Move(tempOld, selfExe); throw; }
      try {
       string pkg = ResolveInstallPath();
       if (HasInstalledPayload(pkg)) File.Copy(selfExe, System.IO.Path.Combine(pkg, "Aetherfall Hub.exe"), true);
      } catch {}
      return true;
     }
    } catch (Exception error) {
     throw new InvalidOperationException("The launcher upgrade could not finish. Retry Update Repack; the installed game has not been updated. " + error.Message, error);
    }
   });
  }

  async Task<bool> RunUpdate(string chosenZip, string repairList = null) {
   if(serverControlBusy || modControlBusy)return false;
   SetBusy(true, "CHECKING FOR UPDATES", "Checking launcher & repack updates…", "Contacting GitHub update channel…");
   Text("UpdateTransferDetail").Visibility = Visibility.Collapsed;
   SetProgress(0, "Checking…", "Update Channel");

   if (String.IsNullOrEmpty(chosenZip) && repairList == null) {
    bool selfUpdated;
    try { selfUpdated = await CheckAndApplyLauncherSelfUpdateAsync(); }
    catch (Exception error) {
     SetBusy(false, "UPDATE PAUSED", "The launcher must update first", error.Message);
     return false;
    }
    if (selfUpdated) {
     SetProgress(1.0, "100%", "✨ Restarting Launcher");
     SetBusy(false, "LAUNCHER UPDATED", "Restarting updated Aetherfall Setup…", "Launching new version now…");
     string selfExe = Process.GetCurrentProcess().MainModule.FileName;
     Process.Start(new ProcessStartInfo(selfExe, "--continue-update") { WorkingDirectory = root, UseShellExecute = true });
     window.Close();
     return false;
    }
   }

   string pkg = ResolveInstallPath();
   if (!IsInstalled()) {
    SetProgress(0, "Base required", "Full repack installation");
    SetBusy(false, "FULL BASE REQUIRED", "Install or select the full repack first",
     RepackInstallation.IsPatchPayload(root) ? RepackInstallation.Problem(root) : RepackInstallation.Problem(pkg));
    RefreshState(true);
    SwitchTab("Hub");
    return false;
   }
   // Carry the maintained updater with Setup, including for users on an older repack.
   string updScript = System.IO.Path.Combine(pkg, "Control", "Update-Repack.ps1");
   try {
    foreach (string name in new[] { "RepackInstallation.cs", "UpdateTransfer.cs", "Update-Repack.ps1" }) {
     using (var source = Assembly.GetExecutingAssembly().GetManifestResourceStream("Aetherfall." + name))
     using (var destination = File.Create(System.IO.Path.Combine(pkg, "Control", name))) source.CopyTo(destination);
    }
   } catch (Exception ex) {
    SetBusy(false, "UPDATE PAUSED", "Could not prepare the updater", ex.Message);
    return false;
   }

   SetBusy(true, repairList != null ? "REPAIRING FILES" : "UPDATING REPACK", "Checking installed files…", "Downloading required update chunks and backing up replaced files…");
   SetProgress(0, "Checking…", "Repack Update");
   try {
    string args = "-PackagePath " + Quote(pkg);
    if (!String.IsNullOrEmpty(chosenZip)) args += " -PatchFile " + Quote(chosenZip);
    if (repairList != null) args += " -RepairList " + Quote(repairList);
    if (!String.IsNullOrWhiteSpace(settings.UpdateUrl)) args += " -UpdateUrl " + Quote(settings.UpdateUrl);
    string lastLine = "", firstError = "";
    string logPath = System.IO.Path.Combine(pkg, "Control", "Logs", "update-latest.log");
    Directory.CreateDirectory(System.IO.Path.GetDirectoryName(logPath));
    File.WriteAllText(logPath, DateTime.Now.ToString("s") + " Update started" + Environment.NewLine);
    int code = await RunPowerShell(updScript, args, line => {
     if (!String.IsNullOrWhiteSpace(line)) {
      if (ApplyUpdaterLine(line)) return;
      lastLine = line; Text("StatusDetail").Text = line;
      File.AppendAllText(logPath, line + Environment.NewLine);
      if (line.StartsWith("UPDATE ERROR: ")) firstError = line;
     }
    }, line => { if (String.IsNullOrWhiteSpace(firstError)) firstError = line; });
    if (code != 0) throw new InvalidOperationException(firstError.Length > 0 ? firstError : (lastLine.Length > 0 ? lastLine : "Update stopped."));
    if (!IsInstalled()) throw new InvalidDataException(RepackInstallation.Problem(pkg) ?? "The base extraction has not finished.");
    SetProgress(1.0, "100%", "✅ Up to date");
    Text("UpdateTransferDetail").Visibility = Visibility.Collapsed;
    SetBusy(false, "UPDATE COMPLETE", "Repack is up to date", lastLine);
    RefreshState(true);
    return true;
   } catch (Exception ex) {
    SetBusy(false, "UPDATE PAUSED", "Could not complete update", ex.Message);
    RefreshState(true);
    return false;
   }
  }

  async Task RunServerControl(string action) {
   if(serverControlBusy || busy || modControlBusy) {
    Text("ServerControlFeedback").Text="Another Hub operation is still running. Wait for it to finish, then try again.";
    return;
   }
   if(original!=null) { await RunOriginalControl(action);return; }
   string pkg = ResolveInstallPath();
   if (!File.Exists(System.IO.Path.Combine(pkg, "REPACK.json"))) {
    Text("ServerControlFeedback").Text = "Install the repack first.";
    return;
   }
   if (action.StartsWith("Start",StringComparison.Ordinal) && !IsInstalled()) {
    Text("ServerControlFeedback").Text = RepackInstallation.IsPatchPayload(root) ? RepackInstallation.Problem(root) : RepackInstallation.Problem(pkg);
    SetBusy(false,"FULL BASE REQUIRED","Install or select the full repack first",Text("ServerControlFeedback").Text);
    SwitchTab("Hub");
    return;
   }
   serverControlBusy=true;
   RefreshMods();
   string[] controls={"StartAllServerBtn","StartDbOnlyBtn","StartGsOnlyBtn","StopAllServerBtn","StopGsBtn","StopLsBtn","StopChatBtn","PrimaryBtn","UpdateNowBtn","ApplyPatchFileBtn","BrowseInstall"};
   foreach(string name in controls)Btn(name).IsEnabled=false;
   try {
    if(action=="GameServer" || action=="LoginServer" || action=="ChatServer") {
     Text("ServerControlFeedback").Text="Stopping "+action+"…";
     string result=await Task.Run(()=>ServerControl.Stop(pkg,action,line=>window.Dispatcher.BeginInvoke(new Action(()=>Text("ServerControlFeedback").Text=line))));
     Text("ServerControlFeedback").Text=result;
     await PollPorts();return;
    }
    Text("ServerControlFeedback").Text = "Running " + action + "…";
    // Each stage must succeed before the next starts. A thrown script error is
    // reported by its first stderr line (the message itself, not the trailer).
    Func<string, Task<bool>> stage = async script => {
     string firstError = null;
     int code = await RunPowerShell(System.IO.Path.Combine(pkg, "Control", script), "", line => {
      if (!String.IsNullOrWhiteSpace(line)) Text("ServerControlFeedback").Text = line;
     }, line => {
      if (firstError == null && !String.IsNullOrWhiteSpace(line)) firstError = line.Trim();
     });
     if (code == 0) return true;
     Text("ServerControlFeedback").Text = firstError ?? (script + " stopped with exit code " + code + ".");
     return false;
    };
    bool ok = true;
    if (action == "StartAll" || action == "StartDb") ok = await stage("Start-Database.ps1");
    if (ok && (action == "StartAll" || action == "StartGs")) ok = await stage("Start-Servers.ps1");
    if (action == "StopDb") ok = await stage("Stop-Database.ps1");
    await PollPorts();
   } catch (Exception ex) {
    Text("ServerControlFeedback").Text = ex.Message;
   } finally {
    serverControlBusy=false;
    RefreshMods();
    foreach(string name in controls)Btn(name).IsEnabled=true;
   }
  }

  async Task RunOriginalControl(string action) {
   serverControlBusy=true;
   string[] controls={"StartAllServerBtn","StartDbOnlyBtn","StartGsOnlyBtn","StopGsBtn","StopLsBtn","StopChatBtn","StopAllServerBtn","PrimaryBtn"};
   foreach(string name in controls)Btn(name).IsEnabled=false;
   try {
    Text("ServerControlFeedback").Text="Running "+action+" for the original installation…";
    if(action=="GameServer" || action=="LoginServer" || action=="ChatServer") {
     Text("ServerControlFeedback").Text=await Task.Run(()=>ServerControl.StopOriginal(original.ServerRoot,original.JavaHome,action,
      line=>window.Dispatcher.BeginInvoke(new Action(()=>Text("ServerControlFeedback").Text=line))));
    } else if(action=="StopDb") {
     Text("ServerControlFeedback").Text=await original.StopDatabase();
    } else {
     if(action=="StartAll" || action=="StartDb")await original.StartDatabase();
     if(action=="StartAll" || action=="StartGs")await original.StartServers();
     Text("ServerControlFeedback").Text=action=="StartDb"?"Original database is ready.":"Original servers are starting; follow startup in their consoles.";
    }
    await PollPorts();
   } catch(Exception ex) { Text("ServerControlFeedback").Text=ex.Message; }
   finally {
    serverControlBusy=false;
    foreach(string name in controls)Btn(name).IsEnabled=true;
   }
  }

  // Completion is the PowerShell process exit, never pipe end-of-file. Control
  // scripts launch long-running programs: Start-Database.ps1 starts mysqld via
  // a redirected Start-Process, which inherits every inheritable handle,
  // including these output pipes. Parameterless WaitForExit() also waits for
  // pipe EOF, i.e. until the database itself stops, so Setup stayed busy and
  // the next stage (Start-Servers) never ran. Output written before exit is
  // drained for a bounded period; then reading stops.
  async Task<int> RunPowerShell(string scriptPath, string extraArgs, Action<string> onLine, Action<string> onErrorLine = null) {
   string ps = System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
   string fullArgs = "-NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File " + Quote(scriptPath) + " " + extraArgs;
   var psi = new ProcessStartInfo(ps, fullArgs) {
    WorkingDirectory = System.IO.Path.GetDirectoryName(scriptPath),
    UseShellExecute = false,
    CreateNoWindow = true,
    WindowStyle = ProcessWindowStyle.Hidden,
    RedirectStandardOutput = true,
    RedirectStandardError = true
   };
   var outEof = new TaskCompletionSource<bool>();
   var errEof = new TaskCompletionSource<bool>();
   var proc = new Process { StartInfo = psi };
   proc.OutputDataReceived += (s, e) => {
    if (e.Data == null) { outEof.TrySetResult(true); return; }
    window.Dispatcher.BeginInvoke(new Action(() => onLine(e.Data)));
   };
   proc.ErrorDataReceived += (s, e) => {
    if (e.Data == null) { errEof.TrySetResult(true); return; }
    window.Dispatcher.BeginInvoke(new Action(() => { if (onErrorLine != null) onErrorLine(e.Data); onLine(e.Data); }));
   };
   try {
    proc.Start();
    proc.BeginOutputReadLine();
    proc.BeginErrorReadLine();
    // Timed waits observe only the process handle (no stream EOF wait).
    await Task.Run(() => { while (!proc.WaitForExit(250)) { } });
    await Task.WhenAny(Task.WhenAll(outEof.Task, errEof.Task), Task.Delay(1500));
    return proc.ExitCode;
   } finally {
    try { proc.CancelOutputRead(); } catch {}
    try { proc.CancelErrorRead(); } catch {}
    // A daemon may still hold the pipe's write end; release off the UI thread.
    Task release = Task.Run(() => { try { proc.Dispose(); } catch {} });
   }
  }

  async Task PollPorts() {
   if (closed) return;
   ServerPortSet ports = ResolveEffectiveServerPorts();
   bool dbUp = false, gsUp = false, gameUp = false, chatUp = false;
   await Task.Run(() => {
    try {
     var listeners = IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners();
     dbUp = listeners.Any(p => p.Port == ports.DatabasePort);
     gsUp = listeners.Any(p => p.Port == ports.LoginClient);
     if (original != null) {
      gameUp = listeners.Any(p => p.Port == ports.GameClient);
      chatUp = listeners.Any(p => p.Port == ports.ChatClient);
     }
    } catch {}
   });
   if (closed) return;
   Find<Ellipse>("DbDot").Fill = Brush(dbUp ? "#9CDEC3" : "#7E8B9B");
   Text("DbBadge").Text = dbUp ? "Database ready (" + ports.DatabasePort + ")" : "Database stopped";
   Find<Ellipse>("GsDot").Fill = Brush(gsUp ? "#9CDEC3" : "#7E8B9B");
   Text("GsBadge").Text = gsUp ? "LoginServer online (" + ports.LoginClient + ")" : "Servers stopped";
   if (original != null) {
    Text("GsBadge").Text = gsUp ? "LoginServer online (" + ports.LoginClient + ")" : "LoginServer stopped";
    Find<Ellipse>("GameDot").Fill = Brush(gameUp ? "#9CDEC3" : "#7E8B9B");
    Text("GameBadge").Text = gameUp ? "GameServer online (" + ports.GameClient + ")" : "GameServer stopped";
    Find<Ellipse>("ChatDot").Fill = Brush(chatUp ? "#9CDEC3" : "#7E8B9B");
    Text("ChatBadge").Text = chatUp ? "ChatServer online (" + ports.ChatClient + ")" : "ChatServer stopped";
   }
  }

  // Slow drifting blue/gold aether light, a periodic light beam and a soft PLAY
  // halo. Targets are half-scale bitmap caches, so frames only move/fade
  // textures; 12 fps keeps the layered window near 5% of one core (classic
  // motes/pulse measured 16%) and the timeline pauses while minimized.
  void StartAether() {
   Find<Canvas>("Aether").Visibility = Visibility.Visible;
   Find<Border>("PrimaryHalo").Visibility = Visibility.Visible;
   Btn("PrimaryBtn").Effect = null;
   aether = new Storyboard { RepeatBehavior = RepeatBehavior.Forever };
   Timeline.SetDesiredFrameRate(aether, 12);
   var ease = new SineEase { EasingMode = EasingMode.EaseInOut };
   Action<string, string, double, double, double> drift = (target, property, from, to, seconds) => {
    var a = new DoubleAnimation(from, to, TimeSpan.FromSeconds(seconds)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever, EasingFunction = ease };
    Storyboard.SetTargetName(a, target); Storyboard.SetTargetProperty(a, new PropertyPath(property));
    aether.Children.Add(a);
   };
   const string X = "(UIElement.RenderTransform).(TranslateTransform.X)", Y = "(UIElement.RenderTransform).(TranslateTransform.Y)";
   drift("AetherBlue", X, 0, -170, 23); drift("AetherBlue", Y, 0, 80, 17); drift("AetherBlue", "Opacity", .40, .75, 9);
   drift("AetherGold", X, 0, -210, 21); drift("AetherGold", Y, 0, -100, 26); drift("AetherGold", "Opacity", .25, .60, 11);
   drift("PrimaryHalo", "Opacity", .30, .90, 2.6);
   var beamX = new DoubleAnimationUsingKeyFrames { Duration = TimeSpan.FromSeconds(16), RepeatBehavior = RepeatBehavior.Forever };
   beamX.KeyFrames.Add(new LinearDoubleKeyFrame(-420, KeyTime.FromTimeSpan(TimeSpan.Zero)));
   beamX.KeyFrames.Add(new LinearDoubleKeyFrame(1380, KeyTime.FromTimeSpan(TimeSpan.FromSeconds(10))));
   beamX.KeyFrames.Add(new DiscreteDoubleKeyFrame(1380, KeyTime.FromTimeSpan(TimeSpan.FromSeconds(16))));
   Storyboard.SetTargetName(beamX, "AetherBeam");
   Storyboard.SetTargetProperty(beamX, new PropertyPath("(UIElement.RenderTransform).(TransformGroup.Children)[1].(TranslateTransform.X)"));
   aether.Children.Add(beamX);
   var beamFade = new DoubleAnimationUsingKeyFrames { Duration = TimeSpan.FromSeconds(16), RepeatBehavior = RepeatBehavior.Forever };
   foreach (double[] k in new[] { new[] { 0d, 0 }, new[] { 1.5, 1 }, new[] { 8.5, 1 }, new[] { 10d, 0 }, new[] { 16d, 0 } })
    beamFade.KeyFrames.Add(new LinearDoubleKeyFrame(k[1], KeyTime.FromTimeSpan(TimeSpan.FromSeconds(k[0]))));
   Storyboard.SetTargetName(beamFade, "AetherBeam"); Storyboard.SetTargetProperty(beamFade, new PropertyPath("Opacity"));
   aether.Children.Add(beamFade);
   if (preview) return;
   aether.Begin(window, true);
   window.StateChanged += delegate {
    if (window.WindowState == WindowState.Minimized) aether.Pause(window); else aether.Resume(window);
   };
  }

  void AddParticles() {
   Canvas canvas = Find<Canvas>("Motes");
   for (int i = 0; i < 30; i++) {
    double size = random.NextDouble() * 2.2 + 1;
    Ellipse mote = new Ellipse { Width = size, Height = size, Fill = Brush(i % 2 == 0 ? "#8AB4F8" : "#F0D7A1"), Opacity = random.NextDouble() * .4 + .12, IsHitTestVisible = false };
    Canvas.SetLeft(mote, random.NextDouble() * 1120);
    Canvas.SetTop(mote, 80 + random.NextDouble() * 580);
    particles.Add(mote);
    canvas.Children.Add(mote);
   }
  }

  void StartGlow() {
   var glow = Find<System.Windows.Media.Effects.DropShadowEffect>("PrimaryGlow");
   if (glow == null) return;
   var pulse = new DoubleAnimation(.20, .52, TimeSpan.FromSeconds(2.6)) { AutoReverse = true, RepeatBehavior = RepeatBehavior.Forever };
   glow.BeginAnimation(System.Windows.Media.Effects.DropShadowEffect.OpacityProperty, pulse);
  }

  void Animate() {
   if (window.WindowState == WindowState.Minimized) return;
   for (int i = 0; i < particles.Count; i++) {
    Ellipse mote = particles[i];
    double y = Canvas.GetTop(mote) - (.10 + i % 4 * .035), x = Canvas.GetLeft(mote) + Math.Sin(ticks * .009 + i) * .06;
    if (y < 30) y = 650;
    Canvas.SetTop(mote, y); Canvas.SetLeft(mote, x);
   }
   if (busy) {
    Find<Rectangle>("ProgressShine").Opacity = 1;
    ((TranslateTransform)Find<Rectangle>("ProgressShine").RenderTransform).X = (ticks * 6 % 700) - 90;
   } else {
    Find<Rectangle>("ProgressShine").Opacity = 0;
   }
  }

  static void OpenFolder(string path) {
   try {
    if (!Directory.Exists(path)) Directory.CreateDirectory(path);
    Process.Start(new ProcessStartInfo(path) { UseShellExecute = true });
   } catch (Exception ex) { MessageBox.Show(ex.Message, "Aion Aetherfall"); }
  }

  void OpenWebsite() {
   string script=original!=null?original.WebsiteScriptPath():null;
   if(!String.IsNullOrWhiteSpace(script) && File.Exists(script)) {
    try {
     Process.Start(new ProcessStartInfo(script) {
      WorkingDirectory=System.IO.Path.GetDirectoryName(script),
      UseShellExecute=true
     });
     Text("ServerControlFeedback").Text="Launching local Aetherfall Website…";
    } catch (Exception ex) {
     Text("ServerControlFeedback").Text="Could not launch website: "+ex.Message;
     MessageBox.Show(ex.Message, "Aion Aetherfall", MessageBoxButton.OK, MessageBoxImage.Error);
    }
    return;
   }
   try {
    Process.Start(new ProcessStartInfo("https://aetherfall-website.vercel.app") { UseShellExecute=true });
    Text("ServerControlFeedback").Text="Opening Aetherfall Website…";
   } catch (Exception ex) {
    Text("ServerControlFeedback").Text="Could not open website: "+ex.Message;
    MessageBox.Show(ex.Message, "Aion Aetherfall", MessageBoxButton.OK, MessageBoxImage.Error);
   }
  }

  void RenderPreview(string[] args) {
   int at = Array.IndexOf(args, "--preview");
   string dest = (at >= 0 && at + 1 < args.Length) ? args[at + 1] : "setup-preview.png";
   if(args.Contains("--servers"))SwitchTab("Servers");
   if(args.Contains("--config") || args.Contains("--ports") || args.Contains("--qol")) {
    EnsureModsConfigWindow();
    RefreshModsConfig();
    foreach(string a in args) {
     if(a.StartsWith("--cube-unified=", StringComparison.OrdinalIgnoreCase)) modWorkingValues[CubeUnifiedKey] = a.Substring(15).Trim();
     else if(a.StartsWith("--cube-start=", StringComparison.OrdinalIgnoreCase)) modWorkingValues[CubeStartKey] = a.Substring(13).Trim();
     else if(a.StartsWith("--cube-max=", StringComparison.OrdinalIgnoreCase)) modWorkingValues[CubeMaxKey] = a.Substring(11).Trim();
    }
    if(args.Contains("--ports")) SelectModCategory("Ports");
    else if(args.Contains("--qol")) SelectModCategory("QoL");
    else ApplyModPreset("Vanilla+");
    foreach(string name in new[]{"PresetDefaultBtn","PresetVanillaBtn","PresetHardcoreBtn","ConfigOpenFileBtn","ConfigResetBtn","ConfigSaveBtn"})Btn(name).IsEnabled=true;
    var root = modsConfigWindow != null ? modsConfigWindow.Content as FrameworkElement : null;
    if (root != null) {
     if (window != null && window.Resources != null) root.Resources = window.Resources;
     double pw = 920, ph = args.Contains("--qol") ? 820 : 760;
     root.Measure(new Size(pw, ph));
     root.Arrange(new Rect(0, 0, pw, ph));
     root.UpdateLayout();
     var mbmp = new RenderTargetBitmap((int)pw, (int)ph, 96, 96, PixelFormats.Pbgra32);
     mbmp.Render(root);
     var menc = new PngBitmapEncoder();
     menc.Frames.Add(BitmapFrame.Create(mbmp));
     using (var fs = File.Create(dest)) menc.Save(fs);
     return;
    }
   }
   if(args.Contains("--mods")) {
    SwitchTab("Mods");
    Text("HdStatus").Text="Standard textures active";
    Text("HdPackInfo").Text="Optional HD pack · 3.57 GiB";
    Text("ModsFeedback").Text="Choose a texture option or manage a local account.";
    foreach(string name in new[]{"HdDownloadBtn","HdInstallBtn","MakeAdminBtn","RemoveAdminBtn"})Btn(name).IsEnabled=true;
    Find<CheckBox>("HdToggle").IsEnabled=true;
    Find<TextBox>("AdminAccountBox").IsEnabled=true;
   }
   Text("InstallPathLabel").Text = @"D:\Games\Aetherfall-0.98.14";
   Text("HeroHeadline").Text = "Install & Manage Aetherfall.";
   Find<Ellipse>("InstallDot").Fill = Brush("#E0B580");
   Text("InstallBadge").Text = "Downloading (38.4%)";
   Text("PrimaryLabel").Text = "PAUSE";
   Text("LaunchCaption").Text = "DOWNLOADING & VERIFYING (v0.98.14)";
   scene.Measure(new Size(1180, 744));
   scene.Arrange(new Rect(0, 0, 1180, 744));
   scene.UpdateLayout();
   SetProgress(0.384, "38.4%  (14.45 GB / 37.62 GB)", "⚡ 42.8 MB/s   ·   ETA 08m 45s");
   Text("StatusTitle").Text = "Downloading Aetherfall 0.98.14 — 38.4%";
   Text("StatusDetail").Text = "Downloaded 14.45 GB of 37.62 GB  ·  8 parallel range streams (Resume enabled)";
   if(args.Contains("--mods") || args.Contains("--config") || args.Contains("--ports")) {
    Text("ReleaseLabel").Text="  REPACK HUB & AUTO-UPDATER  ·  0.98.19";
    Text("InstallBadge").Text="Installed (v0.98.19)";
    Text("PrimaryLabel").Text="PLAY";Text("LaunchCaption").Text="OPEN AETHERFALL GAME LAUNCHER";
    Text("StatusBanner").Text="AETHERFALL REPACK MANAGER";
    Text("StatusTitle").Text="Ready for Atreia.";
    Text("StatusDetail").Text=args.Contains("--ports")?"Configure Login, Game, Chat, Bridge and Web HTTP ports without editing multiple files.":(args.Contains("--config")?"Tune server mods, stores, rates and QoL presets before starting GameServer.":"Manage textures and account access in the Hub.");
    SetProgress(0,"","");
   }
   scene.UpdateLayout();
   var bmp = new RenderTargetBitmap(1180, 744, 96, 96, PixelFormats.Pbgra32);
   bmp.Render(scene);
   var enc = new PngBitmapEncoder();
   enc.Frames.Add(BitmapFrame.Create(bmp));
   using (var fs = File.Create(dest)) enc.Save(fs);
  }
 }
}
