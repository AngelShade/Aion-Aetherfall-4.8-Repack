using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.IO.Compression;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;
using System.Xml.Linq;

namespace Aetherfall {
 public sealed class FileStampEntry {
  public long Length, Ticks;
  public string Sha256;
 }
 public sealed class DomainStampEntry {
  public string Key;
  public Dictionary<string,FileStampEntry> Stamps=new Dictionary<string,FileStampEntry>();
 }
 public sealed class StartupCacheData {
  public int Version=1;
  public string ClientRoot;
  public Dictionary<string,FileStampEntry> Files=new Dictionary<string,FileStampEntry>();
  public Dictionary<string,DomainStampEntry> Domains=new Dictionary<string,DomainStampEntry>();
 }

 // Persistent per-client stamp cache (Mods/Launcher/startup-cache.json).
 // Records verified (Length, LastWriteTimeUtc.Ticks) pairs alongside expected SHA-256 digests.
 // Any length/mtime change, client-folder move, or corruption transparently forces a real byte verification.
 public sealed class StartupCache {
  public const string CachePath="Mods/Launcher/startup-cache.json";
  static readonly UTF8Encoding Utf8=new UTF8Encoding(false,true);
  static readonly JavaScriptSerializer Json=new JavaScriptSerializer { MaxJsonLength=64*1024*1024 };
  readonly string root, fullPath;
  readonly StartupCacheData data;
  public bool Dirty;

  StartupCache(string clientRoot,string path,StartupCacheData loaded) {
   root=clientRoot; fullPath=path; data=loaded;
  }

  public static StartupCache Load(string clientRoot) {
   string root=Path.GetFullPath(clientRoot).TrimEnd(Path.DirectorySeparatorChar);
   string path=Path.Combine(root,CachePath.Replace('/',Path.DirectorySeparatorChar));
   StartupCacheData loaded=null;
   if(File.Exists(path)) {
    try {
     var candidate=Json.Deserialize<StartupCacheData>(File.ReadAllText(path,Utf8));
     if(candidate!=null && candidate.Version==1 && String.Equals(candidate.ClientRoot,root,StringComparison.OrdinalIgnoreCase)) {
      if(candidate.Files==null) candidate.Files=new Dictionary<string,FileStampEntry>();
      if(candidate.Domains==null) candidate.Domains=new Dictionary<string,DomainStampEntry>();
      loaded=candidate;
     }
    } catch(Exception) { loaded=null; }
   }
   bool fresh=loaded==null;
   if(fresh) loaded=new StartupCacheData { Version=1, ClientRoot=root };
   return new StartupCache(root,path,loaded) { Dirty=fresh };
  }

  public void Save() {
   if(!Dirty) return;
   try {
    Directory.CreateDirectory(Path.GetDirectoryName(fullPath));
    string temp=fullPath+"."+Guid.NewGuid().ToString("N")+".tmp";
    try {
     File.WriteAllText(temp,Json.Serialize(data),Utf8);
     if(File.Exists(fullPath)) File.Replace(temp,fullPath,null);
     else File.Move(temp,fullPath);
     Dirty=false;
    } finally {
     if(File.Exists(temp)) try { File.Delete(temp); } catch(IOException) {}
    }
   } catch(IOException) {} catch(UnauthorizedAccessException) {}
  }

  public static string Key(string relative) {
   return relative.Replace('\\','/').TrimStart('/').ToLowerInvariant();
  }

  public static FileStampEntry Stat(string fullFilePath) {
   FileInfo info=new FileInfo(fullFilePath);
   if(!info.Exists) return null;
   return new FileStampEntry { Length=info.Length, Ticks=info.LastWriteTimeUtc.Ticks };
  }

  public static string StreamSha256(string fullFilePath) {
   byte[] buffer=new byte[1024*1024];
   using(var sha=SHA256.Create())
   using(var stream=new FileStream(fullFilePath,FileMode.Open,FileAccess.Read,FileShare.ReadWrite|FileShare.Delete,buffer.Length,FileOptions.SequentialScan)) {
    int read;
    while((read=stream.Read(buffer,0,buffer.Length))>0) sha.TransformBlock(buffer,0,read,null,0);
    sha.TransformFinalBlock(buffer,0,0);
    return BitConverter.ToString(sha.Hash).Replace("-","").ToLowerInvariant();
   }
  }

  // Returns true iff the file exists and its SHA-256 matches expectedLowerHex.
  // Skips re-hashing when (Length, Ticks, Sha256) match a previously verified entry and !forceVerify.
  public bool VerifySha256(string fullFilePath,string relativeKey,string expectedLowerHex,bool forceVerify) {
   FileStampEntry current=Stat(fullFilePath);
   if(current==null) return false;
   string key=Key(relativeKey);
   FileStampEntry cached;
   if(!forceVerify && data.Files.TryGetValue(key,out cached) && cached!=null
      && cached.Length==current.Length && cached.Ticks==current.Ticks
      && String.Equals(cached.Sha256,expectedLowerHex,StringComparison.OrdinalIgnoreCase)) {
    return true;
   }
   string actual=StreamSha256(fullFilePath);
   if(!String.Equals(actual,expectedLowerHex,StringComparison.OrdinalIgnoreCase)) {
    if(data.Files.Remove(key)) Dirty=true;
    return false;
   }
   current.Sha256=actual;
   data.Files[key]=current;
   Dirty=true;
   return true;
  }

  public void RecordVerifiedFile(string fullFilePath,string relativeKey,string sha256Lower) {
   FileStampEntry current=Stat(fullFilePath);
   if(current==null) return;
   current.Sha256=sha256Lower.ToLowerInvariant();
   data.Files[Key(relativeKey)]=current;
   Dirty=true;
  }

  public bool DomainMatches(string domain,string expectedKey,bool forceVerify,out Dictionary<string,FileStampEntry> stamps) {
   stamps=null;
   if(forceVerify) return false;
   DomainStampEntry entry;
   if(!data.Domains.TryGetValue(domain,out entry) || entry==null || entry.Stamps==null) return false;
   if(!String.Equals(entry.Key,expectedKey,StringComparison.Ordinal)) return false;
   foreach(var item in entry.Stamps) {
    if(item.Value==null) return false;
    string target=Path.IsPathRooted(item.Key)?item.Key:Path.Combine(root,item.Key.Replace('/',Path.DirectorySeparatorChar));
    FileStampEntry current=Stat(target);
    if(current==null || current.Length!=item.Value.Length || current.Ticks!=item.Value.Ticks) return false;
   }
   stamps=entry.Stamps;
   return true;
  }

