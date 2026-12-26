// Membership / VIP special-buff icon and tooltip fallback (included by aetherfall_core.cpp).
// SM_PLAYER_INFO sends 0x03 + account.membership (4 = membership 1, 5 = membership 2, ...).
// Stock 4.8 NA Game.dll shows the top-left special-buff slot whenever that field > 1,
// but its itemview type 0x40 icon loader (0x49eb0a) and tooltip builder (0x8d74c5) only
// handle 2 (newbie), 3 (returning) and 10 (cash user), leaving values 4..9 and 11+ with
// an empty texture path (solid black square) and no tooltip.
// Route those membership values to Game.dll's own native Icon_world_vip_buff loader
// (0x49ec9b -> "Data/Skills/Icon_world_vip_buff" with identical 40/64 UVs) and to the
// shared tooltip path (0x8d7aab) using localized STR_VIP_BUFF_NAME (0xdd359) plus a
// localized description written into the caller's 256-wchar_t [rsp+0x1c0] buffer.
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallMembershipDiagnostics[4]={0,0,0,0};
// [0] 1 both hooks installed, 2 site differs, 3 relay/protection failed; [1] VIP icon hits; [2] VIP tooltip hits.
namespace membership_icon {
constexpr size_t ICON_CHECK=0x49eb12, ICON_SITE=0x49eb1e, ICON_CASH=0x49eb24, ICON_EMPTY=0x49eb7c, ICON_VIP=0x49ec9b;
constexpr size_t TIP_CHECK=0x8d74c5, TIP_SITE=0x8d74ef, TIP_CASH=0x8d74fb, TIP_BUILD=0x8d7aab, TIP_NONE=0x8d7d2f;
constexpr uint32_t STR_VIP_BUFF_NAME=0xdd359;
constexpr size_t TIP_DESC_CHARS=256;

bool has_single_int_specifier(const wchar_t* text){
    if(!text)return false;
    int ints=0;
    for(const wchar_t* p=text;*p;++p){
        if(*p!=L'%')continue;
        ++p;
        if(*p==L'%')continue;
        if(*p==L'd'){++ints;continue;}
        return false;
    }
    return ints==1;
}

void fill_vip_desc(wchar_t* desc,int membership){
    if(!desc)return;
    if(membership<=1){
        const wchar_t* text=mod_text::label(
            L"Premium Membership active. Grants bonus XP, AP, GP, item drop rate, crafting crit rate, and daily sell limit.");
        size_t i=0;
        for(;i<TIP_DESC_CHARS-1 && text[i];++i)desc[i]=text[i];
        desc[i]=L'\0';
        return;
    }
    const wchar_t* fallback=L"Membership Tier %d active. Grants bonus XP, AP, GP, item drop rate, crafting crit rate, and daily sell limit.";
    const wchar_t* fmt=mod_text::label(fallback);
    if(!has_single_int_specifier(fmt))fmt=fallback;
    std::swprintf(desc,TIP_DESC_CHARS,fmt,membership);
    desc[TIP_DESC_CHARS-1]=L'\0';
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
void emit_u32(unsigned char*& out,uint32_t value){
    std::memcpy(out,&value,sizeof value);
    out+=sizeof value;
}
void emit_abs_jmp(unsigned char*& out,uintptr_t target){
    emit_bytes(out,{0xff,0x25,0x00,0x00,0x00,0x00});
    emit_u64(out,target);
}

void emit_icon_stub(unsigned char* start){
    unsigned char* out=start;
    emit_bytes(out,{0x48,0x83,0xf8,0x07,0x74,0x00});               // cmp rax, 7; je cash
    unsigned char* je_cash=out-1;
    emit_bytes(out,{0x48,0x83,0xf8,0x01,0x7c,0x00});               // cmp rax, 1; jl empty
    unsigned char* jl_empty=out-1;
    emit_bytes(out,{0x48,0xb8});                                   // mov rax, &diag[1]
    emit_u64(out,reinterpret_cast<uintptr_t>(&AetherfallMembershipDiagnostics[1]));
    emit_bytes(out,{0xf0,0x48,0xff,0x00});                         // lock inc qword ptr [rax]
    emit_abs_jmp(out,reinterpret_cast<uintptr_t>(game()+ICON_VIP));
    *je_cash=static_cast<unsigned char>(out-(je_cash+1));
    emit_abs_jmp(out,reinterpret_cast<uintptr_t>(game()+ICON_CASH));
    *jl_empty=static_cast<unsigned char>(out-(jl_empty+1));
    emit_abs_jmp(out,reinterpret_cast<uintptr_t>(game()+ICON_EMPTY));
}

void emit_tip_stub(unsigned char* start){
    unsigned char* out=start;
    emit_bytes(out,{0x83,0xfb,0x07,0x74,0x00});                    // cmp ebx, 7; je cash
    unsigned char* je_cash=out-1;
    emit_bytes(out,{0x83,0xfb,0x01,0x7c,0x00});                    // cmp ebx, 1; jl none
    unsigned char* jl_none=out-1;
    emit_bytes(out,{0x48,0xb8});                                   // mov rax, &diag[2]
    emit_u64(out,reinterpret_cast<uintptr_t>(&AetherfallMembershipDiagnostics[2]));
    emit_bytes(out,{0xf0,0x48,0xff,0x00});                         // lock inc qword ptr [rax]
    // At 0x8d74ef (after 0x8d7423 sub rsp, 0x438), rsp is 16-byte aligned and r8 holds
    // the bsearch comparator needed by 0x8d7af5. Preserve r8, keep 16-byte alignment +
    // 0x20 shadow space, and pass [original rsp + 0x1c0] (= [current rsp + 0x1f0]).
    emit_bytes(out,{0x41,0x50});                                   // push r8
    emit_bytes(out,{0x48,0x83,0xec,0x28});                         // sub rsp, 0x28
    emit_bytes(out,{0x48,0x8d,0x8c,0x24,0xf0,0x01,0x00,0x00});     // lea rcx, [rsp+0x1f0]
    emit_bytes(out,{0x89,0xda});                                   // mov edx, ebx
    emit_bytes(out,{0x48,0xb8});                                   // mov rax, &fill_vip_desc
    emit_u64(out,reinterpret_cast<uintptr_t>(&fill_vip_desc));
    emit_bytes(out,{0xff,0xd0});                                   // call rax
    emit_bytes(out,{0x48,0x83,0xc4,0x28});                         // add rsp, 0x28
    emit_bytes(out,{0x41,0x58});                                   // pop r8
    emit_bytes(out,{0x41,0xbe});                                   // mov r14d, STR_VIP_BUFF_NAME
    emit_u32(out,STR_VIP_BUFF_NAME);
    emit_abs_jmp(out,reinterpret_cast<uintptr_t>(game()+TIP_BUILD));
    *je_cash=static_cast<unsigned char>(out-(je_cash+1));
    emit_abs_jmp(out,reinterpret_cast<uintptr_t>(game()+TIP_CASH));
    *jl_none=static_cast<unsigned char>(out-(jl_none+1));
    emit_bytes(out,{0x31,0xc0});                                   // xor eax, eax
    emit_abs_jmp(out,reinterpret_cast<uintptr_t>(game()+TIP_NONE));
}

bool install(){
    static const unsigned char icon_lead[]={0x48,0x83,0xe8,0x02,0x74,0x45,0x48,0x83,0xe8,0x01,0x74,0x1e,0x48,0x83,0xf8,0x07,0x75,0x58};
    static const unsigned char icon_vip[]={0x4c,0x8d,0x0d,0xfe,0x06,0x7a,0x00};
    static const unsigned char tip_lead[]={0x83,0xeb,0x02};
    static const unsigned char tip_site[]={0x83,0xfb,0x07,0x74,0x07,0x33,0xc0,0xe9,0x34,0x08,0x00,0x00};
    static const unsigned char tip_build[]={0x45,0x85,0xf6};
    auto* g=game();
    if(!readable(g+ICON_CHECK,sizeof icon_lead) || std::memcmp(g+ICON_CHECK,icon_lead,sizeof icon_lead)
       || !readable(g+ICON_VIP,sizeof icon_vip) || std::memcmp(g+ICON_VIP,icon_vip,sizeof icon_vip)
       || !readable(g+TIP_CHECK,sizeof tip_lead) || std::memcmp(g+TIP_CHECK,tip_lead,sizeof tip_lead)
       || !readable(g+TIP_SITE,sizeof tip_site) || std::memcmp(g+TIP_SITE,tip_site,sizeof tip_site)
       || !readable(g+TIP_BUILD,sizeof tip_build) || std::memcmp(g+TIP_BUILD,tip_build,sizeof tip_build)){
        AetherfallMembershipDiagnostics[0]=2;
        return false;
    }
    unsigned char* relay=alloc_near();
    if(!relay){AetherfallMembershipDiagnostics[0]=3;return false;}
    unsigned char* icon_relay=relay;
    unsigned char* tip_relay=relay+0x80;
    emit_icon_stub(icon_relay);
    emit_tip_stub(tip_relay);
    DWORD prior=0,old_icon=0,old_tip=0,unused=0;
    if(!VirtualProtect(relay,0x10000,PAGE_EXECUTE_READ,&prior)){
        VirtualFree(relay,0,MEM_RELEASE);AetherfallMembershipDiagnostics[0]=3;return false;
    }
    FlushInstructionCache(GetCurrentProcess(),relay,0x200);
    auto* isite=g+ICON_SITE;
    auto* tsite=g+TIP_SITE;
    if(!VirtualProtect(isite,6,PAGE_EXECUTE_READWRITE,&old_icon)){
        VirtualFree(relay,0,MEM_RELEASE);AetherfallMembershipDiagnostics[0]=3;return false;
    }
    if(!VirtualProtect(tsite,12,PAGE_EXECUTE_READWRITE,&old_tip)){
        VirtualProtect(isite,6,old_icon,&unused);
        VirtualFree(relay,0,MEM_RELEASE);AetherfallMembershipDiagnostics[0]=3;return false;
    }
    const int32_t idisp=int32_t(reinterpret_cast<intptr_t>(icon_relay)-reinterpret_cast<intptr_t>(isite)-5);
    isite[0]=0xe9;std::memcpy(isite+1,&idisp,4);isite[5]=0x90;
    const int32_t tdisp=int32_t(reinterpret_cast<intptr_t>(tip_relay)-reinterpret_cast<intptr_t>(tsite)-5);
    tsite[0]=0xe9;std::memcpy(tsite+1,&tdisp,4);std::memset(tsite+5,0x90,7);
    VirtualProtect(tsite,12,old_tip,&unused);
    VirtualProtect(isite,6,old_icon,&unused);
    FlushInstructionCache(GetCurrentProcess(),isite,6);
    FlushInstructionCache(GetCurrentProcess(),tsite,12);
    AetherfallMembershipDiagnostics[0]=1;
    return true;
}
}
bool install_membership_icon(){return membership_icon::install();}
