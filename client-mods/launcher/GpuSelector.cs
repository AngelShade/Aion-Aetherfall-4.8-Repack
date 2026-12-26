using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Runtime.InteropServices;
using System.Text.RegularExpressions;

namespace Aetherfall {
 public sealed class GpuAdapterInfo {
  public string Name;
  public uint VendorId;
  public ulong DedicatedVideoMemory;
  public bool Software;
  public bool Integrated;
 }

 // Enumerates hardware GPUs through native DXGI so Vulkan/DXVK on hybrid iGPU+dGPU
 // systems prefers the discrete GPU instead of hanging on an integrated adapter.
 // Single-GPU systems and user-configured DXVK_FILTER_DEVICE_NAME / dxvk.deviceFilter are left untouched.
 public static class GpuSelector {
  const uint DXGI_ADAPTER_FLAG_SOFTWARE = 2;
  const uint VENDOR_MICROSOFT = 0x1414;
  const uint VENDOR_INTEL = 0x8086;
  const uint VENDOR_AMD = 0x1002;
  const uint VENDOR_NVIDIA = 0x10DE;
  const ulong GIB = 1024UL * 1024UL * 1024UL;

  [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
  struct DXGI_ADAPTER_DESC1 {
   [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)]
   public string Description;
   public uint VendorId;
   public uint DeviceId;
   public uint SubSysId;
   public uint Revision;
   public UIntPtr DedicatedVideoMemory;
   public UIntPtr DedicatedSystemMemory;
   public UIntPtr SharedSystemMemory;
   public long AdapterLuid;
   public uint Flags;
  }