  public void SaveDomain(string domain,string key,Dictionary<string,FileStampEntry> stamps) {
   data.Domains[domain]=new DomainStampEntry { Key=key, Stamps=stamps };
   Dirty=true;
  }
 }

 // Streaming single-entry reader for native Aion .pak archives (EOCD + Central Directory seek).
 // Avoids loading 80+ MB archives or slicing 18,000+ unrelated entries just to inspect one XML file.
 public static class FastPak {
  static readonly uint[] CrcTable=MakeCrcTable();
  static uint[] MakeCrcTable() {
   uint[] table=new uint[256];
   for(uint i=0;i<256;i++) {
    uint value=i;
    for(int j=0;j<8;j++) value=(value&1)!=0?(value>>1)^0xedb88320u:value>>1;
    table[i]=value;
   }
   return table;
  }
  static uint Crc32(byte[] bytes) {
   uint crc=0xffffffffu;
   for(int i=0;i<bytes.Length;i++) crc=CrcTable[(crc^bytes[i])&255]^(crc>>8);
   return ~crc;
  }
  static ushort U16(byte[] b,int p) { return BitConverter.ToUInt16(b,p); }
  static uint U32(byte[] b,int p) { return BitConverter.ToUInt32(b,p); }

  struct CdRecord {
   public string Name;
   public ushort Flags, Method;
   public uint Crc, CompSize, UncompSize, LocalOffset;
  }

  static byte[] DecodeRecord(FileStream stream,CdRecord rec,int version) {
   if((rec.Flags&8)!=0) throw new InvalidDataException("Archive data descriptors are unsupported.");
   if(rec.LocalOffset>stream.Length-30) throw new InvalidDataException("Invalid native archive entry offset.");
   stream.Seek(rec.LocalOffset,SeekOrigin.Begin);
   byte[] lfh=new byte[30];
   if(stream.Read(lfh,0,30)!=30 || U32(lfh,0)!=0xfbfcb4afu) throw new InvalidDataException("Invalid native archive local header.");
   if((U16(lfh,6)&8)!=0) throw new InvalidDataException("Archive descriptors are unsupported.");
   int nameLen=U16(lfh,26), extraLen=U16(lfh,28);
   int compSize=checked((int)rec.CompSize), uncompSize=checked((int)rec.UncompSize);
   stream.Seek(rec.LocalOffset+30+nameLen+extraLen,SeekOrigin.Begin);
   byte[] data=new byte[compSize];
   int offset=0;
   while(offset<compSize) {
    int got=stream.Read(data,offset,compSize-offset);
    if(got<=0) throw new InvalidDataException("Unexpected end of native archive entry.");
    offset+=got;
   }
   byte[] key=QuestPakKeys.Keys[version-1];
   int keyOffset=version==1?(compSize&31)*32:(compSize&1023);
   int xorCount=Math.Min(32,data.Length);
   for(int i=0;i<xorCount;i++) data[i]^=key[keyOffset+i];
   if(rec.Method==0) return data;
   if(rec.Method!=8) throw new InvalidDataException("Unsupported native archive compression.");
   using(var deflate=new DeflateStream(new MemoryStream(data),CompressionMode.Decompress))
   using(var plain=new MemoryStream(uncompSize)) {
    deflate.CopyTo(plain);
    return plain.ToArray();
   }
  }

  public static byte[] ReadEntry(string pakPath,string entryName) {
   using(var stream=new FileStream(pakPath,FileMode.Open,FileAccess.Read,FileShare.ReadWrite|FileShare.Delete,65536,FileOptions.RandomAccess)) {
    long fileLength=stream.Length;
    if(fileLength<22) throw new InvalidDataException("Invalid native archive: "+pakPath);
    int tailLen=(int)Math.Min(fileLength,65557);
    byte[] tail=new byte[tailLen];
    stream.Seek(fileLength-tailLen,SeekOrigin.Begin);
    int read=0;
    while(read<tailLen) {
     int got=stream.Read(tail,read,tailLen-read);
     if(got<=0) break;
     read+=got;
    }
    int eocdPos=-1;
    for(int i=tailLen-22;i>=0;i--) {
     if(U32(tail,i)==0xf9fab4afu) {
      int commentLen=U16(tail,i+20);
      if(i+22+commentLen==tailLen) { eocdPos=i; break; }
     }
    }
    if(eocdPos<0) throw new InvalidDataException("Invalid native archive index: "+pakPath);
    int totalEntries=U16(tail,eocdPos+10);
    uint cdSize=U32(tail,eocdPos+12), cdOffset=U32(tail,eocdPos+16);
    if((long)cdOffset+cdSize>fileLength) throw new InvalidDataException("Native archive central directory out of range: "+pakPath);
    byte[] cd=new byte[checked((int)cdSize)];
    stream.Seek(cdOffset,SeekOrigin.Begin);
    int cdRead=0;
    while(cdRead<cd.Length) {
     int got=stream.Read(cd,cdRead,cd.Length-cdRead);
     if(got<=0) throw new InvalidDataException("Truncated native archive central directory.");
     cdRead+=got;
    }
    CdRecord firstNonEmpty=new CdRecord();
    bool hasNonEmpty=false, foundTarget=false;
    CdRecord target=new CdRecord();
    int pos=0, count=0;
    while(pos<cd.Length && U32(cd,pos)==0xfdfeb4afu) {
     int nameLen=U16(cd,pos+28), extraLen=U16(cd,pos+30), commentLen=U16(cd,pos+32);
     int recLen=46+nameLen+extraLen+commentLen;
     if(pos+recLen>cd.Length) throw new InvalidDataException("Truncated central directory entry.");
     string name=Encoding.UTF8.GetString(cd,pos+46,nameLen);
     CdRecord rec=new CdRecord {
      Name=name,
      Flags=U16(cd,pos+8),
      Method=U16(cd,pos+10),
      Crc=U32(cd,pos+16),
      CompSize=U32(cd,pos+20),
      UncompSize=U32(cd,pos+24),
      LocalOffset=U32(cd,pos+42)
     };
     if(!hasNonEmpty && rec.CompSize>0) { firstNonEmpty=rec; hasNonEmpty=true; }
     if(String.Equals(name,entryName,StringComparison.Ordinal)) {
      if(foundTarget) throw new InvalidDataException("Duplicate native archive member: "+entryName);
      target=rec; foundTarget=true;
     }
     pos+=recLen; count++;
    }
    if(count!=totalEntries || pos!=cd.Length) throw new InvalidDataException("Invalid native archive central directory count.");
    if(!foundTarget) throw new InvalidDataException("Native archive entry missing: "+entryName);
    if(!hasNonEmpty) return new byte[0];
    int version=0;
    for(int candidate=1;candidate<=2;candidate++) {
     try {
      byte[] probe=DecodeRecord(stream,firstNonEmpty,candidate);
      if(probe.Length==firstNonEmpty.UncompSize && Crc32(probe)==firstNonEmpty.Crc) { version=candidate; break; }
     } catch(InvalidDataException) {}
    }
    if(version==0) throw new InvalidDataException("Unknown native archive encoding: "+pakPath);
    byte[] result=DecodeRecord(stream,target,version);
    if(result.Length!=target.UncompSize || Crc32(result)!=target.Crc) throw new InvalidDataException("Native archive CRC mismatch: "+entryName);
    return result;
   }
  }
 }

