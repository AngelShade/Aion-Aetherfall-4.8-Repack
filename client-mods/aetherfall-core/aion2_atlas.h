// Native UI atlas substitution. The original skin supplies geometry, UVs,
// state, clipping, colour and opacity. Only the texture ID changes.
namespace aion2_atlas {
struct Binding { int original, alternate; };
struct Atlas { const char* stock; const char* alternate; int width, height; bool themed; };
#include "aion2_atlas_catalog.h"
constexpr int THEME_COUNT=5;
constexpr const char* themes[]={"aether","ember","gold","ice","jade"};
static_assert(std::size(themes)==THEME_COUNT);
constexpr int TABLE_SIZE=64;
constexpr int SLOT_MASK=TABLE_SIZE-1;
static_assert(std::size(atlas_catalog)<=TABLE_SIZE/2);
static_assert(sizeof(Binding)==8);
struct Palette {
    Binding textures[TABLE_SIZE]{};
    std::atomic<bool> loaded{false};
};
struct Pictures {
    Ptr stock=nullptr;
    Ptr alternate[THEME_COUNT]{};
};
Pictures pictures[std::size(atlas_catalog)]{};
Palette palettes[THEME_COUNT]{};
PVOID volatile active=nullptr;
std::atomic<bool> installed{false};
std::atomic<int> fail_stage{0}, fail_atlas{-1}, last_tex_id{0}, last_theme{-1}, last_render_thread{-1};

struct Site { unsigned rva, renderer; bool texture_in_r8; };
// Direct submissions from the native single and tiled skin implementations.
// The two batched forms take texture ID in edx. The rectangle forms use r8d.
constexpr Site sites[]={
    {0x4d7b31,0x575130,true},{0x4d7bb5,0x575130,true},{0x4d7c0e,0x573880,true},
    {0x4d81ca,0x574210,false},{0x4d8413,0x573880,true},
    {0x4d9370,0x574210,false},{0x4d93f0,0x5757e0,false},
    {0x4d9750,0x573880,true},{0x4d97b1,0x575130,true},{0x4d9b54,0x573880,true},
    {0x4d9d60,0x574210,false},{0x4d9ddf,0x5757e0,false},
    {0x4da13d,0x573880,true},{0x4da19c,0x575130,true},{0x4da514,0x573880,true},
    {0x4da75c,0x5757e0,false},{0x4da8f4,0x575130,true},{0x4dac51,0x573880,true},
    {0x4dae5f,0x5757e0,false},{0x4db01f,0x575130,true},{0x4db341,0x573880,true},
};
constexpr size_t RELAY_STRIDE=96;
constexpr size_t BLOCK_BYTES=0x10000;

unsigned char* near_block(){
    uintptr_t base=reinterpret_cast<uintptr_t>(game());
    uintptr_t lo=base>0x60000000?base-0x60000000:0x10000,hi=base+0x60000000;
    for(uintptr_t cursor=lo;cursor<hi;){
        MEMORY_BASIC_INFORMATION region{};
        if(!VirtualQuery(reinterpret_cast<void*>(cursor),&region,sizeof region))break;
        uintptr_t begin=(reinterpret_cast<uintptr_t>(region.BaseAddress)+0xffff)&~uintptr_t(0xffff);
        uintptr_t end=reinterpret_cast<uintptr_t>(region.BaseAddress)+region.RegionSize;
        if(region.State==MEM_FREE && begin<end && end-begin>=BLOCK_BYTES){
            if(auto p=VirtualAlloc(reinterpret_cast<void*>(begin),BLOCK_BYTES,MEM_RESERVE|MEM_COMMIT,PAGE_READWRITE))
                return static_cast<unsigned char*>(p);
        }
        if(end<=cursor)break;
        cursor=end;
    }
    return nullptr;
}

void emit_relay(unsigned char* start, const Site& site){
    auto* out=start;
    auto bytes=[&](std::initializer_list<unsigned char> values){
        for(unsigned char byte:values)*out++=byte;
    };
    auto pointer=[&](uintptr_t value){std::memcpy(out,&value,sizeof value);out+=sizeof value;};
    bytes({0x49,0xba});pointer(reinterpret_cast<uintptr_t>(&active)); // mov r10,&active
    bytes({0x4d,0x8b,0x12,0x4d,0x85,0xd2,0x74,0});               // load and test current palette
    auto* empty=out-1;
    if(site.texture_in_r8)bytes({0x45,0x89,0xc3});                  // mov r11d,r8d
    else bytes({0x41,0x89,0xd3});                                  // mov r11d,edx
    bytes({0x41,0x83,0xe3,SLOT_MASK});                             // and r11d,SLOT_MASK
    auto* probe=out;
    bytes({0x43,0x83,0x3c,0xda,0,0x74,0});                        // cmp dword ptr [r10+r11*8],0; jz done
    auto* unbound=out-1;
    if(site.texture_in_r8)bytes({0x47,0x3b,0x04,0xda});              // cmp r8d,[r10+r11*8]
    else bytes({0x43,0x3b,0x14,0xda});                             // cmp edx,[r10+r11*8]
    bytes({0x74,0});
    auto* matched=out-1;
    bytes({0x41,0xff,0xc3,0x41,0x83,0xe3,SLOT_MASK,0xeb,0});        // inc r11d; wrap slot; jmp probe
    out[-1]=static_cast<unsigned char>(probe-out);
    *matched=static_cast<unsigned char>(out-matched-1);
    if(site.texture_in_r8)bytes({0x47,0x8b,0x44,0xda,4});            // mov r8d,[r10+r11*8+4]
    else bytes({0x43,0x8b,0x54,0xda,4});                           // mov edx,[r10+r11*8+4]
    *empty=static_cast<unsigned char>(out-empty-1);
    *unbound=static_cast<unsigned char>(out-unbound-1);
    bytes({0xff,0x25,0,0,0,0});pointer(reinterpret_cast<uintptr_t>(game()+site.renderer));
    // Leaf tail jump preserves the caller's stack, all vector args, rcx, r9,
    // and the argument register that does not carry the texture ID.
}

bool is_render_thread();

bool install(){
    if(installed.load(std::memory_order_acquire))return true;
    if(!is_render_thread()){fail_stage.store(1,std::memory_order_release);return false;}
    for(const auto& site:sites){
        auto* code=game()+site.rva;
        const int32_t displacement=int32_t(site.renderer-site.rva-5);
        if(code[0]!=0xe8 || std::memcmp(code+1,&displacement,4)){fail_stage.store(2,std::memory_order_release);return false;}
    }
    auto* relay=near_block();
    if(!relay){fail_stage.store(2,std::memory_order_release);return false;}
    for(size_t i=0;i<std::size(sites);++i)emit_relay(relay+i*RELAY_STRIDE,sites[i]);
    DWORD old=0,ignored=0;
    if(!VirtualProtect(relay,BLOCK_BYTES,PAGE_EXECUTE_READ,&old)){VirtualFree(relay,0,MEM_RELEASE);fail_stage.store(2,std::memory_order_release);return false;}
    FlushInstructionCache(GetCurrentProcess(),relay,BLOCK_BYTES);

    // Preflight every page before altering any call. All sites are native
    // UI-thread draw calls. The switch itself also runs on the native UI thread.
    constexpr size_t PAGE=4096;
    uintptr_t pages[std::size(sites)*2]{};
    DWORD prior[std::size(sites)*2]{};
    size_t count=0;
    for(const auto& site:sites){
        const auto first=reinterpret_cast<uintptr_t>(game()+site.rva)&~(PAGE-1);
        const auto last=reinterpret_cast<uintptr_t>(game()+site.rva+4)&~(PAGE-1);
        for(auto page=first;page<=last;page+=PAGE){
            if(std::find(pages,pages+count,page)!=pages+count)continue;
            if(!VirtualProtect(reinterpret_cast<void*>(page),PAGE,PAGE_EXECUTE_READWRITE,&prior[count])){
                for(size_t i=0;i<count;++i)VirtualProtect(reinterpret_cast<void*>(pages[i]),PAGE,prior[i],&ignored);
                VirtualFree(relay,0,MEM_RELEASE);fail_stage.store(2,std::memory_order_release);return false;
            }
            pages[count++]=page;
        }
    }
    for(size_t i=0;i<std::size(sites);++i){
        auto* code=game()+sites[i].rva;
        const int32_t offset=int32_t(reinterpret_cast<intptr_t>(relay+i*RELAY_STRIDE)-
                                     reinterpret_cast<intptr_t>(code+5));
        std::memcpy(code+1,&offset,4);
    }
    for(size_t i=0;i<count;++i){
        VirtualProtect(reinterpret_cast<void*>(pages[i]),PAGE,prior[i],&ignored);
        FlushInstructionCache(GetCurrentProcess(),reinterpret_cast<void*>(pages[i]),PAGE);
    }
    installed.store(true,std::memory_order_release);
    return true;
}

bool is_render_thread(){
    auto note_render_thread=[](bool ok){last_render_thread.store(ok?1:0,std::memory_order_release);return ok;};
    if(!readable(game()+SYSTEM,sizeof(Ptr)))return note_render_thread(false);
    Ptr sys=global<Ptr>(SYSTEM);
    if(!readable(sys,sizeof(Ptr)))return note_render_thread(false);
    void** vtbl=*static_cast<void***>(sys);
    if(!readable(vtbl,0x1c0))return note_render_thread(false);
    Ptr tm=method<Ptr(*)(Ptr)>(sys,0x1b8)(sys);
    if(!readable(tm,sizeof(Ptr)))return note_render_thread(false);
    void** tm_vtbl=*static_cast<void***>(tm);
    if(!readable(tm_vtbl,0x38))return note_render_thread(false);
    return note_render_thread(method<uint8_t(*)(Ptr)>(tm,0x30)(tm)!=0);
}

bool has_device_texture(int id){
    if(id<=0 || !readable(game()+SYSTEM,sizeof(Ptr)))return false;
    Ptr sys=global<Ptr>(SYSTEM);
    if(!readable(sys,sizeof(Ptr)))return false;
    void** sys_vtbl=*static_cast<void***>(sys);
    if(!readable(sys_vtbl,0x128))return false;
    Ptr renderer=method<Ptr(*)(Ptr)>(sys,0x120)(sys);
    if(!readable(renderer,sizeof(Ptr)))return false;
    void** ren_vtbl=*static_cast<void***>(renderer);
    if(!readable(ren_vtbl,0x3a0))return false;
    Ptr tex=method<Ptr(*)(Ptr,int)>(renderer,0x398)(renderer,id);
    return tex && readable(tex,0x58) && field<Ptr>(tex,0x50)!=nullptr;
}

constexpr size_t FACTORY=0x4dc7b0, SINGLE_SKIN_VTABLE=0xc42498, TEXTURE_ID=0x48;
Ptr make_picture(const char* path,int width,int height){
    constexpr unsigned char signature[]={0x48,0x8b,0xc4,0x48,0x81,0xec,0xa8,0,0,0};
    if(std::memcmp(game()+FACTORY,signature,sizeof signature))return nullptr;
    const Rect bounds{0,0,double(width),double(height)};
    return native<Ptr(*)(const char*,const Rect*,double,double,uint64_t,uint64_t)>(FACTORY)
        (path,&bounds,double(width),double(height),0x30000a,1);
}

bool open_picture(Ptr& picture,const char* path,const Atlas& atlas,int index,bool alternate){
    if(picture)return true;
    if(!is_render_thread()){
        fail_stage.store(1,std::memory_order_release);
        fail_atlas.store(index,std::memory_order_release);
        return false;
    }
    Ptr loaded=make_picture(path,atlas.width,atlas.height);
    if(!loaded || *static_cast<void**>(loaded)!=game()+SINGLE_SKIN_VTABLE){
        fail_stage.store(alternate?5:3,std::memory_order_release);
        fail_atlas.store(index,std::memory_order_release);
        return false;
    }
    const int id=field<int>(loaded,TEXTURE_ID);
    last_tex_id.store(id,std::memory_order_release);
    if(id<=0 || !has_device_texture(id)){
        const auto destroy=*reinterpret_cast<Ptr(* const*)(Ptr,unsigned)>(game()+SINGLE_SKIN_VTABLE);
        destroy(loaded,1);
        fail_stage.store(alternate?6:4,std::memory_order_release);
        fail_atlas.store(index,std::memory_order_release);
        return false;
    }
    picture=loaded;
    return true;
}

bool ready(int theme){
    return theme>=0 && theme<THEME_COUNT && installed.load(std::memory_order_acquire)
        && palettes[theme].loaded.load(std::memory_order_acquire);
}

bool add_binding(Binding* table,Binding binding){
    if(binding.original==binding.alternate)return false;
    unsigned slot=static_cast<unsigned>(binding.original)&SLOT_MASK;
    while(table[slot].original){
        if(table[slot].original==binding.original)return false;
        slot=(slot+1)&SLOT_MASK;
    }
    table[slot]=binding;
    return true;
}

bool load(Palette& palette,int theme){
    fail_stage.store(0,std::memory_order_release);
    fail_atlas.store(-1,std::memory_order_release);
    last_tex_id.store(0,std::memory_order_release);
    Binding bindings[TABLE_SIZE]{};
    for(size_t i=0;i<std::size(atlas_catalog);++i){
        const int index=int(i);
        const Atlas& atlas=atlas_catalog[i];
        Pictures& resources=pictures[i];
        char stock[64]{},alternate[128]{};
        // Native UI skins omit ".dds" (UI_Preload.xml): SingleSkin::SetTexture appends it once when "_L10N" matches.
        std::snprintf(stock,sizeof stock,"Textures/UI/%s",atlas.stock);
        std::snprintf(alternate,sizeof alternate,"Textures/UI/AetherfallAion2/native/%s%s%s",
                      atlas.alternate,atlas.themed?"-":"",atlas.themed?themes[theme]:"");
        Ptr& selected=resources.alternate[atlas.themed?theme:0];
        if(!open_picture(resources.stock,stock,atlas,index,false) || !open_picture(selected,alternate,atlas,index,true))return false;
        if(!add_binding(bindings,{field<int>(resources.stock,TEXTURE_ID),field<int>(selected,TEXTURE_ID)})){
            fail_stage.store(7,std::memory_order_release);
            fail_atlas.store(index,std::memory_order_release);
            return false;
        }
    }
    // Retain native picture leases for the process so an already queued draw
    // can still use its texture after the preference is toggled off.
    std::memcpy(palette.textures,bindings,sizeof bindings);
    palette.loaded.store(true,std::memory_order_release);
    return true;
}

bool select(int theme){
    if(theme<0){
        fail_stage.store(0,std::memory_order_release);
        fail_atlas.store(-1,std::memory_order_release);
        last_tex_id.store(0,std::memory_order_release);
        InterlockedExchangePointer(&active,nullptr);
        return true;
    }
    if(theme>=THEME_COUNT)return false;
    if(ready(theme)){
        fail_stage.store(0,std::memory_order_release);
        fail_atlas.store(-1,std::memory_order_release);
        InterlockedExchangePointer(&active,palettes[theme].textures);
        return true;
    }
    fail_stage.store(0,std::memory_order_release);
    fail_atlas.store(-1,std::memory_order_release);
    last_tex_id.store(0,std::memory_order_release);
    if(!is_render_thread()){fail_stage.store(1,std::memory_order_release);return false;}
    if(!install()){
        if(!fail_stage.load(std::memory_order_acquire))fail_stage.store(2,std::memory_order_release);
        return false;
    }
    Palette& palette=palettes[theme];
    if(!palette.loaded.load(std::memory_order_acquire) && !load(palette,theme)){
        InterlockedExchangePointer(&active,nullptr);
        return false;
    }
    InterlockedExchangePointer(&active,palette.textures);
    return true;
}
}
