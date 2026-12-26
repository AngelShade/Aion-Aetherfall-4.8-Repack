// 4.8 NA paper-doll integration. Browser requests are queued for the native
// browser event pump; only that thread accesses the native character widgets.
// The existing native 3dviews are moved, never copied or replaced by a web model.
#include "../shared/web_endpoint.h"
namespace wardrobe {
using Ptr = void*;
using JSCallback = void(__cdecl*)(Ptr,Ptr,Ptr,Ptr);
using JSSet = void(__cdecl*)(Ptr,JSCallback);
JSSet original_js_set=nullptr;
void(__cdecl* object_callback)(Ptr,Ptr,Ptr)=nullptr;
Ptr(__cdecl* view_url)(Ptr)=nullptr;
size_t(__cdecl* array_size)(Ptr)=nullptr;
Ptr(__cdecl* array_element)(Ptr,size_t)=nullptr;
Ptr(__cdecl* value_string)(Ptr)=nullptr;
int(__cdecl* value_integer)(Ptr)=nullptr;
void(__cdecl* execute_js)(Ptr,Ptr,Ptr)=nullptr;
std::mutex prior_js_mutex;
std::unordered_map<Ptr,JSCallback> prior_js;
DWORD ui_thread=0;
Ptr host=nullptr, paper=nullptr;
bool changing=false;
struct Rect { double x,y,w,h; };
struct Moved {
    Ptr widget; Rect rect; std::array<float,3> camera,angle;
    std::array<float,3> base_camera{},preview_angle{};
    Ptr entity=nullptr; bool camera_ready=false;
};
std::vector<Moved> moved;
Rect paper_rect{};
uint64_t paper_flags=0;
std::array<uint64_t,3> modal_flags{};
bool modal_hidden=false;
const char* last_failure=nullptr;
bool fail(const char* reason){if(last_failure!=reason){log(reason);last_failure=reason;}return false;}
struct State { bool active=true; int completed=0; bool ready=false; bool model_visible=true; bool journey_key_requested=false; int codex_completed=0; bool codex_ready=false; };
struct Command {
    std::shared_ptr<State> state;
    std::string text;
    int request=0,pressed=0;
    Rect bounds{};
    std::vector<uint32_t> items;
    // Per item: the 4-byte dye field of Aion's equipment appearance record
    // (status 1, then R, G, B), or 0 for an undyed item.
    std::vector<uint32_t> colors;
    std::string control;
    std::array<int,5> codex{};  // Codex panel: command, map, x/y/z in hundredths
};
// "ffffff" -> dye field as the native preview record stores it; throws on bad text.
uint32_t dye_field(const std::string& hex){
    if(hex.size()!=6)throw std::runtime_error("Invalid dye");
    uint32_t rgb=0;for(char c:hex){int v=c>='0'&&c<='9'?c-'0':c>='a'&&c<='f'?c-'a'+10:-1;if(v<0)throw std::runtime_error("Invalid dye");rgb=rgb*16+v;}
    return 1u|((rgb>>16&0xff)<<8)|((rgb>>8&0xff)<<16)|((rgb&0xff)<<24);
}
std::mutex queue_mutex;
std::unordered_map<Ptr,std::shared_ptr<State>> states;
std::vector<Command> commands;
bool stock_preview_pending=false;
// AetherfallCore's Codex map panel (loot_codex.h), resolved once the bridge is loaded.
void(*codex_tick)()=nullptr;
void(*codex_action)(int,int,float,float,float)=nullptr;
bool(*codex_browse)(int,int,int)=nullptr;
bool(*codex_locate)(int,float,float,float)=nullptr;
void(*help_track)()=nullptr;
int codex_lookups=0;
void resolve_codex(){
    if(codex_tick || codex_lookups>=40 || (++codex_lookups%10)!=1)return;
    HMODULE core=GetModuleHandleW(L"AetherfallCore.dll");if(!core)return;
    auto tick=reinterpret_cast<decltype(codex_tick)>(GetProcAddress(core,"AetherfallCodexTick"));
    auto action=reinterpret_cast<decltype(codex_action)>(GetProcAddress(core,"AetherfallCodexAction"));
    if(tick && action){codex_action=action;codex_tick=tick;codex_browse=reinterpret_cast<decltype(codex_browse)>(GetProcAddress(core,"AetherfallCodexBrowse"));codex_locate=reinterpret_cast<decltype(codex_locate)>(GetProcAddress(core,"AetherfallCodexLocate"));help_track=reinterpret_cast<decltype(help_track)>(GetProcAddress(core,"AetherfallHelpRequestTrack"));}
}

uint8_t* game(){return reinterpret_cast<uint8_t*>(GetModuleHandleW(L"Game.dll"));}
template<typename T>T& field(Ptr p,size_t offset){return *reinterpret_cast<T*>(static_cast<uint8_t*>(p)+offset);}
template<typename F>F method(Ptr p,size_t offset){return reinterpret_cast<F>(*reinterpret_cast<void**>(field<uint8_t*>(p,0)+offset));}
void rect(Ptr p,const Rect& r){method<void(__cdecl*)(Ptr,const Rect*)>(p,0x1a8)(p,&r);}
Rect rect(Ptr p){return field<Rect>(p,0x50);}
Ptr lookup(Ptr p,const char* name,uint32_t type){return method<Ptr(__cdecl*)(Ptr,const char*,uint32_t)>(p,0x338)(p,name,type);}
void flag(Ptr p,uint64_t bits,bool set){method<void(__cdecl*)(Ptr,uint64_t,int)>(p,set?0xd0:0xd8)(p,bits,0);}
void move(Ptr widget,Ptr parent){
    Ptr old=field<Ptr>(widget,0x290);
    if(old==parent)return;
    if(old)method<void(__cdecl*)(Ptr,Ptr)>(old,0x300)(old,widget);
    field<Ptr>(widget,0x290)=parent;
    if(parent)method<void(__cdecl*)(Ptr,Ptr,int)>(parent,0x2f8)(parent,widget,0);
}
#include "wardrobe_mouse.h"
inline bool is_plugin_slot(int id){return (id>=0x20e && id<=0x221) || (id>=0x1bc && id<=0x1e8);}
Ptr find_host(){
    auto g=game();if(!g)return nullptr;
    for(int id=0x1bc;id<=0x221;++id){
        if(!is_plugin_slot(id))continue;
        Ptr p=*reinterpret_cast<Ptr*>(g+0x13875c0+id*8);
        if(!p || !(field<uint64_t>(p,0x30)&1))continue;
        const char* n=method<const char*(__cdecl*)(Ptr)>(p,0xa8)(p);
        if(n && !std::strcmp(n,"PrivateWardrobe") &&
            (lookup(p,"PrivateWardrobeBrowser",0x2012) || lookup(p,"WardrobeNativeTx",0x200b)))return p;
    }
    return nullptr;
}
void detach(bool hide=true){
    if(changing || !paper)return;
    changing=true;
    mouse::stop();
    field<int>(paper,0x570)=0;
    if(modal_hidden)for(size_t i=0;i<moved.size();++i)flag(moved[i].widget,1,(modal_flags[i]&1)!=0);
    for(const auto& m:moved){mouse::restore(m);move(m.widget,paper);rect(m.widget,m.rect);}
    moved.clear();rect(paper,paper_rect);
    // Run the publisher's hide handler before restoring flags. It resets zoom
    // and marks the next stock ItemPreview to reload the player's equipment.
    if(hide)flag(paper,1,false);
    field<uint64_t>(paper,0x30)=hide?(paper_flags&~uint64_t(1)):paper_flags;
    field<int>(paper,0x574)=1;
    paper=nullptr;host=nullptr;modal_hidden=false;changing=false;
}
// Moves the stock controller's views onto a host; they stay owned by that controller.
bool borrow(Ptr current){
    auto g=game();
    Ptr model_dialog=*reinterpret_cast<Ptr*>(g+0x13875c0+0x110*8);
    if(!model_dialog || field<uint32_t>(model_dialog,0x340)!=0x110)return fail("Wardrobe: native preview controller not found");
    if(paper && (host!=current || paper!=model_dialog))detach();
    if(!paper){
        // The native controller owns these views for the whole UI lifetime.
        if(!field<Ptr>(model_dialog,0x528) || !field<Ptr>(model_dialog,0x530) || !field<Ptr>(model_dialog,0x538))return fail("Wardrobe: native model views are not initialized");
        if(lookup(model_dialog,"char_model",0x2000)!=field<Ptr>(model_dialog,0x528)
            || lookup(model_dialog,"char_model_zoomin",0x2000)!=field<Ptr>(model_dialog,0x530)
            || lookup(model_dialog,"robot_model",0x2000)!=field<Ptr>(model_dialog,0x538))return fail("Wardrobe: native model lookup does not match controller");
        host=current;paper=model_dialog;paper_rect=rect(paper);paper_flags=field<uint64_t>(paper,0x30);
        for(size_t offset:{size_t(0x528),size_t(0x530),size_t(0x538)}){
            Ptr widget=field<Ptr>(paper,offset);moved.push_back({widget,rect(widget),field<std::array<float,3>>(widget,0x6e8),field<std::array<float,3>>(widget,0x654)});move(widget,host);
        }
        // Keep its controller updating while its window and controls are off-screen.
        // OnVisible restores the stock dialog position, so move it offscreen
        // after that handler has run. Only the reparented views remain onscreen.
        flag(paper,1,true);rect(paper,{-10000,-10000,1,1});log("Wardrobe: native character views attached");
    }
    return true;
}
bool attach(const Rect& css){
    Ptr current=find_host();auto g=game();
    if(!current || !g)return fail("Wardrobe: visible host or browser not found");
    if(GetCurrentThreadId()!=ui_thread)return fail("Wardrobe: callback is not on the native UI thread");
    Ptr browser=lookup(current,"PrivateWardrobeBrowser",0x2012);
    Ptr native_anchor=lookup(current,"WardrobePreviewBounds",0x200b);
    if(!browser && !native_anchor)return fail("Wardrobe: native preview controller not found");
    if(!borrow(current))return false;
    const Rect browser_rect=browser?rect(browser):rect(current);
    if(css.x+css.w>browser_rect.w+1 || css.y+css.h>browser_rect.h+1)return fail("Wardrobe: preview bounds exceed native browser");
    Rect r{(browser?browser_rect.x:0)+css.x,(browser?browser_rect.y:0)+css.y,css.w,css.h};
    for(const auto& m:moved)rect(m.widget,r);
    last_failure=nullptr;return true;
}
std::string string(Ptr value){
    std::array<char,1024> buffer{};size_t n=value?to_utf8(value,buffer.data(),buffer.size()):0;
    if(n>=buffer.size())return {};return std::string(buffer.data(),n);
}
bool local_view(Ptr view){
    Ptr url=view_url(view);std::string s=string(url);if(url)destroy_string(url);
    return aetherfall_web::route(s,"/market/wardrobe");
}
bool codex_panel_view(Ptr view){
    Ptr url=view_url(view);std::string s=string(url);if(url)destroy_string(url);
    return aetherfall_web::route(s,"/market/codex?panel=1");
}
bool codex_view(Ptr view){
    Ptr url=view_url(view);std::string s=string(url);if(url)destroy_string(url);
    return aetherfall_web::route(s,"/market/codex");
}
bool companions_view(Ptr view){
    Ptr url=view_url(view);std::string s=string(url);if(url)destroy_string(url);
    return aetherfall_web::route(s,"/market/companions");
}
bool journey_view(Ptr view){
    Ptr url=view_url(view);std::string s=string(url);if(url)destroy_string(url);
    return aetherfall_web::route(s,"/journey");
}
Ptr journey_dialog(){
    auto g=game();if(!g)return nullptr;
    for(int id=0x1bc;id<=0x221;++id){
        if(!is_plugin_slot(id))continue;
        Ptr p=*reinterpret_cast<Ptr*>(g+0x13875c0+id*8);if(!p)continue;
        const char* n=method<const char*(__cdecl*)(Ptr)>(p,0xa8)(p);
        if(n && !std::strcmp(n,"PrivateJourney") && lookup(p,"PrivateJourneyBrowser",0x2012))return p;
    }
    return nullptr;
}
void journey_layout(Ptr dialog){
    auto g=game();Ptr browser=lookup(dialog,"PrivateJourneyBrowser",0x2012);
    const double width=*reinterpret_cast<double*>(g+0x1378ea8),height=*reinterpret_cast<double*>(g+0x1378eb0);
    if(!browser || !std::isfinite(width) || !std::isfinite(height) || width<100 || height<100 || width>16384 || height>16384)return;
    const Rect r{0,0,width,height};const Rect a=rect(dialog),b=rect(browser);
    if(a.x!=r.x || a.y!=r.y || a.w!=r.w || a.h!=r.h)rect(dialog,r);
    if(b.x!=r.x || b.y!=r.y || b.w!=r.w || b.h!=r.h)rect(browser,r);
}
bool parse_preview(Ptr args,Command& command){
    if(array_size(args)!=6)return false;
    command.request=value_integer(array_element(args,5));
    if(command.request<=0)return false;
    Ptr text=value_string(array_element(args,0));std::string ids=string(text);if(text)destroy_string(text);
    Rect r{double(value_integer(array_element(args,1))),double(value_integer(array_element(args,2))),
        double(value_integer(array_element(args,3))),double(value_integer(array_element(args,4)))};
    if(r.x<0 || r.y<0 || r.w<80 || r.h<80 || r.x+r.w>16384 || r.y+r.h>16384)return false;
    std::vector<uint32_t> items;
    if(!ids.empty())for(size_t start=0;start<ids.size();){
        size_t end=ids.find(',',start);if(end==std::string::npos)end=ids.size();
        std::string part=ids.substr(start,end-start);if(part.size()!=9)return false;
        uint32_t item=0;for(char c:part){if(c<'0'||c>'9')return false;item=item*10+c-'0';}
        if(item<100000000 || item>=200000000 || items.size()>=32)return false;
        items.push_back(item);start=end+1;
    }
    command.bounds=r;command.items=std::move(items);return true;
}
void control(const std::string& command,int pressed);
bool preview(const Command& command){
    if(!attach(command.bounds))return false;
    const bool keep_hidden=modal_hidden;
    if(keep_hidden)control("visible",1);
    auto g=game();
    reinterpret_cast<void(__cdecl*)(Ptr,bool)>(g+0x8053f0)(paper,false);
    // Record layout matches the native preview source at 0x804004: item, godstone, dye, enchant.
    for(size_t i=0;i<command.items.size();++i){uint32_t data[4]={command.items[i],0,i<command.colors.size()?command.colors[i]:0,0};reinterpret_cast<void(__cdecl*)(Ptr,const uint32_t*)>(g+0x804bd0)(paper,data);}
    // The stock dialog's next update rebuilds the model. Complete that update
    // before taking the camera baseline; unopened native views have zero cameras.
    field<int>(paper,0x598)=1;
    mouse::refresh_pending=true;
    if(keep_hidden)control("visible",0);
    // Native controls and model flags, including zoom and robot state, stay in the controller.
    return true;
}
// Companion Recruitment: the same native view shows the recruit's own model. The look is the 66 bytes
// the server sends in player info; the seven floats after them stay the human's, because a companion
// keeps its owner's proportions. Nothing here touches the player's actor or the saved result.
namespace pull {
Ptr dialog=nullptr;bool shown=false;int idle=0;
Command pending_model{};bool model_pending=false;ULONGLONG pending_until=0;
bool opening_pending=false;ULONGLONG opening_until=0;
Ptr marker_widget=nullptr,skip_button=nullptr,continue_button=nullptr,result_group=nullptr;
Rect placed{};
constexpr uint64_t NO_SKIN=uint64_t(1)<<21,ACTIVE=2;
std::array<uint64_t,3> view_flags{};
bool skinned=false;
Ptr direct(Ptr parent,const char* name){
    if(!parent)return nullptr;
    // Use the same native child API as Core's NPC dialog owner, rather than
    // treating the widget's internal collection storage as a linked list.
    int count=method<int(__cdecl*)(Ptr)>(parent,0x2f0)(parent);
    if(count<0 || count>2048)return nullptr;
    for(int i=0;i<count;++i){
        Ptr entry=method<Ptr(__cdecl*)(Ptr,int)>(parent,0x2e8)(parent,i);if(!entry)continue;
        const char* found=method<const char*(__cdecl*)(Ptr)>(entry,0xa8)(entry);
        if(found && !std::strcmp(found,name))return entry;
    }
    return nullptr;
}
Ptr find(){
    auto g=game();if(!g)return nullptr;
    Ptr companions=nullptr;
    for(int id=0x1bc;id<=0x221;++id){
        if(!is_plugin_slot(id))continue;
        Ptr p=*reinterpret_cast<Ptr*>(g+0x13875c0+id*8);if(!p)continue;
        const char* n=method<const char*(__cdecl*)(Ptr)>(p,0xa8)(p);
        if(n && !std::strcmp(n,"PlayerBotPull"))return p;
        if(n && !std::strcmp(n,"PrivateCompanions"))companions=p;
    }
    // A dialog loaded after startup may have no plugin slot; it then sits beside the others.
    return companions?direct(field<Ptr>(companions,0x290),"PlayerBotPull"):nullptr;
}
// Draws a widget last, so effects and text stay over the model.
void front(const char* name){
    Ptr w=direct(dialog,name);if(!w)return;
    method<void(__cdecl*)(Ptr,Ptr)>(dialog,0x300)(dialog,w);
    method<void(__cdecl*)(Ptr,Ptr,int)>(dialog,0x2f8)(dialog,w,0);
}
void place(){
    Ptr marker=marker_widget;if(!marker)return;
    // Off the screen until the reveal: the model and its gear load without being seen.
    Rect r=rect(marker);if(!shown)r.x=-10000;
    for(const auto& m:moved)rect(m.widget,r);
    placed=rect(marker);
}
void bind_controls(){
    marker_widget=direct(dialog,"PlayerBotPullModel");
    result_group=direct(dialog,"PlayerBotPullResult");
    skip_button=direct(dialog,"PlayerBotPullSkip");
    continue_button=direct(result_group?result_group:dialog,"PlayerBotPullContinue");
}
void release(bool restore=true){
    model_pending=false;
    opening_pending=false;
    mouse::pull_modal(false);
    marker_widget=skip_button=continue_button=result_group=nullptr;
    if(!dialog)return;
    dialog=nullptr;shown=false;
    if(!paper)return;
    auto g=game();
    // A UI reload can destroy the controller and all borrowed children. Drop
    // those pointers without calling their former vtables.
    if(!g || *reinterpret_cast<Ptr*>(g+0x13875c0+0x110*8)!=paper){
        mouse::stop();moved.clear();paper=nullptr;host=nullptr;modal_hidden=false;skinned=false;return;
    }
    if(skinned){
        for(size_t i=0;i<moved.size();++i){flag(moved[i].widget,NO_SKIN,(view_flags[i]&NO_SKIN)!=0);flag(moved[i].widget,ACTIVE,(view_flags[i]&ACTIVE)!=0);}
        skinned=false;
    }
    Ptr view=field<Ptr>(paper,0x528);
    if(restore && view){
        reinterpret_cast<void(__cdecl*)(Ptr)>(g+0x488650)(view);
        reinterpret_cast<void(__cdecl*)(Ptr,bool)>(g+0x8053f0)(paper,false);
    }
    detach();
}
void begin(){
    // Modal ownership is independent of model success, and starts only after
    // the native queue has actually shown the Lua dialog.
    opening_pending=true;opening_until=GetTickCount64()+3000;
}
void close(){
    Ptr current=dialog;
    if(auto g=game())reinterpret_cast<int(*)(const char*)>(g+0x628270)("/companionpullclose");
    // Escape remains a way out even if the Lua timer/controller failed.
    if(current && find()==current)flag(current,1,false);
    release();
}
bool start(const Command& c){
    Ptr found=find();if(!found || !(field<uint64_t>(found,0x30)&1))return false;
    if(GetCurrentThreadId()!=ui_thread)return false;
    release();detach();
    dialog=found;shown=false;idle=0;
    bind_controls();
    mouse::install();mouse::pull_modal(true);
    if(!borrow(found))return false;
    auto g=game();Ptr view=field<Ptr>(paper,0x528);
    if(!view)return fail("Companion pull: native view missing");
    for(size_t i=0;i<moved.size();++i){
        view_flags[i]=field<uint64_t>(moved[i].widget,0x30);
        // UI3DView::Draw RVA 0x4870aa and skin draw RVA 0x5aed00
        // both test bit 21. This suppresses v5_potrait_bg, not the model.
        // Keep native model admission/update flags. Mouse interaction is
        // already owned by block_input below, independently of model updates.
        flag(moved[i].widget,NO_SKIN,true);
    }
    skinned=true;mouse::block_input(true);
    reinterpret_cast<void(__cdecl*)(Ptr,bool)>(g+0x8053f0)(paper,false);
    uint8_t* look=static_cast<uint8_t*>(paper)+0x880;
    std::memcpy(look,c.text.data(),0x42);
    std::array<int,4> stats{field<int>(view,0x34c),field<int>(view,0x350),field<int>(view,0x358),field<int>(view,0x35c)};
    std::array<uint8_t,0x60> record;std::memcpy(record.data(),look,record.size());
    // A new body needs a new native model; a stock view only rebuilds when its id is clear.
    reinterpret_cast<void(__cdecl*)(Ptr)>(g+0x488650)(view);
    reinterpret_cast<void(__cdecl*)(Ptr,int,float,const uint8_t*)>(g+0x487dd0)(view,c.pressed,1.0f,record.data());
    field<int>(view,0x34c)=stats[0];field<int>(view,0x350)=stats[1];field<int>(view,0x358)=stats[2];field<int>(view,0x35c)=stats[3];
    // Start from nothing, or the human's gear would show in every slot the recruit leaves empty.
    std::memset(static_cast<uint8_t*>(paper)+0x5a0,0,0x170);
    for(size_t i=0;i<c.items.size();++i){uint32_t data[4]={c.items[i],0,c.colors[i],0};reinterpret_cast<void(__cdecl*)(Ptr,const uint32_t*)>(g+0x804bd0)(paper,data);}
    field<int>(paper,0x598)=1;
    mouse::refresh_pending=true;
    for(const char* name:{"PlayerBotPullSparks","PlayerBotPullResult","PlayerBotPullSkipFace","PlayerBotPullSkip"})front(name);
    place();
    last_failure=nullptr;log("Companion pull: native model ready");return true;
}
void queue_model(const Command& c){
    // Lua's Show/SetRect calls are queued. The browser callback and native
    // pump can finish before those calls have made the dialog visible.
    pending_model=c;model_pending=true;pending_until=GetTickCount64()+3000;
}
void tick(){
    if(opening_pending){
        Ptr found=find();
        if(found && (field<uint64_t>(found,0x30)&1)){
            opening_pending=false;dialog=found;idle=0;bind_controls();mouse::install();mouse::pull_modal(true);
        }else if(GetTickCount64()>=opening_until)opening_pending=false;
    }
    if(model_pending){
        Ptr found=find();
        if(found && (field<uint64_t>(found,0x30)&1)){
            Command command=std::move(pending_model);model_pending=false;start(command);
        }else if(GetTickCount64()>=pending_until){
            model_pending=false;fail("Companion pull: native dialog did not become visible");
        }
    }
    if(!dialog)return;
    // The dialog can go with a UI reload; never touch it through a stale pointer.
    if(find()!=dialog){release(false);return;}
    if(!(field<uint64_t>(dialog,0x30)&1)){release();return;}
    idle=0;
    mouse::pull_modal(true);
    if(mouse::pull_closing()){close();return;}
    Ptr button=continue_button && (field<uint64_t>(continue_button,0x30)&1)
        && (!result_group || (field<uint64_t>(result_group,0x30)&1))?continue_button:skip_button;
    const bool enabled=button && (field<uint64_t>(button,0x30)&7)==7;
    Rect hit{};if(enabled)method<void(__cdecl*)(Ptr,Rect*)>(button,0x58)(button,&hit);
    mouse::pull_button(hit,enabled,*reinterpret_cast<double*>(game()+0x1378ea8),*reinterpret_cast<double*>(game()+0x1378eb0));
    Ptr marker=marker_widget;if(!marker)return;
    const bool now=(field<uint64_t>(marker,0x30)&1)!=0;const Rect r=rect(marker);
    if(now!=shown || r.x!=placed.x || r.y!=placed.y || r.w!=placed.w || r.h!=placed.h){shown=now;place();}
}
}
void preview_state(Ptr view,bool ready,int request){
    std::wstring code=L"window.WardrobePreviewState&&window.WardrobePreviewState(";
    code+=ready?L"true,":L"false,";code+=std::to_wstring(request)+L")";
    Ptr script=from_wide(code.c_str(),code.size()),frame=from_wide(L"",0);
    if(script&&frame)execute_js(view,script,frame);
    if(script)destroy_string(script);if(frame)destroy_string(frame);
}
void control(const std::string& command,int pressed){
    if(!paper || GetCurrentThreadId()!=ui_thread)return;
    auto g=game();
    if(command=="visible"){
        if(!pressed && !modal_hidden){for(size_t i=0;i<moved.size();++i){modal_flags[i]=field<uint64_t>(moved[i].widget,0x30);flag(moved[i].widget,1,false);}modal_hidden=true;}
        else if(pressed && modal_hidden){for(size_t i=0;i<moved.size();++i)flag(moved[i].widget,1,(modal_flags[i]&1)!=0);modal_hidden=false;}
    }
    else if(command=="input"){
        mouse::block_input(!pressed);
        if(!pressed)field<int>(paper,0x570)=0;
    }
    else if(command=="left" || command=="right")field<int>(paper,0x570)=pressed?(command=="left"?1:2):0;
    else if(command=="zoom")reinterpret_cast<void(__cdecl*)(Ptr,int)>(g+0x805bd0)(paper,!field<int>(paper,0x57c));
    else if(command=="helmet"){field<int>(paper,0x580)=!field<int>(paper,0x580);reinterpret_cast<void(__cdecl*)(Ptr)>(g+0x805cc0)(paper);}
    else if(command=="combat"){field<int>(paper,0x578)=!field<int>(paper,0x578);field<int>(paper,0x598)=1;reinterpret_cast<void(__cdecl*)(Ptr)>(g+0x805d40)(paper);}
    else if(command=="wings"){
        // Stock paper-doll state 2 uses nwing_001 and displays the wing model.
        // Wings need the full-body view rather than the face zoom view.
        if(field<int>(paper,0x57c))reinterpret_cast<void(__cdecl*)(Ptr,int)>(g+0x805bd0)(paper,0);
        field<int>(paper,0x578)=pressed?2:0;field<int>(paper,0x598)=1;
        reinterpret_cast<void(__cdecl*)(Ptr)>(g+0x805d40)(paper);
    }
    else if(command=="camera-reset")mouse::reset();
}
void(*native_tick_hook)()=nullptr;
// Called immediately before Game.dll's browser event pump (RVA 0x131ef0),
// whose stock ItemPreview handler consumes browser messages on the game thread.
void tick(){
    if(!ui_thread){ui_thread=GetCurrentThreadId();log("Wardrobe: native event thread ready");}
    if(GetCurrentThreadId()!=ui_thread || changing)return;
    if(native_tick_hook)native_tick_hook();
    resolve_codex();
    if(codex_tick)codex_tick();
    if(Ptr dialog=journey_dialog();dialog && (field<uint64_t>(dialog,0x30)&1))journey_layout(dialog);
    std::vector<Command> pending;bool stock=false;
    {std::lock_guard<std::mutex> lock(queue_mutex);pending.swap(commands);stock=stock_preview_pending;stock_preview_pending=false;}
    if(stock){pull::release();detach();}
    for(const auto& command:pending){
        {std::lock_guard<std::mutex> lock(queue_mutex);if(!command.state->active)continue;}
        bool ready=false;
        try{
            if(command.control=="codex"){
                const auto& c=command.codex;
                if(codex_action)codex_action(c[0],c[1],c[2]/100.0f,c[3]/100.0f,c[4]/100.0f);
            }
            else if(command.control=="help-track"){if(help_track)help_track();}
            else if(command.control=="help-location"){
                const auto& c=command.codex;
                if(codex_locate)codex_locate(c[1],c[2]/100.0f,c[3]/100.0f,c[4]/100.0f);
            }
            else if(command.control=="codex-browse"){
                const auto& c=command.codex;
                const bool opened=codex_browse && codex_browse(c[0],c[1],c[2]);
                std::lock_guard<std::mutex> lock(queue_mutex);
                command.state->codex_completed=c[4];command.state->codex_ready=opened;
            }
            else if(command.control=="journey-key"){
                auto g=game();uint64_t key[2]{};if(g)std::memcpy(key,g+0x130c8f0,sizeof(key));
                if(g && !(key[0]|key[1]))reinterpret_cast<void(__cdecl*)()>(g+0x3321c0)();
            }
            else if(command.control=="journey-visible"){
                if(Ptr dialog=journey_dialog()){flag(dialog,1,command.pressed!=0);if(command.pressed)journey_layout(dialog);}
            }
            else if(command.control=="companion-pull"){
                // Plugin slash command, on the game thread. The text was limited to safe characters on arrival.
                pull::release();
                if(auto g=game())reinterpret_cast<int(*)(const char*)>(g+0x628270)(("/companionpull "+command.text).c_str());
                pull::begin();
            }
            else if(command.control=="companion-model")pull::queue_model(command);
            else if(command.control=="journey-companions"){
                // The same slash dispatch the Companions button uses, on the game thread.
                if(Ptr dialog=journey_dialog())flag(dialog,1,false);
                if(auto g=game())reinterpret_cast<int(*)(const char*)>(g+0x628270)("/companions");
            }
            else if(stock)continue;
            else if(command.request){ready=preview(command);if(ready && !command.state->model_visible)control("visible",0);}
            else{if(command.control=="visible")command.state->model_visible=command.pressed!=0;control(command.control,command.pressed);}
        }
        catch(...){fail("Wardrobe: native preview update failed");}
        if(command.request){std::lock_guard<std::mutex> lock(queue_mutex);command.state->completed=command.request;command.state->ready=ready;}
    }
    pull::tick();
    mouse::tick();
}
void __cdecl callback(Ptr view,Ptr object,Ptr name,Ptr args){
    std::string method_name=string(name);
    if(string(object)=="AionObject" && method_name=="HelpRequestTrack"){
        if(companions_view(view) && array_size(args)==0){
            std::lock_guard<std::mutex> lock(queue_mutex);auto& state=states[view];if(!state)state=std::make_shared<State>();
            if(state->active && commands.size()<128){Command command;command.state=state;command.control="help-track";commands.push_back(std::move(command));}
        }return;
    }
    if(string(object)=="AionObject" && method_name=="CodexAction"){
        if(companions_view(view) && array_size(args)==5){
            Ptr value=value_string(array_element(args,0));std::string action=string(value);if(value)destroy_string(value);
            if(action!="help-location")return;
            Command command;command.control="help-location";
            for(size_t i=1;i<command.codex.size();++i)command.codex[i]=value_integer(array_element(args,i));
            if(command.codex[1]<=0)return;
            std::lock_guard<std::mutex> lock(queue_mutex);auto& state=states[view];if(!state)state=std::make_shared<State>();
            if(state->active && commands.size()<128){command.state=state;commands.push_back(std::move(command));}return;
        }
        // CodexAction(action, map, x, y, z): coordinates in hundredths, as the page sends them.
        if(codex_view(view) && array_size(args)==5){
            Ptr value=value_string(array_element(args,0));std::string action=string(value);if(value)destroy_string(value);
            if(action=="event-location"){
                Command command;command.control="help-location";
                for(size_t i=1;i<command.codex.size();++i)command.codex[i]=value_integer(array_element(args,i));
                if(command.codex[1]<=0)return;
                std::lock_guard<std::mutex> lock(queue_mutex);auto& state=states[view];if(!state)state=std::make_shared<State>();
                if(state->active && commands.size()<128){command.state=state;commands.push_back(std::move(command));}return;
            }
            if(action=="map-result"){
                int token=value_integer(array_element(args,4));bool done=false,ready=false;
                {std::lock_guard<std::mutex> lock(queue_mutex);auto found=states.find(view);if(found!=states.end() && found->second->active && found->second->codex_completed==token){done=true;ready=found->second->codex_ready;}}
                if(done){std::wstring code=L"window.CodexMapResult&&window.CodexMapResult("+std::to_wstring(token)+(ready?L",true)":L",false)");Ptr script=from_wide(code.c_str(),code.size()),frame=from_wide(L"",0);if(script&&frame)execute_js(view,script,frame);if(script)destroy_string(script);if(frame)destroy_string(frame);}
                return;
            }
            int kind=action=="resume-map"?0:action=="npc-spawns"?1:action=="item-sources"?2:action=="clear-markers"?3:-1;
            if(kind>=0){
                Command command;command.control="codex-browse";command.codex[0]=kind;
                for(size_t i=1;i<command.codex.size();++i)command.codex[i]=value_integer(array_element(args,i));
                if((kind==1 && (command.codex[1]<=0 || command.codex[1]>=100000000)) || (kind==2 && (command.codex[1]<100000000 || command.codex[1]>=200000000)) || command.codex[4]<0)return;
                std::lock_guard<std::mutex> lock(queue_mutex);auto& state=states[view];if(!state)state=std::make_shared<State>();
                if(state->active && commands.size()<128){command.state=state;commands.push_back(std::move(command));}return;
            }
            if(!codex_panel_view(view))return;
            int code=action=="close"?0:action=="locate"?3:-1;
            if(code<0)return;
            Command command;command.control="codex";command.codex[0]=code;
            for(size_t i=1;i<command.codex.size();++i)command.codex[i]=value_integer(array_element(args,i));
            std::lock_guard<std::mutex> lock(queue_mutex);
            auto& state=states[view];if(!state)state=std::make_shared<State>();
            if(state->active && commands.size()<128){command.state=state;commands.push_back(std::move(command));}
        }return;
    }
    if(string(object)=="AionObject" && method_name=="JourneySession"){
        if(journey_view(view) && array_size(args)==0){
            auto g=game();if(!g)return;
            std::array<uint8_t,16> token{};std::memcpy(token.data(),g+0x130c8f0,token.size());
            bool present=false;for(uint8_t byte:token)present=present||byte!=0;
            if(!present){
                std::lock_guard<std::mutex> lock(queue_mutex);
                auto& state=states[view];if(!state)state=std::make_shared<State>();
                if(state->active && !state->journey_key_requested && commands.size()<128){
                    state->journey_key_requested=true;Command command;command.state=state;command.control="journey-key";commands.push_back(std::move(command));
                }return;
            }
            {std::lock_guard<std::mutex> lock(queue_mutex);auto found=states.find(view);if(found!=states.end())found->second->journey_key_requested=false;}
            const wchar_t* digits=L"0123456789abcdef";
            std::wstring code=L"window.JourneySessionReady&&window.JourneySessionReady('";
            for(uint8_t byte:token){code+=digits[byte>>4];code+=digits[byte&15];}
            code+=L"')";
            Ptr script=from_wide(code.c_str(),code.size()),frame=from_wide(L"",0);
            if(script&&frame)execute_js(view,script,frame);
            if(script)destroy_string(script);if(frame)destroy_string(frame);
        }return;
    }
    if(string(object)=="AionObject" && method_name=="JourneyVisibility"){
        if(journey_view(view) && array_size(args)==1){
            int visible=value_integer(array_element(args,0));if(visible!=0 && visible!=1)return;
            std::lock_guard<std::mutex> lock(queue_mutex);
            auto& state=states[view];if(!state)state=std::make_shared<State>();
            if(state->active && commands.size()<128){Command command;command.state=state;command.control="journey-visible";command.pressed=visible;commands.push_back(std::move(command));}
        }return;
    }
    if(string(object)=="AionObject" && method_name=="CompanionPull"){
        if(companions_view(view) && array_size(args)==1){
            Ptr value=value_string(array_element(args,0));std::string text=string(value);if(value)destroy_string(value);
            if(text.empty() || text.size()>80)return;
            for(char c:text)if(!std::isalnum(static_cast<unsigned char>(c)) && c!='_' && c!=' ')return;
            std::lock_guard<std::mutex> lock(queue_mutex);
            auto& state=states[view];if(!state)state=std::make_shared<State>();
            if(commands.size()<128){Command command;command.state=state;command.control="companion-pull";command.text=std::move(text);commands.push_back(std::move(command));}
        }return;
    }
    if(string(object)=="AionObject" && method_name=="CompanionModel"){
        if(companions_view(view) && array_size(args)==3){
            Command command;command.control="companion-model";
            command.pressed=value_integer(array_element(args,0));
            if(command.pressed<100000 || command.pressed>100003)return;
            Ptr value=value_string(array_element(args,1));std::string look=string(value);if(value)destroy_string(value);
            value=value_string(array_element(args,2));std::string gear=string(value);if(value)destroy_string(value);
            if(look.size()!=0x84)return;
            try{
                for(size_t i=0;i<look.size();i+=2)command.text.push_back(static_cast<char>(std::stoi(look.substr(i,2),nullptr,16)));
                for(size_t start=0;start<gear.size();){
                    size_t end=gear.find(',',start);if(end==std::string::npos)end=gear.size();
                    std::string part=gear.substr(start,end-start);size_t colon=part.find(':');
                    int item=std::stoi(part.substr(0,colon));
                    if(item<100000000 || item>=200000000 || command.items.size()>=16)return;
                    command.items.push_back(item);command.colors.push_back(colon==std::string::npos?0:dye_field(part.substr(colon+1)));
                    start=end+1;
                }
            }catch(...){return;}
            std::lock_guard<std::mutex> lock(queue_mutex);
            auto& state=states[view];if(!state)state=std::make_shared<State>();
            if(commands.size()<128){command.state=state;commands.push_back(std::move(command));}
        }return;
    }
    if(string(object)=="AionObject" && method_name=="JourneyCompanions"){
        if(journey_view(view) && array_size(args)==0){
            std::lock_guard<std::mutex> lock(queue_mutex);
            auto& state=states[view];if(!state)state=std::make_shared<State>();
            if(state->active && commands.size()<128){Command command;command.state=state;command.control="journey-companions";commands.push_back(std::move(command));}
        }return;
    }
    if(string(object)=="AionObject" && (method_name=="WardrobePreview" || method_name=="WardrobeControl" || method_name=="WardrobePoll")){
        if(local_view(view)){
            Command command;bool valid=true;int completed=0;bool ready=false;
            if(method_name=="WardrobePreview")valid=parse_preview(args,command);
            else if(method_name=="WardrobeControl"){
                if(array_size(args)!=2)return;
                Ptr value=value_string(array_element(args,0));command.control=string(value);if(value)destroy_string(value);
                if(command.control!="visible" && command.control!="left" && command.control!="right" && command.control!="zoom" && command.control!="helmet" && command.control!="combat" && command.control!="wings" && command.control!="camera-reset")return;
                command.pressed=value_integer(array_element(args,1))!=0;
            }
            {
                std::lock_guard<std::mutex> lock(queue_mutex);
                auto& state=states[view];if(!state)state=std::make_shared<State>();
                if(method_name=="WardrobePoll"){completed=state->completed;ready=state->ready;}
                else if(valid){
                    command.state=state;
                    // Coalesce successive resize/appearance updates, keeping
                    // control ordering and the queue bounded during browser stalls.
                    if(command.request && !commands.empty() && commands.back().request && commands.back().state==state)commands.back()=std::move(command);
                    else if(commands.size()<128)commands.push_back(std::move(command));
                    else if(command.request){state->completed=command.request;state->ready=false;}
                }else if(command.request){state->completed=command.request;state->ready=false;}
            }
            // Awesomium is only accessed here, on its callback thread. Native
            // completion never dereferences a browser view that may be destroyed.
            if(completed)preview_state(view,ready,completed);
        }return;
    }
    if(method_name=="ItemPreview" && !local_view(view)){std::lock_guard<std::mutex> lock(queue_mutex);stock_preview_pending=true;}
    JSCallback prior=nullptr;
    {std::lock_guard<std::mutex> lock(prior_js_mutex);auto found=prior_js.find(view);if(found!=prior_js.end())prior=found->second;}
    if(prior && prior!=callback)prior(view,object,name,args);
}
void register_methods(Ptr view){
    Ptr object=from_wide(L"AionObject",10), preview=from_wide(L"WardrobePreview",15), control=from_wide(L"WardrobeControl",15),poll=from_wide(L"WardrobePoll",12);
    if(object&&preview&&control&&poll){object_callback(view,object,preview);object_callback(view,object,control);object_callback(view,object,poll);}
    Ptr journey=from_wide(L"JourneyVisibility",17);
    if(object&&journey)object_callback(view,object,journey);
    if(journey)destroy_string(journey);
    Ptr pull=from_wide(L"CompanionPull",13);
    if(object&&pull)object_callback(view,object,pull);
    if(pull)destroy_string(pull);
    Ptr model=from_wide(L"CompanionModel",14);
    if(object&&model)object_callback(view,object,model);
    if(model)destroy_string(model);
    Ptr companions=from_wide(L"JourneyCompanions",17);
    if(object&&companions)object_callback(view,object,companions);
    if(companions)destroy_string(companions);
    Ptr codex=from_wide(L"CodexAction",11);
    if(object&&codex)object_callback(view,object,codex);
    if(codex)destroy_string(codex);
    Ptr help=from_wide(L"HelpRequestTrack",16);
    if(object&&help)object_callback(view,object,help);
    if(help)destroy_string(help);
    Ptr session=from_wide(L"JourneySession",14);
    if(object&&session)object_callback(view,object,session);
    if(session)destroy_string(session);
    if(object)destroy_string(object);if(preview)destroy_string(preview);if(control)destroy_string(control);if(poll)destroy_string(poll);
}
void __cdecl set_js(Ptr view,JSCallback prior){
    if(!view){original_js_set(view,prior);return;}
    if(prior!=callback){std::lock_guard<std::mutex> lock(prior_js_mutex);prior_js[view]=prior;}
    original_js_set(view,callback);
    register_methods(view);
}
void __cdecl set_object(Ptr view,Ptr object,Ptr method_name){
    object_callback(view,object,method_name);
    if(string(object)=="AionObject" && string(method_name)=="ItemPreview")register_methods(view);
}
bool initialize(HMODULE module){
    auto target=symbol<JSSet>(module,"awe_webview_set_callback_js_callback");
    object_callback=symbol<decltype(object_callback)>(module,"awe_webview_set_object_callback");
    view_url=symbol<decltype(view_url)>(module,"awe_webview_get_url");
    array_size=symbol<decltype(array_size)>(module,"awe_jsarray_get_size");array_element=symbol<decltype(array_element)>(module,"awe_jsarray_get_element");
    value_string=symbol<decltype(value_string)>(module,"awe_jsvalue_to_string");value_integer=symbol<decltype(value_integer)>(module,"awe_jsvalue_to_integer");
    execute_js=symbol<decltype(execute_js)>(module,"awe_webview_execute_javascript");
    const uint8_t bytes[]={0x48,0x89,0x54,0x24,0x10,0x48,0x89,0x4c,0x24,0x08,0x48,0x8b,0x4c,0x24,0x08};
    const uint8_t object_bytes[]={0x4c,0x89,0x44,0x24,0x18,0x48,0x89,0x54,0x24,0x10,0x48,0x89,0x4c,0x24,0x08};
    if(!target||!object_callback||!view_url||!array_size||!array_element||!value_string||!value_integer||!execute_js||std::memcmp(reinterpret_cast<void*>(target),bytes,sizeof(bytes))||std::memcmp(reinterpret_cast<void*>(object_callback),object_bytes,sizeof(object_bytes)))return false;
    original_js_set=reinterpret_cast<JSSet>(trampoline(reinterpret_cast<void*>(target),sizeof(bytes)));
    auto object_target=object_callback;
    object_callback=reinterpret_cast<decltype(object_callback)>(trampoline(reinterpret_cast<void*>(object_target),sizeof(object_bytes)));
    detour(reinterpret_cast<void*>(object_target),reinterpret_cast<void*>(set_object),sizeof(object_bytes));
    detour(reinterpret_cast<void*>(target),reinterpret_cast<void*>(set_js),sizeof(bytes));return true;
}
void destroy(Ptr view){
    {std::lock_guard<std::mutex> lock(prior_js_mutex);prior_js.erase(view);}
    std::lock_guard<std::mutex> lock(queue_mutex);
    auto found=states.find(view);if(found!=states.end()){found->second->active=false;states.erase(found);}
}
void visible(Ptr widget,int event){
    if(GetCurrentThreadId()!=ui_thread || changing)return;
    if(pull::dialog && ((widget==host && event<=0) || (widget==paper && event<=0))){pull::release(widget!=paper);return;}
    if((widget==host && event<=0) || (widget==paper && event<=0))detach(widget!=paper);
}
}