 public sealed class StartupStepResult {
  public bool Handled;
  public string Message;
  public static StartupStepResult Done(string message) { return new StartupStepResult { Handled=true, Message=message }; }
  public static StartupStepResult Fallback() { return new StartupStepResult { Handled=false }; }
 }

 // Native in-process implementations of the normal Play pre-launch checks, eliminating
 // 6 PowerShell cold starts, 3 csc.exe Add-Type compilations, and 1.8 GB of redundant
 // SHA-256 re-hashing on every launch while preserving exact byte/hash guards and falling
 // back to the maintained PowerShell installers whenever first-time setup or repair is needed.
 public static class StartupChecks {
  static readonly UTF8Encoding Utf8=new UTF8Encoding(false,true);
  static readonly JavaScriptSerializer Json=new JavaScriptSerializer { MaxJsonLength=64*1024*1024 };
  static readonly Regex PackageIdRegex=new Regex("^[a-f0-9]{16}$",RegexOptions.CultureInvariant);
  static readonly Regex GraphicsArchiveRegex=new Regex(@"^(Levels/[A-Za-z0-9_-]+/[A-Za-z0-9_-]+\.pak|effects/effects_Textures\.pak)$",RegexOptions.CultureInvariant);
  static readonly Regex Sha256LowerRegex=new Regex("^[a-f0-9]{64}$",RegexOptions.CultureInvariant);

  static bool GameRunning() {
   foreach(string name in new string[]{"aion.bin","aion"})
    foreach(Process p in Process.GetProcessesByName(name)) using(p) { if(!p.HasExited) return true; }
   return false;
  }

  static string ReadJsonText(string path) {
   byte[] bytes=File.ReadAllBytes(path);
   try { return Utf8.GetString(bytes).TrimStart('\ufeff'); }
   catch(DecoderFallbackException) { return Encoding.Default.GetString(bytes); }
  }

  static Dictionary<string,object> ReadJsonObject(string path) {
   return Json.Deserialize<Dictionary<string,object>>(ReadJsonText(path));
  }

  static string Str(Dictionary<string,object> map,string key) {
   object v; return map!=null && map.TryGetValue(key,out v) && v!=null ? Convert.ToString(v,CultureInfo.InvariantCulture) : null;
  }

  static int Int(Dictionary<string,object> map,string key,int fallback=0) {
   object v; return map!=null && map.TryGetValue(key,out v) && v!=null ? Convert.ToInt32(v,CultureInfo.InvariantCulture) : fallback;
  }

  static bool Bool(Dictionary<string,object> map,string key,bool fallback=false) {
   object v; return map!=null && map.TryGetValue(key,out v) && v!=null ? Convert.ToBoolean(v,CultureInfo.InvariantCulture) : fallback;
  }

  static Dictionary<string,object> Obj(Dictionary<string,object> map,string key) {
   object v; return map!=null && map.TryGetValue(key,out v) ? v as Dictionary<string,object> : null;
  }

  static System.Collections.ArrayList Arr(Dictionary<string,object> map,string key) {
   object v; return map!=null && map.TryGetValue(key,out v) ? v as System.Collections.ArrayList : null;
  }

  static byte[] Hex(string s) {
   if(s==null || (s.Length&1)!=0) throw new InvalidDataException("Invalid hexadecimal byte specification.");
   byte[] b=new byte[s.Length/2];
   for(int i=0;i<b.Length;i++) b[i]=Convert.ToByte(s.Substring(i*2,2),16);
   return b;
  }

  static void Require(bool condition,string message) {
   if(!condition) throw new InvalidDataException(message);
  }

  static byte[] ReadSlice(FileStream stream,long offset,int length) {
   if(offset<0 || length<0 || offset+length>stream.Length) return null;
   stream.Seek(offset,SeekOrigin.Begin);
   byte[] buf=new byte[length];
   int read=0;
   while(read<length) {
    int got=stream.Read(buf,read,length-read);
    if(got<=0) return null;
    read+=got;
   }
   return buf;
  }

  static bool BytesAt(FileStream stream,long offset,byte[] expected) {
   byte[] actual=ReadSlice(stream,offset,expected.Length);
   return actual!=null && actual.SequenceEqual(expected);
  }

  static void AtomicWrite(string path,byte[] bytes) {
   string temp=path+".launcher-"+Guid.NewGuid().ToString("N")+".tmp";
   try {
    using(var f=new FileStream(temp,FileMode.CreateNew,FileAccess.Write,FileShare.None)) { f.Write(bytes,0,bytes.Length); f.Flush(true); }
    if(File.Exists(path)) File.Replace(temp,path,null);
    else File.Move(temp,path);
   } finally {
    if(File.Exists(temp)) try { File.Delete(temp); } catch(IOException) {}
   }
  }

