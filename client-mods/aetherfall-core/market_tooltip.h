// Live BDO-style Central Market Buy/Sell price block inside native 4.8 item tooltips
// (DlgTooltipEquipItem, DlgTooltipAccessoryItem, DlgTooltipItem). Included by aetherfall_core.cpp.
// Never blocks the UI thread: fetches /market/tooltip asynchronously on one persistent worker thread,
// caches quotes with a 15 s TTL, and refreshes open tooltip widgets in place on AetherfallCodexTick().
// Additively appends a compact Enhancement Aura block strictly on weapons (DlgTooltipEquipItem,
// itemId 100000000..102999999), even when tradable=0, with instant Frame-1 local fallback.
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallMarketTooltipDiagnostics[5]={0,0,0,0,0};
// [0] 1 hooks installed, 2 site mismatch, 3 relay/protect fail; [1] appends; [2] live widget refreshes; [3] HTTP ok; [4] HTTP errors.

namespace market_tooltip {
constexpr size_t EQUIP_SITE=0x980196, EQUIP_RESUME=0x98019f;
constexpr size_t ACCESSORY_SITE=0x981dfb, ACCESSORY_RESUME=0x981e01;
constexpr size_t ITEM_SITE=0x982a7d, ITEM_RESUME=0x982a84;
constexpr size_t ADD_CONTENT_BLOCK=0x5a3360, HTML_LAYOUT=0x4c48a0;
constexpr ULONGLONG CACHE_TTL_MS=15000, RETRY_MS=5000;
constexpr size_t CACHE_CAP=256, QUEUE_CAP=16, ACTIVE_SLOTS=4;

struct Key {
    int item=0, enchant=0, temper=0;
    bool operator==(const Key& o) const { return item==o.item && enchant==o.enchant && temper==o.temper; }
};
struct Quote {
    Key key{};
    bool loaded=false, tradable=true;
    long long price=0, sell=0, sellQty=0, stock=0, buy=0, buyQty=0, buyTotal=0, trades=0;
    bool sawPlusTier=false;
    int plusTier=0;
    std::wstring plusName, plusColor, plusDesc;
    ULONGLONG at=0, retryAfter=0;
    uint64_t seq=0;
};
struct ActiveSlot {
    Ptr dlg=nullptr;
    int dlgId=0;
    Ptr widget=nullptr;
    Key key{};
    long long count=1;
    bool isWeapon=false;
    uint64_t seq=0;
};

std::mutex lock;
std::condition_variable cv;
Quote cache[CACHE_CAP]{};
size_t cacheCount=0;
unsigned cacheNext=0;
std::deque<Key> queue;
std::string workerSession;
std::atomic<bool> workerStarted{false};
std::atomic<uint64_t> updateSeq{0};
uint64_t lastTickSeq=0;
ActiveSlot active[ACTIVE_SLOTS]{};
unsigned activeNext=0;
ULONGLONG lastKeyRequest=0;

struct Internet { HINTERNET handle=nullptr; ~Internet(){if(handle)WinHttpCloseHandle(handle);} };

std::wstring format_kinah(long long v){
    if(v<0)v=0;
    wchar_t raw[32]{};
    std::swprintf(raw,32,L"%lld",v);
    size_t len=std::wcslen(raw);
    std::wstring out;
    out.reserve(len+len/3);
    for(size_t i=0;i<len;++i){
        if(i>0 && (len-i)%3==0)out.push_back(L',');
        out.push_back(raw[i]);
    }
    return out;
}

long long parse_i64(const std::string& v){
    if(v.empty())return 0;
    char* end=nullptr;
    long long n=std::strtoll(v.c_str(),&end,10);
    return end && *end==0 && n>=0?n:0;
}

constexpr int WEAPON_ID_MIN=100000000, WEAPON_ID_MAX=102999999; // excludes 103xxxxxx tools
constexpr int SHIELD_ID_MIN=115000000, SHIELD_ID_MAX=115999999; // shields (115xxxxxx)

struct AuraTierInfo {
    const wchar_t* name;
    const wchar_t* color;
    const wchar_t* desc;
};

inline bool is_weapon_item(int itemId){
    return (itemId>=WEAPON_ID_MIN && itemId<=WEAPON_ID_MAX) ||
           (itemId>=SHIELD_ID_MIN && itemId<=SHIELD_ID_MAX);
}

inline int local_plus_tier(int enchant){
    if(enchant>=20)return 7;
    if(enchant>=15)return 6;
    if(enchant>=12)return 5;
    if(enchant>=9)return 4;
    if(enchant>=7)return 3;
    if(enchant>=5)return 2;
    if(enchant>=3)return 1;
    return 0;
}

inline const AuraTierInfo* local_aura_info(int tier){
    static constexpr AuraTierInfo TABLE[8]={
        {L"",L"",L""},
        {L"Mist Glint",        L"a9e6ff", L"Cold shimmer and faint mist motes"},
        {L"Aether Gale",       L"6ef0c8", L"Emerald blade stream and wisps"},
        {L"Emberforge",        L"ff9e4a", L"Blazing flame stream and embers"},
        {L"Glacial Sovereign", L"5cd8ff", L"Frost waves and crystal shards"},
        {L"Abyssal Eclipse",   L"c47aff", L"Dark void motes and rift cracks"},
        {L"Stormcaller",       L"9eb8ff", L"Void lightning cuts and warp trail"},
        {L"Celestial Rupture", L"ffe07a", L"Rift vortex, lightning and star core"}
    };
    return (tier>=1 && tier<=7)?&TABLE[tier]:nullptr;
}

inline bool is_hex_color6(const std::string& v){
    if(v.size()!=6)return false;
    for(char c:v){
        if(!((c>='0' && c<='9') || (c>='a' && c<='f') || (c>='A' && c<='F')))return false;
    }
    return true;
}

inline std::wstring sanitize_ascii_w(const std::string& v,size_t maxLen){
    std::wstring out;
    out.reserve(v.size()<maxLen?v.size():maxLen);
    for(size_t i=0;i<v.size() && out.size()<maxLen;++i){
        unsigned char c=static_cast<unsigned char>(v[i]);
        if(c<0x20 || c>=0x7f)continue;
        if(c=='<' || c=='>' || c=='"')continue;
        if(c=='&'){
            if(out.size()+3<=maxLen)out+=L"and";
            continue;
        }
        out.push_back(static_cast<wchar_t>(c));
    }
    return out;
}

bool parse_quote(const std::string& body,Quote& out){
    std::istringstream lines(body);
    std::string line;
    bool sawTradable=false;
    while(std::getline(lines,line)){
        if(!line.empty() && line.back()=='\r')line.pop_back();
        size_t eq=line.find('=');
        if(eq==std::string::npos || eq==0)continue;
        std::string k=line.substr(0,eq), v=line.substr(eq+1);
        if(k=="tradable"){if(v.size()>32)v.resize(32);out.tradable=(v=="1");sawTradable=true;}
        else if(k=="price"){if(v.size()>32)v.resize(32);out.price=parse_i64(v);}
        else if(k=="sell"){if(v.size()>32)v.resize(32);out.sell=parse_i64(v);}
        else if(k=="sell_qty"){if(v.size()>32)v.resize(32);out.sellQty=parse_i64(v);}
        else if(k=="stock"){if(v.size()>32)v.resize(32);out.stock=parse_i64(v);}
        else if(k=="buy"){if(v.size()>32)v.resize(32);out.buy=parse_i64(v);}
        else if(k=="buy_qty"){if(v.size()>32)v.resize(32);out.buyQty=parse_i64(v);}
        else if(k=="buy_total"){if(v.size()>32)v.resize(32);out.buyTotal=parse_i64(v);}
        else if(k=="trades"){if(v.size()>32)v.resize(32);out.trades=parse_i64(v);}
        else if(k=="plus_tier"){
            if(v.size()>16)v.resize(16);
            long long t=parse_i64(v);
            if(t>=0 && t<=7){out.sawPlusTier=true;out.plusTier=int(t);}
        }
        else if(k=="plus_name"){out.plusName=sanitize_ascii_w(v,40);}
        else if(k=="plus_color"){if(is_hex_color6(v))out.plusColor=sanitize_ascii_w(v,6);}
        else if(k=="plus_desc"){out.plusDesc=sanitize_ascii_w(v,96);}
    }
    return sawTradable;
}

std::wstring build_aura_inner(const Quote* q,bool isWeapon,int enchant){
    if(!isWeapon)return {};
    int tier=0;
    const wchar_t* name=nullptr;
    const wchar_t* color=nullptr;
    const wchar_t* desc=nullptr;
    if(q && q->loaded && q->sawPlusTier){
        if(q->plusTier<=0)return {};
        tier=q->plusTier;
        const AuraTierInfo* fb=local_aura_info(tier);
        name=!q->plusName.empty()?q->plusName.c_str():(fb?fb->name:L"");
        color=!q->plusColor.empty()?q->plusColor.c_str():(fb?fb->color:L"ffffff");
        desc=!q->plusDesc.empty()?q->plusDesc.c_str():(fb?fb->desc:L"");
    }else{
        tier=local_plus_tier(enchant);
        const AuraTierInfo* fb=local_aura_info(tier);
        if(!fb)return {};
        name=fb->name;
        color=fb->color;
        desc=fb->desc;
    }
    if(!name || !*name)return {};
    std::wstring out;
    out.reserve(256);
    out+=L"<font color=\"";
    out+=color;
    out+=L"\">Enhancement Aura (+";
    out+=std::to_wstring(enchant);
    out+=L"): ";
    out+=name;
    out+=L"</font>";
    if(desc && *desc){
        out+=L"<br><font color=\"c8d4e0\">";
        out+=desc;
        out+=L"</font>";
    }
    return out;
}

// Always 3 compact lines for Central Market so live in-place updates never shift height or wrap
// past 273 px; weapons with an active Enhancement Aura append a compact 2-line aura block below.
std::wstring build_html(const Quote* q,long long count,bool isWeapon=false,int enchant=0){
    const std::wstring aura=build_aura_inner(q,isWeapon,enchant);
    if(q && q->loaded && !q->tradable){
        if(aura.empty()){
            return L"<p><font color=\"8fa3b5\">Central Market: Not tradable</font></p>";
        }
        return L"<p>"+aura+L"</p>";
    }
    if(!q || !q->loaded){
        std::wstring out=L"<p><font color=\"f3c969\">Central Market</font> <font color=\"8fa3b5\">Checking...</font><br>"
                         L"<font color=\"6ee09a\">Sell:</font> <font color=\"8fa3b5\">--</font><br>"
                         L"<font color=\"6ec6ff\">Buy:</font> <font color=\"8fa3b5\">--</font>";
        if(!aura.empty()){out+=L"<br>";out+=aura;}
        out+=L"</p>";
        return out;
    }
    std::wstring out;
    out.reserve(640);
    out+=L"<p>";
    if(count>1 && q->price>0 && q->price<=900000000000000LL/count){
        out+=L"<font color=\"f3c969\">Market:</font> <font color=\"ffffff\">";
        out+=format_kinah(q->price);
        out+=L"</font> <font color=\"9cb4c9\">ea (";
        out+=format_kinah(q->price*count);
        out+=L")</font><br>";
    }else{
        out+=L"<font color=\"f3c969\">Central Market:</font> <font color=\"ffffff\">";
        out+=format_kinah(q->price);
        out+=L"</font> <font color=\"c8d4e0\">Kinah</font><br>";
    }
    if(q->sell>0){
        long long listed=q->stock>0?q->stock:q->sellQty;
        out+=L"<font color=\"6ee09a\">Sell:</font> <font color=\"ffffff\">";
        out+=format_kinah(q->sell);
        out+=L"</font> <font color=\"9cb4c9\">(";
        out+=format_kinah(listed);
        out+=L" listed)</font><br>";
    }else{
        out+=L"<font color=\"6ee09a\">Sell:</font> <font color=\"8fa3b5\">No listings</font><br>";
    }
    if(q->buy>0){
        long long orders=q->buyTotal>0?q->buyTotal:q->buyQty;
        out+=L"<font color=\"6ec6ff\">Buy:</font> <font color=\"ffffff\">";
        out+=format_kinah(q->buy);
        out+=L"</font> <font color=\"9cb4c9\">(";
        out+=format_kinah(orders);
        out+=orders==1?L" order)</font>":L" orders)</font>";
    }else{
        out+=L"<font color=\"6ec6ff\">Buy:</font> <font color=\"8fa3b5\">No buy orders</font>";
    }
    if(!aura.empty()){out+=L"<br>";out+=aura;}
    out+=L"</p>";
    return out;
}

bool fetch_http(const std::string& id,const Key& key,std::string& body){
    if(id.empty())return false;
    const auto endpoint=aetherfall_web::selected(id.c_str());
    if(!endpoint.valid)return false;
    Internet transport{WinHttpOpen(L"Aetherfall MarketTooltip/1",WINHTTP_ACCESS_TYPE_NO_PROXY,nullptr,nullptr,0)};
    if(!transport.handle)return false;
    WinHttpSetTimeouts(transport.handle,300,300,500,800);
    Internet connection{aetherfall_web::connect(transport.handle,endpoint)};
    if(!connection.handle)return false;
    std::wstring path=L"/market/tooltip?session_id="+std::wstring(id.begin(),id.end())
        +L"&item="+std::to_wstring(key.item)
        +L"&enchant="+std::to_wstring(key.enchant)
        +L"&temper="+std::to_wstring(key.temper);
    Internet query{aetherfall_web::request(connection.handle,endpoint,L"GET",path.c_str())};
    if(!query.handle)return false;
    if(!WinHttpSendRequest(query.handle,nullptr,0,nullptr,0,0,0) || !WinHttpReceiveResponse(query.handle,nullptr))return false;
    DWORD status=0,size=sizeof status;
    if(!WinHttpQueryHeaders(query.handle,WINHTTP_QUERY_STATUS_CODE|WINHTTP_QUERY_FLAG_NUMBER,WINHTTP_HEADER_NAME_BY_INDEX,&status,&size,WINHTTP_NO_HEADER_INDEX) || status!=200)return false;
    char buf[512];DWORD got=0;
    do{
        if(!WinHttpReadData(query.handle,buf,sizeof buf,&got) || body.size()+got>4096)return false;
        body.append(buf,got);
    }while(got);
    return !body.empty();
}

Quote* find_locked(const Key& key){
    for(size_t i=0;i<cacheCount;++i)if(cache[i].key==key)return &cache[i];
    return nullptr;
}

Quote& upsert_locked(const Key& key){
    if(Quote* existing=find_locked(key))return *existing;
    Quote& slot=cacheCount<CACHE_CAP?cache[cacheCount++]:cache[cacheNext++%CACHE_CAP];
    slot=Quote{};
    slot.key=key;
    return slot;
}

void worker_loop(){
    for(;;){
        Key next{};
        std::string id;
        {
            std::unique_lock<std::mutex> guard(lock);
            cv.wait(guard,[]{return !queue.empty();});
            next=queue.back();
            queue.pop_back();
            id=workerSession;
        }
        std::string body;
        Quote parsed{};
        parsed.key=next;
        bool ok=fetch_http(id,next,body) && parse_quote(body,parsed);
        ULONGLONG now=GetTickCount64();
        {
            std::lock_guard<std::mutex> guard(lock);
            Quote& slot=upsert_locked(next);
            if(ok){
                uint64_t seq=updateSeq.fetch_add(1,std::memory_order_acq_rel)+1;
                parsed.loaded=true;parsed.at=now;parsed.retryAfter=0;parsed.seq=seq;
                slot=parsed;
                ++AetherfallMarketTooltipDiagnostics[3];
            }else{
                slot.retryAfter=now+RETRY_MS;
                ++AetherfallMarketTooltipDiagnostics[4];
            }
        }
    }
}

void ensure_worker(){
    bool expected=false;
    if(workerStarted.compare_exchange_strong(expected,true)){
        try{std::thread(worker_loop).detach();}
        catch(const std::system_error&){workerStarted=false;}
    }
}

void enqueue_locked(const Key& key,const std::string& id){
    workerSession=id;
    for(auto it=queue.begin();it!=queue.end();++it){
        if(*it==key){queue.erase(it);break;}
    }
    if(queue.size()>=QUEUE_CAP)queue.pop_front();
    queue.push_back(key);
}

void record_slot(Ptr dlg,int dlgId,Ptr widget,const Key& key,long long count,bool isWeapon,uint64_t seq){
    for(auto& s:active){
        if(s.dlg==dlg){s={dlg,dlgId,widget,key,count,isWeapon,seq};return;}
    }
    active[activeNext++%ACTIVE_SLOTS]={dlg,dlgId,widget,key,count,isWeapon,seq};
}

// Called on the native UI thread from DlgTooltipEquipItem / Accessory / Item page-1 builders.
void append(Ptr dlg,double* y_cursor,bool divider_above){
    if(!dlg || !y_cursor || !readable(dlg,0x680))return;
    Ptr item=field<Ptr>(dlg,0x670);
    if(!readable(item,0x100))return;
    int itemId=field<int>(item,0x0c);
    if(itemId<=0 || itemId==KINAH)return;
    int enchant=int(field<unsigned char>(item,0xb9));
    int temper=int(field<unsigned char>(item,0xee));
    long long count=field<long long>(item,0x10);
    if(count<1)count=1;
    // EQUIP_SITE (DlgTooltipEquipItem) passes divider_above==false; Accessory/Item pass true.
    const bool isWeapon=(!divider_above) && is_weapon_item(itemId);
    std::string id=help_quest::session();
    ULONGLONG now=GetTickCount64();
    if(id.empty()){
        if(!lastKeyRequest || now-lastKeyRequest>10000){
            lastKeyRequest=now;
            native<void(*)()>(0x3321c0)();
        }
        const std::wstring auraOnly=build_aura_inner(nullptr,isWeapon,enchant);
        if(!auraOnly.empty()){
            const std::wstring html=L"<p>"+auraOnly+L"</p>";
            field<int>(dlg,0x528)=0;
            native<Ptr(*)(Ptr,const wchar_t*,double*)>(ADD_CONTENT_BLOCK)(dlg,html.c_str(),y_cursor);
            field<int>(dlg,0x528)=1;
            ++AetherfallMarketTooltipDiagnostics[1];
        }
        return;
    }
    Key key{itemId,enchant,temper};
    Quote snapshot{};
    bool hasSnapshot=false, needFetch=false;
    {
        std::lock_guard<std::mutex> guard(lock);
        Quote* found=find_locked(key);
        if(found && found->loaded){
            snapshot=*found;
            hasSnapshot=true;
            if(now-found->at>=CACHE_TTL_MS && now>=found->retryAfter){
                found->retryAfter=now+RETRY_MS;
                enqueue_locked(key,id);
                needFetch=true;
            }
        }else if(!found || now>=found->retryAfter){
            Quote& slot=upsert_locked(key);
            slot.retryAfter=now+RETRY_MS;
            enqueue_locked(key,id);
            needFetch=true;
        }
    }
    if(needFetch){ensure_worker();cv.notify_one();}
    if(hasSnapshot && !snapshot.tradable && build_aura_inner(&snapshot,isWeapon,enchant).empty())return;

    std::wstring html=build_html(hasSnapshot?&snapshot:nullptr,count,isWeapon,enchant);
    if(html.empty())return;
    field<int>(dlg,0x528)=divider_above?1:0;
    Ptr widget=native<Ptr(*)(Ptr,const wchar_t*,double*)>(ADD_CONTENT_BLOCK)(dlg,html.c_str(),y_cursor);
    field<int>(dlg,0x528)=1;
    ++AetherfallMarketTooltipDiagnostics[1];
    if(widget){
        int dlgId=method<int(*)(Ptr)>(dlg,0x18)(dlg);
        record_slot(dlg,dlgId,widget,key,count,isWeapon,hasSnapshot?snapshot.seq:0);
    }
}

// Called on the native UI thread from AetherfallCodexTick(). Zero work unless a fetch completed.
void tick(){
    uint64_t current=updateSeq.load(std::memory_order_acquire);
    if(current==lastTickSeq)return;
    lastTickSeq=current;
    for(auto& slot:active){
        if(!slot.dlg || !slot.widget || slot.dlgId<=0 || slot.dlgId>int(DIALOG_LIMIT))continue;
        if(dialog(slot.dlgId)!=slot.dlg || !effectively_shown(slot.dlg) || !readable(slot.widget,0x2a0)
           || field<Ptr>(slot.widget,0x290)!=slot.dlg || !shown(slot.widget)){
            slot.dlg=nullptr;slot.widget=nullptr;continue;
        }
        Ptr item=field<Ptr>(slot.dlg,0x670);
        if(!readable(item,0x100))continue;
        Key live{field<int>(item,0x0c),int(field<unsigned char>(item,0xb9)),int(field<unsigned char>(item,0xee))};
        if(!(live==slot.key)){slot.dlg=nullptr;slot.widget=nullptr;continue;}
        Quote q{};
        bool updated=false;
        {
            std::lock_guard<std::mutex> guard(lock);
            Quote* found=find_locked(slot.key);
            if(found && found->loaded && found->seq!=slot.seq){q=*found;updated=true;}
        }
        if(!updated)continue;
        std::wstring html=build_html(&q,slot.count,slot.isWeapon,slot.key.enchant);
        method<void(*)(Ptr,const wchar_t*)>(slot.widget,0x290)(slot.widget,html.c_str());
        native<void(*)(Ptr)>(HTML_LAYOUT)(slot.widget);
        slot.seq=q.seq;
        ++AetherfallMarketTooltipDiagnostics[2];
    }
}

void emit_bytes(unsigned char*& out,std::initializer_list<unsigned char> v){for(unsigned char b:v)*out++=b;}
void emit_u64(unsigned char*& out,uintptr_t v){std::memcpy(out,&v,sizeof v);out+=sizeof v;}
void emit_abs_jmp(unsigned char*& out,uintptr_t target){emit_bytes(out,{0xff,0x25,0x00,0x00,0x00,0x00});emit_u64(out,target);}

// Emits a Win64 ABI-safe trampoline that saves all 7 volatile GPRs, aligns rsp (caller rsp is
// 16-byte aligned; 7 pushes = 56 bytes + 0x28 shadow/align = 96 bytes), calls append(dlg, &y, div),
// restores volatile GPRs, executes the displaced original instructions, and jumps back.
void emit_stub(unsigned char* start,std::initializer_list<unsigned char> load_args,
               std::initializer_list<unsigned char> displaced,uintptr_t resume){
    unsigned char* out=start;
    emit_bytes(out,{0x50,0x51,0x52,0x41,0x50,0x41,0x51,0x41,0x52,0x41,0x53}); // push rax,rcx,rdx,r8,r9,r10,r11
    emit_bytes(out,{0x48,0x83,0xec,0x28});                                     // sub rsp, 0x28
    emit_bytes(out,load_args);                                                 // mov rcx,dlg; mov rdx,&y; mov r8d,divider
    emit_bytes(out,{0x48,0xb8});                                               // mov rax, &append
    emit_u64(out,reinterpret_cast<uintptr_t>(&append));
    emit_bytes(out,{0xff,0xd0});                                               // call rax
    emit_bytes(out,{0x48,0x83,0xc4,0x28});                                     // add rsp, 0x28
    emit_bytes(out,{0x41,0x5b,0x41,0x5a,0x41,0x59,0x41,0x58,0x5a,0x59,0x58}); // pop r11,r10,r9,r8,rdx,rcx,rax
    emit_bytes(out,displaced);
    emit_abs_jmp(out,resume);
}

bool install(){
    static const unsigned char equip_expected[]={0x48,0x8b,0x06,0x48,0x8b,0xce,0xff,0x50,0x18};
    static const unsigned char acc_expected[]={0x48,0x8b,0x03,0x48,0x8b,0xcb};
    static const unsigned char item_expected[]={0x4c,0x8b,0x87,0x70,0x06,0x00,0x00};
    static const unsigned char add_expected[]={0x48,0x83,0xec,0x58,0x83,0xb9,0x28,0x05,0x00,0x00,0x00};
    static const unsigned char layout_expected[]={0x40,0x53,0x48,0x83,0xec,0x60,0x48,0x83,0xb9,0xf0,0x02,0x00};
    auto* g=game();
    if(!readable(g+EQUIP_SITE,sizeof equip_expected) || std::memcmp(g+EQUIP_SITE,equip_expected,sizeof equip_expected)
       || !readable(g+ACCESSORY_SITE,sizeof acc_expected) || std::memcmp(g+ACCESSORY_SITE,acc_expected,sizeof acc_expected)
       || !readable(g+ITEM_SITE,sizeof item_expected) || std::memcmp(g+ITEM_SITE,item_expected,sizeof item_expected)
       || !readable(g+ADD_CONTENT_BLOCK,sizeof add_expected) || std::memcmp(g+ADD_CONTENT_BLOCK,add_expected,sizeof add_expected)
       || !readable(g+HTML_LAYOUT,sizeof layout_expected) || std::memcmp(g+HTML_LAYOUT,layout_expected,sizeof layout_expected)){
        AetherfallMarketTooltipDiagnostics[0]=2;
        return false;
    }
    unsigned char* relay=membership_icon::alloc_near();
    if(!relay){AetherfallMarketTooltipDiagnostics[0]=3;return false;}
    unsigned char* equip_stub=relay;
    unsigned char* acc_stub=relay+0x80;
    unsigned char* item_stub=relay+0x100;
    // Equip: rcx=rsi, rdx=r14, r8d=0 (directly under 4 restriction icons, above divider)
    emit_stub(equip_stub,{0x48,0x89,0xf1,0x4c,0x89,0xf2,0x45,0x31,0xc0},
              {0x48,0x8b,0x06,0x48,0x8b,0xce,0xff,0x50,0x18},reinterpret_cast<uintptr_t>(g+EQUIP_RESUME));
    // Accessory: rcx=rbx, rdx=rbp, r8d=1 (divider above & below)
    emit_stub(acc_stub,{0x48,0x89,0xd9,0x48,0x89,0xea,0x41,0xb8,0x01,0x00,0x00,0x00},
              {0x48,0x8b,0x03,0x48,0x8b,0xcb},reinterpret_cast<uintptr_t>(g+ACCESSORY_RESUME));
    // Item: rcx=rdi, rdx=rbp, r8d=1 (divider above & below)
    emit_stub(item_stub,{0x48,0x89,0xf9,0x48,0x89,0xea,0x41,0xb8,0x01,0x00,0x00,0x00},
              {0x4c,0x8b,0x87,0x70,0x06,0x00,0x00},reinterpret_cast<uintptr_t>(g+ITEM_RESUME));
    DWORD prior=0,unused=0;
    if(!VirtualProtect(relay,0x10000,PAGE_EXECUTE_READ,&prior)){
        VirtualFree(relay,0,MEM_RELEASE);AetherfallMarketTooltipDiagnostics[0]=3;return false;
    }
    FlushInstructionCache(GetCurrentProcess(),relay,0x180);
    struct Site { size_t rva; size_t len; unsigned char* stub; const unsigned char* orig; };
    const Site sites[3]={
        {EQUIP_SITE,sizeof equip_expected,equip_stub,equip_expected},
        {ACCESSORY_SITE,sizeof acc_expected,acc_stub,acc_expected},
        {ITEM_SITE,sizeof item_expected,item_stub,item_expected}
    };
    DWORD oldProt[3]{};
    for(int i=0;i<3;++i){
        if(!VirtualProtect(g+sites[i].rva,sites[i].len,PAGE_EXECUTE_READWRITE,&oldProt[i])){
            for(int k=0;k<i;++k)VirtualProtect(g+sites[k].rva,sites[k].len,oldProt[k],&unused);
            VirtualFree(relay,0,MEM_RELEASE);AetherfallMarketTooltipDiagnostics[0]=3;return false;
        }
    }
    for(int i=0;i<3;++i){
        auto* p=g+sites[i].rva;
        int32_t disp=int32_t(reinterpret_cast<intptr_t>(sites[i].stub)-reinterpret_cast<intptr_t>(p)-5);
        p[0]=0xe9;std::memcpy(p+1,&disp,4);
        if(sites[i].len>5)std::memset(p+5,0x90,sites[i].len-5);
        VirtualProtect(p,sites[i].len,oldProt[i],&unused);
        FlushInstructionCache(GetCurrentProcess(),p,sites[i].len);
    }
    AetherfallMarketTooltipDiagnostics[0]=1;
    return true;
}
}
bool install_market_tooltip(){return market_tooltip::install();}
