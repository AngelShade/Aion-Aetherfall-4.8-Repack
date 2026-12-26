#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <wincred.h>
#include <cwchar>
#include <cstring>
#include <cstdint>
#include <cstdio>
#include "remember_lifecycle.h"
#include "dx9_nv_guard.h"
#include "crysystem_res_guard.h"
#include "../shared/mod_text_catalog.h"
#ifndef REMEMBER_TEST
#include <tlhelp32.h>
#include <cstdlib>
#endif
#pragma comment(lib,"advapi32.lib")
#pragma comment(lib,"user32.lib")

// Aion 4.8 NA x64. All widget access happens on the native UI thread.
namespace {
HMODULE module;
using Ptr=void*;
RememberLifecycle lifecycle;
#ifndef REMEMBER_TEST
#include "startup_gate.h"
#endif
// The launcher supplies a fresh, per-launch event. Signal only from native
// login draws after widget/notice restoration, never from DLL load or HWND creation.
void notifyLauncherLoginReady(){
#ifndef REMEMBER_TEST
    static HANDLE event=nullptr;static bool attempted=false,finished=false;static ULONGLONG firstDraw=0;
    if(finished)return;
    if(!attempted){
        attempted=true;wchar_t name[96]{};
        DWORD count=GetEnvironmentVariableW(L"AETHERFALL_LOGIN_READY_EVENT",name,96);
        const wchar_t prefix[]=L"Local\\AetherfallLoginReady-";
        constexpr size_t prefixSize=(sizeof(prefix)/sizeof(wchar_t))-1;
        if(count!=prefixSize+32||count>=96||wcsncmp(name,prefix,prefixSize)){finished=true;return;}
        for(size_t i=prefixSize;i<count;++i)if(!((name[i]>=L'0'&&name[i]<=L'9')||(name[i]>=L'a'&&name[i]<=L'f'))){finished=true;return;}
        event=OpenEventW(EVENT_MODIFY_STATE,FALSE,name);
        if(!event){finished=true;return;}
    }
    ULONGLONG now=GetTickCount64();
    if(!firstDraw){firstDraw=now;return;}
    // A subsequent visible draw confirms the restored login survived the
    // preceding native render passes, rather than merely being constructed.
    if(now-firstDraw<250)return;
    startup::log("Account/password widgets have survived native login draws; reporting ready.");
    SetEvent(event);CloseHandle(event);event=nullptr;finished=true;
#endif
}
#ifdef REMEMBER_TEST
unsigned char* testGame;
DWORD testVaultError=0;
using NoticeCallback=void(*)(Ptr,const char*);
NoticeCallback testNotice;
#endif
template<class T>T method(Ptr object,size_t offset){return reinterpret_cast<T>((*reinterpret_cast<void***>(object))[offset/8]);}
Ptr find(Ptr dialog,const char* name){return dialog?method<Ptr(*)(Ptr,const char*)>(dialog,0x340)(dialog,name):nullptr;}
void text(Ptr widget,const wchar_t* value){if(widget)method<void(*)(Ptr,const wchar_t*)>(widget,0x290)(widget,value);}
void check(Ptr box,int value){if(box)method<void(*)(Ptr,int)>(box,0x598)(box,value);}
bool checked(Ptr box){return box&&method<int(*)(Ptr)>(box,0x5a8)(box)!=0;}
void status(Ptr dialog,const wchar_t* value){text(find(dialog,"remember_login_status"),mod_text::label(value));}
// Separate each client installation; never read unrelated Windows credentials.
bool target(wchar_t (&out)[96]){
    wchar_t path[32768];DWORD n=GetModuleFileNameW(module,path,32768);
    if(!n||n>=32768)return false;
    CharLowerBuffW(path,n);uint64_t hash=14695981039346656037ULL;
    for(DWORD i=0;i<n;++i){hash^=uint16_t(path[i]);hash*=1099511628211ULL;}
    swprintf_s(out,L"Aetherfall/Aion48/RememberLogin/%016llx",static_cast<unsigned long long>(hash));
    return true;
}
struct Secret {
    wchar_t account[65]{},password[33]{};
    ~Secret(){SecureZeroMemory(this,sizeof *this);}
};
bool bounded(const wchar_t* source,wchar_t* destination,size_t capacity){
    if(!source)return false;
    size_t n=wcsnlen_s(source,capacity);
    if(!n||n>=capacity)return false;
    memcpy(destination,source,(n+1)*sizeof(wchar_t));return true;
}
bool fields(Ptr dialog,Secret& secret){
    auto a=find(dialog,"account"),p=find(dialog,"password");
    return a&&p&&bounded(method<const wchar_t*(*)(Ptr)>(a,0x298)(a),secret.account,65)
        &&bounded(method<const wchar_t*(*)(Ptr)>(p,0x298)(p),secret.password,33);
}
bool erase(){
    wchar_t name[96];if(!target(name))return false;
    return CredDeleteW(name,CRED_TYPE_GENERIC,0)||GetLastError()==ERROR_NOT_FOUND;
}
bool save(const Secret& secret){
    wchar_t name[96];if(!target(name))return false;
    CREDENTIALW c{};c.Type=CRED_TYPE_GENERIC;c.TargetName=name;
    c.UserName=const_cast<wchar_t*>(secret.account);
    c.CredentialBlobSize=DWORD(wcslen(secret.password)*sizeof(wchar_t));
    c.CredentialBlob=reinterpret_cast<BYTE*>(const_cast<wchar_t*>(secret.password));
    c.Persist=CRED_PERSIST_LOCAL_MACHINE;
    bool ok=CredWriteW(&c,0)!=FALSE;
#ifdef REMEMBER_TEST
    testVaultError=ok?0:GetLastError();
#endif
    return ok;
}
// 0 = absent, 1 = restored, -1 = unavailable/invalid. No plaintext file fallback.
int load(Secret& secret){
    wchar_t name[96];if(!target(name))return -1;
    PCREDENTIALW c=nullptr;
    if(!CredReadW(name,CRED_TYPE_GENERIC,0,&c))return GetLastError()==ERROR_NOT_FOUND?0:-1;
    bool valid=c->Type==CRED_TYPE_GENERIC&&c->CredentialBlob&&c->CredentialBlobSize>=2
        &&c->CredentialBlobSize<=64&&c->CredentialBlobSize%2==0
        &&bounded(c->UserName,secret.account,65);
    if(valid){
        memcpy(secret.password,c->CredentialBlob,c->CredentialBlobSize);
        size_t n=c->CredentialBlobSize/sizeof(wchar_t);
        valid=wcsnlen_s(secret.password,33)==n; // reject embedded NULs
    }
    if(c->CredentialBlob)SecureZeroMemory(c->CredentialBlob,c->CredentialBlobSize);
    CredFree(c);return valid?1:-1;
}
void remember(Ptr dialog){
    auto box=find(dialog,"remember_login");if(!box)return;
    if(!checked(box)){
        if(erase())status(dialog,L"");
        else {check(box,1);status(dialog,L"Could not remove the saved login.");}
        return;
    }
    Secret secret;
    if(!fields(dialog,secret))return;
    status(dialog,save(secret)?L"Login saved on this PC.":L"Could not save the login on this PC.");
}
}
void restoreLogin(Ptr dialog){
    auto box=find(dialog,"remember_login");if(!box)return;
    Secret secret;int result=load(secret);check(box,result==1?1:0);
    if(result==1){text(find(dialog,"account"),secret.account);text(find(dialog,"password"),secret.password);}
    status(dialog,result<0?L"Saved login could not be read.":result==1?L"Login saved on this PC.":L"");
}
extern "C" __declspec(dllexport) void AionRememberLoad(Ptr dialog){
    restoreLogin(dialog);lifecycle.arm(dialog);
}
unsigned char* gameBase(){
#ifdef REMEMBER_TEST
    return testGame;
#else
    static auto base=reinterpret_cast<unsigned char*>(GetModuleHandleW(L"Game.dll"));return base;
#endif
}
extern "C" __declspec(dllexport) void AionRememberVisibility(Ptr dialog,uint64_t previous){
    auto game=gameBase();
    if(!game)return;
    auto login=*reinterpret_cast<Ptr*>(game+0x13875d0);
    // The native login Reset observer sends a null widget and the actual
    // dialog pointer here. Stock flag notifications always have a widget.
    // Reset can leave the visible bit unchanged while clearing the fields.
    if(!dialog){lifecycle.reset(login,reinterpret_cast<Ptr>(previous));return;}
    if(dialog!=login)return;
    if(!(previous&1) && (*reinterpret_cast<uint64_t*>(static_cast<unsigned char*>(dialog)+0x30)&1))lifecycle.arm(dialog);
}
extern "C" __declspec(dllexport) void AionRememberRefresh(Ptr dialog){
    auto game=gameBase();
    if(!game||!dialog||dialog!=*reinterpret_cast<Ptr*>(game+0x13875d0)||!(*reinterpret_cast<uint64_t*>(static_cast<unsigned char*>(dialog)+0x30)&1))return;
    static Ptr restored=nullptr;
    if(lifecycle.pending!=dialog){if(restored==dialog)notifyLauncherLoginReady();return;}
    auto notice=find(dialog,"htmlview_notice");
    bool ready=find(dialog,"remember_login")&&find(dialog,"account")&&find(dialog,"password")&&notice;
    if(!lifecycle.consume(dialog,true,ready))return;
    restoreLogin(dialog);
    if(notice){
#ifdef REMEMBER_TEST
        if(testNotice)testNotice(dialog,"native-login-notice");
#else
        // LoginNotice is an XML wrapper around Contents/URL, not an HTML file.
        // Reuse the login dialog's own localized XML reader and SetText path.
        reinterpret_cast<int(*)(Ptr)>(game+0x79df40)(dialog);
#endif
    }
    restored=dialog;notifyLauncherLoginReady();
}
extern "C" __declspec(dllexport) int AionRememberClick(Ptr dialog,Ptr event){
    if(!dialog||!event)return 0;
    Ptr widget=*static_cast<Ptr*>(event);if(!widget)return 0;
    const char* name=method<const char*(*)(Ptr)>(widget,0xa8)(widget);
    if(!name||strcmp(name,"remember_login"))return 0;
    // Native UIButton toggles its checkbox state before dispatching the event.
    if(checked(widget))status(dialog,L"Your login will be saved when you log in.");
    else if(erase())status(dialog,L"");
    else {check(widget,1);status(dialog,L"Could not remove the saved login.");}
    return 1;
}
extern "C" __declspec(dllexport) void AionRememberAction(Ptr,const char* action){
    if(!action||strcmp(action,"login_auth_server"))return;
    auto game=reinterpret_cast<unsigned char*>(GetModuleHandleW(L"Game.dll"));
#ifdef REMEMBER_TEST
    game=testGame;
#endif
    if(game)remember(*reinterpret_cast<Ptr*>(game+0x13875d0));
}
#ifdef REMEMBER_TEST
extern "C" __declspec(dllexport) void AionRememberTestNotice(NoticeCallback notice){testNotice=notice;}
extern "C" __declspec(dllexport) void AionRememberTestSubmit(Ptr dialog){remember(dialog);}
extern "C" __declspec(dllexport) void AionRememberTestBase(unsigned char* base){testGame=base;}
extern "C" __declspec(dllexport) int AionRememberTestDelete(){return erase()?1:0;}
extern "C" __declspec(dllexport) DWORD AionRememberTestError(){return testVaultError;}
extern "C" __declspec(dllexport) int AionRememberTestTarget(wchar_t* out){wchar_t name[96];if(!target(name))return 0;wcscpy_s(out,96,name);return 1;}
extern "C" __declspec(dllexport) int AionRememberTestDx9Guard(){
    if(!dx9_nv_guard::is_nvidia_dx9_umd_path(L"C:\\Windows\\System32\\DriverStore\\FileRepository\\nv_dispig\\nvd3dumx.dll"))return 1;
    if(!dx9_nv_guard::is_nvidia_dx9_umd_path(L"C:\\Windows\\System32\\DriverStore\\FileRepository\\nv_dispig\\nvldumdx.dll"))return 2;
    if(dx9_nv_guard::is_nvidia_dx9_umd_path(L"C:\\Windows\\System32\\aticfx64.dll"))return 3;
    if(dx9_nv_guard::is_nvidia_dx9_umd_path(L"C:\\Windows\\System32\\igd9dxva64.dll"))return 4;
    if(!dx9_nv_guard::is_system_d3d9_path(L"C:\\Windows\\System32\\d3d9.dll",L"C:\\Windows\\System32"))return 5;
    if(dx9_nv_guard::is_system_d3d9_path(L"C:\\Game\\bin64\\d3d9.dll",L"C:\\Windows\\System32"))return 6;
    if(dx9_nv_guard::is_system_d3d9_path(L"C:\\Windows\\System32\\sub\\d3d9.dll",L"C:\\Windows\\System32"))return 7;
    dx9_nv_guard::D3dddiArgCreateDevice cd{};cd.Interface=9;cd.Flags=0x5;
    UINT b=0,a=0;
    if(!dx9_nv_guard::clear_allow_multithreading(&cd,&b,&a)||b!=0x5||a!=0x4||cd.Flags!=0x4)return 8;
    if(dx9_nv_guard::clear_allow_multithreading(&cd,&b,&a)||b!=0x4||a!=0x4)return 9;
    cd.Interface=10;cd.Flags=0x1;
    if(dx9_nv_guard::clear_allow_multithreading(&cd,&b,&a)||cd.Flags!=0x1)return 10;
    return 0;
}
extern "C" __declspec(dllexport) int AionRememberTestCrySystemResGuard(const wchar_t* cry_path){
    using namespace crysystem_res_guard;
    if(!is_sibling_crysystem_path(L"C:\\Aion\\bin64\\crysystem.dll",L"C:\\Aion\\bin64"))return 1;
    if(!is_sibling_crysystem_path(L"C:\\Aion\\bin64\\CrySystem.DLL",L"C:\\Aion\\bin64\\"))return 2;
    if(!is_sibling_crysystem_path(L"\\\\?\\C:\\Aion\\bin64\\crysystem.dll",L"C:\\Aion\\bin64"))return 3;
    if(is_sibling_crysystem_path(L"C:\\Other\\bin64\\crysystem.dll",L"C:\\Aion\\bin64"))return 4;
    if(is_sibling_crysystem_path(L"C:\\Aion\\bin64\\sub\\crysystem.dll",L"C:\\Aion\\bin64"))return 5;
    if(is_sibling_crysystem_path(L"C:\\Aion\\bin64\\d3d9.dll",L"C:\\Aion\\bin64"))return 6;
    if(is_sibling_crysystem_path(L"C:\\Aion\\bin64\\crysystem.dll",L""))return 7;

    auto* buf=static_cast<unsigned char*>(VirtualAlloc(nullptr,0x60000,MEM_RESERVE|MEM_COMMIT,PAGE_READWRITE));
    if(!buf)return 8;
    auto free_buf=[&](){VirtualFree(buf,0,MEM_RELEASE);};
    if(patch_mapped_pe(buf,0x60000,true)!=PatchResult::InvalidHeader){free_buf();return 9;}
    auto* dos=reinterpret_cast<IMAGE_DOS_HEADER*>(buf);
    dos->e_magic=IMAGE_DOS_SIGNATURE;dos->e_lfanew=0x80;
    auto* nt=reinterpret_cast<IMAGE_NT_HEADERS64*>(buf+0x80);
    nt->Signature=IMAGE_NT_SIGNATURE;nt->OptionalHeader.Magic=IMAGE_NT_OPTIONAL_HDR64_MAGIC;
    nt->OptionalHeader.SizeOfImage=0x50800;
    if(patch_mapped_pe(buf,0x60000,true)!=PatchResult::InvalidHeader){free_buf();return 10;}
    nt->OptionalHeader.SizeOfImage=0x60000;
    // Partial match must leave both sites untouched (atomic verification).
    memcpy(buf+RVA_WIDTH_BOUNDS,EXPECTED_WIDTH_STOCK,BOUNDS_PATCH_LEN);
    if(patch_mapped_pe(buf,0x60000,true)!=PatchResult::Mismatch){free_buf();return 11;}
    if(memcmp(buf+RVA_WIDTH_BOUNDS,EXPECTED_WIDTH_STOCK,BOUNDS_PATCH_LEN)!=0){free_buf();return 12;}
    memcpy(buf+RVA_HEIGHT_BOUNDS,EXPECTED_HEIGHT_STOCK,BOUNDS_PATCH_LEN);
    DWORD oldp=0;
    if(!VirtualProtect(buf+RVA_WIDTH_BOUNDS,PATCH_SPAN_BYTES,PAGE_EXECUTE_READ,&oldp)){free_buf();return 13;}
    if(patch_mapped_pe(buf,0x60000,true)!=PatchResult::Patched){free_buf();return 14;}
    if(memcmp(buf+RVA_WIDTH_BOUNDS,EXPECTED_WIDTH_PATCHED,BOUNDS_PATCH_LEN)!=0){free_buf();return 15;}
    if(memcmp(buf+RVA_HEIGHT_BOUNDS,EXPECTED_HEIGHT_PATCHED,BOUNDS_PATCH_LEN)!=0){free_buf();return 16;}
    uint32_t wmax=0,hmax=0;
    memcpy(&wmax,buf+RVA_WIDTH_BOUNDS+MAX_DIM_OFFSET,4);
    memcpy(&hmax,buf+RVA_HEIGHT_BOUNDS+MAX_DIM_OFFSET,4);
    if(wmax!=16384u||hmax!=16384u){free_buf();return 17;}
    if(patch_mapped_pe(buf,0x60000,true)!=PatchResult::AlreadyPatched){free_buf();return 18;}
    free_buf();

    if(cry_path && *cry_path){
        HANDLE f=CreateFileW(cry_path,GENERIC_READ,FILE_SHARE_READ|FILE_SHARE_WRITE,nullptr,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
        if(f==INVALID_HANDLE_VALUE)return 19;
        auto* raw=static_cast<unsigned char*>(VirtualAlloc(nullptr,0x60000,MEM_RESERVE|MEM_COMMIT,PAGE_READWRITE));
        DWORD got=0;
        bool ok=raw && ReadFile(f,raw,0x60000,&got,nullptr) && got==0x60000;
        CloseHandle(f);
        if(!ok){if(raw)VirtualFree(raw,0,MEM_RELEASE);return 20;}
        // First section maps 1:1 (VA 0x1000 == Raw 0x1000, size 0x306000), so raw buffer matches mapped offsets.
        const PatchResult r1=patch_mapped_pe(raw,0x60000,true);
        const PatchResult r2=patch_mapped_pe(raw,0x60000,true);
        VirtualFree(raw,0,MEM_RELEASE);
        if(r1!=PatchResult::Patched||r2!=PatchResult::AlreadyPatched)return 21;
    }
    return 0;
}
#endif
extern "C" __declspec(dllexport) int AionRememberCrySystemResGuardStatus(){
    return static_cast<int>(InterlockedCompareExchange(&crysystem_res_guard::g_status,0,0));
}
extern "C" __declspec(dllexport) int AionStartupSuppressSplash(){
#ifndef REMEMBER_TEST
    return startup::begin()?1:0;
#else
    return 0;
#endif
}
BOOL WINAPI DllMain(HINSTANCE instance,DWORD reason,LPVOID reserved){
    if(reason==DLL_PROCESS_ATTACH){
        module=instance;DisableThreadLibraryCalls(instance);
#ifndef REMEMBER_TEST
        crysystem_res_guard::install(instance);
        dx9_nv_guard::install(instance);
#endif
    } else if(reason==DLL_PROCESS_DETACH && !reserved){
#ifndef REMEMBER_TEST
        dx9_nv_guard::uninstall();
        crysystem_res_guard::uninstall();
#endif
    }
    return TRUE;
}