  // Minimal streaming PE64 header reader (reads only headers + import directory, never the whole 25 MB DLL).
  sealed class StreamPe64 {
   readonly FileStream stream;
   readonly byte[] sections;
   readonly int sectionCount;
   readonly uint importRva;

   public StreamPe64(FileStream s,string errorMessage) {
    stream=s;
    byte[] dos=ReadSlice(s,0,64);
    Require(dos!=null,"PE file too small.");
    int pe=BitConverter.ToInt32(dos,60);
    byte[] sig=ReadSlice(s,pe,24);
    Require(sig!=null && sig[0]==80 && sig[1]==69 && sig[2]==0 && sig[3]==0 && sig[4]==100 && sig[5]==134,errorMessage);
    sectionCount=BitConverter.ToUInt16(sig,6);
    int optSize=BitConverter.ToUInt16(sig,20);
    int opt=pe+24, table=opt+optSize;
    byte[] optHead=ReadSlice(s,opt,Math.Min(optSize,128));
    Require(optHead!=null && optHead.Length>=124,errorMessage);
    importRva=BitConverter.ToUInt32(optHead,120);
    sections=ReadSlice(s,table,sectionCount*40);
    Require(sections!=null,errorMessage);
   }

   int RvaToOffset(uint rva) {
    for(int i=0;i<sectionCount;i++) {
     int h=i*40;
     uint va=BitConverter.ToUInt32(sections,h+12), size=BitConverter.ToUInt32(sections,h+16);
     if(rva>=va && rva-va<size) return checked((int)(BitConverter.ToUInt32(sections,h+20)+rva-va));
    }
    throw new InvalidDataException("Graphics menu: unmapped native address.");
   }

   public List<byte[]> FindImportDescriptors(string targetModule) {
    var matches=new List<byte[]>();
    int p=RvaToOffset(importRva);
    for(int i=0;i<4096;i++,p+=20) {
     byte[] d=ReadSlice(stream,p,20);
     Require(d!=null,"Graphics menu import table has no terminator.");
     bool zero=true; for(int k=0;k<20;k++) if(d[k]!=0) { zero=false; break; }
     if(zero) return matches;
     int nameOff=RvaToOffset(BitConverter.ToUInt32(d,12));
     byte[] nameBuf=ReadSlice(stream,nameOff,(int)Math.Min(256,stream.Length-nameOff));
     Require(nameBuf!=null,"Graphics menu import name is damaged.");
     int end=Array.IndexOf(nameBuf,(byte)0);
     Require(end>=0 && end<256,"Graphics menu import name is damaged.");
     string mod=Encoding.ASCII.GetString(nameBuf,0,end);
     if(mod.Equals(targetModule,StringComparison.OrdinalIgnoreCase)) matches.Add(d);
    }
    throw new InvalidDataException("Graphics menu import table has no terminator.");
   }
  }

  static string CanonXml(XElement n) {
   return new XElement(n.Name,
    n.Attributes().OrderBy(a=>a.Name.ToString(),StringComparer.Ordinal).Select(a=>new XAttribute(a)),
    n.Nodes().Select(x=>x is XElement?(object)XElement.Parse(CanonXml((XElement)x)):x)
   ).ToString(SaveOptions.DisableFormatting);
  }

  static void VerifyPageScreenWidgets(XElement root,string pakPath,IEnumerable<string> expectedWidgets) {
   var pages=root.DescendantsAndSelf("Widget").Where(x=>(string)x.Attribute("name")=="page_screen").ToList();
   Require(pages.Count==1,"Graphics menu: Screen page is missing or duplicated.");
   var page=pages[0];
   foreach(string text in expectedWidgets) {
    var expected=XElement.Parse(text);
    string name=(string)expected.Attribute("name");
    var found=root.DescendantsAndSelf("Widget").Where(x=>(string)x.Attribute("name")==name).ToList();
    Require(found.Count==1 && found[0].Parent==page && CanonXml(found[0])==CanonXml(expected),
     "Graphics menu control damaged: "+name+" in "+pakPath+". Repair the Graphics menu before launching.");
   }
  }

  // 1. Portable repack path check (replaces Control/Prepare-Client.ps1 when already prepared for this folder).
  public static StartupStepResult PortablePreparation(string root,StartupCache cache,bool forceVerify) {
   string statePath=Path.Combine(root,"Mods","portable-client.json");
   if(!File.Exists(statePath)) return StartupStepResult.Fallback();
   // Let Prepare-Client.ps1 run HDTextures.ps1 -Action Ensure when optional HD component metadata is present.
   if(File.Exists(Path.Combine(root,"Mods","HDTextures","component.json"))) return StartupStepResult.Fallback();
   var state=ReadJsonObject(statePath);
   string oldRoot=Str(state,"preparedRoot"), gameHash=Str(state,"gameDllSha256"), aionHash=Str(state,"aionBinSha256");
   if(String.IsNullOrEmpty(oldRoot) || String.IsNullOrEmpty(gameHash) || String.IsNullOrEmpty(aionHash)) return StartupStepResult.Fallback();
   if(!String.Equals(oldRoot,root,StringComparison.OrdinalIgnoreCase)) return StartupStepResult.Fallback();
   if(!cache.VerifySha256(Path.Combine(root,"bin64","Game.dll"),"bin64/Game.dll",gameHash,forceVerify))
    throw new InvalidDataException("Client binary changed after packaging. No ownership records were changed.");
   if(!cache.VerifySha256(Path.Combine(root,"bin64","aion.bin"),"bin64/aion.bin",aionHash,forceVerify))
    throw new InvalidDataException("Client startup binary changed after packaging.");
   return StartupStepResult.Done("Portable client paths verified.");
  }

