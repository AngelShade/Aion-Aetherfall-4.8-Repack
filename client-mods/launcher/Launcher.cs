using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net.NetworkInformation;
using System.Reflection;
using System.Runtime.InteropServices;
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

namespace Aetherfall {
 public sealed class ReleaseInfo { public string Product, Version; }
 public sealed class ModInfo { public string Title, Description, Switch; public bool Listed=true; public string[] Files=new string[0]; }
 public sealed class InstalledFile { public string path, installedSha256; }
 public sealed class ModInventory { public Dictionary<string,List<InstalledFile>> features=new Dictionary<string,List<InstalledFile>>(); }
 public sealed class Preferences { public bool Animations = true; public bool CloseAfter = false; public string TextLanguage="enu", VoiceLanguage="enu"; }
 public sealed class ConnectionSettings { public string Arguments; }
 public sealed class Step { public string Title, Script; public string[] Arguments; public Step(string title, string script, params string[] args) { Title=title; Script=script; Arguments=args; } }
 public sealed partial class Launcher {
  Window window; Grid scene; string root, support, logPath, gameArgs, host; int port=2106;
  bool busy, closeRequested, closed, polling, preview; Mutex mutex; EventWaitHandle activation;
  Preferences preferences=new Preferences(); DispatcherTimer timer; ModsPage modsPage;
  readonly List<Ellipse> particles=new List<Ellipse>(); readonly Random random=new Random(48);
  int ticks;
  [DllImport("user32.dll")] static extern bool AllowSetForegroundWindow(uint processId);
  [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr window);
  [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
  T Find<T>(string name) where T:class { return window.FindName(name) as T; }
  TextBlock Text(string name) { return Find<TextBlock>(name); }
  Button Button(string name) { return Find<Button>(name); }
  static string Quote(string value) { return "\""+value.Replace("\"","\\\"")+"\""; }
  static SolidColorBrush Brush(string color) { return (SolidColorBrush)new BrushConverter().ConvertFromString(color); }

  [STAThread] public static int Main(string[] args) {
   try {
    if(args.Contains("--install-language-pack")) {
     Func<string,string> option=key=>{int index=Array.IndexOf(args,key);return index>=0&&index+1<args.Length?args[index+1]:null;};
     string client=option("--client"),archive=option("--archive");if(client==null||archive==null)throw new ArgumentException("Provide a client folder and language ZIP.");
     var pack=LanguageDownloads.Identify(client,archive);LanguageDownloads.Install(client,pack,archive);
     if(option("--report")!=null)File.WriteAllText(option("--report"),new JavaScriptSerializer().Serialize(new { status="installed",id=pack.id,version=pack.version }));return 0;
    }
    if(args.Contains("--language-sync")) {
     Func<string,string> option=key=>{int index=Array.IndexOf(args,key);return index>=0&&index+1<args.Length?args[index+1]:null;};
     string client=option("--client");if(client==null)throw new ArgumentException("Language preparation requires a client folder.");
     LanguageResult result=Languages.Prepare(client,option("--text")??"enu",option("--voice")??"enu",option("--output"),option("--packs"));
     if(option("--report")!=null)File.WriteAllText(option("--report"),new JavaScriptSerializer { MaxJsonLength=64*1024*1024 }.Serialize(result));
     return 0;
    }
    if(args.Contains("--companion-art-sync")) {
     int at=Array.IndexOf(args,"--client"),report=Array.IndexOf(args,"--report");
     if(at<0||at+1>=args.Length)throw new ArgumentException("Companion artwork preparation requires a client folder.");
     string result=CompanionArt.Refresh(args[at+1]);
     if(report>=0&&report+1<args.Length)File.WriteAllText(args[report+1],result);
     return 0;
    }
    if(args.Contains("--aetherfall-interface")) {
     int at=Array.IndexOf(args,"--client"), state=Array.IndexOf(args,"--state"), theme=Array.IndexOf(args,"--theme"), report=Array.IndexOf(args,"--report");
     if(at<0||at+1>=args.Length)throw new ArgumentException("Aetherfall Interface requires a client folder.");
     string result=AetherfallInterface.Apply(args[at+1],state>=0&&state+1<args.Length?args[state+1]:null,theme>=0&&theme+1<args.Length?args[theme+1]:null);
     if(report>=0&&report+1<args.Length)File.WriteAllText(args[report+1],result);
     return 0;
    }
    if(args.Contains("--mods-apply")) {
     int at=Array.IndexOf(args,"--client"), report=Array.IndexOf(args,"--report");
     if(at<0||at+1>=args.Length)throw new ArgumentException("Applying mod switches requires a client folder.");
     string result=ModCatalog.Apply(args[at+1]);
     if(report>=0&&report+1<args.Length)File.WriteAllText(args[report+1],result);
     return 0;
    }
    if(args.Contains("--detect-gpus")) {
     string report=null; int idx=Array.IndexOf(args,"--report"); if(idx>=0&&idx+1<args.Length)report=args[idx+1];
     string conf=null; int cidx=Array.IndexOf(args,"--client"); if(cidx>=0&&cidx+1<args.Length)conf=System.IO.Path.Combine(args[cidx+1],"dxvk.conf");
     string summary; string chosen=GpuSelector.ResolveForVulkan(conf,Environment.GetEnvironmentVariable("DXVK_FILTER_DEVICE_NAME"),Environment.GetEnvironmentVariable("DXVK_FILTER_DEVICE_UUID"),out summary);
     string outText=new JavaScriptSerializer().Serialize(new { chosen=chosen, summary=summary, adapters=GpuSelector.EnumerateHardwareAdapters() });
     if(report!=null)File.WriteAllText(report,outText); else Console.WriteLine(outText);
     return 0;
    }
    if(args.Contains("--custom-quests-sync")) {
     int at=Array.IndexOf(args,"--client"), report=Array.IndexOf(args,"--report");
     if(at<0||at+1>=args.Length)throw new ArgumentException("Custom quest loading requires a client folder.");
     string result=CustomQuests.Sync(args[at+1],args.Contains("--adopt-installed"));
     if(report>=0&&report+1<args.Length)File.WriteAllText(args[report+1],result);
     return 0;
    }
    if(args.Contains("--startup-check")) {
     int at=Array.IndexOf(args,"--client"), report=Array.IndexOf(args,"--report");
     if(at<0||at+1>=args.Length)throw new ArgumentException("Startup verification requires a client folder.");
     string result=RunStartupCheckCli(args[at+1],args.Contains("--force"));
     if(report>=0&&report+1<args.Length)File.WriteAllText(args[report+1],result); else Console.WriteLine(result);
     return 0;
    }
    Application app=new Application(); app.ShutdownMode=ShutdownMode.OnMainWindowClose;
    Launcher launcher=new Launcher(); launcher.Initialize(args);
    if(launcher.window==null)return 0;
    if (launcher.preview) { launcher.RenderPreview(args); return 0; }
    app.Run(launcher.window); return 0;
   } catch(Exception error) {
    if(args.Contains("--custom-quests-sync")||args.Contains("--aetherfall-interface")||args.Contains("--mods-apply")||args.Contains("--companion-art-sync")||args.Contains("--language-sync")||args.Contains("--install-language-pack")||args.Contains("--startup-check")) {
     int report=Array.IndexOf(args,"--report");if(report>=0&&report+1<args.Length)File.WriteAllText(args[report+1],error.ToString());return 1;
    }
    int at=Array.IndexOf(args,"--preview");
    if(at>=0 && at+1<args.Length) File.WriteAllText(args[at+1]+".error.txt",error.ToString());
    else MessageBox.Show("The Aetherfall launcher could not open.\n\n"+error.Message,"Aion Aetherfall",MessageBoxButton.OK,MessageBoxImage.Error);
    return 1;
   }
  }
  void Initialize(string[] args) {
   root=AppDomain.CurrentDomain.BaseDirectory.TrimEnd(System.IO.Path.DirectorySeparatorChar);
   for(int i=0;i+1<args.Length;i++) if(args[i]=="--client") root=System.IO.Path.GetFullPath(args[i+1]).TrimEnd(System.IO.Path.DirectorySeparatorChar);
   preview=args.Contains("--preview"); support=System.IO.Path.Combine(root,"Mods","Launcher");
   if(!Directory.Exists(support)) throw new DirectoryNotFoundException("Launcher files are missing from Mods\\Launcher.");
   string key; using(SHA256 hash=SHA256.Create()) key=BitConverter.ToString(hash.ComputeHash(Encoding.UTF8.GetBytes(root.ToUpperInvariant()))).Replace("-","").Substring(0,20);
   bool created; mutex=new Mutex(true,"Local\\AetherfallLauncher-"+key,out created);
   activation=new EventWaitHandle(false,EventResetMode.AutoReset,"Local\\AetherfallLauncherActivate-"+key);
   if(!created && !preview) { activation.Set(); activation.Dispose(); mutex.Dispose(); return; }
   using(Stream stream=Assembly.GetExecutingAssembly().GetManifestResourceStream("Aetherfall.MainWindow.xaml")) window=(Window)XamlReader.Load(stream);
   LanguageSelector.Theme(window);
   scene=Find<Grid>("Scene");
   string iconPath=System.IO.Path.Combine(root,"AionClient.ico"); if(File.Exists(iconPath)) window.Icon=BitmapFrame.Create(new Uri(iconPath));
   ImageSource hero=LoadImage("atreia.png"), frame=LoadImage("frame.png");
   Find<Image>("Hero").Source=hero; Find<Image>("Frame").Source=frame;
   Find<Image>("AionLogo").Source=new CroppedBitmap(LoadImage("aion-native-atlas.png"),new Int32Rect(0,272,624,162));
   Find<Image>("AetherfallLogo").Source=new CroppedBitmap(LoadImage("aetherfall-logo.png"),new Int32Rect(0,146,2048,460));
   double availableW=SystemParameters.WorkArea.Width-35, availableH=SystemParameters.WorkArea.Height-35;
   double rawScale=Math.Min(1,Math.Min(availableW/1180,availableH/744));
   double scale=(double.IsNaN(rawScale)||double.IsInfinity(rawScale)||rawScale<=0)?1:rawScale;
   double targetW=1180*scale, targetH=744*scale;
   window.MinWidth=window.MaxWidth=targetW; window.MinHeight=window.MaxHeight=targetH;
   window.Width=targetW; window.Height=targetH;
   bool restoringSize=false;
   window.StateChanged+=delegate {
    if(restoringSize||window.WindowState!=WindowState.Normal) return;
    if(double.IsNaN(targetW)||double.IsNaN(targetH)||targetW<=0||targetH<=0) return;
    if(Math.Abs(window.Width-targetW)<=0.5 && Math.Abs(window.Height-targetH)<=0.5 &&
       Math.Abs(window.ActualWidth-targetW)<=0.5 && Math.Abs(window.ActualHeight-targetH)<=0.5) return;
    restoringSize=true;
    try {
     window.MinWidth=window.MaxWidth=targetW; window.MinHeight=window.MaxHeight=targetH;
     window.Width=targetW; window.Height=targetH;
    } finally { restoringSize=false; }
   };
   string preferencePath=System.IO.Path.Combine(support,"preferences.json");
   try { if(File.Exists(preferencePath)) preferences=new JavaScriptSerializer().Deserialize<Preferences>(File.ReadAllText(preferencePath))??new Preferences(); } catch { preferences=new Preferences(); }
   Find<CheckBox>("Animations").IsChecked=preferences.Animations; Find<CheckBox>("CloseAfter").IsChecked=preferences.CloseAfter;
   LoadLanguages();
   bool vulkan=ReadVulkan(); Find<RadioButton>("Vulkan").IsChecked=vulkan; Find<RadioButton>("Direct3D").IsChecked=!vulkan;
   ReadGameArguments(); Text("ServerAddress").Text=host+" : "+port;
   Find<TextBox>("ConnectionHost").Text=host;Find<TextBox>("ConnectionPort").Text=port.ToString(CultureInfo.InvariantCulture);
   Find<Border>("DragArea").MouseLeftButtonDown+=delegate { if(Mouse.LeftButton==MouseButtonState.Pressed) window.DragMove(); };
   Button("Minimize").Click+=delegate { window.WindowState=WindowState.Minimized; };
   Button("Exit").Click+=delegate { window.Close(); };
   Button("OverviewTab").Click+=delegate { Page("Overview"); };
   modsPage=new ModsPage(window,root,()=>busy,GameRunning);
   Button("ModsTab").Click+=delegate { modsPage.Open(); };
   Button("SettingsTab").Click+=delegate { Page("Settings"); };
   Button("LanguagesTab").Click+=delegate { Page("Languages"); };
   Button("Folder").Click+=delegate { Open(root); };
   Button("OpenLog").Click+=delegate { if(logPath!=null) Open(logPath); };
   Button("SaveSettings").Click+=delegate { SaveSettings(); };
   Button("ResetGraphics").Click+=async delegate { await RestoreGraphicsDefaults(); };
   Button("Play").Click+=async delegate { await Launch(); };
   window.Closing+=delegate(object sender,System.ComponentModel.CancelEventArgs e) {
    if(busy) { e.Cancel=true; closeRequested=true; }
   };
   window.Closed+=delegate { closed=true; if(timer!=null) timer.Stop(); activation.Dispose(); try { mutex.ReleaseMutex(); } catch(ApplicationException) {} mutex.Dispose(); };
   ReadRelease(); AddParticles(); SetMotion();
   timer=new DispatcherTimer { Interval=TimeSpan.FromMilliseconds(50) }; timer.Tick+=async delegate {
    if(activation.WaitOne(0)) { if(window.WindowState==WindowState.Minimized)window.WindowState=WindowState.Normal; window.Show(); window.Activate(); }
    Animate(); if(++ticks%100==1) await PollServer();
   };
   if(!preview) timer.Start();
   window.Loaded+=async delegate { if(!preview) await PollServer(); };
  }
  BitmapImage LoadImage(string name) {
   BitmapImage image=new BitmapImage(); image.BeginInit(); image.CacheOption=BitmapCacheOption.OnLoad;
   image.UriSource=new Uri(System.IO.Path.Combine(support,"Assets",name)); image.EndInit(); image.Freeze(); return image;
  }
  void ReadGameArguments() {
   string path=System.IO.Path.Combine(support,"connection.json");
   if(!File.Exists(path)) throw new FileNotFoundException("Connection settings are missing from Mods\\Launcher\\connection.json.");
   ConnectionSettings connection=new JavaScriptSerializer().Deserialize<ConnectionSettings>(File.ReadAllText(path));
   gameArgs=connection==null?null:connection.Arguments;
   if(String.IsNullOrWhiteSpace(gameArgs) || gameArgs.IndexOfAny(new char[]{'&','|','<','>','\r','\n','\0'})>=0) throw new InvalidDataException("Invalid client arguments in Mods\\Launcher\\connection.json.");
   gameArgs=gameArgs.Trim(); port=2106;
   Match ip=Regex.Match(gameArgs,@"(?:^|\s)-ip:([^\s]+)"); host=ip.Success?ip.Groups[1].Value:"127.0.0.1";
   Match portMatch=Regex.Match(gameArgs,@"(?:^|\s)-port:(\d+)");
   if(portMatch.Success && (!int.TryParse(portMatch.Groups[1].Value,out port)||port<1||port>65535)) throw new InvalidDataException("Invalid login port in Mods\\Launcher\\connection.json.");
  }
  bool ReadVulkan() {
   string ini=File.ReadAllText(System.IO.Path.Combine(root,"DXVK","renderer.ini"));
   Match match=Regex.Match(ini,@"(?im)^\s*Vulkan\s*=\s*([01])\s*$");
   if(!match.Success) throw new InvalidDataException("The renderer setting is missing. Check DXVK\\renderer.ini.");
   return match.Groups[1].Value=="1";
  }
  static bool GameRunning() { return Process.GetProcessesByName("aion.bin").Any() || Process.GetProcessesByName("aion").Any(); }
  void Page(string page) {
   if(page=="Languages")LoadLanguages();
   foreach(string name in new string[]{"Overview","Settings","Languages"}) {
    Find<FrameworkElement>(name+"Panel").Visibility=name==page?Visibility.Visible:Visibility.Collapsed;
    Button(name+"Tab").Background=Brush(name==page?"#B8203A48":"#00000000");
    Button(name+"Tab").BorderBrush=Brush(name==page?"#7477998E":"#00000000");
   }
  }
  void SaveSettings() {
   if(busy) return;
   try {
    int selectedPort;
    if(!int.TryParse(Find<TextBox>("ConnectionPort").Text,out selectedPort) || selectedPort<1 || selectedPort>65535)throw new InvalidDataException("Login port must be between 1 and 65535.");
    string selectedHost=ServerConnection.ValidateHost(Find<TextBox>("ConnectionHost").Text);
    bool selected=Find<RadioButton>("Vulkan").IsChecked==true;
    if(selected!=ReadVulkan()) {
     if(GameRunning()) throw new InvalidOperationException("Close Aion before changing the renderer.");
     string path=System.IO.Path.Combine(root,"DXVK","renderer.ini");
     string text=File.ReadAllText(path); text=Regex.Replace(text,@"(?im)^(\s*Vulkan\s*=\s*)[01](\s*)$","${1}"+(selected?"1":"0")+"${2}");
     File.WriteAllText(path,text,Encoding.ASCII);
    }
    preferences.Animations=Find<CheckBox>("Animations").IsChecked==true; preferences.CloseAfter=Find<CheckBox>("CloseAfter").IsChecked==true;
    ServerConnection.Save(System.IO.Path.Combine(support,"connection.json"),selectedHost,selectedPort);
    ReadGameArguments();Text("ServerAddress").Text=host+" : "+port;
    var _=PollServer();
    LanguageSelection.SaveFields(root,new Dictionary<string,object> { {"Animations",preferences.Animations},{"CloseAfter",preferences.CloseAfter} });
    SetMotion();
    Text("SettingsFeedback").Text="Saved ("+host+":"+port+"). Your next launch will use "+(selected?"Vulkan / DXVK.":"Direct3D 9.");
   } catch(Exception error) { Text("SettingsFeedback").Text=error.Message; }
  }
  internal static System.Collections.Specialized.StringDictionary SafeEnvironment(ProcessStartInfo start) {
   if(start==null) throw new ArgumentNullException("start");
   if(EnvironmentVariablesField!=null) {
    var existing=EnvironmentVariablesField.GetValue(start) as System.Collections.Specialized.StringDictionary;
    if(existing!=null) return existing;
    var created=NewEnvironmentDictionary();
    var chosenKey=new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
    var chosenVal=new Dictionary<string,string>(StringComparer.OrdinalIgnoreCase);
    foreach(System.Collections.DictionaryEntry entry in Environment.GetEnvironmentVariables()) {
     string key=entry.Key as string;
     if(String.IsNullOrEmpty(key)) continue;
     string val=entry.Value as string??"";
     string prevKey;
     if(!chosenKey.TryGetValue(key,out prevKey)) {
      chosenKey[key]=key; chosenVal[key]=val;
     } else {
      string prevVal=chosenVal[key];
      bool replace=String.IsNullOrEmpty(prevVal)&&!String.IsNullOrEmpty(val);
      if(!replace&&String.IsNullOrEmpty(prevVal)==String.IsNullOrEmpty(val)) {
       bool isUpper=key==key.ToUpperInvariant(), prevUpper=prevKey==prevKey.ToUpperInvariant();
       if(isUpper&&!prevUpper) replace=true;
      }
      if(replace) { chosenKey[key]=key; chosenVal[key]=val; }
     }
    }
    foreach(var pair in chosenKey) created[pair.Value]=chosenVal[pair.Key];
    EnvironmentVariablesField.SetValue(start,created);
    return created;
   }
   return start.EnvironmentVariables;
  }
  static readonly FieldInfo EnvironmentVariablesField=FindEnvironmentVariablesField();
  static readonly Type StringDictionaryWithComparerType=typeof(System.Collections.Specialized.StringDictionary).Assembly.GetType("System.Collections.Specialized.StringDictionaryWithComparer");
  static FieldInfo FindEnvironmentVariablesField() {
   FieldInfo named=typeof(ProcessStartInfo).GetField("environmentVariables",BindingFlags.Instance|BindingFlags.NonPublic);
   if(named!=null&&typeof(System.Collections.Specialized.StringDictionary).IsAssignableFrom(named.FieldType)) return named;
   foreach(FieldInfo f in typeof(ProcessStartInfo).GetFields(BindingFlags.Instance|BindingFlags.NonPublic))
    if(typeof(System.Collections.Specialized.StringDictionary).IsAssignableFrom(f.FieldType)) return f;
   return null;
  }
  static System.Collections.Specialized.StringDictionary NewEnvironmentDictionary() {
   if(StringDictionaryWithComparerType!=null) {
    try {
     object created=Activator.CreateInstance(StringDictionaryWithComparerType,BindingFlags.Instance|BindingFlags.Public|BindingFlags.NonPublic,null,new object[] { StringComparer.OrdinalIgnoreCase },null);
     var typed=created as System.Collections.Specialized.StringDictionary;
     if(typed!=null) return typed;
    } catch(Exception) {}
   }
   return new System.Collections.Specialized.StringDictionary();
  }
  async Task RestoreGraphicsDefaults() {
   if(busy) return;
   if(GameRunning()) { Text("SettingsFeedback").Text="Close Aion before restoring graphics defaults."; return; }
   Button("ResetGraphics").IsEnabled=false;
   try {
    string path=ClientPath("Mods/Renderer/QualityProfile.ps1");
    if(!File.Exists(path)) throw new FileNotFoundException("Graphics profile helper is missing: Mods\\Renderer\\QualityProfile.ps1");
    string args="-NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "+Quote(path)+" -ClientPath "+Quote(root)+" -Force";
    string powershell=System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows),"System32","WindowsPowerShell","v1.0","powershell.exe");
    ProcessStartInfo start=new ProcessStartInfo(powershell,args) { WorkingDirectory=root,UseShellExecute=false,CreateNoWindow=true,WindowStyle=ProcessWindowStyle.Hidden,RedirectStandardOutput=true,RedirectStandardError=true };
    SafeEnvironment(start)["PSModulePath"]=System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows),"System32","WindowsPowerShell","v1.0","Modules");
    using(Process process=new Process { StartInfo=start }) {
     process.Start(); Task<string> stdout=process.StandardOutput.ReadToEndAsync(), stderr=process.StandardError.ReadToEndAsync();
     await Task.Run(()=>process.WaitForExit()); string output=await stdout, errors=await stderr;
     if(process.ExitCode!=0) throw new InvalidOperationException(errors.Split(new char[]{'\r','\n'},StringSplitOptions.RemoveEmptyEntries).FirstOrDefault()??"Could not restore graphics defaults.");
     Text("SettingsFeedback").Text="Restored Aetherfall High Quality graphics defaults. Future launches will keep any changes you make in-game.";
    }
   } catch(Exception error) { Text("SettingsFeedback").Text=error.Message; }
   finally { Button("ResetGraphics").IsEnabled=true; }
  }
  void ReadRelease() {
   try {
    ReleaseInfo release=new JavaScriptSerializer().Deserialize<ReleaseInfo>(File.ReadAllText(ClientPath("Mods/release.json")));
    if(release==null || String.IsNullOrWhiteSpace(release.Product) || !Regex.IsMatch(release.Version??"",@"^\d+\.\d+(?:\.\d+)?$")) throw new InvalidDataException("Invalid release metadata.");
    Text("ReleaseLabel").Text="  "+release.Product+" "+release.Version;
   } catch(Exception error) {
    if(!(error is IOException || error is UnauthorizedAccessException || error is ArgumentException || error is InvalidOperationException))throw;
    Text("ReleaseLabel").Text="  Release information unavailable";
   }
  }
  void AddParticles() {
   Canvas canvas=Find<Canvas>("Motes");
   for(int i=0;i<32;i++) {
    double size=random.NextDouble()*2+1;
    Ellipse mote=new Ellipse { Width=size,Height=size,Fill=Brush(i%3==0?"#A6E5F4":"#F0D7A1"),Opacity=random.NextDouble()*.4+.1,IsHitTestVisible=false };
    Canvas.SetLeft(mote,random.NextDouble()*1120); Canvas.SetTop(mote,80+random.NextDouble()*580);
    particles.Add(mote); canvas.Children.Add(mote);
   }
  }
  void SetMotion() {
   System.Windows.Media.Effects.DropShadowEffect glow=Find<System.Windows.Media.Effects.DropShadowEffect>("PlayGlow");
   if(glow==null) return;
   glow.BeginAnimation(System.Windows.Media.Effects.DropShadowEffect.OpacityProperty,null);
   if(preferences.Animations) {
    DoubleAnimation pulse=new DoubleAnimation(.18,.48,TimeSpan.FromSeconds(2.8)); pulse.AutoReverse=true; pulse.RepeatBehavior=RepeatBehavior.Forever;
    glow.BeginAnimation(System.Windows.Media.Effects.DropShadowEffect.OpacityProperty,pulse);
   } else glow.Opacity=.24;
  }
  void Animate() {
   if(window.WindowState==WindowState.Minimized) return;
   Find<Canvas>("Motes").Visibility=preferences.Animations?Visibility.Visible:Visibility.Hidden;
   if(preferences.Animations) for(int i=0;i<particles.Count;i++) {
    Ellipse mote=particles[i]; double y=Canvas.GetTop(mote)-(.10+i%4*.035), x=Canvas.GetLeft(mote)+Math.Sin(ticks*.009+i)*.06;
    if(y<30) y=650; Canvas.SetTop(mote,y); Canvas.SetLeft(mote,x);
   }
   if(busy) { Find<Rectangle>("ProgressShine").Opacity=1; ((TranslateTransform)Find<Rectangle>("ProgressShine").RenderTransform).X=(ticks*6%700)-90; }
   else Find<Rectangle>("ProgressShine").Opacity=0;
  }
  async Task PollServer() {
   if(polling || closed) return; polling=true; bool online=false, known=false;
   try {
    // Passive local listener lookup: do not create empty login connections.
    if(host=="127.0.0.1" || host=="localhost" || host=="::1") {
     online=await Task.Run(()=>IPGlobalProperties.GetIPGlobalProperties().GetActiveTcpListeners().Any(p=>p.Port==port)); known=true;
    }
   } catch(Exception) {} finally { polling=false; }
   if(closed) return;
   Text("ServerStatus").Text=known?(online?"Login port open":"Login port closed"):"Remote server";
   Find<Ellipse>("ServerDot").Fill=Brush(online?"#9CDEC3":"#E0B580");
  }
  static string ClientPathOf(string clientRoot,string relative) {
   string path=System.IO.Path.GetFullPath(System.IO.Path.Combine(clientRoot,relative));
   if(!path.StartsWith(clientRoot+System.IO.Path.DirectorySeparatorChar,StringComparison.OrdinalIgnoreCase)) throw new InvalidDataException("A launcher path is outside this client.");
   return path;
  }
  string ClientPath(string relative) { return ClientPathOf(root,relative); }
  static string PortablePreparationOf(string clientRoot) {
   string package=Directory.GetParent(clientRoot).FullName;
   if(!File.Exists(System.IO.Path.Combine(package,"REPACK.json")))return null;
   if(!String.Equals(clientRoot,System.IO.Path.Combine(package,"Client"),StringComparison.OrdinalIgnoreCase))
    throw new InvalidOperationException("The portable launcher must remain in this repack's Client folder.");
   string helper=System.IO.Path.Combine(package,"Control","Prepare-Client.ps1");
   if(!File.Exists(helper))throw new FileNotFoundException("The repack's client preparation helper is missing.",helper);
   return helper;
  }
  static List<Step> BuildSteps(string clientRoot) {
   List<Step> steps=new List<Step>();
   if(PortablePreparationOf(clientRoot)!=null)steps.Add(new Step("Preparing portable client paths","@PortablePreparation"));
   if(AetherfallInterface.Installed(clientRoot))steps.Add(new Step("Preparing the Aetherfall interface","@AetherfallInterface"));
   if(Directory.GetDirectories(ClientPathOf(clientRoot,"Mods")).Select(x=>System.IO.Path.Combine(x,"mod.json")).Any(x=>File.Exists(x)&&File.ReadAllText(x).Contains("\"Switch\""))&&ModCatalog.Read(clientRoot).Any(x=>x.Kind==ModKind.Switchable))
    steps.Add(new Step("Preparing switchable mods","@ModSwitches"));
   if(Directory.Exists(ClientPathOf(clientRoot,"Mods/CustomQuests/Quests")))steps.Add(new Step("Preparing custom quests","@CustomQuests"));
   steps.Add(new Step("Preparing the Graphics menu","Mods/GraphicsMenu/Install-GraphicsMenu.ps1"));
   steps.Add(new Step("Selecting your renderer","Mods/Renderer/SelectRenderer.ps1"));
   steps.Add(new Step("Preparing the native cursor","Mods/CursorFix/Install-CursorFix.ps1"));
   steps.Add(new Step("Applying graphics settings","Mods/Renderer/QualityProfile.ps1","-Startup"));
   steps.Add(new Step("Enabling client flight","Mods/FreeFlight/Install-FreeFlight.ps1"));
   string queuePath=ClientPathOf(clientRoot,"Mods/GraphicsOverhaul/queued.json");
   if(File.Exists(queuePath)) {
    Dictionary<string,object> queue=new JavaScriptSerializer().Deserialize<Dictionary<string,object>>(File.ReadAllText(queuePath));
    string id=Convert.ToString(queue["packageId"],CultureInfo.InvariantCulture);
    if(!Regex.IsMatch(id,"^[a-f0-9]{16}$")) throw new InvalidDataException("The graphics package name is invalid.");
    steps.Add(new Step("Preparing world artwork","Mods/GraphicsOverhaul/Install-GraphicsOverhaul.ps1","-PackagePath",ClientPathOf(clientRoot,"Mods/GraphicsOverhaul/packages/"+id)));
   }
   if(CompanionArt.Installed(clientRoot))steps.Add(new Step("Preparing companion artwork","@CompanionArt"));
   return steps;
  }
  static StartupStepResult TryRunInProcess(string clientRoot,Step step,StartupCache cache,bool forceVerify) {
   if(step.Script=="@PortablePreparation") return StartupChecks.PortablePreparation(clientRoot,cache,forceVerify);
   if(step.Script=="@CompanionArt") return StartupStepResult.Done(CompanionArt.Refresh(clientRoot,cache,forceVerify));
   if(step.Script=="@AetherfallInterface") return StartupStepResult.Done(AetherfallInterface.Apply(clientRoot));
   if(step.Script=="@ModSwitches") return StartupStepResult.Done(ModCatalog.Apply(clientRoot));
   if(step.Script=="@CustomQuests") return StartupStepResult.Done(CustomQuests.Sync(clientRoot,false));
   if(step.Script=="Mods/GraphicsMenu/Install-GraphicsMenu.ps1") return StartupChecks.GraphicsMenu(clientRoot,cache,forceVerify);
   if(step.Script=="Mods/Renderer/SelectRenderer.ps1") return StartupChecks.SelectRenderer(clientRoot,cache,forceVerify);
   if(step.Script=="Mods/CursorFix/Install-CursorFix.ps1") return StartupChecks.CursorFix(clientRoot,cache,forceVerify);
   if(step.Script=="Mods/Renderer/QualityProfile.ps1" && step.Arguments.Length==1 && step.Arguments[0]=="-Startup") return StartupChecks.QualityProfileStartup(clientRoot);
   if(step.Script=="Mods/FreeFlight/Install-FreeFlight.ps1") return StartupChecks.FreeFlight(clientRoot);
   if(step.Script=="Mods/GraphicsOverhaul/Install-GraphicsOverhaul.ps1" && step.Arguments.Length==2 && step.Arguments[0]=="-PackagePath") {
    string pkgId=System.IO.Path.GetFileName(step.Arguments[1].TrimEnd(System.IO.Path.DirectorySeparatorChar,System.IO.Path.AltDirectorySeparatorChar));
    return StartupChecks.GraphicsOverhaul(clientRoot,pkgId,cache,forceVerify);
   }
   return StartupStepResult.Fallback();
  }
  static string RunPowerShellSync(string clientRoot,Step step) {
   string path=step.Script=="@PortablePreparation"?PortablePreparationOf(clientRoot):ClientPathOf(clientRoot,step.Script);
   if(path==null || !File.Exists(path)) throw new FileNotFoundException("A mod startup helper is missing: "+step.Script);
   string args="-NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "+Quote(path)+" -ClientPath "+Quote(clientRoot);
   foreach(string arg in step.Arguments) args+=" "+(arg.StartsWith("-")?arg:Quote(arg));
   string powershell=System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows),"System32","WindowsPowerShell","v1.0","powershell.exe");
   ProcessStartInfo start=new ProcessStartInfo(powershell,args) { WorkingDirectory=clientRoot,UseShellExecute=false,CreateNoWindow=true,WindowStyle=ProcessWindowStyle.Hidden,RedirectStandardOutput=true,RedirectStandardError=true };
   SafeEnvironment(start)["PSModulePath"]=System.IO.Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.Windows),"System32","WindowsPowerShell","v1.0","Modules");
   using(Process process=new Process { StartInfo=start }) {
    process.Start();
    Task<string> stdout=process.StandardOutput.ReadToEndAsync(), stderr=process.StandardError.ReadToEndAsync();
    process.WaitForExit();
    string output=stdout.Result, errors=stderr.Result;
    if(process.ExitCode!=0) {
     string last=errors.Split(new char[]{'\r','\n'},StringSplitOptions.RemoveEmptyEntries).FirstOrDefault()??"The startup helper returned an error.";
     throw new InvalidOperationException(last.Length>180?last.Substring(0,180):last);
    }
    return output+errors;
   }
  }
  static string RunStartupCheckCli(string clientArg,bool forceVerify) {
   string clientRoot=System.IO.Path.GetFullPath(clientArg).TrimEnd(System.IO.Path.DirectorySeparatorChar);
   Stopwatch total=Stopwatch.StartNew();
   StartupCache cache=StartupCache.Load(clientRoot);
   var records=new List<object>();
   foreach(Step step in BuildSteps(clientRoot)) {
    Stopwatch sw=Stopwatch.StartNew();
    StartupStepResult fast=TryRunInProcess(clientRoot,step,cache,forceVerify);
    string mode, output;
    if(fast.Handled) { mode="in-process"; output=fast.Message; }
    else { mode="powershell"; output=RunPowerShellSync(clientRoot,step).Trim(); }
    sw.Stop();
    records.Add(new { title=step.Title, mode=mode, ms=sw.ElapsedMilliseconds, message=output });
   }
   cache.Save();
   Stopwatch langSw=Stopwatch.StartNew();
   Preferences prefs=new Preferences();
   string prefPath=System.IO.Path.Combine(clientRoot,"Mods","Launcher","preferences.json");
   try { if(File.Exists(prefPath)) prefs=new JavaScriptSerializer().Deserialize<Preferences>(File.ReadAllText(prefPath))??new Preferences(); } catch {}
   LanguageResult lang=Languages.Prepare(clientRoot,prefs.TextLanguage??"enu",prefs.VoiceLanguage??"enu");
   langSw.Stop();
   records.Add(new { title="Preparing text and voices", mode="in-process", ms=langSw.ElapsedMilliseconds, message=lang.Summary });
   total.Stop();
   return new JavaScriptSerializer().Serialize(new { totalMs=total.ElapsedMilliseconds, force=forceVerify, steps=records });
  }
  async Task RunScript(Step step,StartupCache cache) {
   Stopwatch sw=Stopwatch.StartNew();
   StartupStepResult fast=await Task.Run(()=>TryRunInProcess(root,step,cache,false));
   if(fast.Handled) {
    sw.Stop();
    File.AppendAllText(logPath,"\r\n"+DateTime.Now.ToString("HH:mm:ss")+" ["+sw.ElapsedMilliseconds+" ms] "+step.Title+"\r\n"+fast.Message+"\r\n");
    return;
   }
   string output=await Task.Run(()=>RunPowerShellSync(root,step));
   sw.Stop();
   File.AppendAllText(logPath,"\r\n"+DateTime.Now.ToString("HH:mm:ss")+" ["+sw.ElapsedMilliseconds+" ms, ps1] "+step.Title+"\r\n"+output);
  }
  async Task Launch() {
   if(busy) return; busy=true; closeRequested=false; Button("Play").IsEnabled=false; Button("SaveSettings").IsEnabled=false; Button("ResetGraphics").IsEnabled=false; languageSelector.SetEnabled(false);
   LoadingDisplay(true); Button("OpenLog").Visibility=Visibility.Collapsed;
   try {
    Stopwatch prelaunch=Stopwatch.StartNew();
    ReadGameArguments(); string logs=ClientPath("Mods/Launcher/Logs"); Directory.CreateDirectory(logs);
    logPath=System.IO.Path.Combine(logs,"launch-"+DateTime.Now.ToString("yyyyMMdd-HHmmss-fff")+".log");
    File.WriteAllText(logPath,"Aion Aetherfall launcher\r\nClient: "+root+"\r\n");
    if(GameRunning()) File.AppendAllText(logPath,"Additional client requested; startup helpers must reuse the current renderer and installed files.\r\n");
    if(File.Exists(ClientPath("bin64/game.dll.patched"))) throw new InvalidOperationException("A pending Game.dll update needs to be installed before launch. Open the client folder and finish that update.");
    if(!File.Exists(ClientPath("bin64/aion.bin"))) throw new FileNotFoundException("The 64-bit Aion client was not found.");
    StartupCache cache=await Task.Run(()=>StartupCache.Load(root));
    List<Step> steps=await Task.Run(()=>BuildSteps(root));
    double width=Find<Grid>("ProgressTrack").ActualWidth;
    for(int i=0;i<steps.Count;i++) {
     if(closeRequested) { busy=false; window.Close(); return; }
     await RunScript(steps[i],cache);
     Find<Border>("ProgressFill").BeginAnimation(FrameworkElement.WidthProperty,new DoubleAnimation(.6*(i+1)*width/steps.Count,TimeSpan.FromMilliseconds(180)));
    }
    await Task.Run(()=>cache.Save());
    if(closeRequested) { busy=false; window.Close(); return; }
    Text("StatusTitle").Text="Preparing text and voices";Text("StatusDetail").Text="Checking the selected language against your current mods.";
    ReadLanguagePreferences();
    File.AppendAllText(logPath,"\r\nSelected text: "+preferences.TextLanguage+"; selected voices: "+preferences.VoiceLanguage+"\r\n");
    LanguageResult language=await Task.Run(()=>{Languages.Sweep(root);return Languages.Prepare(root,preferences.TextLanguage??"enu",preferences.VoiceLanguage??"enu");});
    if(closeRequested) { busy=false; window.Close(); return; }
    gameArgs=Languages.Arguments(gameArgs,language.Locale);File.AppendAllText(logPath,"\r\n"+language.Summary+"\r\nNative locale: "+language.Locale+"\r\n");
    ProcessStartInfo start=new ProcessStartInfo(ClientPath("bin64/aion.bin"),gameArgs) { WorkingDirectory=root,UseShellExecute=false,CreateNoWindow=true,WindowStyle=ProcessWindowStyle.Hidden };
    var gameEnv=SafeEnvironment(start);
    Languages.SetModTextEnvironment(start,root,language);
    gameEnv["DXVK_CONFIG_FILE"]=ClientPath("dxvk.conf");
    string rendererLogs=ClientPath("Mods/Renderer/logs"); Directory.CreateDirectory(rendererLogs); gameEnv["DXVK_LOG_PATH"]=rendererLogs;
    if(ReadVulkan()) {
     string gpuSummary;
     string preferredGpu=GpuSelector.ResolveForVulkan(ClientPath("dxvk.conf"),gameEnv["DXVK_FILTER_DEVICE_NAME"],gameEnv["DXVK_FILTER_DEVICE_UUID"],out gpuSummary);
     File.AppendAllText(logPath,"\r\n"+gpuSummary+"\r\n");
     if(!String.IsNullOrEmpty(preferredGpu)) gameEnv["DXVK_FILTER_DEVICE_NAME"]=preferredGpu;
     string layer=ClientPath("Mods/GraphicsOverhaul/vulkan64"), previous=gameEnv["VK_LAYER_PATH"];
     gameEnv["VK_LAYER_PATH"]=layer+(String.IsNullOrEmpty(previous)?"":";"+previous);
     previous=gameEnv["VK_INSTANCE_LAYERS"];
     gameEnv["VK_INSTANCE_LAYERS"]="VK_LAYER_reshade"+(String.IsNullOrEmpty(previous)?"":";"+previous);
     gameEnv["RESHADE_BASE_PATH_OVERRIDE"]=ClientPath("Mods/GraphicsOverhaul/PostFX");
    }
    prelaunch.Stop();
    File.AppendAllText(logPath,"\r\nPre-launch preparation complete: "+prelaunch.ElapsedMilliseconds+" ms.\r\n");
    string readyName="Local\\AetherfallLoginReady-"+Guid.NewGuid().ToString("N");
    using(EventWaitHandle loginReady=new EventWaitHandle(false,EventResetMode.ManualReset,readyName))
    using(EventWaitHandle showClient=new EventWaitHandle(false,EventResetMode.ManualReset,readyName+"-Show")) {
    gameEnv["AETHERFALL_STARTUP_GATE"]=readyName+"-Show";
    gameEnv["AETHERFALL_STARTUP_TRACE"]=logPath+".presentation.log";
    gameEnv["AETHERFALL_LAUNCHER_PID"]=Process.GetCurrentProcess().Id.ToString(CultureInfo.InvariantCulture);
    try {
    gameEnv["AETHERFALL_LOGIN_READY_EVENT"]=readyName;
    using(Process game=Process.Start(start)) {
     bool boostedPriority=false;
     try { game.PriorityClass=ProcessPriorityClass.AboveNormal; boostedPriority=true; } catch(Exception) {}
     File.AppendAllText(logPath,"Game process created: "+game.Id+(boostedPriority?" (startup priority AboveNormal)":"")+"\r\n");
     Stopwatch deadline=Stopwatch.StartNew(); bool windowSeen=false;
     try {
      while(!loginReady.WaitOne(0)) {
       await Task.Run(()=>loginReady.WaitOne(50)); game.Refresh();
       if(game.HasExited) throw new InvalidOperationException("Aion closed during startup (exit "+game.ExitCode+"). See the launch log and client log.txt.");
       if(closeRequested) { busy=false; window.Close(); return; }
       if(deadline.Elapsed>TimeSpan.FromMinutes(4)) throw new InvalidOperationException("The login screen has not reported ready. Check the game window or the launch log.");
       if(!windowSeen && ClientWindow.Find(game.Id)!=IntPtr.Zero) {
        windowSeen=true; Find<Border>("ProgressFill").BeginAnimation(FrameworkElement.WidthProperty,new DoubleAnimation(width*.85,TimeSpan.FromMilliseconds(350)));
       }
      }
     } finally {
      if(boostedPriority) { try { game.Refresh(); if(!game.HasExited) game.PriorityClass=ProcessPriorityClass.Normal; } catch(Exception) {} }
     }
     File.AppendAllText(logPath,"\r\nNative login screen ready: "+deadline.ElapsedMilliseconds+" ms after process start.\r\n");
     Find<Border>("ProgressFill").BeginAnimation(FrameworkElement.WidthProperty,new DoubleAnimation(width,TimeSpan.FromMilliseconds(120)));
     await Task.Delay(120);
     bool giveFocus=GetForegroundWindow()==new System.Windows.Interop.WindowInteropHelper(window).Handle;
     if(giveFocus)AllowSetForegroundWindow((uint)game.Id);
     showClient.Set(); // Reveal only after native login readiness, never HWND creation.
     window.Topmost=false;
     IntPtr loginWindow=IntPtr.Zero;
     Stopwatch revealDeadline=Stopwatch.StartNew();
     while(revealDeadline.Elapsed<TimeSpan.FromSeconds(5)) {
      await Task.Delay(25);game.Refresh();
      if(game.HasExited)throw new InvalidOperationException("Aion closed during the login handoff. See the launch log.");
      loginWindow=ClientWindow.Find(game.Id);
      if(loginWindow!=IntPtr.Zero && ClientWindow.IsWindowVisible(loginWindow))break;
     }
     if(loginWindow==IntPtr.Zero || !ClientWindow.IsWindowVisible(loginWindow))
      throw new InvalidOperationException("Login is ready but the game window has not acknowledged the handoff. See the presentation log.");
     File.AppendAllText(logPath,"Native login window visible after the ready handoff.\r\n");
     if(giveFocus && GetForegroundWindow()==new System.Windows.Interop.WindowInteropHelper(window).Handle)SetForegroundWindow(loginWindow);
    }
    } finally { showClient.Set(); } // Errors/cancellation must never strand a hidden game.
    }
    Find<Border>("ProgressFill").BeginAnimation(FrameworkElement.WidthProperty,new DoubleAnimation(width,TimeSpan.FromMilliseconds(300)));
    Text("StatusTitle").Text="Ready to log in."; Text("StatusDetail").Text="The login screen is ready."; Text("StageCount").Text="";
    Text("LaunchCaption").Text="PLAY AGAIN";
    busy=false; if(preferences.CloseAfter) window.Close(); else window.WindowState=WindowState.Minimized;
   } catch(Exception error) {
    Text("StatusTitle").Text="Launch paused"; Text("StatusDetail").Text=error.Message; Text("StageCount").Text="ACTION NEEDED";
    if(logPath!=null) { try { File.AppendAllText(logPath,"\r\nStopped: "+error+"\r\n"); } catch(IOException) {} Button("OpenLog").Visibility=Visibility.Visible; }
   } finally {
    busy=false; LoadingDisplay(false); Button("Play").IsEnabled=true; Button("SaveSettings").IsEnabled=true; Button("ResetGraphics").IsEnabled=true; languageSelector.SetEnabled(true);
    if(closeRequested && !closed) window.Close();
   }
  }
  void LoadingDisplay(bool loading) {
   window.Topmost=false;
   Visibility value=loading?Visibility.Hidden:Visibility.Visible;
   Find<StackPanel>("StatusHeading").Visibility=value; Text("StatusTitle").Visibility=value;
   Text("StatusDetail").Visibility=value; Text("LaunchCaption").Visibility=value;
   if(loading) { Find<Border>("ProgressFill").BeginAnimation(FrameworkElement.WidthProperty,null); Find<Border>("ProgressFill").Width=0; }
  }
  public static void Open(string path) { try { Process.Start(new ProcessStartInfo(path) { UseShellExecute=true }); } catch(Exception error) { MessageBox.Show(error.Message,"Aion Aetherfall"); } }
  void RenderPreview(string[] args) {
   string destination=null, page="Overview";
   for(int i=0;i+1<args.Length;i++) { if(args[i]=="--preview") destination=args[i+1]; if(args[i]=="--page") page=args[i+1]; }
   if(destination==null) throw new ArgumentException("Provide a preview output file.");
   if(page=="Mods") { Page("Overview"); modsPage.Open(); } else Page(page);
   Text("ServerStatus").Text="Login server offline";
   if(args.Contains("--loading")) { LoadingDisplay(true); Find<Border>("ProgressFill").Width=260; }
   scene.Measure(new Size(1180,744)); scene.Arrange(new Rect(0,0,1180,744)); scene.UpdateLayout();
   RenderTargetBitmap bitmap=new RenderTargetBitmap(1180,744,96,96,PixelFormats.Pbgra32); bitmap.Render(scene);
   PngBitmapEncoder encoder=new PngBitmapEncoder(); encoder.Frames.Add(BitmapFrame.Create(bitmap));
   using(FileStream file=File.Create(destination)) encoder.Save(file);
   activation.Dispose(); mutex.ReleaseMutex(); mutex.Dispose();
  }
 }
}
