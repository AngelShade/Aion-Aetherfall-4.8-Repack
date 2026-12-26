// Slash-command lookup without Lua on the game thread (included by aetherfall_core.cpp).
// Game.dll 0x628270 asks IsSlashCmd whether a line is a plugin command, then queues it for
// the addon worker. That question runs Lua on the game thread while the worker runs the same
// state with no lock, and one collision overwrote Lua's shared nil, which disabled every
// plugin command and froze the worker. Answer from the worker's published list instead;
// the queued command still runs through the stock DoSlashCmd on the worker.
#pragma once
#include "slash_names.h"
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallSlashDiagnostics[4]={0,0,0,0};
// [0] 1 installed, 2 site differs, 3 relay/protection failed; [1] list answers; [2] stock answers.
constexpr size_t SLASH_LOOKUP_SITE=0x62832a, IS_SLASH_COMMAND=0x6254a0;
constexpr size_t ADDON_ACTIVE_HEAD_RVA=0x137e218, ADDON_ALL_HEAD_RVA=0x137e1e8;
using IsSlashFn=int(*)(Ptr,const char*);
inline const char* addon_name_of(Ptr addon){
    if(!addon || !readable(addon,0xe8))return nullptr;
    const size_t cap=field<size_t>(addon,0xe0);
    const char* name=cap>=0x10?field<const char*>(addon,0xc8):reinterpret_cast<const char*>(addon)+0xc8;
    if(!name || !readable(name,1) || !name[0])return nullptr;
    if(cap<0x10)return std::memchr(name,0,16)?name:nullptr;
    const size_t limit=std::min<size_t>(cap<4096?cap+1:128,128);
    for(size_t i=0;i<limit;++i){
        if(!readable(name+i,1))return nullptr;
        if(!name[i])return name;
    }
    return nullptr;
}
inline Ptr addon_lua_of(Ptr addon){
    return addon && readable(addon,0xb8)?field<Ptr>(addon,0xb0):nullptr;
}
inline bool addon_has_toc(Ptr addon){
    return addon && readable(addon,0x138) && field<Ptr>(addon,0x128)!=field<Ptr>(addon,0x130);
}
// Bounded MSVC std::map<std::string, Addon*> inorder walk (node->is_nil at +0x49, value at +0x40).
template<class Visitor>
inline size_t walk_addon_map(size_t head_rva,Visitor&& visit,size_t max_nodes=64){
    auto* g=game();
    if(!g || !readable(g+head_rva,sizeof(Ptr)))return 0;
    Ptr head=global<Ptr>(head_rva);
    if(!head || !readable(head,0x50))return 0;
    Ptr node=field<Ptr>(head,0);
    size_t visited=0;
    while(node && node!=head && visited<max_nodes){
        if(!readable(node,0x50) || field<unsigned char>(node,0x49)!=0)break;
        Ptr addon=field<Ptr>(node,0x40);
        ++visited;
        if(!visit(addon))break;
        Ptr right=field<Ptr>(node,0x10);
        if(!right || !readable(right,0x50))break;
        if(field<unsigned char>(right,0x49)==0){
            node=right;
            int depth=0;
            while(depth++<64 && readable(node,0x50)){
                Ptr left=field<Ptr>(node,0);
                if(!left || !readable(left,0x50) || field<unsigned char>(left,0x49)!=0)break;
                node=left;
            }
        }else{
            Ptr parent=field<Ptr>(node,8);
            int depth=0;
            while(depth++<64 && parent && readable(parent,0x50) && field<unsigned char>(parent,0x49)==0 && node==field<Ptr>(parent,0x10)){
                node=parent;
                parent=field<Ptr>(node,8);
            }
            node=parent;
        }
    }
    return visited;
}
inline const char* find_addon_name_by_lua(Ptr L){
    if(!L)return nullptr;
    const char* found=nullptr;
    auto probe=[&](Ptr addon)->bool{
        if(addon_lua_of(addon)==L){found=addon_name_of(addon);return false;}
        return true;
    };
    walk_addon_map(ADDON_ACTIVE_HEAD_RVA,probe,64);
    if(!found)walk_addon_map(ADDON_ALL_HEAD_RVA,probe,64);
    return found;
}
int slash_lookup(Ptr self,const char* line){
    const slash_names::List* list=slash_names::current.load(std::memory_order_acquire);
    const Ptr addon_L=addon_lua_of(self);
    if(!list){  // Nothing published yet: the worker has not reached its first timer tick.
        if(!addon_L || !addon_has_toc(self))return 0;
        ++AetherfallSlashDiagnostics[2];
        return native<IsSlashFn>(IS_SLASH_COMMAND)(self,line);
    }
    if(slash_names::matches_owner(*list,addon_L,addon_name_of(self))){
        ++AetherfallSlashDiagnostics[1];
        return slash_names::known(*list,line)?1:0;
    }
    // Non-owner addon (e.g. empty zombie Plugin\Cache or another plugin): never hijack RelicCalc's commands.
    if(!addon_L || !addon_has_toc(self))return 0;
    ++AetherfallSlashDiagnostics[2];
    return native<IsSlashFn>(IS_SLASH_COMMAND)(self,line);
}
bool install_slash_lookup(){
    unsigned char expected[5]{0xe8};int32_t native_displacement=int32_t(intptr_t(IS_SLASH_COMMAND)-intptr_t(SLASH_LOOKUP_SITE)-5);
    std::memcpy(expected+1,&native_displacement,4);
    auto site=game()+SLASH_LOOKUP_SITE;
    if(std::memcmp(site,expected,5)){AetherfallSlashDiagnostics[0]=2;return false;}
    // Same near relay as the quest hooks: the native call stays five bytes.
    uintptr_t center=reinterpret_cast<uintptr_t>(game()),lower=center>0x60000000?center-0x60000000:0x10000,upper=center+0x60000000;
    unsigned char* relay=nullptr;MEMORY_BASIC_INFORMATION region{};
    for(uintptr_t cursor=lower;cursor<upper;){
        if(!VirtualQuery(reinterpret_cast<void*>(cursor),&region,sizeof region))break;
        uintptr_t begin=(reinterpret_cast<uintptr_t>(region.BaseAddress)+0xffff)&~uintptr_t(0xffff),end=reinterpret_cast<uintptr_t>(region.BaseAddress)+region.RegionSize;
        if(region.State==MEM_FREE && begin<end && end-begin>=0x10000){relay=static_cast<unsigned char*>(VirtualAlloc(reinterpret_cast<void*>(begin),0x10000,MEM_RESERVE|MEM_COMMIT,PAGE_READWRITE));if(relay)break;}
        if(end<=cursor)break;cursor=end;
    }
    if(!relay){AetherfallSlashDiagnostics[0]=3;return false;}
    const void* target=reinterpret_cast<const void*>(&slash_lookup);
    relay[0]=0xff;relay[1]=0x25;std::memset(relay+2,0,4);std::memcpy(relay+6,&target,8);
    DWORD prior=0,unused=0,old=0;
    if(!VirtualProtect(relay,0x10000,PAGE_EXECUTE_READ,&prior)){VirtualFree(relay,0,MEM_RELEASE);AetherfallSlashDiagnostics[0]=3;return false;}
    FlushInstructionCache(GetCurrentProcess(),relay,16);
    if(!VirtualProtect(site,5,PAGE_EXECUTE_READWRITE,&old)){VirtualFree(relay,0,MEM_RELEASE);AetherfallSlashDiagnostics[0]=3;return false;}
    int32_t displacement=int32_t(reinterpret_cast<intptr_t>(relay)-reinterpret_cast<intptr_t>(site)-5);
    site[0]=0xe8;std::memcpy(site+1,&displacement,4);VirtualProtect(site,5,old,&unused);FlushInstructionCache(GetCurrentProcess(),site,5);
    AetherfallSlashDiagnostics[0]=1;return true;
}