  // 2. Graphics menu ownership verification (Schema 2 parity with Mods/GraphicsMenu/Install-GraphicsMenu.ps1).
  public static StartupStepResult GraphicsMenu(string root,StartupCache cache,bool forceVerify) {
   string statePath=Path.Combine(root,"Mods","GraphicsMenu","installed.json");
   if(!File.Exists(statePath)) return StartupStepResult.Fallback();
   var state=ReadJsonObject(statePath);
   if(Str(state,"restoredAt")!=null) return StartupStepResult.Done("Graphics menu has been restored; launch continues without its controls.");
   if(Int(state,"ownershipSchema",0)!=2 || !String.Equals(Str(state,"clientRoot"),root,StringComparison.OrdinalIgnoreCase))
    return StartupStepResult.Fallback();
   string ownPath=Path.Combine(root,"Mods","GraphicsMenu","ownership.json");
   if(!File.Exists(ownPath)) throw new FileNotFoundException("Graphics ownership definition is missing. Repair the Graphics menu support files.",ownPath);

   FileStampEntry stateStamp=StartupCache.Stat(statePath), ownStamp=StartupCache.Stat(ownPath);
   string domainKey="v2|"+stateStamp.Length+"|"+stateStamp.Ticks+"|"+ownStamp.Length+"|"+ownStamp.Ticks;
   Dictionary<string,FileStampEntry> cachedStamps;
   if(cache.DomainMatches("graphics-menu",domainKey,forceVerify,out cachedStamps))
    return StartupStepResult.Done("Graphics menu DLL, import, hook instructions and Screen controls verified.");

   var spec=ReadJsonObject(ownPath);
   Require(Int(spec,"schema",0)==2,"Unsupported Graphics menu ownership definition.");
   string dllHash=Str(spec,"dllHash");
   Require(!String.IsNullOrEmpty(dllHash),"Unsupported Graphics menu ownership definition.");
   string dllRel="bin64/AionGraphicsMenu.dll", dllFull=Path.Combine(root,"bin64","AionGraphicsMenu.dll");
   Require(File.Exists(dllFull) && cache.VerifySha256(dllFull,dllRel,dllHash.ToLowerInvariant(),forceVerify),
    "Graphics menu DLL damaged or missing: bin64/AionGraphicsMenu.dll. Repair it before launching.");

   string gameRel="bin64/Game.dll", gameFull=Path.Combine(root,"bin64","Game.dll");
   Require(File.Exists(gameFull),"Graphics menu requires the supported x64 Game.dll.");
   using(var gs=new FileStream(gameFull,FileMode.Open,FileAccess.Read,FileShare.ReadWrite|FileShare.Delete,4096,FileOptions.RandomAccess)) {
    var pe=new StreamPe64(gs,"Graphics menu requires the supported x64 Game.dll.");
    int sectionOffset=Int(spec,"sectionOffset",-1);
    Require(BytesAt(gs,sectionOffset,Hex(Str(spec,"sectionHeader"))),"Graphics menu import section header damaged in Game.dll.");
    var ranges=Arr(spec,"ranges");
    Require(ranges!=null,"Unsupported Graphics menu ownership definition.");
    foreach(Dictionary<string,object> r in ranges) {
     int offset=Int(r,"offset",-1);
     Require(BytesAt(gs,offset,Hex(Str(r,"installed"))),"Graphics menu hook/import bytes damaged in Game.dll at 0x"+offset.ToString("x",CultureInfo.InvariantCulture)+". Repair it before launching.");
    }
    var own=pe.FindImportDescriptors("AionGraphicsMenu.dll");
    byte[] expectedDesc=Hex(Str(spec,"descriptor"));
    Require(own.Count==1 && own[0].SequenceEqual(expectedDesc),"Graphics menu active import damaged or missing in Game.dll. Repair it before launching.");
   }

   var stamps=new Dictionary<string,FileStampEntry>();
   stamps["Mods/GraphicsMenu/installed.json"]=stateStamp;
   stamps["Mods/GraphicsMenu/ownership.json"]=ownStamp;
   stamps[dllRel]=StartupCache.Stat(dllFull);
   stamps[gameRel]=StartupCache.Stat(gameFull);

   var uiList=Arr(spec,"ui");
   Require(uiList!=null,"Unsupported Graphics menu ownership definition.");
   foreach(Dictionary<string,object> u in uiList) {
    string rel=Str(u,"path"), entry=Str(u,"entry");
    var widgetsArr=Arr(u,"widgets");
    Require(!String.IsNullOrEmpty(rel) && !String.IsNullOrEmpty(entry) && widgetsArr!=null,"Unsupported Graphics menu ownership definition.");
    string pakFull=Path.Combine(root,rel.Replace('/',Path.DirectorySeparatorChar));
    byte[] xmlBytes=FastPak.ReadEntry(pakFull,entry);
    XElement xml=QuestBinaryXml.Decode(xmlBytes);
    VerifyPageScreenWidgets(xml,rel,widgetsArr.Cast<object>().Select(x=>Convert.ToString(x,CultureInfo.InvariantCulture)));
    stamps[rel.Replace('\\','/')]=StartupCache.Stat(pakFull);
   }
   cache.SaveDomain("graphics-menu",domainKey,stamps);
   return StartupStepResult.Done("Graphics menu DLL, import, hook instructions and Screen controls verified.");
  }

  static bool ReadRendererChoice(string root) {
   string path=Path.Combine(root,"DXVK","renderer.ini");
   if(!File.Exists(path)) return true;
   MatchCollection matches=Regex.Matches(File.ReadAllText(path),@"(?im)^Vulkan\s*=\s*([01])\s*$");
   if(matches.Count!=1) throw new InvalidDataException("Invalid DXVK/renderer.ini: expected one Vulkan=0 or Vulkan=1 setting.");
   return matches[0].Groups[1].Value=="1";
  }

  static string ResolveRendererFile(string root,string relative,out string cacheKey) {
   string norm=relative.Replace('\\','/');
   string active=Path.Combine(root,norm.Replace('/',Path.DirectorySeparatorChar));
   if(!norm.Equals("bin32/d3d9.dll",StringComparison.OrdinalIgnoreCase) && !norm.Equals("bin64/d3d9.dll",StringComparison.OrdinalIgnoreCase)) {
    cacheKey=norm; return active;
   }
   string parkedRel=norm.Substring(0,norm.Length-"d3d9.dll".Length)+"d3d9.dxvk-disabled.dll";
   string parked=Path.Combine(root,parkedRel.Replace('/',Path.DirectorySeparatorChar));
   bool hasActive=File.Exists(active), hasParked=File.Exists(parked);
   if(hasActive==hasParked) throw new InvalidDataException("Expected exactly one DXVK copy for "+relative+".");
   cacheKey=hasActive?norm:parkedRel;
   return hasActive?active:parked;
  }

