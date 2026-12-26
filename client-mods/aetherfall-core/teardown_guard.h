// Defensive null guard for Game.dll+0x57B89B teardown crash (included by aetherfall_core.cpp).
// Game.dll+0x57AEA0..0x57B94C clears the global AutoSkillTest std::list at 0x134F050
// without checking whether its sentinel head pointer is still non-null. If CRT atexit
// (0xb7a270) has already freed and zeroed [0x134F050] before a re-entrant shutdown or
// teardown reaches 0x57B89B, `mov rcx,[rax]; mov [rax],rax` faults with 0xC0000005.
// Guard the 6-byte dereference at 0x57B89B: when RAX is null, zero _Mysize (0x134F058),
// record the guard hit, and resume teardown at 0x57B8D5.
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallTeardownGuardDiagnostics[4]={0,0,0,0};
// [0] 1 teardown installed, 2 site differs, 3 relay/protection failed; [1] null-head skips caught;
// [2] 1 DlgBuilderDev tooltip guard installed, 2 site differs, 3 protect failed; [3] null tooltip skips caught.
namespace teardown_guard {
constexpr size_t LOAD_HEAD=0x57b871, SITE=0x57b89b, RESUME_CLEAR=0x57b8a1, RESUME_AFTER=0x57b8d5;
constexpr size_t LIST_SIZE=0x134f058;
// NCSoft's DlgBuilderDev (Shift+F1 GM panel) vtable[+0x4e0] (Game.dll+0x65c590) loads
// `rcx = [rdx + 0x20]` and immediately reads `[rcx + 8]` without checking for null
// (unlike sibling 0x65c5f0 right below it), crashing on hover over empty slots/areas.
constexpr size_t BUILDER_DEV_VTABLE_SLOT=0xc855e8;
constexpr size_t BUILDER_DEV_TOOLTIP_FN=0x65c590;
using BuilderDevTooltipFn=int(__fastcall*)(void*,void*);
static BuilderDevTooltipFn orig_builder_dev_tooltip=nullptr;

int __fastcall guarded_builder_dev_tooltip(void* self,void* ctx){
    if(!ctx || !readable(ctx,0x28)){
        InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallTeardownGuardDiagnostics[3]));
        return 0;
    }
    const uintptr_t data=*reinterpret_cast<const uintptr_t*>(static_cast<const uint8_t*>(ctx)+0x20);
    if(!data || !readable(reinterpret_cast<const void*>(data),0x10)){
        InterlockedIncrement64(reinterpret_cast<volatile LONG64*>(&AetherfallTeardownGuardDiagnostics[3]));
        return 0;
    }
    return orig_builder_dev_tooltip ? orig_builder_dev_tooltip(self,ctx) : 0;
}

inline bool is_guarded_slot(const void* fn){
    return fn==reinterpret_cast<const void*>(&guarded_builder_dev_tooltip);
}

bool install_builder_dev_tooltip_guard(){
    static const unsigned char fn_bytes[]={0x48,0x83,0xec,0x28,0x48,0x8b,0x4a,0x20,0x44,0x8b,0x41,0x08};
    auto* g=game();
    if(!readable(g+BUILDER_DEV_TOOLTIP_FN,sizeof fn_bytes)
       || std::memcmp(g+BUILDER_DEV_TOOLTIP_FN,fn_bytes,sizeof fn_bytes)!=0
       || !readable(g+BUILDER_DEV_VTABLE_SLOT,sizeof(uintptr_t))){
        AetherfallTeardownGuardDiagnostics[2]=2;
        return false;
    }
    auto* slot=reinterpret_cast<uintptr_t*>(g+BUILDER_DEV_VTABLE_SLOT);
    const uintptr_t expected=reinterpret_cast<uintptr_t>(g+BUILDER_DEV_TOOLTIP_FN);
    if(*slot!=expected){
        AetherfallTeardownGuardDiagnostics[2]=(*slot==reinterpret_cast<uintptr_t>(&guarded_builder_dev_tooltip))?1:2;
        return *slot==reinterpret_cast<uintptr_t>(&guarded_builder_dev_tooltip);
    }
    orig_builder_dev_tooltip=reinterpret_cast<BuilderDevTooltipFn>(expected);
    DWORD old=0,unused=0;
    if(!VirtualProtect(slot,sizeof(uintptr_t),PAGE_READWRITE,&old)){
        AetherfallTeardownGuardDiagnostics[2]=3;
        return false;
    }
    *slot=reinterpret_cast<uintptr_t>(&guarded_builder_dev_tooltip);
    VirtualProtect(slot,sizeof(uintptr_t),old,&unused);
    AetherfallTeardownGuardDiagnostics[2]=1;
    return true;
}

