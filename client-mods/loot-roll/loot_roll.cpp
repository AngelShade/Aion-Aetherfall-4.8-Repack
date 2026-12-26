#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <algorithm>
#include <initializer_list>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <string>
#include "../shared/mod_text_catalog.h"

// Aion 4.8 NA x64 native dlg_loot_roll. Called only on the native UI thread.
// Item icons/tooltips, countdown, packet writer and bid handling stay native.
namespace {
using Ptr=void*;
struct Rect { double x,y,w,h; };
unsigned char* game(){return reinterpret_cast<unsigned char*>(GetModuleHandleW(L"Game.dll"));}
template<class T>T method(Ptr p,size_t slot){return reinterpret_cast<T>((*reinterpret_cast<void***>(p))[slot/8]);}
template<class T>T& field(Ptr p,size_t offset){return *reinterpret_cast<T*>(static_cast<unsigned char*>(p)+offset);}
Ptr find(Ptr p,const char* name,int type=0x2001){return method<Ptr(*)(Ptr,const char*,int)>(p,0x338)(p,name,type);}
void text(Ptr p,const wchar_t* value){if(p)method<void(*)(Ptr,const wchar_t*)>(p,0x290)(p,value);}
void visible(Ptr p,bool value){if(p)method<void(*)(Ptr,int,int)>(p,value?0xd0:0xd8)(p,1,0);}
Ptr entry(int slot){
    auto g=game();if(!g || slot<0 || slot>=5)return nullptr;
    Ptr player=*reinterpret_cast<Ptr*>(g+0x12eda48);if(!player)return nullptr;
    Ptr sentinel=field<Ptr>(player,0xe68);if(!sentinel)return nullptr;
    Ptr cursor=field<Ptr>(sentinel,0);
    for(int count=0;cursor && cursor!=sentinel && count<512;++count,cursor=field<Ptr>(cursor,0)){
        Ptr item=field<Ptr>(cursor,0x10);
        if(item && field<int>(item,0x6e8)==slot)return item;
    }
    return nullptr;
}
void bounds(Ptr p,Rect r){if(p && std::memcmp(&field<Rect>(p,0x50),&r,sizeof r))method<void(*)(Ptr,const Rect*)>(p,0x1a8)(p,&r);}
struct Vote { int corpse=0,index=0,item=0;bool sent=false;int choice=0; } votes[5];
bool same(Vote& v,Ptr item){return v.corpse==field<int>(item,0x6dc) && v.index==field<int>(item,0x6d8) && v.item==field<int>(item,8);}
struct Placement {
    Ptr dialog=nullptr;Rect last{};
    double scale=0,width=0,height=0,offsetX=0,offsetY=0;
    Vote identity{};
} placements[5];
HMODULE selfModule=nullptr;
struct StackAnchor {bool custom=false;double x=0,y=0;} anchor;
bool anchorLoaded=false;
double savedAnchorX=-1.0,savedAnchorY=-1.0;
ULONGLONG lastAnchorSaveMs=0;
std::wstring anchor_path(){
    if(!selfModule)return {};
    wchar_t path[32768];
    DWORD n=GetModuleFileNameW(selfModule,path,32768);
    if(!n||n>=32768)return {};
    return (std::filesystem::path(path).parent_path().parent_path()/L"Mods"/L"AetherfallUI"/L"loot-roll-anchor.cfg").wstring();
}
void load_anchor(){
    if(anchorLoaded)return;
    anchorLoaded=true;
    auto path=anchor_path();if(path.empty())return;
    HANDLE file=CreateFileW(path.c_str(),GENERIC_READ,FILE_SHARE_READ|FILE_SHARE_WRITE,nullptr,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
    if(file==INVALID_HANDLE_VALUE)return;
    char buf[128]{};DWORD got=0;
    bool ok=ReadFile(file,buf,sizeof(buf)-1,&got,nullptr) && got>0 && got<sizeof(buf);
    CloseHandle(file);
    if(!ok)return;
    double x=0,y=0;
    if(sscanf_s(buf,"x=%lf\ny=%lf",&x,&y)==2 && std::isfinite(x) && std::isfinite(y)){
        x=std::max(0.0,std::min(1.0,x));
        y=std::max(0.0,std::min(1.0,y));
        anchor={true,x,y};
        savedAnchorX=x;savedAnchorY=y;
    }
}
void save_anchor_if_dirty(bool force=false){
    if(!anchor.custom)return;
    double x=std::max(0.0,std::min(1.0,anchor.x));
    double y=std::max(0.0,std::min(1.0,anchor.y));
    if(!std::isfinite(x)||!std::isfinite(y))return;
    if(std::abs(x-savedAnchorX)<=0.002 && std::abs(y-savedAnchorY)<=0.002)return;
    ULONGLONG now=GetTickCount64();
    if(!force && lastAnchorSaveMs && now-lastAnchorSaveMs<250)return;
    auto path=anchor_path();if(path.empty())return;
    std::error_code ec;
    auto dir=std::filesystem::path(path).parent_path();
    if(!std::filesystem::is_directory(dir,ec))std::filesystem::create_directories(dir,ec);
    char buf[96]{};
    int len=std::snprintf(buf,sizeof(buf),"x=%.6f\ny=%.6f\n",x,y);
    if(len<=0||len>=int(sizeof(buf)))return;
    std::wstring temp=path+L".tmp";
    HANDLE file=CreateFileW(temp.c_str(),GENERIC_WRITE,0,nullptr,CREATE_ALWAYS,FILE_ATTRIBUTE_NORMAL,nullptr);
    if(file==INVALID_HANDLE_VALUE)return;
    DWORD written=0;
    bool ok=WriteFile(file,buf,DWORD(len),&written,nullptr) && written==DWORD(len);
    CloseHandle(file);
    if(ok && MoveFileExW(temp.c_str(),path.c_str(),MOVEFILE_REPLACE_EXISTING)){
        savedAnchorX=x;savedAnchorY=y;lastAnchorSaveMs=now;
    }else DeleteFileW(temp.c_str());
}
bool moved(const Rect& a,const Rect& b){return std::abs(a.x-b.x)>.01 || std::abs(a.y-b.y)>.01;}
bool finite(const Rect& r){return std::isfinite(r.x) && std::isfinite(r.y) && std::isfinite(r.w) && std::isfinite(r.h);}
}

extern "C" __declspec(dllexport) void AionLootLayout(Ptr dialog){
    auto g=game();if(!g || !dialog)return;
    int slot=field<int>(dialog,0x340)-0x123;if(slot<0 || slot>=5)return;
    Ptr item=entry(slot);bool rolling=item && field<int>(item,0x6e0)==2;
    Ptr greed=find(dialog,"greed");
    static const auto need=mod_text::label(L"Need"),bid=mod_text::label(L"Bid"),pass=mod_text::label(L"Pass",L"Loot Roll: Pass");
    text(find(dialog,"roll"),rolling?need:bid);text(find(dialog,"abandon"),pass);
    if(!item){save_anchor_if_dirty(true);return;}
    Vote& vote=votes[slot];
    bool newItem=!same(vote,item);
    if(newItem){vote={field<int>(item,0x6dc),field<int>(item,0x6d8),field<int>(item,8),false,0};}
    visible(greed,rolling && !vote.sent);
    visible(find(dialog,"roll"),!rolling || !vote.sent);visible(find(dialog,"abandon"),!rolling || !vote.sent);
    Ptr choice=find(dialog,"your_choice",0x2022);visible(choice,rolling && vote.sent);
    if(vote.sent){
        static const auto votedNeed=mod_text::label(L"Your choice: Need"),votedGreed=mod_text::label(L"Your choice: Greed"),votedPass=mod_text::label(L"Your choice: Pass");
        text(choice,vote.choice==1?votedNeed:vote.choice==2?votedGreed:votedPass);
    }
    double scale=*reinterpret_cast<double*>(g+0x1378ec8),width=*reinterpret_cast<double*>(g+0x1378ea8),height=*reinterpret_cast<double*>(g+0x1378eb0);
    if(!std::isfinite(scale) || scale<=0 || scale>4 || !std::isfinite(width) || !std::isfinite(height) || width<=0 || height<=0)return;
    load_anchor();
    Ptr peers[5]{}, records[5]{}; int count=0;
    // One bounded pass over the native roll list supplies identities for all
    // rows. A newly initialized slot must never look like a title drag.
    Ptr player=*reinterpret_cast<Ptr*>(g+0x12eda48);
    Ptr sentinel=player?field<Ptr>(player,0xe68):nullptr;
    Ptr cursor=sentinel?field<Ptr>(sentinel,0):nullptr;
    for(int n=0;cursor && cursor!=sentinel && n<512;++n,cursor=field<Ptr>(cursor,0)){
        Ptr record=field<Ptr>(cursor,0x10); if(!record)continue;
        int i=field<int>(record,0x6e8);if(i>=0 && i<5)records[i]=record;
    }
    // Inspect every row before placing any row: an earlier countdown callback
    // must not erase a drag on a different row.
    for(int i=0;i<5;++i){
        Ptr peer=*reinterpret_cast<Ptr*>(g+0x13875c0+(0x123+i)*8);
        if(!peer || !records[i] || !(method<int(*)(Ptr)>(peer,0xb8)(peer)&1))continue;
        peers[i]=peer;++count;
        auto& p=placements[i];auto current=field<Rect>(peer,0x50);
        if(p.dialog==peer && same(p.identity,records[i]) && p.scale==scale && p.width==width && p.height==height
           && finite(current) && moved(current,p.last)){
            anchor.custom=true;anchor.x=(current.x-p.offsetX)/width;anchor.y=(current.y-p.offsetY)/height;
        }
    }
    if(!count){save_anchor_if_dirty(true);return;}
    double h=128*scale,gap=5*scale,step=h+gap;
    int rows=std::max(1,std::min(count,int(std::max(0.0,height-16*scale)/step)));
    int columns=(count+rows-1)/rows;
    double groupW=columns*(334*scale+gap)-gap,groupH=rows*step-gap;
    double x=anchor.custom?anchor.x*width:width-groupW-16*scale;
    double y=anchor.custom?anchor.y*height:std::min(height*.24,height-groupH-12*scale);
    x=std::max(0.0,std::min(width-groupW,x));y=std::max(0.0,std::min(height-groupH,y));
    int index=0;
    for(int i=0;i<5;++i){
        if(!peers[i])continue;
        double dx=(index/rows)*(334*scale+gap),dy=(index%rows)*step;
        bounds(peers[i],{x+dx,y+dy,334*scale,h});
        auto& p=placements[i];p.dialog=peers[i];p.last=field<Rect>(peers[i],0x50);
        p.scale=scale;p.width=width;p.height=height;p.offsetX=dx;p.offsetY=dy;
        p.identity={field<int>(records[i],0x6dc),field<int>(records[i],0x6d8),field<int>(records[i],8),false,0};
        ++index;
    }
    // MoveUI's native hold can apply its draft inside SetRect. Adopt the held
    // row's actual anchor and move its peers in the same callback.
    bool held=false;index=0;
    for(int i=0;i<5;++i)if(peers[i]){
        auto& p=placements[i];Rect requested{x+p.offsetX,y+p.offsetY,334*scale,h};
        if(!held && finite(p.last) && moved(p.last,requested)){
            x=p.last.x-p.offsetX;y=p.last.y-p.offsetY;held=true;
            anchor.custom=true;anchor.x=x/width;anchor.y=y/height;
        }
        ++index;
    }
    if(held)for(int i=0;i<5;++i)if(peers[i]){
        auto& p=placements[i];bounds(peers[i],{x+p.offsetX,y+p.offsetY,334*scale,h});p.last=field<Rect>(peers[i],0x50);
    }
    save_anchor_if_dirty();

}

extern "C" __declspec(dllexport) int AionLootCommand(Ptr dialog,Ptr event){
    if(!dialog || !event)return 0;
    Ptr button=*static_cast<Ptr*>(event);if(!button)return 0;
    const char* name=method<const char*(*)(Ptr)>(button,0xa8)(button);if(!name)return 0;
    int choice=!std::strcmp(name,"roll")?1:!std::strcmp(name,"greed")?2:!std::strcmp(name,"abandon")?0:-1;
    if(choice<0)return 0;
    int slot=field<int>(dialog,0x340)-0x123;Ptr item=entry(slot);
    if(!item || field<int>(item,0x6e0)!=2)return 0; // Native bidding is unchanged.
    Vote& vote=votes[slot];if(same(vote,item) && vote.sent)return 1;
    // Exact native C_GROUP_ITEM_DIST item descriptor, copied as the native
    // Need and Pass senders do; the only new wire value is decision 2 (Greed).
    unsigned char descriptor[15]{};
    std::memcpy(descriptor,static_cast<unsigned char*>(item)+8,4);
    std::memcpy(descriptor+4,static_cast<unsigned char*>(item)+0x10,4);
    std::memcpy(descriptor+8,static_cast<unsigned char*>(item)+0xc,4);
    descriptor[12]=field<unsigned char>(item,0xbe);descriptor[13]=field<unsigned char>(item,0x6c9);descriptor[14]=field<unsigned char>(item,0xbf);
    vote={field<int>(item,0x6dc),field<int>(item,0x6d8),field<int>(item,8),true,choice};
    using Send=void(*)(Ptr,int,const void*,int,int,int,int64_t);
    reinterpret_cast<Send>(game()+0x347370)(game()+0x1313948,vote.index,descriptor,vote.corpse,2,choice,0);
    // Keep the result/countdown row visible, but disable local repeat choices.
    AionLootLayout(dialog);
    return 1;
}

BOOL WINAPI DllMain(HINSTANCE instance,DWORD reason,LPVOID){
    if(reason==DLL_PROCESS_ATTACH){selfModule=instance;DisableThreadLibraryCalls(instance);}
    else if(reason==DLL_PROCESS_DETACH)save_anchor_if_dirty(true);
    return TRUE;
}