  static void VerifyRendererFiles(string root,Dictionary<string,object> state,StartupCache cache,bool forceVerify,string mismatchPrefix) {
   var files=Arr(state,"files");
   Require(files!=null,"Invalid renderer installation record.");
   foreach(Dictionary<string,object> entry in files) {
    string rel=Str(entry,"path"), installed=Str(entry,"installed");
    if(rel!="bin32/d3d9.dll" && rel!="bin64/d3d9.dll" && rel!="dxvk.conf")
     throw new InvalidDataException("Unexpected renderer file in installation record.");
    string key; string current=ResolveRendererFile(root,rel,out key);
    if(!cache.VerifySha256(current,key,installed,forceVerify))
     throw new InvalidDataException(mismatchPrefix=="select"?"Renderer checksum mismatch: "+rel+". No renderer files changed.":"Installed DXVK files changed.");
   }
  }

  // 3. Renderer selection (parity with Mods/Renderer/SelectRenderer.ps1).
  public static StartupStepResult SelectRenderer(string root,StartupCache cache,bool forceVerify) {
   string statePath=Path.Combine(root,"Mods","Renderer","installed.json");
   if(!File.Exists(statePath)) return StartupStepResult.Fallback();
   var state=ReadJsonObject(statePath);
   if(!String.Equals(Str(state,"clientRoot"),root,StringComparison.OrdinalIgnoreCase) || Str(state,"restoredAt")!=null)
    return StartupStepResult.Fallback();
   bool enabled=ReadRendererChoice(root);
   var files=Arr(state,"files");
   Require(files!=null,"Invalid renderer installation record.");
   var moves=new List<KeyValuePair<string,string>>();
   var movedHashes=new List<KeyValuePair<string,string>>();
   foreach(Dictionary<string,object> entry in files) {
    string rel=Str(entry,"path"), installed=Str(entry,"installed");
    if(rel!="bin32/d3d9.dll" && rel!="bin64/d3d9.dll" && rel!="dxvk.conf")
     throw new InvalidDataException("Unexpected renderer file in installation record.");
    string key; string current=ResolveRendererFile(root,rel,out key);
    if(!cache.VerifySha256(current,key,installed,forceVerify))
     throw new InvalidDataException("Renderer checksum mismatch: "+rel+". No renderer files changed.");
    if(rel=="dxvk.conf") continue;
    string destRel=enabled?rel:rel.Substring(0,rel.Length-"d3d9.dll".Length)+"d3d9.dxvk-disabled.dll";
    string dest=Path.Combine(root,destRel.Replace('/',Path.DirectorySeparatorChar));
    if(!String.Equals(current,dest,StringComparison.OrdinalIgnoreCase)) {
     moves.Add(new KeyValuePair<string,string>(current,dest));
     movedHashes.Add(new KeyValuePair<string,string>(destRel,installed));
    }
   }
   string val=enabled?"1":"0";
   string wantIni="[Renderer]\r\nVulkan="+val+"\r\nActiveVulkan="+val+"\r\n";
   string wantEnv="@set \"AION_USE_VULKAN="+val+"\"\r\n";
   string iniPath=Path.Combine(root,"DXVK","renderer.ini");
   string envPath=Path.Combine(root,"Mods","Renderer","renderer-env.bat");
   if(GameRunning()) {
    if(moves.Count>0) throw new InvalidOperationException("Exit all Aion clients normally before switching renderers.");
    if(!File.Exists(envPath) || !String.Equals(File.ReadAllText(envPath),wantEnv,StringComparison.Ordinal))
     throw new InvalidOperationException("Exit all Aion clients normally before repairing the renderer environment.");
    return StartupStepResult.Done("Renderer verified; additional client will use the current renderer.");
   }
   var done=new List<KeyValuePair<string,string>>();
   try {
    foreach(var m in moves) { File.Move(m.Key,m.Value); done.Add(m); }
    if(!File.Exists(iniPath) || !String.Equals(File.ReadAllText(iniPath,Encoding.ASCII),wantIni,StringComparison.Ordinal))
     File.WriteAllText(iniPath,wantIni,Encoding.ASCII);
    if(!File.Exists(envPath) || !String.Equals(File.ReadAllText(envPath,Encoding.ASCII),wantEnv,StringComparison.Ordinal))
     File.WriteAllText(envPath,wantEnv,Encoding.ASCII);
   } catch {
    foreach(var m in done) try { File.Move(m.Value,m.Key); } catch(IOException) {}
    throw;
   }
   for(int i=0;i<done.Count;i++) cache.RecordVerifiedFile(done[i].Value,movedHashes[i].Key,movedHashes[i].Value);
   return StartupStepResult.Done(enabled?"Renderer selected: Vulkan (DXVK).":"Renderer selected: system Direct3D 9. Vulkan post effects are disabled.");
  }

