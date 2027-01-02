#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <atomic>
#include <winsock2.h>
#include <windows.h>
#include <wincodec.h>
#include <wrl/client.h>
#include <bcrypt.h>
#include <winhttp.h>
#include <xaudio2.h>
#pragma comment(lib,"xaudio2.lib")
#define AETHERFALL_WEB_OWNER
#include "../shared/web_endpoint.h"
#include "aion2_window.h"
#include "icon_codec.h"
#include <filesystem>
#include <fstream>
#include <list>
#include <memory>
#include <mutex>
#include <cctype>
#include <cmath>
#include <cstdio>
#include <string>
#include <unordered_map>
#include <future>
#include <chrono>
#include <sstream>
#include <algorithm>
#include <regex>
#include "web_shells.h"
#include "web_relay.h"

namespace {
using Microsoft::WRL::ComPtr;
using Ptr=void*;
using Callback=Ptr(__cdecl*)(Ptr,Ptr);
using Create=Ptr(__cdecl*)(int,int,bool);
using Resize=void(__cdecl*)(Ptr,int,int,bool,int);
using LoadUrl=void(__cdecl*)(Ptr,Ptr,Ptr,Ptr,Ptr);
using Set=void(__cdecl*)(Ptr,Callback);
using Destroy=void(__cdecl*)(Ptr);
namespace wardrobe { void destroy(Ptr view); }
Ptr(__cdecl* request_url)(Ptr);
void(__cdecl* request_header)(Ptr,Ptr,Ptr);
size_t(__cdecl* to_utf8)(Ptr,char*,size_t);
Ptr(__cdecl* from_wide)(const wchar_t*,size_t);
void(__cdecl* destroy_string)(Ptr);
Ptr(__cdecl* response_create)(size_t,const unsigned char*,Ptr);
Set set_callback,original_set;
Create original_create;
Resize original_resize;
LoadUrl original_load_url=nullptr;
Destroy original_destroy;
HMODULE own_module;
HANDLE archive=INVALID_HANDLE_VALUE;
std::mutex cache_mutex,callback_mutex;
std::mutex relay_views_mutex;
std::unordered_map<Ptr,web_relay::Snapshot> relay_views;
struct PendingRelayGrant { web_relay::Snapshot state; std::string url; };
std::unordered_map<int,PendingRelayGrant> relay_view_ids;
std::once_flag initialize_once;
std::once_flag connection_once;
std::once_flag log_path_once;
bool connection_initialized=false;
bool initialized=false;
std::filesystem::path log_path;
std::mutex log_mutex;
void ensure_log_path(){
    std::call_once(log_path_once,[]{try{
        wchar_t path[32768];DWORD count=GetModuleFileNameW(own_module,path,DWORD(std::size(path)));if(!count||count>=std::size(path))return;
        auto root=std::filesystem::path(path).parent_path().parent_path();std::error_code error;std::filesystem::create_directories(root/L"Logs",error);
        std::lock_guard<std::mutex> lock(log_mutex);
        log_path=root/L"Logs"/(L"NativeIcons."+std::to_wstring(GetCurrentProcessId())+L".log");
    }catch(...){}});
}
bool logged_market=false,logged_shop=false;
unsigned char* web_game=nullptr;
struct WebMetadata { std::string origin,message;std::array<uint8_t,16> token{};int scale=100,flags=0;bool received=false; };
WebMetadata web_metadata;
std::mutex web_mutex;
aetherfall_web::Endpoint server_endpoint(const char* expected=nullptr){
    aetherfall_web::Endpoint out;std::lock_guard<std::mutex> lock(web_mutex);
    bool same=web_game&&web_metadata.received&&!std::memcmp(web_game+0x130c8f0,web_metadata.token.data(),16);
    if(same&&expected){constexpr char hex[]="0123456789abcdef";std::string id;for(uint8_t b:web_metadata.token){id+=hex[b>>4];id+=hex[b&15];}same=id==expected;}
    if(same){out=aetherfall_web::parse(aetherfall_web::wide(web_metadata.origin));out.text_scale=web_metadata.scale;out.flags=web_metadata.flags;if(!web_metadata.message.empty())out.error=web_metadata.message;}
    return out;
}
bool relay_session_valid(const char* expected,const aetherfall_web::Endpoint& endpoint){auto current=server_endpoint(expected);return current.valid&&current.origin==endpoint.origin&&current.pin==endpoint.pin;}
struct RelaySessionBinding {RelaySessionBinding(){web_relay::validate_session.store(relay_session_valid);}} relay_session_binding;
// AFW1 version 2 window commands from the server. Command 1 opens the Central Market
// (a retired NPC Broker); Lua takes it on its next tick through AetherfallCore's "takemarket".
// Command 2 states whether the native Broker is enabled (1) or retired (0); -1 until the
// server says, which the Broker Swap module treats as retired so nothing is shown and hidden.
// Command 3 states whether Aion 2 custom skills (5000..6655) are enabled (1) or disabled (0);
// -1 until the server says, which AetherfallCore treats as disabled so unlearned custom skills stay hidden.
std::atomic<ULONGLONG> market_open_requested{0};
std::atomic<int> broker_state{-1};
std::atomic<int> aion2_skills_state{-1};
// AFW1 version 3: Character Select weapon/shield enhancement params (opcode 152, sent before SM_CHARACTER_LIST).
// Payload: 0xAF "AFW1" 3, count:u8, count * 16 B LE [playerObjId:u32, mainSkinId:u32, mainParam:u16, offSkinId:u32, offParam:u16].
struct CharWeaponFx { uint32_t main_skin=0, off_skin=0; uint16_t main_param=0, off_param=0; };
std::unordered_map<uint32_t,CharWeaponFx> char_weapon_fx;
std::mutex char_weapon_fx_mutex;
std::atomic<uint32_t> char_weapon_fx_seq{0};
void log(const char* message);
bool memory_span(const void* address,size_t bytes);
bool receive_char_weapon_fx(const uint8_t* body,size_t available){
    if(available<29 || body[0]!=0xaf || std::memcmp(body+1,"AFW1",4) || body[5]!=3)return false;
    const size_t count=body[6];
    if(count>64)return false;
    const size_t needed=7u+count*16u;
    if(needed>available || !memory_span(body,needed<29u?29u:needed))return false;
    std::unordered_map<uint32_t,CharWeaponFx> next;
    next.reserve(count);
    for(size_t i=0;i<count;++i){
        const uint8_t* p=body+7u+i*16u;
        const uint32_t player_id=icons::u32(p);
        if(!player_id)continue;
        CharWeaponFx fx{};
        fx.main_skin=icons::u32(p+4);
        fx.main_param=icons::u16(p+8);
        fx.off_skin=icons::u32(p+10);
        fx.off_param=icons::u16(p+14);
        next[player_id]=fx;
    }
    {std::lock_guard<std::mutex> lock(char_weapon_fx_mutex);char_weapon_fx=std::move(next);}
    char_weapon_fx_seq.fetch_add(1,std::memory_order_release);
    log("Character Select weapon FX metadata received");
    return true;
}
void log(const char* message);
bool memory_span(const void* address,size_t bytes){
    if(!address || !bytes)return false;MEMORY_BASIC_INFORMATION info{};
    auto start=reinterpret_cast<uintptr_t>(address);
    return VirtualQuery(address,&info,sizeof info) && info.State==MEM_COMMIT && !(info.Protect&(PAGE_GUARD|PAGE_NOACCESS))
        && start>=reinterpret_cast<uintptr_t>(info.BaseAddress) && bytes<=info.RegionSize-(start-reinterpret_cast<uintptr_t>(info.BaseAddress));
}
bool receive_web_metadata(const uint8_t* body,size_t size){
    if(size<29 || body[0]!=0xaf || std::memcmp(body+1,"AFW1",4) || body[5]!=1)return false;
    size_t origin_size=icons::u16(body+6),message_size=icons::u16(body+8);
    if(origin_size>512 || message_size>512 || size!=29+origin_size+message_size || icons::u16(body+10)>200 || body[12]>1)return false;
    WebMetadata next;next.origin.assign(reinterpret_cast<const char*>(body+29),origin_size);
    next.message.assign(reinterpret_cast<const char*>(body+29+origin_size),message_size);
    if(!next.origin.empty() && !aetherfall_web::parse(aetherfall_web::wide(next.origin)).valid)return false;
    if(next.origin.find('\0')!=std::string::npos || next.message.find('\0')!=std::string::npos)return false;
    std::memcpy(next.token.data(),body+13,16);next.scale=icons::u16(body+10);next.flags=body[12];next.received=true;
    {std::lock_guard<std::mutex> lock(web_mutex);web_metadata=std::move(next);}
    log("Window connection: server metadata received");return true;
}
void log(const char* message){try{std::lock_guard<std::mutex> lock(log_mutex);if(!log_path.empty()){std::ofstream out(log_path,std::ios::app);out<<message<<'\n';}}catch(...){}}
struct Asset {uint32_t offset,compressed,size,crc,sprite_side;uint16_t method,key_size;uint8_t key[32];};
static_assert(sizeof(Asset)==56);
std::vector<Asset> assets;
std::unordered_map<uint32_t,uint32_t> item_assets;
std::unordered_map<Ptr,Callback> previous_callbacks;
std::list<uint32_t> recent;
struct Cached {std::shared_ptr<std::vector<uint8_t>> bytes;std::list<uint32_t>::iterator position;};
std::unordered_map<uint32_t,Cached> cache;
constexpr size_t callback_offset=0xe8;
template<typename T>T symbol(HMODULE module,const char* name){return reinterpret_cast<T>(GetProcAddress(module,name));}
void check(HRESULT result){if(FAILED(result))throw std::runtime_error("WIC failure");}

std::vector<uint8_t> png(const icons::Image& image,unsigned out_w=64,unsigned out_h=64){
    if(!image.width || !image.height || !out_w || !out_h || image.bgra.size()!=size_t(image.width)*image.height*4)return {};
    HRESULT apartment=CoInitializeEx(nullptr,COINIT_MULTITHREADED);
    struct Uninitialize{bool active;~Uninitialize(){if(active)CoUninitialize();}} uninitialize{apartment==S_OK || apartment==S_FALSE};
    if(FAILED(apartment)&&apartment!=RPC_E_CHANGED_MODE)check(apartment);
    ComPtr<IWICImagingFactory> factory;check(CoCreateInstance(CLSID_WICImagingFactory,nullptr,CLSCTX_INPROC_SERVER,IID_PPV_ARGS(&factory)));
    ComPtr<IWICBitmap> bitmap;check(factory->CreateBitmapFromMemory(image.width,image.height,GUID_WICPixelFormat32bppBGRA,image.width*4,UINT(image.bgra.size()),const_cast<BYTE*>(image.bgra.data()),&bitmap));
    ComPtr<IWICBitmapScaler> scaled;check(factory->CreateBitmapScaler(&scaled));check(scaled->Initialize(bitmap.Get(),out_w,out_h,WICBitmapInterpolationModeHighQualityCubic));
    ComPtr<IStream> stream;check(CreateStreamOnHGlobal(nullptr,TRUE,&stream));
    ComPtr<IWICBitmapEncoder> encoder;check(factory->CreateEncoder(GUID_ContainerFormatPng,nullptr,&encoder));check(encoder->Initialize(stream.Get(),WICBitmapEncoderNoCache));
    ComPtr<IWICBitmapFrameEncode> frame;check(encoder->CreateNewFrame(&frame,nullptr));check(frame->Initialize(nullptr));check(frame->SetSize(out_w,out_h));
    WICPixelFormatGUID format=GUID_WICPixelFormat32bppBGRA;check(frame->SetPixelFormat(&format));check(frame->WriteSource(scaled.Get(),nullptr));check(frame->Commit());check(encoder->Commit());
    STATSTG stat{};check(stream->Stat(&stat,STATFLAG_NONAME));if(stat.cbSize.QuadPart==0||stat.cbSize.QuadPart>1024*1024)return {};
    LARGE_INTEGER zero{};check(stream->Seek(zero,STREAM_SEEK_SET,nullptr));std::vector<uint8_t> bytes(size_t(stat.cbSize.QuadPart));ULONG got=0;check(stream->Read(bytes.data(),ULONG(bytes.size()),&got));if(got!=bytes.size())throw std::runtime_error("Short PNG");return bytes;
}
std::array<uint8_t,32> file_hash(HANDLE file){
    BCRYPT_ALG_HANDLE algorithm=nullptr;BCRYPT_HASH_HANDLE hash=nullptr;
    struct Release{BCRYPT_ALG_HANDLE& a;BCRYPT_HASH_HANDLE& h;~Release(){if(h)BCryptDestroyHash(h);if(a)BCryptCloseAlgorithmProvider(a,0);}} release{algorithm,hash};
    if(BCryptOpenAlgorithmProvider(&algorithm,BCRYPT_SHA256_ALGORITHM,nullptr,0)<0||BCryptCreateHash(algorithm,&hash,nullptr,0,nullptr,0,0)<0)throw std::runtime_error("Hash initialization");
    std::array<uint8_t,65536> buffer{};DWORD got;LARGE_INTEGER zero{};if(!SetFilePointerEx(file,zero,nullptr,FILE_BEGIN))throw std::runtime_error("Archive seek");
    do{if(!ReadFile(file,buffer.data(),DWORD(buffer.size()),&got,nullptr))throw std::runtime_error("Archive hash read");if(got&&BCryptHashData(hash,buffer.data(),got,0)<0)throw std::runtime_error("Archive hash");}while(got);
    std::array<uint8_t,32> result{};if(BCryptFinishHash(hash,result.data(),DWORD(result.size()),0)<0)throw std::runtime_error("Archive hash finish");return result;
}
bool load_index(const std::filesystem::path& root){
    std::ifstream input(root/L"bin64/AionIconBridge.index",std::ios::binary|std::ios::ate);if(!input)return false;
    auto length=input.tellg();if(length<56||length>8*1024*1024)return false;
    std::vector<uint8_t> data(size_t(length),0);input.seekg(0);input.read(reinterpret_cast<char*>(data.data()),std::streamsize(data.size()));if(!input)return false;
    if(std::memcmp(data.data(),"AICON002",8))return false;
    uint32_t items=icons::u32(data.data()+8),count=icons::u32(data.data()+12);uint64_t archive_size;std::memcpy(&archive_size,data.data()+16,8);
    if(items>200000||count>30000||56+uint64_t(items)*8+uint64_t(count)*56!=data.size())return false;
    HANDLE file=CreateFileW((root/L"Data/Items/Items.pak").c_str(),GENERIC_READ,FILE_SHARE_READ,nullptr,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
    if(file==INVALID_HANDLE_VALUE)return false;
    struct Close{HANDLE h;~Close(){if(h!=INVALID_HANDLE_VALUE)CloseHandle(h);}} close{file};
    LARGE_INTEGER size{};if(!GetFileSizeEx(file,&size)||uint64_t(size.QuadPart)!=archive_size)return false;
    auto hash=file_hash(file);if(std::memcmp(hash.data(),data.data()+24,32))return false;
    std::vector<Asset> new_assets(count);std::memcpy(new_assets.data(),data.data()+56+items*8,count*56);
    for(const auto& a:new_assets)if(uint64_t(a.offset)+a.compressed>archive_size||a.compressed>16*1024*1024||a.size>16*1024*1024||a.size<128||a.key_size>32||(a.method!=0&&a.method!=8)||(a.sprite_side!=40&&a.sprite_side!=64))return false;
    std::unordered_map<uint32_t,uint32_t> mapping;for(uint32_t i=0;i<items;++i){const uint8_t* p=data.data()+56+i*8;uint32_t index=icons::u32(p+4);if(index>=count||!mapping.emplace(icons::u32(p),index).second)return false;}
    archive=file;close.h=INVALID_HANDLE_VALUE;assets=std::move(new_assets);item_assets=std::move(mapping);return true;
}
std::shared_ptr<std::vector<uint8_t>> get_icon(uint32_t item){
    std::lock_guard<std::mutex> lock(cache_mutex);auto found=item_assets.find(item);if(found==item_assets.end())return {};
    uint32_t index=found->second;auto hit=cache.find(index);if(hit!=cache.end()){recent.splice(recent.begin(),recent,hit->second.position);return hit->second.bytes;}
    const auto& a=assets[index];std::vector<uint8_t> compressed(a.compressed);LARGE_INTEGER offset{};offset.QuadPart=a.offset;DWORD got=0;
    if(!SetFilePointerEx(archive,offset,nullptr,FILE_BEGIN)||!ReadFile(archive,compressed.data(),a.compressed,&got,nullptr)||got!=a.compressed)throw std::runtime_error("Archive read");
    for(unsigned i=0;i<a.key_size;++i)compressed[i]^=a.key[i];auto plain=a.method==8?icons::inflate(compressed,a.size):std::move(compressed);
    if(plain.size()!=a.size||icons::crc32(plain)!=a.crc)throw std::runtime_error("DDS CRC");
    auto encoded=png(icons::crop(icons::sprite(icons::dds(plain),a.sprite_side)));
    if(encoded.empty())return {};
    auto bytes=std::make_shared<std::vector<uint8_t>>(std::move(encoded));recent.push_front(index);cache.emplace(index,Cached{bytes,recent.begin()});
    if(cache.size()>512){cache.erase(recent.back());recent.pop_back();}return bytes;
}
// Player Companions window art: UI sprites read in memory from the client's own Textures/ui archives
// (bin64/AionUiArt.index from prepare_ui_art.py). Optional; without the index only item icons are served.
struct Art {uint8_t archive,transform;uint16_t x,y,w,h,method;uint32_t offset,compressed,size,crc;uint16_t key_size;uint8_t key[32];};
std::unordered_map<std::string,Art> arts;
std::vector<HANDLE> art_archives;
std::unordered_map<std::string,std::shared_ptr<std::vector<uint8_t>>> art_cache;
bool load_ui_art(const std::filesystem::path& root){
    std::ifstream input(root/L"bin64/AionUiArt.index",std::ios::binary|std::ios::ate);if(!input)return false;
    auto length=input.tellg();if(length<12||length>1024*1024)return false;
    std::vector<uint8_t> data(size_t(length),0);input.seekg(0);input.read(reinterpret_cast<char*>(data.data()),std::streamsize(data.size()));if(!input||std::memcmp(data.data(),"AIART001",8))return false;
    uint32_t count=icons::u32(data.data()+8);const size_t archives=2,archive_size=64+8+32,record=94;if(count>256||12+archives*archive_size+count*record!=data.size())return false;
    std::vector<HANDLE> handles;struct Close{std::vector<HANDLE>& h;bool keep=false;~Close(){if(!keep)for(auto f:h)CloseHandle(f);}} close{handles};
    for(size_t a=0;a<archives;++a){
        const uint8_t* p=data.data()+12+a*archive_size;std::string rel(reinterpret_cast<const char*>(p),strnlen(reinterpret_cast<const char*>(p),64));if(rel.empty()||rel.find("..")!=std::string::npos)return false;
        HANDLE file=CreateFileW((root/std::filesystem::path(rel)).c_str(),GENERIC_READ,FILE_SHARE_READ,nullptr,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);if(file==INVALID_HANDLE_VALUE)return false;handles.push_back(file);
        uint64_t expected;std::memcpy(&expected,p+64,8);LARGE_INTEGER size{};if(!GetFileSizeEx(file,&size)||uint64_t(size.QuadPart)!=expected)return false;
        auto hash=file_hash(file);if(std::memcmp(hash.data(),p+72,32))return false;
    }
    std::unordered_map<std::string,Art> loaded;
    for(uint32_t i=0;i<count;++i){
        const uint8_t* p=data.data()+12+archives*archive_size+i*record;Art a{};std::string name(reinterpret_cast<const char*>(p),strnlen(reinterpret_cast<const char*>(p),32));
        a.archive=p[32];a.transform=p[33];a.x=icons::u16(p+34);a.y=icons::u16(p+36);a.w=icons::u16(p+38);a.h=icons::u16(p+40);a.method=icons::u16(p+42);
        a.offset=icons::u32(p+44);a.compressed=icons::u32(p+48);a.size=icons::u32(p+52);a.crc=icons::u32(p+56);a.key_size=icons::u16(p+60);std::memcpy(a.key,p+62,32);
        if(name.empty()||a.archive>=archives||a.transform>2||!a.w||!a.h||a.key_size>32||(a.method!=0&&a.method!=8)||a.compressed>16*1024*1024||a.size>16*1024*1024)return false;
        for(char c:name)if(!(c>='a'&&c<='z')&&c!='-'&&c!='_')return false;
        loaded.emplace(name,a);
    }
    close.keep=true;art_archives=std::move(handles);arts=std::move(loaded);return true;
}
std::shared_ptr<std::vector<uint8_t>> get_art(const std::string& name){
    std::lock_guard<std::mutex> lock(cache_mutex);auto found=arts.find(name);if(found==arts.end())return {};
    auto hit=art_cache.find(name);if(hit!=art_cache.end())return hit->second;
    const auto& a=found->second;std::vector<uint8_t> compressed(a.compressed);LARGE_INTEGER offset{};offset.QuadPart=a.offset;DWORD got=0;HANDLE file=art_archives[a.archive];
    if(!SetFilePointerEx(file,offset,nullptr,FILE_BEGIN)||!ReadFile(file,compressed.data(),a.compressed,&got,nullptr)||got!=a.compressed)throw std::runtime_error("Archive read");
    for(unsigned i=0;i<a.key_size;++i)compressed[i]^=a.key[i];auto plain=a.method==8?icons::inflate(compressed,a.size):std::move(compressed);
    if(plain.size()!=a.size||icons::crc32(plain)!=a.crc)throw std::runtime_error("DDS CRC");
    auto texture=icons::dds(plain);if(a.x+a.w>texture.width||a.y+a.h>texture.height)throw std::runtime_error("Sprite bounds");
    icons::Image sprite{a.w,a.h,std::vector<uint8_t>(size_t(a.w)*a.h*4)};
    for(unsigned y=0;y<a.h;++y)std::memcpy(sprite.bgra.data()+y*a.w*4,texture.bgra.data()+((a.y+y)*texture.width+a.x)*4,a.w*4);
    for(size_t i=0;i<sprite.bgra.size();i+=4){uint8_t* px=sprite.bgra.data()+i;
        if(a.transform==1){unsigned l=std::min(255u,(px[0]*29u+px[1]*150u+px[2]*77u)/256u*3u);const unsigned dark[3]={58,112,150},light[3]={180,230,250};for(int c=0;c<3;++c)px[c]=uint8_t((dark[c]*(255-l)+light[c]*l)/255);}
        else if(a.transform==2)for(int c=0;c<3;++c)px[c]=uint8_t(std::min(255u,px[c]*19u/10u));}
    unsigned side=a.transform==1?96:0;
    auto encoded=png(sprite,side?side:a.w,side?side:a.h);
    if(encoded.empty())return {};
    auto bytes=std::make_shared<std::vector<uint8_t>>(std::move(encoded));art_cache.emplace(name,bytes);return bytes;
}
std::string art_name(const std::string& url){
    const std::string path=aetherfall_web::resource_path(url),prefix="/market/companions/media/art/";if(path.compare(0,prefix.size(),prefix))return {};
    const size_t slash=url.size()-path.size();
    size_t start=slash+prefix.size(),end=url.find(".png",start);if(end==std::string::npos||end==start||end-start>31||(url.size()!=end+4&&url[end+4]!='?'))return {};
    std::string name=url.substr(start,end-start);for(char c:name)if(!(c>='a'&&c<='z')&&c!='-'&&c!='_')return {};return name;
}
uint32_t icon_id(const std::string& url){
    const auto path=aetherfall_web::resource_path(url);if(path.empty())return 0;const size_t slash=url.size()-path.size();
    size_t start=0;for(const auto* prefix:{"/market/media/icons/","/shop/media/icons/"}){size_t n=std::strlen(prefix);if(url.compare(slash,n,prefix)==0){start=slash+n;break;}}
    if(!start||url.size()<start+13||url.compare(start+9,4,".png")|| (url.size()!=start+13&&url[start+13]!='?'))return 0;
    uint32_t item=0;for(size_t i=start;i<start+9;++i){if(url[i]<'0'||url[i]>'9')return 0;item=item*10+url[i]-'0';}return item;
}
std::unordered_map<std::string,std::shared_ptr<std::vector<uint8_t>>> shell_cache;
std::shared_ptr<std::vector<uint8_t>> window_shell(const std::string& path,int scale,const char*& mime){
    static const auto records=[](){std::unordered_map<std::string,const web_shells::Record*> out;for(const auto& a:web_shells::assets)out.emplace(a.path,&a);return out;}();
    auto found=records.find(path);if(found==records.end())return {};
    const auto& record=*found->second;mime=record.mime;
    std::string key=path+"|"+std::to_string(scale);std::lock_guard<std::mutex> lock(cache_mutex);
    auto cached=shell_cache.find(key);if(cached!=shell_cache.end())return cached->second;
    std::vector<uint8_t> compressed(record.data,record.data+record.packed);auto data=icons::inflate(compressed,record.size);
    if(path.size()>=4 && path.compare(path.size()-4,4,".css")==0 && scale>0){
        // The existing WindowTextScale policy, applied once to a cached static
        // shell. Its server-owned scale travels in the same session metadata.
        static const std::regex sizes("(font-size\\s*:\\s*|font\\s*:[^;}]*?)(\\d+(?:\\.\\d+)?)px");
        std::string css(data.begin(),data.end()),out;size_t offset=0;
        for(std::sregex_iterator i(css.begin(),css.end(),sizes),end;i!=end;++i){
            const auto& match=*i;double px=std::stod(match[2].str()),readable=px<16?px+(16-px)*.45:px;
            long value=px<=0?0:std::lround(readable*(std::min)((std::max)(scale,50),200)/100.0);
            out.append(css,offset,size_t(match.position())-offset);out+=match[1].str()+std::to_string(value)+"px";offset=size_t(match.position()+match.length());
        }
        out.append(css,offset,std::string::npos);data.assign(out.begin(),out.end());
    }
    auto result=std::make_shared<std::vector<uint8_t>>(std::move(data));if(shell_cache.size()>=128)shell_cache.clear();shell_cache.emplace(key,result);return result;
}
Ptr browser_response(const std::vector<uint8_t>& bytes,const char* type){
    if(bytes.empty() || bytes.size()>4*1024*1024 || !type || !type[0])return nullptr;
    std::wstring name(type,type+std::strlen(type));Ptr mime=from_wide(name.c_str(),name.size());if(!mime)return nullptr;
    Ptr response=response_create(bytes.size(),bytes.data(),mime);destroy_string(mime);return response;
}
constexpr char web_text_route[]="/market/media/af-i18n.js";
std::shared_ptr<std::vector<uint8_t>> web_text_script(){
    static const auto bytes=[]() -> std::shared_ptr<std::vector<uint8_t>> {
        wchar_t path[32768]{};
        DWORD length=GetEnvironmentVariableW(L"AETHERFALL_WEB_TEXT",path,DWORD(std::size(path)));
        if(!length || length>=std::size(path))return {};
        std::filesystem::path source(path);
        std::error_code error;
        if(!source.is_absolute() || !std::filesystem::is_regular_file(source,error))return {};
        auto size=std::filesystem::file_size(source,error);
        if(error || !size || size>4*1024*1024)return {};
        std::ifstream input(source,std::ios::binary);
        std::string data(size_t(size),'\0');
        if(!input.read(data.data(),std::streamsize(data.size())))return {};
        auto dictionary=aetherfall_web::wide(data);
        if(dictionary.empty())return {};
        const char* type=nullptr;
        auto helper=window_shell(web_text_route,100,type);
        if(!helper)return {};
        // Encode the pack bytes as a JS string. Even a malformed pack is data
        // for JSON.parse, never browser source code.
        constexpr char digits[]="0123456789abcdef";
        std::string script="window.AetherfallWebText=\"";
        script.reserve(script.size()+6*dictionary.size()+4+helper->size());
        for(wchar_t unit:dictionary){
            script+="\\u";
            for(int shift:{12,8,4,0})script+=digits[(unsigned(unit)>>shift)&15];
        }
        script+="\";\n";
        auto result=std::make_shared<std::vector<uint8_t>>(script.begin(),script.end());
        result->insert(result->end(),helper->begin(),helper->end());
        return result;
    }();
    return bytes;
}
int lookup_view_id(Ptr webview);
Ptr __cdecl on_resource(Ptr view,Ptr request){
    try{
        std::array<char,1024> address{};Ptr value=request_url(request);size_t count=value?to_utf8(value,address.data(),address.size()):address.size();if(value)destroy_string(value);
        if(count<address.size()){
            std::string url(address.data(),count),path=aetherfall_web::resource_path(url),session=aetherfall_web::token(url);
            // Only a native session navigation grants this WebView access.
            // Secret headers are never given to unrelated pages or hosts.
            web_relay::Snapshot relay;
            {std::lock_guard<std::mutex> lock(relay_views_mutex);auto found=relay_views.find(view);if(found!=relay_views.end())relay=found->second;}
            if(!relay){
                // Belt-and-suspenders exact-URL promotion if a resource fires before load_url_view promoted the pending view_id grant.
                const int view_id=lookup_view_id(view);
                if(view_id>=0){
                    std::lock_guard<std::mutex> lock(relay_views_mutex);
                    auto found=relay_view_ids.find(view_id);
                    if(found!=relay_view_ids.end() && found->second.state && found->second.state->active
                       && url==found->second.url && web_relay::same_origin(url,*found->second.state)
                       && web_relay::path_allowed(url.substr(found->second.state->origin.size()))){
                        relay=found->second.state;
                        relay_views[view]=relay;
                        relay_view_ids.erase(found);
                    }
                }
            }
            if(relay && web_relay::same_origin(url,*relay)){
                auto target=url.substr(relay->origin.size());
                auto authenticated=server_endpoint(relay->session.c_str());
                if(!relay->active || !authenticated.valid || authenticated.origin!=relay->endpoint.origin || !web_relay::path_allowed(target)){
                    auto error=aetherfall_web::error_json("This window belongs to an earlier connection. Reopen it from Additional Functions.");
                    auto response=browser_response(std::vector<uint8_t>(error.begin(),error.end()),"application/json");if(response)return response;
                }else if(request_header){
                    auto secret=aetherfall_web::wide(relay->secret);Ptr name=from_wide(L"X-Aetherfall-Relay",18),value=from_wide(secret.c_str(),secret.size());
                    if(name&&value)request_header(request,name,value);if(name)destroy_string(name);if(value)destroy_string(value);
                }
            }
            auto endpoint=server_endpoint(session.empty()?nullptr:session.c_str());
            if(endpoint.valid&&endpoint.secure&&aetherfall_web::browser_origin(endpoint).empty()){
                endpoint.valid=false;endpoint.error="The secure window connection could not be opened. Reopen this window.";
            }
            auto query=path.find('?');std::string bare=path.substr(0,query);bool shop_fetch=bare=="/shop" && path.find("af_fetch=1")!=std::string::npos;
            const char* type=nullptr;
            if(bare==web_text_route && endpoint.valid && aetherfall_web::route(url,web_text_route)){
                auto bytes=web_text_script();
                if(bytes){auto response=browser_response(*bytes,"application/javascript");if(response)return response;}
            }
            // The server remains the owner of all current window pages. Local
            // shells exist only to show the established connection message
            // when metadata is unavailable; never replace a working page.
            if(!endpoint.valid && !shop_fetch){auto bytes=window_shell(bare,endpoint.text_scale,type);if(bytes){auto response=browser_response(*bytes,type);if(response)return response;}}
            bool api=shop_fetch || (bare.size()>=6 && bare.compare(bare.size()-6,6,"/state")==0) || (bare.size()>=7 && bare.compare(bare.size()-7,7,"/action")==0) || bare=="/market/companions/help";
            std::string error;
            if(api && !endpoint.valid)error=endpoint.error;
            auto browser_origin=aetherfall_web::browser_origin(endpoint);
            if(api && endpoint.valid && (browser_origin.empty() || url.compare(0,browser_origin.size(),browser_origin)))error="This window belongs to an earlier connection. Reopen it from Additional Functions.";
            if(api && bare.rfind("/journey/",0)==0 && !(endpoint.flags&1))error="Choose Your Journey is available only to this server's local game client.";
            if(!error.empty()){auto json=aetherfall_web::error_json(error);std::vector<uint8_t> bytes(json.begin(),json.end());auto response=browser_response(bytes,"application/json");if(response)return response;}
        }
        if(count<address.size()){std::string url(address.data(),count);auto art=art_name(url);if(!art.empty()){auto bytes=get_art(art);if(bytes&&!bytes->empty()&&bytes->size()<=4*1024*1024){Ptr mime=from_wide(L"image/png",9);if(mime){Ptr response=response_create(bytes->size(),bytes->data(),mime);destroy_string(mime);if(response)return response;}}}}
        if(count<address.size()){auto bytes=get_icon(icon_id(std::string(address.data(),count)));if(bytes&&!bytes->empty()&&bytes->size()<=4*1024*1024){Ptr mime=from_wide(L"image/png",9);if(mime){Ptr response=response_create(bytes->size(),bytes->data(),mime);destroy_string(mime);if(response){std::lock_guard<std::mutex> lock(log_mutex);bool& recorded=std::strstr(address.data(),"/market/")?logged_market:logged_shop;if(!recorded){recorded=true;if(!log_path.empty()){std::ofstream out(log_path,std::ios::app);out<<"Native icon served: "<<address.data()<<'\n';}}return response;}}}}
    }catch(...){/* Preserve callback chaining; the native-only server returns 404. */}
    Callback prior=nullptr;{std::lock_guard<std::mutex> lock(callback_mutex);auto found=previous_callbacks.find(view);if(found!=previous_callbacks.end())prior=found->second;}
    return prior&&prior!=on_resource?prior(view,request):nullptr;
}
void attach(Ptr view){
    if(!view)return;{std::lock_guard<std::mutex> lock(callback_mutex);auto prior=*reinterpret_cast<Callback*>(reinterpret_cast<uint8_t*>(view)+callback_offset);if(prior==on_resource)return;previous_callbacks[view]=prior;}
    (original_set?original_set:set_callback)(view,on_resource);log("Browser view attached");
}
bool valid_view_size(int width, int height) {
    // Awesomium computes the BGRA allocation in signed 32-bit arithmetic.
    constexpr int max_side = 8192;
    constexpr int max_pixels = 7680 * 4320; // 8K UHD
    return width > 0 && height > 0 && width <= max_side && height <= max_side
        && width * height <= max_pixels;
}
void log_invalid_view_size(const char* operation, int width, int height) {
    char message[128];
    std::snprintf(message, sizeof(message), "Browser view %s: invalid size %d x %d", operation, width, height);
    log(message);
}
Ptr __cdecl create_view(int width,int height,bool transparent) {
    if (!valid_view_size(width, height)) {
        static std::atomic<bool> reported{false};
        if (!reported.exchange(true, std::memory_order_relaxed)) log_invalid_view_size("using fallback", width, height);
        width = 1280;
        height = 935; // Default Central Market browser frame.
    }
    Ptr view = original_create(width, height, transparent);
    attach(view);
    return view;
}
void __cdecl resize_view(Ptr view,int width,int height,bool wait,int timeout) {
    if (!valid_view_size(width, height)) {
        static std::atomic<bool> reported{false};
        if (!reported.exchange(true, std::memory_order_relaxed)) log_invalid_view_size("resize skipped", width, height);
        return;
    }
    original_resize(view, width, height, wait, timeout);
}
void __cdecl set_resource(Ptr view,Callback callback){if(!view){original_set(view,callback);return;}{std::lock_guard<std::mutex> lock(callback_mutex);previous_callbacks[view]=callback==on_resource?nullptr:callback;}original_set(view,on_resource);}
void drop_pending_webview(Ptr view);
void __cdecl destroy_view(Ptr view){drop_pending_webview(view);{std::lock_guard<std::mutex> lock(relay_views_mutex);relay_views.erase(view);}{std::lock_guard<std::mutex> lock(callback_mutex);previous_callbacks.erase(view);}wardrobe::destroy(view);original_destroy(view);}
void __cdecl load_url_view(Ptr view,Ptr url_str,Ptr frame,Ptr user,Ptr pass){
    if(view && url_str && to_utf8){
        std::array<char,2048> buf{};
        const size_t count=to_utf8(url_str,buf.data(),buf.size());
        if(count<buf.size()){
            const std::string url(buf.data(),count);
            // Lock order: never call lookup_view_id (Game.dll CS 0x130b8a0) while holding relay_views_mutex.
            const int view_id=lookup_view_id(view);
            std::lock_guard<std::mutex> lock(relay_views_mutex);
            bool granted=false;
            if(view_id>=0){
                auto pending=relay_view_ids.find(view_id);
                if(pending!=relay_view_ids.end()){
                    auto state=pending->second.state;
                    const bool match=state && state->active && url==pending->second.url
                        && web_relay::same_origin(url,*state)
                        && web_relay::path_allowed(url.substr(state->origin.size()));
                    relay_view_ids.erase(pending);
                    if(match){
                        relay_views[view]=std::move(state);
                        granted=true;
                    }
                }
            }
            if(!granted){
                auto existing=relay_views.find(view);
                if(existing!=relay_views.end()){
                    auto state=existing->second;
                    if(!(state && state->active && web_relay::same_origin(url,*state)
                         && web_relay::path_allowed(url.substr(state->origin.size())))){
                        relay_views.erase(existing);
                    }
                }
            }
        }else{
            std::lock_guard<std::mutex> lock(relay_views_mutex);
            relay_views.erase(view);
        }
    }
    original_load_url(view,url_str,frame,user,pass);
}
void jump(uint8_t* p,void* destination){const uint8_t op[]={0xff,0x25,0,0,0,0};std::memcpy(p,op,6);std::memcpy(p+6,&destination,8);}
void* trampoline(void* target,size_t length){auto memory=static_cast<uint8_t*>(VirtualAlloc(nullptr,length+14,MEM_COMMIT|MEM_RESERVE,PAGE_EXECUTE_READWRITE));if(!memory)throw std::runtime_error("Trampoline allocation");std::memcpy(memory,target,length);jump(memory+length,static_cast<uint8_t*>(target)+length);return memory;}
void detour(void* target,void* destination,size_t length){DWORD old;if(!VirtualProtect(target,length,PAGE_EXECUTE_READWRITE,&old))throw std::runtime_error("Hook protection");jump(static_cast<uint8_t*>(target),destination);std::memset(static_cast<uint8_t*>(target)+14,0x90,length-14);DWORD ignored;VirtualProtect(target,length,old,&ignored);FlushInstructionCache(GetCurrentProcess(),target,length);}
using BrowserLoad=uintptr_t(__cdecl*)(Ptr,int,const char*);
BrowserLoad original_browser_load=nullptr;
struct PendingNavigation {Ptr manager;int view;Ptr webview;std::string url;std::array<uint8_t,16> token;ULONGLONG since;};
std::mutex pending_mutex;
std::vector<PendingNavigation> pending_navigation;
// Lock order: Game.dll CS (0x130b8a0) is never acquired while holding pending_mutex.
Ptr lookup_webview(int view_id){
    if(!web_game)return nullptr;
    auto* cs=reinterpret_cast<CRITICAL_SECTION*>(web_game+0x130b8a0);
    auto* head_slot=reinterpret_cast<Ptr*>(web_game+0x130b980);
    if(!memory_span(cs,sizeof(CRITICAL_SECTION)) || !memory_span(head_slot,sizeof(Ptr)))return nullptr;
    if(cs->LockCount==0 && cs->RecursionCount==0 && cs->OwningThread==nullptr && cs->DebugInfo==nullptr)return nullptr;
    Ptr found=nullptr;
    EnterCriticalSection(cs);
    auto* head=static_cast<uint8_t*>(*head_slot);
    if(head && memory_span(head,0x20)){
        uint8_t* node=nullptr;std::memcpy(&node,head,sizeof(node));
        for(int steps=0;node && node!=head && steps<4096;++steps){
            if(!memory_span(node,0x20))break;
            int id=0;std::memcpy(&id,node+0x10,sizeof(id));
            if(id==view_id){std::memcpy(&found,node+0x18,sizeof(found));break;}
            uint8_t* next=nullptr;std::memcpy(&next,node,sizeof(next));node=next;
        }
    }
    LeaveCriticalSection(cs);
    return found;
}
int lookup_view_id(Ptr webview){
    if(!web_game || !webview)return -1;
    auto* cs=reinterpret_cast<CRITICAL_SECTION*>(web_game+0x130b8a0);
    auto* head_slot=reinterpret_cast<Ptr*>(web_game+0x130b980);
    if(!memory_span(cs,sizeof(CRITICAL_SECTION)) || !memory_span(head_slot,sizeof(Ptr)))return -1;
    if(cs->LockCount==0 && cs->RecursionCount==0 && cs->OwningThread==nullptr && cs->DebugInfo==nullptr)return -1;
    int found=-1;
    EnterCriticalSection(cs);
    auto* head=static_cast<uint8_t*>(*head_slot);
    if(head && memory_span(head,0x20)){
        uint8_t* node=nullptr;std::memcpy(&node,head,sizeof(node));
        for(int steps=0;node && node!=head && steps<4096;++steps){
            if(!memory_span(node,0x20))break;
            Ptr current=nullptr;std::memcpy(&current,node+0x18,sizeof(current));
            if(current==webview){std::memcpy(&found,node+0x10,sizeof(found));break;}
            uint8_t* next=nullptr;std::memcpy(&next,node,sizeof(next));node=next;
        }
    }
    LeaveCriticalSection(cs);
    return found;
}
void drop_pending_webview(Ptr view){
    if(!view)return;
    std::lock_guard<std::mutex> lock(pending_mutex);
    pending_navigation.erase(std::remove_if(pending_navigation.begin(),pending_navigation.end(),[view](const PendingNavigation& p){return p.webview==view;}),pending_navigation.end());
}
bool metadata_for(const uint8_t* token){std::lock_guard<std::mutex> lock(web_mutex);return web_metadata.received && !std::memcmp(token,web_metadata.token.data(),16);}
using SecurityResponse=uintptr_t(__cdecl*)(Ptr,Ptr);
SecurityResponse original_security_response=nullptr;
uintptr_t __cdecl connected_security_response(Ptr context,Ptr packet){
    // Use the consumer's actual current payload pointer, exactly as its
    // original instructions do. A packet delivered by the native dispatcher
    // need not retain the transport header or use our fixture's cursor of 7.
    if(memory_span(packet,0x24)){
        auto object=static_cast<const uint8_t*>(packet);const uint8_t* data=nullptr;int offset=0;
        std::memcpy(&data,object+0x18,8);std::memcpy(&offset,object+0x20,4);
        if(offset>=0 && offset<=8192-29 && data){
            auto body=data+offset;
            if(memory_span(body,29) && body[0]==0xaf && !std::memcmp(body+1,"AFW1",4) && body[5]==2){
                // A command never touches the stored connection metadata.
                if(body[6]==1){market_open_requested.store(GetTickCount64());log("Window command: open Central Market");}
                else if(body[6]==2 && body[7]<=1){broker_state.store(body[7]);log(body[7]?"Window command: Broker enabled":"Window command: Broker retired");}
                else if(body[6]==3 && body[7]<=1){aion2_skills_state.store(body[7]);log(body[7]?"Window command: Aion 2 skills enabled":"Window command: Aion 2 skills disabled");}
                else log("Window command rejected: unknown command");
                return 0;
            }
            if(memory_span(body,29) && body[0]==0xaf && !std::memcmp(body+1,"AFW1",4) && body[5]==3){
                // Never touches web_metadata.received; replaces the lobby weapon FX table atomically.
                const size_t max_avail=size_t(8192-offset);
                if(!receive_char_weapon_fx(body,max_avail))log("Character Select weapon FX rejected: invalid payload bounds");
                return 0;
            }
            if(memory_span(body,29) && body[0]==0xaf){
                {std::lock_guard<std::mutex> lock(web_mutex);web_metadata.received=false;}
                size_t size=29+size_t(icons::u16(body+6))+size_t(icons::u16(body+8));
                if(size>1053 || !memory_span(body,size) || !receive_web_metadata(body,size))log("Window connection metadata rejected: invalid version or payload bounds");
                return 0;
            }
        }
    }
    return original_security_response(context,packet);
}
// Help requests uses Companions' exact authenticated route. Its section is added
// here, after authentication and before navigation() selects the LAN/WAN origin.
std::string rewrite_pending_route(const std::string& url){
    constexpr char companions[]="http://127.0.0.1:8091/market/companions?session_id=";
    if(!url.compare(0,sizeof(companions)-1,companions)){
        HMODULE core=GetModuleHandleW(L"AetherfallCore.dll");
        auto take=core?reinterpret_cast<bool(__cdecl*)()>(GetProcAddress(core,"AetherfallTakeHelpView")):nullptr;
        if(take && take())return url+"&help_requests=1";
    }
    constexpr char market[]="http://127.0.0.1:8091/market?session_id=";
    if(!url.compare(0,sizeof(market)-1,market)){
        HMODULE core=GetModuleHandleW(L"AetherfallCore.dll");
        auto take=core?reinterpret_cast<bool(__cdecl*)()>(GetProcAddress(core,"AetherfallTakeCodexView")):nullptr;
        if(take && take())return "http://127.0.0.1:8091/market/codex?session_id="+url.substr(sizeof(market)-1);
    }
    return url;
}
std::string window_navigation(const std::string& url,bool allow_consume=true){
    std::string next=allow_consume?rewrite_pending_route(url):url;
    if(aion2_window::themed_page(next)){
        HMODULE core=GetModuleHandleW(L"AetherfallCore.dll");
        auto use=core?reinterpret_cast<bool(__cdecl*)()>(GetProcAddress(core,"AetherfallUseAion2Layout")):nullptr;
        if(use && use())next=aion2_window::with_appearance(std::move(next));
    }
    return aetherfall_web::navigation(next);
}
void grant_browser_navigation(int view,const std::string& url){
    Ptr webview=lookup_webview(view);
    auto state=web_relay::manager().snapshot();
    const bool allowed=state && web_relay::same_origin(url,*state) && web_relay::path_allowed(url.substr(state->origin.size()));
    std::lock_guard<std::mutex> lock(relay_views_mutex);
    if(allowed){
        if(relay_view_ids.size()>=64){
            for(auto it=relay_view_ids.begin();it!=relay_view_ids.end();){
                if(!it->second.state || !it->second.state->active)it=relay_view_ids.erase(it);
                else ++it;
            }
            if(relay_view_ids.size()>=64)relay_view_ids.clear();
        }
        relay_view_ids[view]=PendingRelayGrant{state,url};
        if(webview)relay_views[webview]=std::move(state);
    }else{
        relay_view_ids.erase(view);
        if(webview)relay_views.erase(webview);
    }
}
uintptr_t __cdecl connected_browser_load(Ptr manager,int view,const char* url){
    if(!url)return original_browser_load(manager,view,url);
    constexpr char prefix[]="http://127.0.0.1:8091";const std::string requested=url;
    auto endpoint=server_endpoint();
    bool waiting_transport=endpoint.valid&&endpoint.secure&&aetherfall_web::browser_origin(endpoint).empty();
    if(web_game && requested.compare(0,sizeof(prefix)-1,prefix)==0 && aetherfall_web::private_path(requested.substr(sizeof(prefix)-1)) && (!metadata_for(web_game+0x130c8f0)||waiting_transport)){
        Ptr webview=lookup_webview(view);
        PendingNavigation pending{manager,view,webview,rewrite_pending_route(requested),{},GetTickCount64()};std::memcpy(pending.token.data(),web_game+0x130c8f0,16);
        std::lock_guard<std::mutex> lock(pending_mutex);
        auto found=std::find_if(pending_navigation.begin(),pending_navigation.end(),[view](const auto& p){return p.view==view;});
        if(found!=pending_navigation.end())*found=std::move(pending);
        else if(pending_navigation.size()<16)pending_navigation.push_back(std::move(pending));
        return 0;
    }
    // This is the existing native navigation queue: authentication and all
    // window owners run unchanged, then the selected endpoint is substituted.
    auto selected=window_navigation(url);grant_browser_navigation(view,selected);return original_browser_load(manager,view,selected.c_str());
}
bool connect_browser(){
    auto base=reinterpret_cast<uint8_t*>(GetModuleHandleW(L"Game.dll"));if(!base)return false;
    constexpr uint8_t prologue[]={0x48,0x8b,0xc4,0x48,0x81,0xec,0xd8,0x01,0,0,0xc7,0x44,0x24,0x30,0x03,0,0,0};
    constexpr uint8_t security_prologue[]={0x4c,0x8b,0xdc,0x48,0x81,0xec,0xa8,0,0,0,0x48,0x63,0x42,0x20};
    auto entry=base+0x12cc80,security=base+0x3663c0;
    if(std::memcmp(entry,prologue,sizeof prologue) || std::memcmp(security,security_prologue,sizeof security_prologue))return false;
    web_game=base;
    original_browser_load=reinterpret_cast<BrowserLoad>(trampoline(entry,sizeof prologue));
    original_security_response=reinterpret_cast<SecurityResponse>(trampoline(security,sizeof security_prologue));
    detour(security,reinterpret_cast<void*>(connected_security_response),sizeof security_prologue);
    detour(entry,reinterpret_cast<void*>(connected_browser_load),sizeof prologue);return true;
}
bool ensure_connection(){
    ensure_log_path();
    std::call_once(connection_once,[]{connection_initialized=connect_browser();});return connection_initialized;
}
std::array<uint8_t,16> connection_token{};
bool connection_can_send=false;
void connection_tick(){
    if(!ensure_connection())return;
    auto token=web_game+0x130c8f0;
    // Use SendChat/web-key's existing native socket admission. A token may
    // arrive before sending is enabled; make one request when that changes.
    bool can_send=*reinterpret_cast<Ptr*>(web_game+0x133bb30) && web_game[0x133bb38]!=0;
    bool dropped=connection_can_send && !can_send;
    bool admitted=can_send && !connection_can_send;connection_can_send=can_send;
    bool present=false;for(int i=0;i<16;++i)present|=token[i]!=0;
    bool token_changed=std::memcmp(token,connection_token.data(),16)!=0;
    if(dropped || (token_changed && !present)){
        broker_state.store(-1);
        aion2_skills_state.store(-1);
        std::lock_guard<std::mutex> lock(relay_views_mutex);
        relay_view_ids.clear();
        relay_views.clear();
    }
    if(token_changed || admitted){
        std::memcpy(connection_token.data(),token,16);
        if(present && can_send && !metadata_for(token)){
        // The bridge used to install its receive hook only when Lua created
        // the first browser, after the login/enter-world reply. Recover once
        // per changed native session through the existing web-key request.
            reinterpret_cast<void(__cdecl*)()>(web_game+0x3321c0)();
            log("Window connection: requested metadata for newly observed game session");
        }
    }
    auto endpoint=server_endpoint();
    std::string session;constexpr char digits[]="0123456789abcdef";
    if(present&&can_send)for(int i=0;i<16;++i){session+=digits[token[i]>>4];session+=digits[token[i]&15];}
    web_relay::manager().configure(endpoint,session);
    {
        std::lock_guard<std::mutex> lock(pending_mutex);
        if(pending_navigation.empty())return;
    }
    bool received=metadata_for(token)&&(!endpoint.secure||!aetherfall_web::browser_origin(endpoint).empty());auto now=GetTickCount64();
    std::vector<PendingNavigation> ready_list;
    {
        std::lock_guard<std::mutex> lock(pending_mutex);
        for(size_t i=0;i<pending_navigation.size();){
            auto& pending=pending_navigation[i];
            if(std::memcmp(token,pending.token.data(),16)){pending_navigation.erase(pending_navigation.begin()+i);continue;}
            if(!received && now-pending.since<4000){++i;continue;}
            ready_list.push_back(std::move(pending));pending_navigation.erase(pending_navigation.begin()+i);
        }
    }
    for(auto& ready:ready_list){
        if(ready.webview && lookup_webview(ready.view)!=ready.webview)continue;
        auto destination=window_navigation(ready.url,false);grant_browser_navigation(ready.view,destination);original_browser_load(ready.manager,ready.view,destination.c_str());
    }
}
#include "wardrobe_preview.h"
#include "wardrobe_native_ui.h"
#include "season_pass_native_ui.h"
#include "enhance_audio.h"
#include "enhance_native_ui.h"
#include "../playerbots/playerbot_bar.h"
unsigned native_icon_side(unsigned item){auto found=item_assets.find(item);return found==item_assets.end()?40:assets[found->second].sprite_side;}
struct NativeIconBinding { NativeIconBinding(){wardrobe::native_ui::icon_side=native_icon_side;season_pass_native::icon_side=native_icon_side;enhance_native::icon_side=native_icon_side;} } native_icon_binding;
bool setup(const std::filesystem::path& root){
    HMODULE module=GetModuleHandleW(L"Awesomium.dll");if(!module)return false;
    request_url=symbol<decltype(request_url)>(module,"awe_resource_request_get_url");request_header=symbol<decltype(request_header)>(module,"awe_resource_request_append_extra_header");to_utf8=symbol<decltype(to_utf8)>(module,"awe_string_to_utf8");from_wide=symbol<decltype(from_wide)>(module,"awe_string_create_from_wide");destroy_string=symbol<decltype(destroy_string)>(module,"awe_string_destroy");response_create=symbol<decltype(response_create)>(module,"awe_resource_response_create");set_callback=symbol<Set>(module,"awe_webview_set_callback_resource_request");
    if(!(request_url&&request_header&&to_utf8&&from_wide&&destroy_string&&response_create&&set_callback&&load_index(root)))return false;
    if(arts.empty())log(load_ui_art(root)?"Companion window art: original Textures/ui archives":"Companion window art unavailable: AionUiArt.index missing or client archives changed");
    return true;
}
}
extern "C" __declspec(dllexport) void __cdecl AionWardrobeVisibility(Ptr widget,int event){
    if(event==-1){
        wardrobe::native_ui::on_destroy(widget);
        season_pass_native::on_destroy(widget);
        enhance_native::on_destroy(widget);
    }else if(event==0 && wardrobe::ui_thread==GetCurrentThreadId() && widget && widget==wardrobe::native_ui::active && wardrobe::native_ui::is_live_plugin_ptr(widget)){
        wardrobe::native_ui::tooltip(widget,"");
    }
    wardrobe::visible(widget,event);
}
extern "C" __declspec(dllexport) int __cdecl AionWebConnection(const char* expected,wchar_t* origin,size_t capacity,char* error,size_t error_capacity,int* scale,int* flags){
    auto out=server_endpoint(expected);bool ready=out.valid;
    if(ready&&!out.pin.empty()){
        if(expected){auto state=web_relay::manager().snapshot(expected);if(state&&state->endpoint.origin==out.origin&&state->endpoint.pin==out.pin)out.origin=aetherfall_web::wide(state->origin);else{ready=false;out.error="The secure window connection is still opening. Reopen this window.";}}
        else out.origin+=L"#sha256="+aetherfall_web::wide(out.pin);
    }
    if(origin && capacity){origin[0]=0;if(ready && out.origin.size()<capacity)std::memcpy(origin,out.origin.c_str(),(out.origin.size()+1)*sizeof(wchar_t));else ready=false;}
    if(error && error_capacity){size_t n=(std::min)(out.error.size(),error_capacity-1);std::memcpy(error,out.error.data(),n);error[n]=0;}
    if(scale)*scale=out.text_scale;if(flags)*flags=out.flags;return ready?1:0;
}
extern "C" __declspec(dllexport) int __cdecl AionWebBrowserOrigin(const char* expected,wchar_t* origin,size_t capacity){
    auto endpoint=server_endpoint(expected);if(!endpoint.valid||!endpoint.secure||!origin||!capacity)return 0;
    auto state=web_relay::manager().snapshot(expected);if(!state||state->endpoint.origin!=endpoint.origin||state->endpoint.pin!=endpoint.pin)return 0;
    auto value=aetherfall_web::wide(state->origin);if(value.size()>=capacity)return 0;
    std::memcpy(origin,value.c_str(),(value.size()+1)*sizeof(wchar_t));return 1;
}
// Hands one pending Central Market request to the caller; a request older than 10 s is dropped.
extern "C" __declspec(dllexport) int __cdecl AionTakeMarketOpen(){
    ULONGLONG at=market_open_requested.exchange(0);return at && GetTickCount64()-at<10000 ? 1 : 0;
}
// Native Broker state from the server: 1 enabled, 0 retired, -1 not yet received this session.
extern "C" __declspec(dllexport) int __cdecl AionBrokerState(){return broker_state.load();}
// Aion 2 custom skills state from the server: 1 enabled, 0 disabled, -1 not yet received this session.
extern "C" __declspec(dllexport) int __cdecl AionAion2SkillsState(){return aion2_skills_state.load();}
// Character Select weapon/shield enhancement params received via AFW1 v3 (returns 1 if player_id is present).
extern "C" __declspec(dllexport) int __cdecl AionIconBridgeGetCharWeaponFx(uint32_t player_id,uint32_t* main_skin,uint16_t* main_param,uint32_t* off_skin,uint16_t* off_param){
    if(main_skin)*main_skin=0;
    if(main_param)*main_param=0;
    if(off_skin)*off_skin=0;
    if(off_param)*off_param=0;
    if(!player_id)return 0;
    std::lock_guard<std::mutex> lock(char_weapon_fx_mutex);
    auto found=char_weapon_fx.find(player_id);
    if(found==char_weapon_fx.end())return 0;
    if(main_skin)*main_skin=found->second.main_skin;
    if(main_param)*main_param=found->second.main_param;
    if(off_skin)*off_skin=found->second.off_skin;
    if(off_param)*off_param=found->second.off_param;
    return 1;
}
extern "C" __declspec(dllexport) uint32_t __cdecl AionIconBridgeCharWeaponFxSeq(){return char_weapon_fx_seq.load(std::memory_order_acquire);}
extern "C" __declspec(dllexport) void __cdecl AionWardrobeTick(){connection_tick();wardrobe::tick();if(wardrobe::ui_thread==GetCurrentThreadId() && !wardrobe::changing){season_pass_native::tick();enhance_native::tick();companion_bar::tick();}}
extern "C" __declspec(dllexport) int __cdecl AionIconBridgeAttach(Ptr view,const wchar_t* root){try{if(!view||!root||!setup(root))return 0;attach(view);return 1;}catch(...){return 0;}}
extern "C" __declspec(dllexport) size_t __cdecl AionIconBridgeDecode(uint32_t item,uint8_t* output,size_t capacity){try{auto bytes=get_icon(item);if(!bytes)return 0;if(output&&capacity>=bytes->size())std::memcpy(output,bytes->data(),bytes->size());return bytes->size();}catch(...){return 0;}}
extern "C" __declspec(dllexport) int __cdecl AionIconBridgeInitialize(){
    std::call_once(initialize_once,[]{try{
        ensure_log_path();
        wchar_t path[32768];DWORD count=GetModuleFileNameW(own_module,path,DWORD(std::size(path)));if(!count||count>=std::size(path))return;
        auto root=std::filesystem::path(path).parent_path().parent_path();
        if(!setup(root)){log("Initialization failed: client archive, index or browser API mismatch; native icons unavailable");return;}
        HMODULE module=GetModuleHandleW(L"Awesomium.dll");auto create=symbol<Create>(module,"awe_webcore_create_webview");auto destroy=symbol<Destroy>(module,"awe_webview_destroy");
        auto resize=symbol<Resize>(module,"awe_webview_resize");
        auto load_url=symbol<LoadUrl>(module,"awe_webview_load_url");
        const uint8_t create_bytes[]={0x44,0x88,0x44,0x24,0x18,0x89,0x54,0x24,0x10,0x89,0x4c,0x24,0x08,0x48,0x83,0xec,0x48};
        const uint8_t resize_bytes[]={0x44,0x88,0x4c,0x24,0x20,0x44,0x89,0x44,0x24,0x18,0x89,0x54,0x24,0x10};
        const uint8_t load_url_bytes[]={0x4c,0x89,0x4c,0x24,0x20,0x4c,0x89,0x44,0x24,0x18,0x48,0x89,0x54,0x24,0x10,0x48,0x89,0x4c,0x24,0x08};
        const uint8_t destroy_bytes[]={0x48,0x89,0x4c,0x24,0x08,0x48,0x83,0xec,0x48,0x48,0x8b,0x44,0x24,0x50};
        const uint8_t set_bytes[]={0x48,0x89,0x54,0x24,0x10,0x48,0x89,0x4c,0x24,0x08,0x48,0x8b,0x4c,0x24,0x08};
        if(!create||!destroy||!resize||!load_url||std::memcmp(reinterpret_cast<void*>(create),create_bytes,sizeof(create_bytes))||std::memcmp(reinterpret_cast<void*>(resize),resize_bytes,sizeof(resize_bytes))||std::memcmp(reinterpret_cast<void*>(load_url),load_url_bytes,sizeof(load_url_bytes))||std::memcmp(reinterpret_cast<void*>(destroy),destroy_bytes,sizeof(destroy_bytes))||std::memcmp(reinterpret_cast<void*>(set_callback),set_bytes,sizeof(set_bytes))){log("Initialization failed: unsupported browser prologue; native icons unavailable");return;}
        original_create=reinterpret_cast<Create>(trampoline(reinterpret_cast<void*>(create),sizeof(create_bytes)));original_destroy=reinterpret_cast<Destroy>(trampoline(reinterpret_cast<void*>(destroy),sizeof(destroy_bytes)));original_set=reinterpret_cast<Set>(trampoline(reinterpret_cast<void*>(set_callback),sizeof(set_bytes)));
        original_resize=reinterpret_cast<Resize>(trampoline(reinterpret_cast<void*>(resize),sizeof(resize_bytes)));
        original_load_url=reinterpret_cast<LoadUrl>(trampoline(reinterpret_cast<void*>(load_url),sizeof(load_url_bytes)));
        detour(reinterpret_cast<void*>(set_callback),reinterpret_cast<void*>(set_resource),sizeof(set_bytes));detour(reinterpret_cast<void*>(destroy),reinterpret_cast<void*>(destroy_view),sizeof(destroy_bytes));detour(reinterpret_cast<void*>(create),reinterpret_cast<void*>(create_view),sizeof(create_bytes));
        detour(reinterpret_cast<void*>(resize),reinterpret_cast<void*>(resize_view),sizeof(resize_bytes));
        detour(reinterpret_cast<void*>(load_url),reinterpret_cast<void*>(load_url_view),sizeof(load_url_bytes));
        if(!wardrobe::initialize(module))throw std::runtime_error("Unsupported Wardrobe browser callback");
        if(!ensure_connection())throw std::runtime_error("Unsupported native browser navigation owner");
        initialized=true;log("Initialized: original Items.pak, 512-texture memory cache, native Wardrobe preview");
    }catch(...){log("Initialization failed: native exception; native icons unavailable");}});return initialized?1:0;
}
BOOL WINAPI DllMain(HINSTANCE module,DWORD reason,LPVOID){if(reason==DLL_PROCESS_ATTACH){own_module=module;DisableThreadLibraryCalls(module);}return TRUE;}
