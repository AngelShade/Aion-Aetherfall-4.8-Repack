// The World Event assistant (Guild Wars 2's event tracker): the player's current world event, read from the server's
// /market/companions/events/assistant (EventJournal.assistant) as key=value lines. The UI thread only reads this
// cache; one short-lived worker asks the server once a second while the World Event quest (14979, the fourth
// help_quest slot) is in the journal, or every 5 seconds while the World Map (DlgNewMap) is open for World Boss pins.
namespace event_assistant {
constexpr int QUEST=14979;
constexpr ULONGLONG POLL_MS=1000,LINGER_MS=25000,MAP_POLL_MS=5000;
struct Spot {
    bool active=false; int map=0; float x=0,y=0,z=0; bool boss=false;
    std::string label; int seconds=0;
};
struct Data {
    bool active=false;
    std::string chain,stage,objective,count,medal,icon,outcome;
    int group=0,progress=0,seconds=0,shield=0,map=0;
    float x=0,y=0,z=0;
    std::vector<Spot> bosses;
    std::vector<Spot> events;
    ULONGLONG at=0;
};
std::mutex lock;
Data data;
std::string active_label(const Data& d){
    if(d.chain.empty())return d.stage;
    if(d.stage.empty() || d.stage==d.chain)return d.chain;
    return d.chain+" - "+d.stage;
}
int remaining_seconds(int base,ULONGLONG at){
    if(base<=0)return 0;
    const ULONGLONG age=at?GetTickCount64()-at:0;
    return std::max(0,base-int(age/1000));
}
Spot spot(int shownWorld){
    std::lock_guard<std::mutex> guard(lock);
    if(data.active && data.outcome.empty() && data.map!=0 && (shownWorld==0 || data.map==shownWorld))
        return Spot{true,data.map,data.x,data.y,data.z,data.icon=="boss",active_label(data),remaining_seconds(data.seconds,data.at)};
    if(shownWorld!=0){
        for(const auto& b:data.bosses)
            if(b.map==shownWorld)return Spot{true,b.map,b.x,b.y,b.z,true,b.label,remaining_seconds(b.seconds,data.at)};
        for(const auto& ev:data.events)
            if(ev.map==shownWorld)return Spot{true,ev.map,ev.x,ev.y,ev.z,false,ev.label,remaining_seconds(ev.seconds,data.at)};
    }
    return Spot{};
}
std::vector<Spot> markers(int shownWorld){
    std::vector<Spot> out;
    std::lock_guard<std::mutex> guard(lock);
    auto try_add=[&](const Spot& candidate){
        if(!candidate.active || candidate.map==0)return;
        if(shownWorld!=0 && candidate.map!=shownWorld)return;
        for(auto& existing:out){
            if(existing.map!=candidate.map)continue;
            float dx=existing.x-candidate.x,dy=existing.y-candidate.y;
            if(dx*dx+dy*dy<64.0f){
                if(candidate.boss)existing.boss=true;
                if(existing.label.empty() && !candidate.label.empty())existing.label=candidate.label;
                if(existing.seconds<=0 && candidate.seconds>0)existing.seconds=candidate.seconds;
                return;
            }
        }
        if(out.size()>=4)return;
        Spot copy=candidate;
        copy.seconds=remaining_seconds(candidate.seconds,data.at);
        out.push_back(std::move(copy));
    };
    if(data.active && data.outcome.empty() && data.map!=0)
        try_add(Spot{true,data.map,data.x,data.y,data.z,data.icon=="boss",active_label(data),data.seconds});
    for(const auto& b:data.bosses)try_add(b);
    for(const auto& ev:data.events)try_add(ev);
    return out;
}
Spot spot(){return spot(0);}
std::atomic<bool> running{false};
ULONGLONG lastAsk=0,questSeen=0;
// [0] answers applied, [1] refused answers, [2] requests started
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallEventAssistantDiagnostics[3]={0,0,0};
struct Internet { HINTERNET handle=nullptr;~Internet(){if(handle)WinHttpCloseHandle(handle);} };
bool fetch(const std::string& id,std::string& body){
    const auto endpoint=aetherfall_web::selected(id.c_str());if(!endpoint.valid)return false;
    Internet transport{WinHttpOpen(L"Aetherfall Events/1",WINHTTP_ACCESS_TYPE_NO_PROXY,nullptr,nullptr,0)};if(!transport.handle)return false;
    WinHttpSetTimeouts(transport.handle,500,500,800,1500);
    Internet connection{aetherfall_web::connect(transport.handle,endpoint)};if(!connection.handle)return false;
    std::wstring path=L"/market/companions/events/assistant?session_id="+std::wstring(id.begin(),id.end());
    Internet query{aetherfall_web::request(connection.handle,endpoint,L"GET",path.c_str())};if(!query.handle)return false;
    if(!WinHttpSendRequest(query.handle,nullptr,0,nullptr,0,0,0) || !WinHttpReceiveResponse(query.handle,nullptr))return false;
    DWORD status=0,size=sizeof status;
    if(!WinHttpQueryHeaders(query.handle,WINHTTP_QUERY_STATUS_CODE|WINHTTP_QUERY_FLAG_NUMBER,WINHTTP_HEADER_NAME_BY_INDEX,&status,&size,WINHTTP_NO_HEADER_INDEX) || status!=200)return false;
    char buffer[1024];DWORD got=0;
    do{if(!WinHttpReadData(query.handle,buffer,sizeof buffer,&got) || body.size()+got>8192)return false;body.append(buffer,got);}while(got);
    return true;
}
int number(const std::string& v){try{return std::stoi(v);}catch(...){return 0;}}
float decimal(const std::string& v){try{float f=std::stof(v);return std::isfinite(f)?f:0.f;}catch(...){return 0.f;}}
// Accepts both stock "map:x:y:z;..." and extended "map:x:y:z|Label|seconds;..." entries.
void parse_bosses(const std::string& v,std::vector<Spot>& out,bool boss=true){
    out.clear();
    std::istringstream items(v);std::string item;
    while(std::getline(items,item,';') && out.size()<24){
        int m=0,used=0;float bx=0,by=0,bz=0;
        if(sscanf_s(item.c_str(),"%d:%f:%f:%f%n",&m,&bx,&by,&bz,&used)!=4 || m==0)continue;
        std::string lbl;int sec=0;
        if(used>0 && size_t(used)<item.size() && item[size_t(used)]=='|'){
            std::string rest=item.substr(size_t(used)+1);
            const size_t bar=rest.find('|');
            if(bar==std::string::npos){lbl=rest;}
            else{lbl=rest.substr(0,bar);sec=std::max(0,number(rest.substr(bar+1)));}
            if(lbl.size()>120)lbl.resize(120);
        }
        out.push_back(Spot{true,m,bx,by,bz,boss,std::move(lbl),sec});
    }
}
// key=value lines; unknown keys are ignored so a newer server can add fields.
bool parse(const std::string& body,Data& out){
    std::istringstream lines(body);std::string line;bool any=false;
    while(std::getline(lines,line)){
        if(!line.empty() && line.back()=='\r')line.pop_back();
        size_t eq=line.find('=');if(eq==std::string::npos || eq==0)continue;
        std::string k=line.substr(0,eq),v=line.substr(eq+1);size_t cap=(k=="bosses" || k=="events")?1024:240;if(v.size()>cap)v.resize(cap);any=true;
        if(k=="active")out.active=v=="1";
        else if(k=="chain")out.chain=v;
        else if(k=="stage")out.stage=v;
        else if(k=="objective")out.objective=v;
        else if(k=="count")out.count=v;
        else if(k=="medal")out.medal=v;
        else if(k=="icon")out.icon=v;
        else if(k=="outcome")out.outcome=v;
        else if(k=="group")out.group=number(v);
        else if(k=="progress")out.progress=std::clamp(number(v),0,1000);
        else if(k=="seconds")out.seconds=std::max(0,number(v));
        else if(k=="shield")out.shield=number(v);
        else if(k=="map")out.map=number(v);
        else if(k=="x")out.x=decimal(v);
        else if(k=="y")out.y=decimal(v);
        else if(k=="z")out.z=decimal(v);
        else if(k=="bosses")parse_bosses(v,out.bosses,true);
        else if(k=="events")parse_bosses(v,out.events,false);
    }
    return any;
}
void work(std::string id){
    std::string body;Data next;
    bool ok=fetch(id,body) && parse(body,next);
    {
        std::lock_guard<std::mutex> guard(lock);
        if(ok){next.at=GetTickCount64();data=next;++AetherfallEventAssistantDiagnostics[0];}
        else ++AetherfallEventAssistantDiagnostics[1];
    }
    running=false;
}
// Native UI thread (AetherfallCodexTick). Asks every second while the event quest is in the journal
// (or lingering briefly after completion), and every 5 seconds while the World Map is open so active
// World Boss markers stay current with zero background traffic otherwise.
void tick(bool mapOpen=false){
    ULONGLONG now=GetTickCount64();
    if(active_quest(QUEST))questSeen=now;
    bool wanted=questSeen && now-questSeen<=LINGER_MS;
    if(!wanted && !mapOpen){
        std::lock_guard<std::mutex> guard(lock);
        if(data.active || ((!data.bosses.empty() || !data.events.empty()) && (!data.at || now-data.at>MAP_POLL_MS)))data=Data{};
        return;
    }
    ULONGLONG interval=wanted?POLL_MS:MAP_POLL_MS;
    if(running || (lastAsk && now-lastAsk<interval))return;
    std::string id=help_quest::session();if(id.empty())return;
    lastAsk=now;running=true;++AetherfallEventAssistantDiagnostics[2];
    try{std::thread(work,id).detach();}catch(const std::system_error&){running=false;}
}
// Lua: active, chain, stage, objective, count, progress (0-1), seconds left, medal, icon, group, shield, outcome, map, x, y, z.
// The timer counts down between answers, so it moves every second without a request.
int query(Ptr L){
    Data d;{std::lock_guard<std::mutex> guard(lock);d=data;}
    if(!d.active)return boolean(L,false);
    ULONGLONG age=d.at?GetTickCount64()-d.at:0;
    int seconds=std::max(0,d.seconds-int(age/1000));
    boolean(L,true);push(L,d.chain.c_str());push(L,d.stage.c_str());push(L,d.objective.c_str());push(L,d.count.c_str());
    push(L,d.progress/1000.0);push(L,double(seconds));push(L,d.medal.c_str());push(L,d.icon.c_str());
    boolean(L,d.group!=0);boolean(L,d.shield!=0);push(L,d.outcome.c_str());
    push(L,double(d.map));push(L,double(d.x));push(L,double(d.y));push(L,double(d.z));
    return 16;
}
}