  // 4. Native cursor patch verification (always verifies the 4 live bytes directly via seek, < 1 ms).
  public static StartupStepResult CursorFix(string root,StartupCache cache,bool forceVerify) {
   string statePath=Path.Combine(root,"Mods","Renderer","installed.json");
   if(!File.Exists(statePath)) return StartupStepResult.Fallback();
   var state=ReadJsonObject(statePath);
   if(Str(state,"restoredAt")!=null) return StartupStepResult.Done("Renderer was restored; CursorFix is inactive.");
   var patch=Obj(state,"nativeCursorPatch");
   string[] paths={ "bin64/XRenderD3D9.dll", "bin64/Game.dll" };
   int[] offsets={ 0x1202d7, 0x551c96 };
   byte[][] originals={ new byte[]{ 0x7c, 0x0c }, new byte[]{ 0x78, 0x18 } };
   byte[] nop={ 0x90, 0x90 };
   if(patch!=null && Str(patch,"restoredAt")!=null) {
    for(int i=0;i<2;i++) {
     using(var s=new FileStream(Path.Combine(root,paths[i].Replace('/',Path.DirectorySeparatorChar)),FileMode.Open,FileAccess.Read,FileShare.ReadWrite|FileShare.Delete,4096,FileOptions.RandomAccess))
      Require(BytesAt(s,offsets[i],originals[i]),"Restored cursor instructions changed in "+paths[i]+".");
    }
    return StartupStepResult.Done("CursorFix remains restored; use -Reinstall to enable it again.");
   }
   VerifyRendererFiles(root,state,cache,forceVerify,"cursor");
   if(patch==null || Int(patch,"ownershipSchema",0)!=2 || !String.Equals(Str(state,"clientRoot"),root,StringComparison.OrdinalIgnoreCase))
    return StartupStepResult.Fallback();
   for(int i=0;i<2;i++) {
    using(var s=new FileStream(Path.Combine(root,paths[i].Replace('/',Path.DirectorySeparatorChar)),FileMode.Open,FileAccess.Read,FileShare.ReadWrite|FileShare.Delete,4096,FileOptions.RandomAccess)) {
     new StreamPe64(s,"Graphics menu requires the supported x64 Game.dll.");
     Require(BytesAt(s,offsets[i],nop),"Native cursor instructions damaged in "+paths[i]+" at 0x"+offsets[i].ToString("x",CultureInfo.InvariantCulture)+". Repair CursorFix before launching.");
    }
   }
   return StartupStepResult.Done("Native cursor instruction bytes verified (four bytes).");
  }

  static readonly Encoding Latin1=Encoding.GetEncoding(28591);
  static string XorSystemCfgLine(string line) {
   if(line.Length==0 || line.StartsWith("--",StringComparison.Ordinal)) return line;
   byte[] bytes=Latin1.GetBytes(line);
   for(int i=0;i<bytes.Length;i++) bytes[i]=(byte)(bytes[i]^255);
   return Latin1.GetString(bytes);
  }

  static bool PatchSystemCfg(string configPath,Dictionary<string,string> updates,bool ignoreCaseKey,bool checkRunningBeforeWrite,string runningError) {
   if(!File.Exists(configPath)) throw new FileNotFoundException("Aion system.cfg was not found.",configPath);
   byte[] original=File.ReadAllBytes(configPath);
   string raw=Latin1.GetString(original);
   if(!raw.StartsWith("-- [System-Configuration Ver1.0]",StringComparison.Ordinal))
    throw new InvalidDataException("Unsupported Aion system.cfg format.");
   string[] parts=Regex.Split(raw,"(\r\n|\n|\r)");
   var lookup=ignoreCaseKey?new Dictionary<string,string>(updates,StringComparer.OrdinalIgnoreCase):updates;
   var seen=new HashSet<string>(ignoreCaseKey?StringComparer.OrdinalIgnoreCase:StringComparer.Ordinal);
   bool anyChange=false;
   for(int i=0;i<parts.Length;i+=2) {
    string decoded=XorSystemCfgLine(parts[i]);
    Match m=Regex.Match(decoded,@"^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$");
    if(m.Success) {
     string k=m.Groups[1].Value, wanted;
     if(lookup.TryGetValue(k,out wanted)) {
      seen.Add(k);
      if(wanted!=null) {
       string canonicalKey=ignoreCaseKey?updates.Keys.First(x=>String.Equals(x,k,StringComparison.OrdinalIgnoreCase)):k;
       string encoded=XorSystemCfgLine(canonicalKey+" = "+wanted);
       if(!String.Equals(parts[i],encoded,StringComparison.Ordinal)) { parts[i]=encoded; anyChange=true; }
      }
     }
    }
   }
   string result=String.Concat(parts);
   foreach(var kv in updates) {
    if(!seen.Contains(kv.Key) && kv.Value!=null) {
     if(!result.EndsWith("\n",StringComparison.Ordinal) && !result.EndsWith("\r",StringComparison.Ordinal)) result+="\r\n";
     result+=XorSystemCfgLine(kv.Key+" = "+kv.Value)+"\r\n";
     anyChange=true;
    }
   }
   if(!anyChange || String.Equals(raw,result,StringComparison.Ordinal)) return false;
   if(checkRunningBeforeWrite && GameRunning()) throw new InvalidOperationException(runningError);
   AtomicWrite(configPath,Latin1.GetBytes(result));
   return true;
  }

  // 5. High Quality profile startup check (parity with Mods/Renderer/QualityProfile.ps1 -Startup).
  public static StartupStepResult QualityProfileStartup(string root) {
   if(GameRunning()) return StartupStepResult.Done("Another Aion client is running; reusing current graphics settings.");
   string stateRoot=Path.Combine(root,"Mods","Renderer");
   string appliedMarker=Path.Combine(stateRoot,"profile-applied.json");
   string baselineCfg=Path.Combine(stateRoot,"profile-original","system.cfg");
   if(!File.Exists(appliedMarker) && !File.Exists(baselineCfg)) return StartupStepResult.Fallback();
   string configPath=Path.Combine(root,"system.cfg");
   if(!File.Exists(configPath)) return StartupStepResult.Fallback();
   string raw=Latin1.GetString(File.ReadAllBytes(configPath));
   if(!raw.StartsWith("-- [System-Configuration Ver1.0]",StringComparison.Ordinal))
    throw new InvalidDataException("Unsupported Aion system.cfg format.");
   var existing=new Dictionary<string,string>(StringComparer.Ordinal);
   foreach(string line in Regex.Split(raw,"\r\n|\n|\r")) {
    string decoded=XorSystemCfgLine(line);
    Match m=Regex.Match(decoded,@"^\s*([A-Za-z0-9_]+)\s*=\s*(.*?)\s*$");
    if(m.Success) existing[m.Groups[1].Value]=m.Groups[2].Value;
   }
   var compat=new Dictionary<string,string>(StringComparer.Ordinal);
   string cursorVal, fpsVal;
   if(!existing.TryGetValue("r_3dvision_cursor",out cursorVal) || cursorVal!="\"1\"") compat["r_3dvision_cursor"]="\"1\"";
   if(!existing.TryGetValue("g_maxfps",out fpsVal) || fpsVal=="\"60\"") compat["g_maxfps"]="\"500\"";
   if(compat.Count>0) PatchSystemCfg(configPath,compat,false,false,null);
   if(!File.Exists(appliedMarker)) {
    Directory.CreateDirectory(stateRoot);
    File.WriteAllText(appliedMarker,Json.Serialize(new { schema=1, appliedAt=DateTime.Now.ToString("o",CultureInfo.InvariantCulture), mode="preserved" }),Utf8);
   }
   return StartupStepResult.Done("Preserving your saved graphics settings (initial High Quality profile already applied).");
  }

