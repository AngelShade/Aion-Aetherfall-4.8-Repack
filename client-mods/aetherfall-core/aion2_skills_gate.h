// Client-side visibility gate for Aion 2 custom skills (IDs 5000..6655) in
// Game.dll's loaded client_skill_learns table (0xed1010), included by aetherfall_core.cpp.
//
// The server sends AFW1 v2 command 3 (SM_WEB_COMMAND.AION2_SKILLS_STATE: 1 = enabled,
// 0 = disabled) at login through AionIconBridge.dll (AionAion2SkillsState()).
// While disabled (or before the server says 1), this gate flips the native hide_in_ui
// flag ([entry + 0x14] = 1, matching <ui_display>0</ui_display>) and single-rank pc_level
// ([level_node + 0x1c] = 0) on every loaded 5000..6655 entry across all 34 (race, class)
// maps at Game.dll + 0xed1020 so DlgSkillList (K -> Unlearned Skills), GetUnlearnedSkillList,
// and level-up skill previews hide them cleanly without touching Game.dll code bytes or
// freeing any native nodes. When the server sends 1, exact original values are restored.
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallAion2SkillsDiagnostics[4]={0,0,0,0};
// [0] 0 waiting, 1 active, 2 signature differs; [1] tracked custom entries; [2] applied visible (0/1); [3] last bridge state.
namespace aion2_skills_gate {
constexpr size_t SKILL_LEARN_LOADED=0xed1018;
constexpr size_t SKILL_LEARN_MAPS=0xed1020;  // 2 races * 17 classes, stride 0x18 (head at +0x08)
constexpr size_t MAP_STRIDE=0x18;
constexpr size_t MAP_COUNT=2*17;
constexpr uint32_t CUSTOM_SKILL_MIN=5000, CUSTOM_SKILL_MAX=6655;

constexpr size_t SIG_DLG_HIDE=0x8a5a8d;      // 44 39 6f 14 (cmp [rdi+0x14], r13d)
constexpr size_t SIG_LUA_HIDE=0x39d73;       // 83 79 14 00 (cmp dword ptr [rcx+0x14], 0)
constexpr size_t SIG_LVL_CHECK=0xa6d0f7;     // 8b 48 1c 85 c9 (mov ecx,[rax+0x1c]; test ecx,ecx)

struct TrackedEntry {
    Ptr entry;
    int orig_hide_in_ui;
    Ptr level_node;
    int orig_pc_level;
};

bool scanned=false;
bool signature_ok=false;
int applied_visible=-1;  // -1 not yet applied, 0 hidden, 1 visible
std::vector<TrackedEntry> tracked;

bool verify_signatures(){
    auto* g=game();
    static const unsigned char dlg_sig[]={0x44,0x39,0x6f,0x14};
    static const unsigned char lua_sig[]={0x83,0x79,0x14,0x00};
    static const unsigned char lvl_sig[]={0x8b,0x48,0x1c,0x85,0xc9};
    return g
        && readable(g+SIG_DLG_HIDE,sizeof dlg_sig) && !std::memcmp(g+SIG_DLG_HIDE,dlg_sig,sizeof dlg_sig)
        && readable(g+SIG_LUA_HIDE,sizeof lua_sig) && !std::memcmp(g+SIG_LUA_HIDE,lua_sig,sizeof lua_sig)
        && readable(g+SIG_LVL_CHECK,sizeof lvl_sig) && !std::memcmp(g+SIG_LVL_CHECK,lvl_sig,sizeof lvl_sig);
}

int query_bridge_state(){
    using StateFn=int(__cdecl*)();
    static StateFn cached=nullptr;
    if(!cached){
        HMODULE bridge=GetModuleHandleW(L"AionIconBridge.dll");
        if(bridge)cached=reinterpret_cast<StateFn>(GetProcAddress(bridge,"AionAion2SkillsState"));
    }
    return cached?cached():-1;
}

void scan_table(){
    if(scanned)return;
    auto* g=game();
    if(!g || !readable(g+SKILL_LEARN_LOADED,sizeof(int)) || global<int>(SKILL_LEARN_LOADED)==0)return;
    scanned=true;
    if(!verify_signatures()){
        AetherfallAion2SkillsDiagnostics[0]=2;
        return;
    }
    tracked.clear();
    for(size_t m=0;m<MAP_COUNT;++m){
        const size_t map_rva=SKILL_LEARN_MAPS+m*MAP_STRIDE;
        if(!readable(g+map_rva,MAP_STRIDE))continue;
        Ptr head=field<Ptr>(g+map_rva,0x08);
        if(!head || !readable(head,0x30))continue;
        Ptr node=field<Ptr>(head,0x00); // _Myhead->_Left = begin()
        for(int guard=0;node && node!=head && guard<16384;++guard){
            if(!readable(node,0x30) || field<char>(node,0x29))break;
            const uint32_t skill_id=field<uint32_t>(node,0x18);
            if(skill_id>=CUSTOM_SKILL_MIN && skill_id<=CUSTOM_SKILL_MAX){
                Ptr entry=field<Ptr>(node,0x20);
                if(entry && readable(entry,0x38)){
                    Ptr lvl_node=nullptr;
                    int orig_lvl=0;
                    // Only touch single-rank level trees (size == 1) so RB-tree ordering is always invariant.
                    if(field<size_t>(entry,0x30)==1){
                        Ptr lhead=field<Ptr>(entry,0x28);
                        if(lhead && readable(lhead,0x28)){
                            Ptr first=field<Ptr>(lhead,0x00);
                            if(first && first!=lhead && readable(first,0x24) && !field<char>(first,0x21)){
                                lvl_node=first;
                                orig_lvl=field<int>(first,0x1c);
                            }
                        }
                    }
                    tracked.push_back(TrackedEntry{entry,field<int>(entry,0x14),lvl_node,orig_lvl});
                }
            }
            // Standard MSVC std::map RB-tree successor
            Ptr right=field<Ptr>(node,0x10);
            if(right && readable(right,0x30) && !field<char>(right,0x29)){
                node=right;
                for(int d=0;d<64;++d){
                    Ptr left=field<Ptr>(node,0x00);
                    if(!left || !readable(left,0x30) || field<char>(left,0x29))break;
                    node=left;
                }
            }else{
                Ptr parent=field<Ptr>(node,0x08);
                for(int d=0;parent && readable(parent,0x30) && !field<char>(parent,0x29) && node==field<Ptr>(parent,0x10) && d<64;++d){
                    node=parent;
                    parent=field<Ptr>(node,0x08);
                }
                node=parent;
            }
        }
    }
    signature_ok=true;
    AetherfallAion2SkillsDiagnostics[0]=1;
    AetherfallAion2SkillsDiagnostics[1]=tracked.size();
}

void apply_visibility(bool visible){
    for(const auto& item:tracked){
        if(readable(item.entry,0x18))
            field<int>(item.entry,0x14)=visible?item.orig_hide_in_ui:1;
        if(item.level_node && readable(item.level_node,0x20))
            field<int>(item.level_node,0x1c)=visible?item.orig_pc_level:0;
    }
    applied_visible=visible?1:0;
    AetherfallAion2SkillsDiagnostics[2]=uintptr_t(applied_visible);
}

void tick_with_state(int state){
    AetherfallAion2SkillsDiagnostics[3]=uintptr_t(uint32_t(state));
    if(!scanned)scan_table();
    if(!signature_ok)return;
    const int wanted=(state==1)?1:0;
    if(wanted==applied_visible)return;
    apply_visibility(wanted==1);
}

void tick(){
    tick_with_state(query_bridge_state());
}
}
