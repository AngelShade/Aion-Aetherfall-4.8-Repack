// The native game event pump already invokes the core before the addon loads.
// Between characters it uses the last Full HUD profile's appearance preference.
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallAion2Diagnostics[8]={0,0,0,0,0,0,0,0};
namespace aion2_lobby {
enum class Phase { read_preference, wait_for_lobby, lobby, world, dormant };
Phase phase=Phase::read_preference;
constexpr const char* preference_file="appearance-session.cfg";
constexpr unsigned MAX_LOBBY_RETRIES=60;
constexpr ULONGLONG RETRY_INTERVAL_MS=500;
int lobby_theme=-1;
ULONGLONG next_retry_ms=0;
unsigned retry_attempts=0;
std::mutex mu,atlas_mu;
std::condition_variable cv;
std::atomic<bool> main_thread_seen{false};
std::atomic<uint64_t> tick_count{0};
std::atomic<DWORD> tick_thread{0};
bool pending=false;
int request_theme=-1;
bool request_result=false;
uint64_t seq=0,done_seq=0;

void sync_aion2_diagnostics(){
    AetherfallAion2Diagnostics[0]=InterlockedCompareExchangePointer(&aion2_atlas::active,nullptr,nullptr)!=nullptr?1:0;
    AetherfallAion2Diagnostics[1]=aion2_atlas::installed.load(std::memory_order_acquire)?1:0;
    AetherfallAion2Diagnostics[2]=uintptr_t(uint32_t(aion2_atlas::last_render_thread.load(std::memory_order_acquire)));
    AetherfallAion2Diagnostics[3]=uintptr_t(tick_count.load(std::memory_order_acquire));
    AetherfallAion2Diagnostics[4]=uintptr_t(uint32_t(aion2_atlas::last_theme.load(std::memory_order_acquire)));
    AetherfallAion2Diagnostics[5]=uintptr_t(uint32_t(aion2_atlas::fail_stage.load(std::memory_order_acquire)));
    AetherfallAion2Diagnostics[6]=uintptr_t(uint32_t(aion2_atlas::fail_atlas.load(std::memory_order_acquire)));
    AetherfallAion2Diagnostics[7]=uintptr_t(uint32_t(aion2_atlas::last_tex_id.load(std::memory_order_acquire)));
}

// Launcher state is a JSON object. Find unescaped, top-level string keys and
// values, ignoring Stamps and the nested Graphics object.
std::string_view string_field(std::string_view json,std::string_view key){
    size_t depth=0;
    for(size_t i=0;i<json.size();++i){
        const char c=json[i];
        if(c=='{' || c=='['){++depth;continue;}
        if(c=='}' || c==']'){if(!depth)return {};--depth;continue;}
        if(c!='"')continue;
        const size_t start=++i;
        for(;i<json.size() && json[i]!='"';++i)if(json[i]=='\\')++i;
        if(i>=json.size() || depth!=1 || json.substr(start,i-start)!=key)continue;
        const auto separator=json.find_first_not_of(" \t\r\n",i+1);
        if(separator==json.npos || json[separator]!=':')continue;
        const auto value=json.find_first_not_of(" \t\r\n",separator+1);
        if(value==json.npos || json[value]!='"')return {};
        const auto end=json.find('"',value+1);
        if(end==json.npos)return {};
        return json.substr(value+1,end-value-1);
    }
    return {};
}

int launcher_theme(std::string_view json){
    if(string_field(json,"Applied")!="layout")return -1;
    const auto name=string_field(json,"AppliedTheme");
    for(int i=0;i<aion2_atlas::THEME_COUNT;++i)if(name==aion2_atlas::themes[i])return i;
    return 0; // Saved launcher state from before the theme selector.
}
bool saved_preference(){
    char value[8];
    DWORD size=0;
    return read_mod_file(preference_file,value,size) && std::string_view(value,size)=="1\n";
}
int read_launcher_theme(){
    char state[32768];
    DWORD size=0;
    return read_mod_file("state.json",state,size)?launcher_theme(std::string_view(state,size)):-1;
}
bool visible_lobby(){
    auto* g=game();
    if(!g)return false;
    if(readable(g+0x1312fd0,sizeof(int)) && global<int>(0x1312fd0)==14)return false;
    if(readable(g+PLAYER,sizeof(Ptr)) && global<Ptr>(PLAYER)!=nullptr)return false;
    // All IDs are established by the original UI registry.
    constexpr int owners[]={2,3,506,508,510,517,521,522,524};
    for(int id:owners)if(effectively_shown(dialog(id)))return true;
    return false;
}
bool apply_profile_direct(int theme){
    bool applied=false;
    {
        std::lock_guard<std::mutex> atlas_lock(atlas_mu);
        applied=aion2_atlas::select(theme);
        const bool preference=theme>=0 && applied;
        {
            std::lock_guard<std::mutex> lock(mu);
            phase=Phase::world;
            lobby_theme=preference?theme:-1;
            retry_attempts=0;
            next_retry_ms=0;
        }
        if((theme<0 || applied) && saved_preference()!=preference)
            save_file(preference_file,preference?"1\n":"0\n",2);
    }
    return applied;
}
void tick(){
    tick_thread.store(GetCurrentThreadId(),std::memory_order_release);
    tick_count.fetch_add(1,std::memory_order_acq_rel);
    main_thread_seen.store(true,std::memory_order_release);
    bool has_request=false;
    int queued_theme=-1;
    uint64_t queued_id=0;
    int start_lobby_theme=-1;
    {
        std::lock_guard<std::mutex> lock(mu);
        if(pending){
            has_request=true;
            queued_theme=request_theme;
            queued_id=seq;
            pending=false;
        }else if(phase==Phase::read_preference){
            lobby_theme=saved_preference()?read_launcher_theme():-1;
            phase=lobby_theme>=0?Phase::wait_for_lobby:Phase::dormant;
        }else if(phase==Phase::wait_for_lobby && visible_lobby()){
            const ULONGLONG now=GetTickCount64();
            if(now>=next_retry_ms)start_lobby_theme=lobby_theme;
        }
    }
    if(start_lobby_theme>=0){
        aion2_atlas::last_theme.store(start_lobby_theme,std::memory_order_release);
        bool ok=false;
        {
            std::lock_guard<std::mutex> atlas_lock(atlas_mu);
            ok=aion2_atlas::select(start_lobby_theme);
        }
        std::lock_guard<std::mutex> lock(mu);
        if(phase==Phase::wait_for_lobby){
            if(ok){
                phase=Phase::lobby;
                retry_attempts=0;
                next_retry_ms=0;
            }else{
                const int stage=aion2_atlas::fail_stage.load(std::memory_order_acquire);
                if(stage==2 || stage==7 || ++retry_attempts>=MAX_LOBBY_RETRIES){
                    phase=Phase::dormant;
                    next_retry_ms=0;
                }else{
                    next_retry_ms=GetTickCount64()+RETRY_INTERVAL_MS;
                }
            }
        }
    }
    if(has_request){
        const bool ok=apply_profile_direct(queued_theme);
        {
            std::lock_guard<std::mutex> lock(mu);
            request_result=ok;
            done_seq=queued_id;
        }
        cv.notify_all();
    }
    sync_aion2_diagnostics();
}
bool apply_profile(int theme){
    aion2_atlas::last_theme.store(theme,std::memory_order_release);
    if(theme<0 || aion2_atlas::is_render_thread() || aion2_atlas::ready(theme)
       || GetCurrentThreadId()==tick_thread.load(std::memory_order_acquire)){
        const bool ok=apply_profile_direct(theme);
        sync_aion2_diagnostics();
        return ok;
    }
    std::unique_lock<std::mutex> lock(mu);
    pending=true;
    request_theme=theme;
    const uint64_t id=++seq;
    const auto timeout=main_thread_seen.load(std::memory_order_acquire)
        ?std::chrono::milliseconds(3000):std::chrono::milliseconds(500);
    if(!cv.wait_for(lock,timeout,[&]{return done_seq==id;})){
        if(pending && seq==id)pending=false;
        aion2_atlas::fail_stage.store(8,std::memory_order_release);
        sync_aion2_diagnostics();
        return false;
    }
    sync_aion2_diagnostics();
    return request_result;
}
bool leave_world(){
    {
        std::lock_guard<std::mutex> lock(mu);
        if(pending){pending=false;request_result=false;done_seq=seq;}
    }
    cv.notify_all();
    std::lock_guard<std::mutex> atlas_lock(atlas_mu);
    const bool cleared=aion2_atlas::select(-1);
    {
        std::lock_guard<std::mutex> lock(mu);
        phase=lobby_theme>=0?Phase::wait_for_lobby:Phase::dormant;
        retry_attempts=0;
        next_retry_ms=0;
    }
    sync_aion2_diagnostics();
    return cleared;
}
}