  // 6. Client free-flight check (parity with Mods/FreeFlight/Install-FreeFlight.ps1).
  public static StartupStepResult FreeFlight(string root) {
   string configPath=Path.Combine(root,"system.cfg");
   if(!File.Exists(configPath)) throw new FileNotFoundException("Aion system.cfg was not found.",configPath);
   var updates=new Dictionary<string,string>(StringComparer.Ordinal) { { "g_freefly", "\"1\"" } };
   PatchSystemCfg(configPath,updates,true,true,"Close Aion before applying its startup flight setting.");
   return StartupStepResult.Done("Client free flight is enabled for this launch.");
  }

  // 7. World artwork package verification (parity with Mods/GraphicsOverhaul/Install-GraphicsOverhaul.ps1).
  // Falls back to PowerShell when a brand-new or unapplied package needs backup + installation.
  public static StartupStepResult GraphicsOverhaul(string root,string packageId,StartupCache cache,bool forceVerify) {
   if(String.IsNullOrEmpty(packageId) || !PackageIdRegex.IsMatch(packageId))
    throw new InvalidDataException("The graphics package name is invalid.");
   string goRoot=Path.Combine(root,"Mods","GraphicsOverhaul");
   string statePath=Path.Combine(goRoot,"installed.json");
   string pkgPath=Path.Combine(goRoot,"packages",packageId);
   string manifestPath=Path.Combine(pkgPath,"manifest.json");
   if(!File.Exists(statePath) || !File.Exists(manifestPath)) return StartupStepResult.Fallback();

   var state=ReadJsonObject(statePath);
   if(!String.Equals(Str(state,"packageId"),packageId,StringComparison.Ordinal) || Bool(state,"restored",false))
    return StartupStepResult.Fallback();
   if(!String.Equals(Str(state,"clientRoot"),root,StringComparison.OrdinalIgnoreCase))
    return StartupStepResult.Fallback();

   FileStampEntry stateStamp=StartupCache.Stat(statePath), manifestStamp=StartupCache.Stat(manifestPath);
   string domainKey=packageId+"|"+stateStamp.Length+"|"+stateStamp.Ticks+"|"+manifestStamp.Length+"|"+manifestStamp.Ticks;
   Dictionary<string,FileStampEntry> cachedStamps;
   if(cache.DomainMatches("graphics-overhaul",domainKey,forceVerify,out cachedStamps))
    return StartupStepResult.Done("Broad graphics package verified.");

   var manifest=ReadJsonObject(manifestPath);
   var files=Arr(manifest,"files");
   string manifestId=Str(manifest,"packageId");
   if(Int(manifest,"schema",0)!=1 || !PackageIdRegex.IsMatch(manifestId??"") || files==null || files.Count<1)
    throw new InvalidDataException("Unsupported graphics manifest.");
   if(!String.Equals(manifestId,packageId,StringComparison.Ordinal))
    throw new InvalidDataException("Graphics restore record mismatch.");
   if(!String.Equals(Str(manifest,"clientRoot"),root,StringComparison.OrdinalIgnoreCase))
    throw new InvalidDataException("Package belongs to another client.");

   var seen=new HashSet<string>(StringComparer.OrdinalIgnoreCase);
   var domainStamps=new Dictionary<string,FileStampEntry>();
   domainStamps["Mods/GraphicsOverhaul/installed.json"]=stateStamp;
   domainStamps["Mods/GraphicsOverhaul/packages/"+packageId+"/manifest.json"]=manifestStamp;

   int installedCount=0, originalCount=0;
   foreach(Dictionary<string,object> entry in files) {
    string rel=Str(entry,"path"), origHash=Str(entry,"original"), stagedHash=Str(entry,"staged");
    if(String.IsNullOrEmpty(rel) || !GraphicsArchiveRegex.IsMatch(rel) || !seen.Add(rel)
       || !Sha256LowerRegex.IsMatch(origHash??"") || !Sha256LowerRegex.IsMatch(stagedHash??""))
     throw new InvalidDataException("Unsupported archive path or hash.");

    string pkgRel="Mods/GraphicsOverhaul/packages/"+packageId+"/"+rel;
    string pkgFile=Path.Combine(pkgPath,rel.Replace('/',Path.DirectorySeparatorChar));
    if(!File.Exists(pkgFile) || !cache.VerifySha256(pkgFile,pkgRel,stagedHash,forceVerify))
     throw new InvalidDataException("Package checksum failed: "+rel);

    string liveFile=Path.Combine(root,rel.Replace('/',Path.DirectorySeparatorChar));
    if(!File.Exists(liveFile))
     throw new InvalidDataException("Archive changed after preparation: "+rel+". No files changed.");
    if(cache.VerifySha256(liveFile,rel,stagedHash,forceVerify)) {
     installedCount++;
     domainStamps[pkgRel]=StartupCache.Stat(pkgFile);
     domainStamps[rel]=StartupCache.Stat(liveFile);
    } else {
     string actual=StartupCache.StreamSha256(liveFile);
     if(String.Equals(actual,origHash,StringComparison.OrdinalIgnoreCase)) {
      originalCount++;
     } else {
      throw new InvalidDataException("Archive changed after preparation: "+rel+". No files changed.");
     }
    }
   }
   if(installedCount==files.Count) {
    cache.SaveDomain("graphics-overhaul",domainKey,domainStamps);
    return StartupStepResult.Done("Broad graphics package verified.");
   }
   if(originalCount==files.Count) return StartupStepResult.Fallback();
   throw new InvalidDataException("Mixed archive states detected. No files changed.");
  }
 }
}