  [ComImport, Guid("770aae78-f26f-4dba-a829-253c83d1b387"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IDXGIFactory1 {
   int SetPrivateData(ref Guid name, uint size, IntPtr data);
   int SetPrivateDataInterface(ref Guid name, IntPtr unknown);
   int GetPrivateData(ref Guid name, ref uint size, IntPtr data);
   int GetParent(ref Guid riid, out IntPtr parent);
   int EnumAdapters(uint index, out IntPtr adapter);
   int MakeWindowAssociation(IntPtr hwnd, uint flags);
   int GetWindowAssociation(out IntPtr hwnd);
   int CreateSwapChain(IntPtr device, IntPtr desc, out IntPtr swapChain);
   int CreateSoftwareAdapter(IntPtr module, out IntPtr adapter);
   [PreserveSig] int EnumAdapters1(uint index, out IDXGIAdapter1 adapter);
   [PreserveSig] bool IsCurrent();
  }

  [ComImport, Guid("29038f61-3839-4626-91fd-086879011a05"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
  interface IDXGIAdapter1 {
   int SetPrivateData(ref Guid name, uint size, IntPtr data);
   int SetPrivateDataInterface(ref Guid name, IntPtr unknown);
   int GetPrivateData(ref Guid name, ref uint size, IntPtr data);
   int GetParent(ref Guid riid, out IntPtr parent);
   int EnumOutputs(uint index, out IntPtr output);
   int GetDesc(IntPtr desc);
   int CheckInterfaceSupport(ref Guid interfaceName, out long umdVersion);
   [PreserveSig] int GetDesc1(out DXGI_ADAPTER_DESC1 desc);
  }

  [DllImport("dxgi.dll")]
  static extern int CreateDXGIFactory1(ref Guid riid, [MarshalAs(UnmanagedType.Interface)] out IDXGIFactory1 factory);

  public static bool IsIntegrated(string name, uint vendorId, ulong dedicatedVram) {
   string lower = (name ?? "").ToLowerInvariant();
   if (vendorId == VENDOR_NVIDIA) return false;
   if (vendorId == VENDOR_INTEL) {
    if (lower.Contains("arc")) return false;
    return dedicatedVram < 3UL * GIB;
   }
   if (vendorId == VENDOR_AMD) {
    if (dedicatedVram < 2UL * GIB && (lower.Contains("radeon(tm) graphics") || lower.Contains("radeon graphics")
     || lower.Contains("vega") || lower.Contains("apu") || lower.Contains("610m") || lower.Contains("660m")
     || lower.Contains("680m") || lower.Contains("740m") || lower.Contains("760m") || lower.Contains("780m")
     || lower.Contains("880m") || lower.Contains("890m"))) return true;
    return dedicatedVram < 2UL * GIB && !lower.Contains("rx ") && !lower.Contains("pro ") && !lower.Contains("firepro");
   }
   return dedicatedVram < 1UL * GIB;
  }

   public static List<GpuAdapterInfo> EnumerateHardwareAdapters() {
   var result = new List<GpuAdapterInfo>();
   var seen = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
   Guid iid = new Guid("770aae78-f26f-4dba-a829-253c83d1b387");
   IDXGIFactory1 factory = null;
   try {
    if (CreateDXGIFactory1(ref iid, out factory) != 0 || factory == null) return result;
    for (uint i = 0; i < 16; i++) {
     IDXGIAdapter1 adapter;
     int hr = factory.EnumAdapters1(i, out adapter);
     if (hr != 0 || adapter == null) break;
     try {
      DXGI_ADAPTER_DESC1 desc;
      if (adapter.GetDesc1(out desc) != 0) continue;
      bool software = (desc.Flags & DXGI_ADAPTER_FLAG_SOFTWARE) != 0 || desc.VendorId == VENDOR_MICROSOFT;
      if (software) continue;
      string name = (desc.Description ?? "").Trim();
      if (string.IsNullOrEmpty(name)) continue;
      ulong vram = desc.DedicatedVideoMemory.ToUInt64();
      string key = name + "|" + desc.VendorId + "|" + vram;
      if (!seen.Add(key)) continue;
      result.Add(new GpuAdapterInfo {
       Name = name,
       VendorId = desc.VendorId,
       DedicatedVideoMemory = vram,
       Software = false,
       Integrated = IsIntegrated(name, desc.VendorId, vram)
      });
     } finally {
      Marshal.ReleaseComObject(adapter);
     }
    }
   } catch {
    // Non-fatal: fall back to DXVK's default device selection.
   } finally {
    if (factory != null) Marshal.ReleaseComObject(factory);
   }
   return result;
  }

  public static bool HasConfigDeviceFilter(string dxvkConfPath) {
   if (string.IsNullOrEmpty(dxvkConfPath) || !File.Exists(dxvkConfPath)) return false;
   try {
    foreach (string raw in File.ReadAllLines(dxvkConfPath)) {
     string line = raw.Trim();
     if (line.Length == 0 || line.StartsWith("#")) continue;
     if (Regex.IsMatch(line, @"^dxvk\.deviceFilter\s*=\s*\S", RegexOptions.IgnoreCase)) return true;
    }
   } catch {}
   return false;
  }

  // Pure selection logic (also exercised by offline checks).
  public static string PickDiscreteAdapter(IList<GpuAdapterInfo> adapters) {
   if (adapters == null) return null;
   var hardware = adapters.Where(a => a != null && !a.Software && !string.IsNullOrWhiteSpace(a.Name)).ToList();
   if (hardware.Count < 2) return null;
   var discrete = hardware.Where(a => !a.Integrated).OrderByDescending(a => a.DedicatedVideoMemory).ToList();
   if (discrete.Count == 0) return null;
   // Only force DXVK_FILTER_DEVICE_NAME when an integrated GPU is also present (hybrid system)
   // or one discrete GPU has substantially more dedicated VRAM than another hardware GPU.
   bool hasIntegrated = hardware.Any(a => a.Integrated);
   var best = discrete[0];
   if (hasIntegrated) return best.Name;
   var second = hardware.Where(a => a != best).OrderByDescending(a => a.DedicatedVideoMemory).FirstOrDefault();
   if (second != null && best.DedicatedVideoMemory >= 2UL * GIB && best.DedicatedVideoMemory >= second.DedicatedVideoMemory * 2UL)
    return best.Name;
   return null;
  }

  public static string ResolveForVulkan(string dxvkConfPath, string existingFilterEnv, string existingUuidEnv, out string summary) {
   if (!string.IsNullOrWhiteSpace(existingFilterEnv) || !string.IsNullOrWhiteSpace(existingUuidEnv)) {
    summary = "Vulkan GPU selection: keeping user DXVK_FILTER_DEVICE environment override.";
    return null;
   }
   if (HasConfigDeviceFilter(dxvkConfPath)) {
    summary = "Vulkan GPU selection: keeping user dxvk.deviceFilter setting from dxvk.conf.";
    return null;
   }
   var adapters = EnumerateHardwareAdapters();
   if (adapters.Count == 0) {
    summary = "Vulkan GPU selection: DXGI reported no hardware adapters; using DXVK default.";
    return null;
   }
   string list = string.Join(", ", adapters.Select(a => a.Name + " (" + (a.DedicatedVideoMemory / (1024UL * 1024UL)) + " MB" + (a.Integrated ? ", iGPU" : ", dGPU") + ")"));
   string chosen = PickDiscreteAdapter(adapters);
   if (chosen == null) {
    summary = "Vulkan GPU selection: " + list + " -> using DXVK default.";
    return null;
   }
   summary = "Vulkan GPU selection: " + list + " -> preferring discrete GPU \"" + chosen + "\".";
   return chosen;
  }
 }
}