unsigned char* alloc_near(){
    const uintptr_t center=reinterpret_cast<uintptr_t>(game());
    const uintptr_t lower=center>0x60000000?center-0x60000000:0x10000, upper=center+0x60000000;
    MEMORY_BASIC_INFORMATION region{};
    for(uintptr_t cursor=lower;cursor<upper;){
        if(!VirtualQuery(reinterpret_cast<void*>(cursor),&region,sizeof region))break;
        const uintptr_t begin=(reinterpret_cast<uintptr_t>(region.BaseAddress)+0xffff)&~uintptr_t(0xffff);
        const uintptr_t end=reinterpret_cast<uintptr_t>(region.BaseAddress)+region.RegionSize;
        if(region.State==MEM_FREE && begin<end && end-begin>=0x10000){
            if(auto* p=VirtualAlloc(reinterpret_cast<void*>(begin),0x10000,MEM_RESERVE|MEM_COMMIT,PAGE_READWRITE))
                return static_cast<unsigned char*>(p);
        }
        if(end<=cursor)break;
        cursor=end;
    }
    return nullptr;
}

void emit_bytes(unsigned char*& out,std::initializer_list<unsigned char> values){
    for(unsigned char b:values)*out++=b;
}
void emit_u64(unsigned char*& out,uintptr_t value){
    std::memcpy(out,&value,sizeof value);
    out+=sizeof value;
}
void emit_abs_jmp(unsigned char*& out,uintptr_t target){
    emit_bytes(out,{0xff,0x25,0x00,0x00,0x00,0x00});
    emit_u64(out,target);
}

void emit_stub(unsigned char* start){
    unsigned char* out=start;
    emit_bytes(out,{0x48,0x85,0xc0,0x74,0x00});                    // test rax, rax; jz null_head
    unsigned char* jz_null=out-1;
    emit_bytes(out,{0x48,0x8b,0x08,0x48,0x89,0x00});               // mov rcx, [rax]; mov [rax], rax
    emit_abs_jmp(out,reinterpret_cast<uintptr_t>(game()+RESUME_CLEAR));
    *jz_null=static_cast<unsigned char>(out-(jz_null+1));
    emit_bytes(out,{0x48,0xb8});                                   // mov rax, Game.dll + 0x134F058
    emit_u64(out,reinterpret_cast<uintptr_t>(game()+LIST_SIZE));
    emit_bytes(out,{0x4c,0x89,0x30});                              // mov [rax], r14 (r14 == 0)
    emit_bytes(out,{0x48,0xb8});                                   // mov rax, &diag[1]
    emit_u64(out,reinterpret_cast<uintptr_t>(&AetherfallTeardownGuardDiagnostics[1]));
    emit_bytes(out,{0xf0,0x48,0xff,0x00});                         // lock inc qword ptr [rax]
    emit_bytes(out,{0x31,0xc0});                                   // xor eax, eax
    emit_abs_jmp(out,reinterpret_cast<uintptr_t>(game()+RESUME_AFTER));
}

bool install(){
    static const unsigned char load_head[]={0x48,0x8b,0x05,0xd8,0x37,0xdd,0x00};
    static const unsigned char site_bytes[]={0x48,0x8b,0x08,0x48,0x89,0x00};
    static const unsigned char resume_bytes[]={0x48,0x8b,0x05,0xa8,0x37,0xdd,0x00};
    auto* g=game();
    if(!readable(g+LOAD_HEAD,sizeof load_head) || std::memcmp(g+LOAD_HEAD,load_head,sizeof load_head)
       || !readable(g+SITE,sizeof site_bytes) || std::memcmp(g+SITE,site_bytes,sizeof site_bytes)
       || !readable(g+RESUME_CLEAR,sizeof resume_bytes) || std::memcmp(g+RESUME_CLEAR,resume_bytes,sizeof resume_bytes)){
        AetherfallTeardownGuardDiagnostics[0]=2;
        return false;
    }
    unsigned char* relay=alloc_near();
    if(!relay){AetherfallTeardownGuardDiagnostics[0]=3;return false;}
    emit_stub(relay);
    DWORD prior=0,old=0,unused=0;
    if(!VirtualProtect(relay,0x10000,PAGE_EXECUTE_READ,&prior)){
        VirtualFree(relay,0,MEM_RELEASE);AetherfallTeardownGuardDiagnostics[0]=3;return false;
    }
    FlushInstructionCache(GetCurrentProcess(),relay,0x80);
    auto* site=g+SITE;
    if(!VirtualProtect(site,6,PAGE_EXECUTE_READWRITE,&old)){
        VirtualFree(relay,0,MEM_RELEASE);AetherfallTeardownGuardDiagnostics[0]=3;return false;
    }
    const int32_t disp=int32_t(reinterpret_cast<intptr_t>(relay)-reinterpret_cast<intptr_t>(site)-5);
    site[0]=0xe9;std::memcpy(site+1,&disp,4);site[5]=0x90;
    VirtualProtect(site,6,old,&unused);
    FlushInstructionCache(GetCurrentProcess(),site,6);
    AetherfallTeardownGuardDiagnostics[0]=1;
    return true;
}
}
bool install_teardown_guard(){
    const bool teardown_ok=teardown_guard::install();
    const bool builder_ok=teardown_guard::install_builder_dev_tooltip_guard();
    return teardown_ok && builder_ok;
}
