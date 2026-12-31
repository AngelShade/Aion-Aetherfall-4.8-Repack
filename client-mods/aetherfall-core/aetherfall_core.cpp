#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <commctrl.h>
#include <intrin.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstddef>
#include <cstdlib>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <string>
#include <string_view>
#include <unordered_map>
#include <deque>
#include <vector>
#include <future>
#include <sstream>
#include <optional>
#include <winhttp.h>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <map>
#include <mutex>
#include <set>
#include <system_error>
#include <thread>
#include <vector>
#include "../shared/web_endpoint.h"
#include "../shared/mod_text_catalog.h"
#pragma comment(lib, "winhttp.lib")
#pragma comment(lib, "user32.lib")  // cursor and button state for addon dragging ("cursor")
#pragma comment(lib, "comctl32.lib")  // SetWindowSubclass for toggleable Raw Input right-drag fix

// Aion 4.8 NA x64 Lua bridge for the Aetherfall Interface. Data commands read
// engine state that native windows already display and push Lua values. The
// writes cover the interface's own window placement: "move" (native SetRect,
// as the loot-roll bridge positions its dialogs), "pin" (keeps a moved dialog's or
// start-menu button's spot when the game re-places it; the start menu's own buttons and
// mouse-through gaps) and "setshown" (native show/hide). "save"/"read" store bounded
// settings files in Mods/AetherfallUI, because this client's Lua io library has no
// write. "command" runs one chat command the player could type (the Broker button's
// "/say .broker"), as the start-menu entries do. "setcamerasetting" updates only the
// two allowlisted local camera CVars. Nothing writes gameplay state. Called only
// from the client's Lua states on the native UI thread. Quest target hooks also
// decorate native name/tooltip formatter outputs; actor names and quest state
// remain native and unchanged.
namespace {
using Ptr=void*;
constexpr char CORE_VERSION[]="1.3.121";  // Block 4.8 login_{light,dark}class_*.seq cutscenes (11001..12012) in Classic Select Class so 1.0 camera pedestals stay framed.
constexpr uintptr_t PREFERRED=0x10000000;  // Game.dll has no relocations.
unsigned char* image=nullptr;
unsigned char* game(){return image;}
template<class T>T& field(Ptr p,size_t offset){return *reinterpret_cast<T*>(static_cast<unsigned char*>(p)+offset);}
template<class T>T& global(size_t rva){return *reinterpret_cast<T*>(game()+rva);}
template<class T>T method(Ptr p,size_t slot){return reinterpret_cast<T>((*reinterpret_cast<void***>(p))[slot/8]);}
template<class T>T native(size_t rva){return reinterpret_cast<T>(game()+rva);}

// Static addresses (Game.dll RVAs); evidence in docs/AETHERFALL_UI_ELVUI_MAP.md.
constexpr size_t LUA_TABLE_PREVIOUS=0xbad1d0, LUA_TABLE_DUPLICATE=0xbad1e0;  // two identical UnregisterPredefinedQuestIndicator rows
constexpr size_t LUA_DUPLICATE_FN=0x606ed0, LUA_NEWLSTR=0xd3070, LUA_GC_STEP=0xb9860;
constexpr size_t PLAYER=0x12eda48, ITEM_TREE=0xa98;  // bag inventory map (native GetInventoryItemCount 0x613420)
constexpr size_t EXP_MAX=0x1318e98, EXP_RECOVERABLE=0x1318ea0, EXP_CURRENT=0x1318ea8;
constexpr size_t REPOSE_CURRENT=0x1318f38, REPOSE_MAX=0x1318f40;
constexpr size_t INFO=0x1319618, PLAYER_AURAS=0x17ad30, TARGET_RECORD=0x17bd80, TARGET_TARGET_RECORD=0x17c4c0;
constexpr size_t SKILL_TEMPLATE=0xa65020, STRINGS_BEGIN=0xed13f0, STRINGS_END=0xed13f8;
constexpr size_t DIALOGS=0x13875c0, DIALOG_LIMIT=0x224, SYSTEM=0x1311088, PLUGIN_LAST=0x221;
inline bool is_plugin_dialog_slot(int id){return id>=0x20e && id<=0x221;}
constexpr size_t CHAT_COMMAND=0x628270;  // runs one plugin slash command (market-shortcut buttons)
// The chat box's own submit (Game.dll 0x680ab0: chat input dialog, wide text), as typing a line and
// pressing Enter: built-in commands such as /say (the server's ".broker"), then plugin slash commands.
constexpr size_t CHAT_SUBMIT=0x680ab0, CHAT_INPUT_ID=0xcf;
constexpr size_t CURSOR_X=0x1379478, CURSOR_Y=0x137947c;  // mouse in UI pixels (the dispatcher's hit point)
constexpr size_t UI_SCALE=0x1378ec8, UI_WIDTH=0x1378ea8, UI_HEIGHT=0x1378eb0;  // loot bridge layout globals
constexpr int KINAH=182400001, AURA_LIMIT=0x70;

#pragma pack(push,1)
struct Aura { int32_t first,skill,slot,time; int16_t level; };  // native 18-byte effect head
#pragma pack(pop)
static_assert(sizeof(Aura)==18,"native aura record");

// Lua 5.1 x64 layout used by the client's own registered functions
// (UnitHP/UnitName push by writing L->top directly).
struct Value { union { double n; Ptr p; int b; } v; int tt; int pad; };
static_assert(sizeof(Value)==16,"Lua TValue");
Value*& top(Ptr L){return field<Value*>(L,0x10);}
Value* arg(Ptr L,int i){Value* b=field<Value*>(L,0x18)+(i-1);return b<top(L)?b:nullptr;}
const char* text(Ptr L,int i){Value* a=arg(L,i);return a && a->tt==4?static_cast<const char*>(a->v.p)+0x18:nullptr;}
size_t text_length(Ptr L,int i){Value* a=arg(L,i);return a && a->tt==4?field<size_t>(a->v.p,0x10):0;}
double number(Ptr L,int i,double fallback=0){Value* a=arg(L,i);return a && a->tt==3?a->v.n:fallback;}
int push(Ptr L,double n){Value* t=top(L);t->v.p=nullptr;t->v.n=n;t->tt=3;top(L)=t+1;return 1;}
int nil(Ptr L){Value* t=top(L);t->v.p=nullptr;t->tt=0;top(L)=t+1;return 1;}
int boolean(Ptr L,bool b){Value* t=top(L);t->v.p=nullptr;t->v.b=b;t->tt=1;top(L)=t+1;return 1;}
int push(Ptr L,const char* s,size_t n){
    if(!s)return nil(L);
    auto g=field<unsigned char*>(L,0x20);
    if(field<size_t>(g,0x78)>=field<size_t>(g,0x70))native<void(*)(Ptr)>(LUA_GC_STEP)(L);
    Ptr string=native<Ptr(*)(Ptr,const char*,size_t)>(LUA_NEWLSTR)(L,s,n);
    Value* t=top(L);t->v.p=string;t->tt=4;top(L)=t+1;return 1;
}
int push(Ptr L,const char* s){return s?push(L,s,std::strlen(s)):nil(L);}
int push(Ptr L,const wchar_t* w,size_t limit=256){
    if(!w)return nil(L);
    char utf8[1024];int n=WideCharToMultiByte(CP_UTF8,0,w,int(wcsnlen(w,limit)),utf8,sizeof utf8,nullptr,nullptr);
    return n>0?push(L,utf8,size_t(n)):push(L,"",0);
}


bool readable(const void* p,size_t n){
    MEMORY_BASIC_INFORMATION m{};
    if(!p || !VirtualQuery(p,&m,sizeof m) || m.State!=MEM_COMMIT || (m.Protect&(PAGE_GUARD|PAGE_NOACCESS)))return false;
    return static_cast<const unsigned char*>(p)+n<=static_cast<unsigned char*>(m.BaseAddress)+m.RegionSize;
}

namespace ui_thread {
std::atomic<DWORD> g_id{0};
inline void note(){
    if(!g_id.load(std::memory_order_relaxed))
        g_id.store(GetCurrentThreadId(),std::memory_order_release);
}
inline bool is_current(){
    const DWORD id=g_id.load(std::memory_order_acquire);
    return id!=0 && GetCurrentThreadId()==id;
}
}

#include "quest_targets.h"
#include "camera_settings.h"
#include "slash_lookup.h"
#include "membership_icon.h"
#include "teardown_guard.h"
#include "nameplate_self_guard.h"
#include "addon_lifecycle.h"
#include "aion2_skills_gate.h"

// Native string table: sorted 20-byte rows {int id, ..., const wchar_t* at +0xc}
// (the lookup GetUnlearnedSkillList inlines with bsearch and comparator 0xa873d0).
const wchar_t* localized(int id){
    auto begin=global<unsigned char*>(STRINGS_BEGIN),end=global<unsigned char*>(STRINGS_END);
    if(!id || !begin || end<=begin)return nullptr;
    size_t lo=0,hi=size_t(end-begin)/20;
    while(lo<hi){
        size_t mid=(lo+hi)/2;int key=*reinterpret_cast<int*>(begin+mid*20);
        if(key==id){auto s=*reinterpret_cast<const wchar_t**>(begin+mid*20+0xc);return readable(s,2)?s:nullptr;}
        if(key<id)lo=mid+1;else hi=mid;
    }
    return nullptr;
}
const wchar_t* skill_name(int skill){
    if(skill<=0)return nullptr;
    Ptr t=native<Ptr(*)(Ptr,int)>(SKILL_TEMPLATE)(nullptr,skill);
    return t?localized(field<int>(t,0)):nullptr;
}

// Engine snapshots, filled by the same getters the native HUD dialogs use.
alignas(16) unsigned char auras[0x800], record[0x1000];
size_t record_getter(const char* unit){
    return !unit?0:!std::strcmp(unit,"target")?TARGET_RECORD:!std::strcmp(unit,"targettarget")?TARGET_TARGET_RECORD:0;
}
bool unit_record(const char* unit){
    size_t getter=record_getter(unit);if(!getter)return false;
    std::memset(record,0,sizeof record);
    native<void(*)(Ptr,Ptr)>(getter)(game()+INFO,record);
    return field<int>(record,0)!=0;
}
int aura_list(const char* unit,const Aura*& list){
    list=nullptr;
    if(unit && !std::strcmp(unit,"player")){
        if(!global<Ptr>(PLAYER))return -1;
        std::memset(auras,0,sizeof auras);
        native<void(*)(Ptr,Ptr)>(PLAYER_AURAS)(game()+INFO,auras);
        int count=field<int>(auras,0x7e0);
        if(count<0 || count>AURA_LIMIT)return -1;
        list=reinterpret_cast<const Aura*>(auras);return count;
    }
    if(!unit_record(unit))return -1;
    int count=field<int>(record,0x884);
    if(count<0 || count>AURA_LIMIT)return -1;
    list=reinterpret_cast<const Aura*>(record+0xa4);return count;
}

// MSVC std::map<object id, Item*> of the bag inventory; Kinah is item 182400001.
// Mirrors GetInventoryItemCount: items flagged at +0x6bc are not counted.
long long kinah(){
    Ptr player=global<Ptr>(PLAYER);if(!player || !readable(player,ITEM_TREE+sizeof(Ptr)))return -1;
    Ptr head=field<Ptr>(player,ITEM_TREE);if(!head || !readable(head,0x30))return -1;
    Ptr node=field<Ptr>(head,0);
    for(int guard=0;node && node!=head && guard<8192;++guard){
        if(!readable(node,0x30))break;
        Ptr item=field<Ptr>(node,0x20);
        if(item && readable(item,0x6c0) && field<int>(item,0xc)==KINAH && !field<int>(item,0x6bc))return field<long long>(item,0x10);
        Ptr right=field<Ptr>(node,0x10);
        if(!right || !readable(right,0x30))break;
        if(!field<char>(right,0x29)){
            node=right;
            int depth=0;
            while(depth++<64 && readable(node,0x30)){
                Ptr left=field<Ptr>(node,0);
                if(!left || !readable(left,0x30) || field<char>(left,0x29))break;
                node=left;
            }
        }else{
            Ptr parent=field<Ptr>(node,8);
            int depth=0;
            while(depth++<64 && parent && readable(parent,0x30) && !field<char>(parent,0x29) && node==field<Ptr>(parent,0x10)){
                node=parent;
                parent=field<Ptr>(node,8);
            }
            node=parent;
        }
    }
    return 0;
}

// Native dialogs/widgets: dialog table indexed by type id; widget lookup is the
// dialog's own recursive find(name, widget type) (vtable +0x338).
struct Rect { double x,y,w,h; };
constexpr int ITEMVIEW=0x2011,STATIC=0x2022,GAUGE=0x200e;
// UI3DView ("3dview" in layouts; constructor 0x486360, 0x920 bytes): build a body from a look, clear it.
constexpr int VIEW3D=0x2000;
constexpr size_t VIEW3D_BYTES=0x920,VIEW3D_MODEL=0x487dd0,VIEW3D_CLEAR=0x488650;
#include "unit_class.h"
#include "target_portrait.h"
Ptr dialog(int id){return id>0 && id<=int(DIALOG_LIMIT)?global<Ptr>(DIALOGS+size_t(id)*8):nullptr;}
bool shown(Ptr w){return w && (method<int(*)(Ptr)>(w,0xb8)(w)&1);}
// The local shown flag does not include hidden parent containers/dialogs.
bool effectively_shown(Ptr w){
    for(int depth=0;w && depth<128;++depth){
        if(!shown(w))return false;
        w=field<Ptr>(w,0x290);
        if(!w)return true;
    }
    return false;
}
Rect screen_rect(Ptr w){
    Rect r=field<Rect>(w,0x50);
    Ptr parent=field<Ptr>(w,0x290);
    if(parent){
        // Same read-only conversion as the native widget's +0x58 rectangle
        // calculation (0x5aaaf0). Includes every container and native offset;
        // unlike that getter, does not update render caches or invoke painting.
        size_t helper=method<int(*)(Ptr)>(w,0xb8)(w)&0x40?0x5b4660:0x5b4580;
        native<void(*)(Ptr,double*,double*)>(helper)(parent,&r.x,&r.y);
    }
    return r;
}
// Invert the same parent/content/scroll conversion used by native painting.
// A screen position is not necessarily the object's stored +0x50 position.
Rect local_rect(Ptr w,Rect screen){
    if(!w)return screen;  // synthetic tooltip groups have no single widget
    Rect at=screen_rect(w),local=field<Rect>(w,0x50);
    screen.x-=at.x-local.x;screen.y-=at.y-local.y;
    return screen;
}
bool is_kind(const char* a,const char* b){return !std::strcmp(a,b);}
// Native FindWidget compares exact type ids (5ae37f..5ae384); zero is
// not a wildcard. Traverse the same child list for explicitly untyped lookups.
Ptr find_any(Ptr parent,const char* name,int depth,int& budget){
    if(!parent || depth>24 || --budget<0 || !readable(parent,0x2a8))return nullptr;
    Ptr head=field<Ptr>(parent,0x2a0);
    if(!head || !readable(head,0x18))return nullptr;
    Ptr node=field<Ptr>(head,0);
    for(int count=0;node && node!=head;++count){
        if(count>=512 || budget<=0 || !readable(node,0x18))return nullptr;
        Ptr entry=field<Ptr>(node,0x10);
        if(entry && readable(entry,0x2a8)){
            const char* found=method<const char*(*)(Ptr)>(entry,0xa8)(entry);
            if(found && !std::strcmp(found,name))return entry;
            if(Ptr result=find_any(entry,name,depth+1,budget))return result;
        }
        node=field<Ptr>(node,0);
    }
    return nullptr;
}
Ptr child(Ptr parent,int n);
Ptr direct_child(Ptr parent,const char* name){
    if(!parent || !readable(parent,0x2a8))return nullptr;
    Ptr head=field<Ptr>(parent,0x2a0);
    if(!head || !readable(head,0x18))return nullptr;
    Ptr node=field<Ptr>(head,0);Ptr result=nullptr;
    for(int count=0;node && node!=head && count<2048;++count){
        if(!readable(node,0x18))return nullptr;
        Ptr entry=field<Ptr>(node,0x10);
        if(entry && readable(entry,0x2a8)){
            const char* found=method<const char*(*)(Ptr)>(entry,0xa8)(entry);
            if(found && !std::strcmp(found,name)){
                if(result)return nullptr;
                result=entry;
            }
        }
        node=field<Ptr>(node,0);
    }
    return result;
}
// One resolver for geometry, placement, inspection and sparse hit testing.
// A plain name retains native recursive lookup. Paths select direct children;
// ordinal segments address unnamed containers without pretending they have names.
Ptr resolve_widget(Ptr parent,const char* path,int type){
    if(!parent || !path || !*path)return parent;
    if(path[0]!='#' && !std::strchr(path,'/')){
        if(type)return method<Ptr(*)(Ptr,const char*,int)>(parent,0x338)(parent,path,type);
        int budget=2048;return find_any(parent,path,0,budget);
    }
    for(int depth=0;depth<24 && *path;++depth){
        const char* slash=std::strchr(path,'/');size_t length=slash?size_t(slash-path):std::strlen(path);
        if(!length || length>=128)return nullptr;
        char segment[128]{};std::memcpy(segment,path,length);
        Ptr next=nullptr;
        if(segment[0]=='#'){
            char* end=nullptr;long index=std::strtol(segment+1,&end,10);
            if(end==segment+1 || *end || index<1 || index>2048)return nullptr;
            next=child(parent,int(index));
        }else next=direct_child(parent,segment);
        if(!next)return nullptr;
        parent=next;
        if(!slash)return !type || method<int(*)(Ptr)>(parent,0x10)(parent)==type?parent:nullptr;
        path=slash+1;if(!*path)return nullptr;
    }
    return nullptr;
}
Ptr widget(int id,const char* name,int type){
    Ptr d=dialog(id);if(!d || !name || !*name)return nullptr;
    return resolve_widget(d,name,type);
}

#include "render_slots.h"
#include "portrait_view.h"
#include "help_quest.h"
#include "market_tooltip.h"
#include "quest_journal.h"

// Pinned windows. The game re-places some HUD dialogs itself before Lua hears of it: the
// target re-centres at the top of the screen on every target change (Game.dll 0x8bd2c8,
// 0x8bd349, 0x8bd3ad: x from the screen width, y from its group container), so a moved
// target was drawn there for a frame; the market-shortcut mod re-places start-menu buttons
// every frame. Dispatch through guarded native class slots while keeping each
// object's original class pointer: the maintained inventory layout and native code
// compare that pointer for concrete-class admission. Policies remain per object;
// other instances delegate unchanged to the saved native methods.
constexpr size_t SET_RECT=0x1a8, VTABLE_SLOTS=1024;  // the dialog vtables have about 620 slots
// The start menu (dlg_start, vtable RVA 0xcea9e8): +0x418 is its "point inside" test (Game.dll
// 0x53f054, the dispatcher skips a window and its buttons when it answers no) and +0x490 its
// button command handler (0x8b5ea0, which the market-shortcut mod extends).
constexpr size_t START_VTABLE=0xcea9e8, HIT_TEST=0x418, START_COMMAND=0x490;
constexpr int BUTTON=0x2001,CONTAINER=0x2008,FLYGAUGE=0x200d;  // widget types (vtable +0x10)
using SetRectFn=uintptr_t(*)(Ptr,const Rect*);
constexpr int PARTY_DIALOG=0x21;
constexpr size_t PARTY_VTABLE=0xcd2848, PARTY_RECT_CHANGED=0x480, PARTY_NATIVE_LAYOUT=0x807710;
void party_rect_changed(Ptr self,const Rect* previous);
// Pin modes: 0 top-left at x,y; 1 top-right, 2 bottom-left, 3 bottom-right corner at x,y
// (tooltips grow away from an anchor whatever their size); 4 beside the mouse, x,y added (the
// tooltip's cursor anchor; it flips to the other side at the screen edge); 5 kept off screen.
// clamp keeps the window inside the screen; w,h
// (when above 0) replace the game's size. A widget's spot is relative to its dialog.
// Mode 6 (tooltips): decided when the game places it: the "ui" spot (umode, ux, uy) while the mouse
// is over a game window, else the world spot (wmode, x, y); a mode below 0 leaves it where the game put it.
struct Pin { int id; char widget[48]; int type; Ptr target; Ptr owner; double x,y,w,h; int mode; bool clamp; unsigned calls,retargets;
             int wmode,umode; double ux,uy; void** native_class; void** owner_class; };
bool pin_live(const Pin& p);
struct Table { void** native; void** original; void* copy[VTABLE_SLOTS+1]; int next; bool ready; size_t slots; };
// 192 filled up in game (1.4.15): resized unit frames, party rows, portraits and the layout together
// passed it, and the newest pin (the target portrait) was refused without a word, so it was built,
// refused and rebuilt in a loop. Lookups scan only the pins in use, so the capacity costs only memory.
constexpr int PIN_LIMIT=1024;
Pin pins[PIN_LIMIT];int pin_count=0;
struct Refusal { int id; char widget[48]; const char* why; };
Refusal refusals[32];int refusal_next=0;
void refuse(int id,const char* name,const char* why){
    for(auto& r:refusals)if(r.id==id && !std::strcmp(r.widget,name)){r.why=why;return;}
    Refusal& r=refusals[refusal_next++%32];r.id=id;std::memcpy(r.widget,name,std::strlen(name)+1);r.why=why;
}
void accept(int id,const char* name){for(auto& r:refusals)if(r.id==id && !std::strcmp(r.widget,name))r.id=0;}
constexpr int TABLE_LIMIT=512;  // bounded cache for native HUD pins and backdrop classes across a session
Table tables[TABLE_LIMIT];int table_count=0;
constexpr size_t TABLE_BUCKETS=1024;
int table_buckets[TABLE_BUCKETS]{};
size_t table_bucket(void** vt){return (reinterpret_cast<uintptr_t>(vt)>>3)%TABLE_BUCKETS;}
constexpr size_t DRAW_SKIN=0x3c8,DRAW_SKIN_ABSOLUTE=0x3d0,DRAW_SKIN_BYTES=0x3d8,DRAW_SKIN_BYTES_ABSOLUTE=0x3e0;
using DrawSkinFn=void(*)(Ptr,int,const float*,float,float,Ptr);
using DrawSkinBytesFn=void(*)(Ptr,int,Ptr,unsigned char,unsigned char,unsigned char,unsigned char,float,float);
void backdrop_draw(Ptr,int,const float*,float,float,Ptr);
void backdrop_draw_absolute(Ptr,int,const float*,float,float,Ptr);
void backdrop_draw_bytes(Ptr,int,Ptr,unsigned char,unsigned char,unsigned char,unsigned char,float,float);
void backdrop_draw_bytes_absolute(Ptr,int,Ptr,unsigned char,unsigned char,unsigned char,unsigned char,float,float);
const char* hook_refusal="";  // why the last hook() failed (for pininfo)
bool gaps[DIALOG_LIMIT+1];  // dialogs whose empty space lets the mouse through (start menu)
Pin* find_pin(int id,const char* name){
    for(int i=0;i<pin_count;++i)if(pins[i].id==id && !std::strcmp(pins[i].widget,name))return &pins[i];
    return nullptr;
}
Table* own_table(Ptr d){
    void** vt=*static_cast<void***>(d);
    for(int link=table_buckets[table_bucket(vt)];link;link=tables[link-1].next)
        if(tables[link-1].native==vt)return &tables[link-1];
    return nullptr;
}
#include "tooltip_classes.h"
constexpr size_t TOOLTIP_CLASS_COUNT=sizeof TOOLTIP_CLASSES/sizeof TOOLTIP_CLASSES[0];
struct TooltipHook { void** slot; SetRectFn original; };
TooltipHook tooltip_hooks[TOOLTIP_CLASS_COUNT]{};
Pin tooltip_policy{};
bool tooltip_enabled=false;
unsigned tooltip_calls=0;
using HitTestFn=int(*)(Ptr,double,double,int,int);
const TooltipClass* tooltip_class(Ptr d){
    if(!d)return nullptr;
    void** vt=*static_cast<void***>(d);
    if(Table* t=own_table(d))vt=t->native;
    size_t rva=reinterpret_cast<uintptr_t>(vt)-reinterpret_cast<uintptr_t>(game());
    size_t lo=0,hi=TOOLTIP_CLASS_COUNT;
    while(lo<hi){size_t mid=(lo+hi)/2;if(TOOLTIP_CLASSES[mid].vtable<rva)lo=mid+1;else hi=mid;}
    return lo<TOOLTIP_CLASS_COUNT && TOOLTIP_CLASSES[lo].vtable==rva?&TOOLTIP_CLASSES[lo]:nullptr;
}
bool over_ui(Ptr self);
// The mouse in UI pixels. The engine's dispatcher copy (CURSOR_X/Y) comes from
// window mouse messages, which Windows keeps reporting from the last visible
// cursor position while the system cursor is hidden; only the version.dll camera
// fix corrects them. Read the real cursor, as "cursor" does for MoveUI dragging,
// and keep the engine copy when the game is not in front.
void cursor_ui(double& x,double& y){
    x=global<int>(CURSOR_X);y=global<int>(CURSOR_Y);
    HWND hwnd=GetForegroundWindow();DWORD pid=0;
    if(!hwnd || !GetWindowThreadProcessId(hwnd,&pid) || pid!=GetCurrentProcessId())return;
    POINT p{};RECT client{};
    if(!GetCursorPos(&p) || !ScreenToClient(hwnd,&p) || !GetClientRect(hwnd,&client) || client.right<=0 || client.bottom<=0)return;
    double width=global<double>(UI_WIDTH),height=global<double>(UI_HEIGHT);
    if(width<=0 || height<=0)return;
    x=p.x*width/client.right;y=p.y*height/client.bottom;
}
Rect placed(const Pin& given,Rect p){
    Pin pin=given;
    if(pin.mode==6){
        bool ui=over_ui(pin.target);
        int m=ui?pin.umode:pin.wmode;
        if(m<0)return p;  // native
        pin.mode=m;
        if(ui){pin.x=pin.ux;pin.y=pin.uy;}
    }
    if(pin.w>0 && pin.h>0){p.w=pin.w;p.h=pin.h;}
    // Size-only pins preserve the native LOCAL x/y, including nested selection widgets.
    // Converting that position through the owner origin would move the widget on each SetRect.
    if(pin.mode==7)return p;
    double width=global<double>(UI_WIDTH),height=global<double>(UI_HEIGHT);
    if(pin.mode==4){
        double gap=16*global<double>(UI_SCALE),cx,cy;cursor_ui(cx,cy);
        p.x=cx+gap+pin.x;p.y=cy+gap+pin.y;
        if(width>0 && p.x+p.w>width)p.x=cx-gap-p.w-pin.x;
        if(height>0 && p.y+p.h>height)p.y=cy-gap-p.h-pin.y;
    }
    else if(pin.mode==5){p.x=-20000;p.y=-20000;}
    else{p.x=pin.mode&1?pin.x-p.w:pin.x;p.y=pin.mode&2?pin.y-p.h:pin.y;}
    // Minimise/focus transitions expose temporary viewport dimensions. They
    // must not drag a held bar to that temporary bottom/right edge.
    DWORD foreground=0;GetWindowThreadProcessId(GetForegroundWindow(),&foreground);
    if(pin.clamp && pin.mode!=5 && foreground==GetCurrentProcessId() && width>=800 && height>=600){
        p.x=std::max(0.0,std::min(width-p.w,p.x));p.y=std::max(0.0,std::min(height-p.h,p.y));
    }
    if(pin.widget[0] && pin.owner){
        // Widget pins are relative to their dialog's visible origin, including
        // widgets inside containers. Native parent offsets can change on focus
        // return; using x/y as raw local coordinates separates art and hit areas.
        // Subtract the owner origin before conversion so a parent SetRect that
        // is still laying out its children does not introduce its pending move.
        Rect owner=screen_rect(pin.owner);
        p.x+=owner.x;p.y+=owner.y;
    }
    return local_rect(pin.target,p);
}
void codex_frame_changed(Ptr);
void hire_frame_changed(Ptr);
bool help_journal_adjust(Ptr self,Rect& r);
uintptr_t pinned_set_rect(Ptr self,const Rect* r){
    Table* t=own_table(self);
    auto original=reinterpret_cast<SetRectFn>(t->original[SET_RECT/8]);
    // Quest details opening beside Q (help_journal.h): the corrected rectangle replaces the incoming one.
    Rect opening{};if(r){opening=*r;if(help_journal_adjust(self,opening))r=&opening;}
    for(int i=0;r && i<pin_count;++i){
        if(pins[i].target!=self || !pin_live(pins[i]))continue;
        ++pins[i].calls;
        Rect p=placed(pins[i],*r);
        auto result=original(self,&p);codex_frame_changed(self);hire_frame_changed(self);return result;
    }
    auto result=original(self,r);codex_frame_changed(self);hire_frame_changed(self);return result;
}
// DlgTargetBuffStatus recalculates its anchor INSIDE SetRect, through +0x478
// (Game.dll 0x654f60). Holding only the incoming SetRect loses to that later
// calculation. Keep its native layout, then apply the held canvas origin.
using AdjustRectFn=uintptr_t(*)(Ptr,Rect*);
constexpr size_t AURA_VTABLE=0xc7f668, ADJUST_RECT=0x478, AURA_ADJUST=0x654f60;
// These verified 4.8 classes overwrite x/y inside UIWidget::SetRect as well.
// Holding its input alone cannot override their later native anchor calculation.
size_t anchor_adjust(unsigned char* vt){
    if(vt==game()+AURA_VTABLE)return AURA_ADJUST;
    if(vt==game()+0xcea368)return 0x8bdf20; // DlgTargetAssist
    if(vt==game()+0xce9ce8)return 0x8bc630; // DlgTarget
    if(vt==game()+0xce6fb8)return 0x8a2d00; // DlgTargetDelay
    if(vt==game()+0xc69998)return 0x8a2f30; // DlgTargetAssistDelay
    return 0;
}
uintptr_t pinned_aura_adjust(Ptr self,Rect* r){
    Table* t=own_table(self);
    auto result=reinterpret_cast<AdjustRectFn>(t->original[ADJUST_RECT/8])(self,r);
    for(int i=0;r && i<pin_count;++i)if(pins[i].target==self && !*pins[i].widget && pin_live(pins[i])){
        *r=placed(pins[i],*r);break;
    }
    return result;
}
// The named tooltip_proto windows are layout templates. The visible outer window is
// a freshly-created DlgTooltip* (normally slots 0x1ec..0x1ee). Its native placement
// reaches SetRect at 0x59e700, before it is shown. Hook only these verified classes:
// a per-object hook installed on the next Lua tick misses the first rendered frame.
// Keeping the templates untouched also preserves their relative text/item layout.
bool tooltip_group_busy=false;
bool item_tooltip(const TooltipClass* cls){
    return cls && (cls->vtable==0xd0e508 || cls->vtable==0xd0ebe8 || cls->vtable==0xd0f2c8);
}
// An item that grants skills (a stigma) opens one DlgTooltipSkill per skill in 0x1ed+ (0x8e4ee2 via
// 0x929580), and the native layout 0x8ee150 sets every filled 0x1ed/0x1ee beside the item like an
// equipped comparison. Placed on their own they all took the cursor spot and covered each other.
bool skill_tooltip(const TooltipClass* cls){return cls && cls->vtable==0xd0f9a8;}
bool item_column(int id,const TooltipClass* cls){
    return item_tooltip(cls) || (id!=0x1ec && skill_tooltip(cls));
}
bool in_item_group(Ptr self,const TooltipClass* cls){
    if(item_tooltip(cls))return true;
    return skill_tooltip(cls) && (self==dialog(0x1ed) || self==dialog(0x1ee))
        && item_tooltip(tooltip_class(dialog(0x1ec)));
}
bool map_hover(){
    // DlgNewMap occupies native slot 0xe5 (map code 0x7d23aa etc.).
    // Require its verified class and real hit region; other windows using the
    // slot, a closed map, and world hovers must not change tooltip behavior.
    Ptr d=dialog(0xe5);
    if(!d)return false;
    void** vt=*static_cast<void***>(d);
    if(Table* t=own_table(d))vt=t->native;
    if(reinterpret_cast<uintptr_t>(vt)!=reinterpret_cast<uintptr_t>(game()+0xccfb88) || !shown(d))return false;
    double x,y;cursor_ui(x,y);
    const Rect& r=field<Rect>(d,0x50);
    return x>=r.x && y>=r.y && x<=r.x+r.w && y<=r.y+r.h
        && method<HitTestFn>(d,HIT_TEST)(d,x,y,0,0)!=0;
}
bool place_map_tooltips(Ptr self,const Rect& requested,uintptr_t& result){
    // Native text tooltips may coexist in 0x1ec and the alternate slot 0x1ef
    // (0x8e4fc0/0x8ec290). Applying the same cursor/mover position to each
    // independently collapses the map's hover panels. Lay out the visible UI
    // tooltip group once, including an incoming panel before its first Show.
    const auto current=tooltip_class(self);
    if(!current || current->context || item_tooltip(current) || !map_hover())return false;
    Pin policy=tooltip_policy;policy.mode=policy.umode;policy.x=policy.ux;policy.y=policy.uy;
    if(policy.mode<0 || policy.mode==5)return false;
    Ptr members[4]{};const TooltipClass* classes[4]{};Rect rects[4]{};
    int count=0,selected=-1;
    for(int id=0x1ec;id<=0x1ef;++id){
        Ptr d=dialog(id);const auto cls=tooltip_class(d);
        if(!cls || cls->context || item_tooltip(cls) || (d!=self && !shown(d)))continue;
        Rect r=d==self?requested:field<Rect>(d,0x50);
        if(!std::isfinite(r.w) || !std::isfinite(r.h) || r.w<=0 || r.h<=0)continue;
        if(d==self)selected=count;
        members[count]=d;classes[count]=cls;rects[count++]=r;
    }
    if(count<2 || selected<0)return false;
    const double width=global<double>(UI_WIDTH),height=global<double>(UI_HEIGHT);
    const double gap=5*global<double>(UI_SCALE);
    if(width<=0 || height<=0 || gap<=0)return false;
    double row=gap*(count-1),column=row,maxw=0,maxh=0;
    for(int i=0;i<count;++i){row+=rects[i].w;column+=rects[i].h;maxw=std::max(maxw,rects[i].w);maxh=std::max(maxh,rects[i].h);}
    // Prefer adjacent columns. At a narrow viewport stack vertically if that
    // fits; do not shrink native content or change the user's anchor policy.
    const bool vertical=row>width && column<=height;
    Rect group=rects[0];group.w=vertical?maxw:row;group.h=vertical?column:maxh;
    group=placed(policy,group);
    double x=group.x,y=group.y;
    for(int i=0;i<count;++i){
        rects[i].x=x;rects[i].y=y;
        if(vertical)y+=rects[i].h+gap;else x+=rects[i].w+gap;
    }
    tooltip_group_busy=true;
    for(int i=0;i<count;++i){
        auto original=tooltip_hooks[classes[i]-TOOLTIP_CLASSES].original;
        const uintptr_t placed_result=original(members[i],&rects[i]);
        if(i==selected)result=placed_result;
    }
    tooltip_group_busy=false;
    return true;
}
bool place_item_comparison(Ptr self,const Rect& requested,uintptr_t& result){
    // Native comparison layout (0x8ee150): primary slot 0x1ec, equipped items
    // 0x1ed/0x1ee, 5*scale horizontal gaps and 20*scale vertical inset. Anchor
    // this group once; anchoring each member separately collapses the columns.
    Ptr members[3]{};const TooltipClass* classes[3]{};Rect rects[3]{};
    int count=0,selected=-1;
    for(int id=0x1ec;id<=0x1ee;++id){
        Ptr d=dialog(id);const auto cls=tooltip_class(d);
        if(!item_column(id,cls)){if(id==0x1ec)return false;continue;}
        Rect r=d==self?requested:field<Rect>(d,0x50);
        if(!std::isfinite(r.w) || !std::isfinite(r.h) || r.w<=0 || r.h<=0){if(id==0x1ec)return false;continue;}
        if(d==self)selected=count;
        members[count]=d;classes[count]=cls;rects[count++]=r;
    }
    if(count<2 || selected<0)return false;
    Pin policy=tooltip_policy;policy.mode=policy.umode;policy.x=policy.ux;policy.y=policy.uy;
    if(policy.mode<0 || policy.mode==5)return false;  // native layout or hidden
    const double width=global<double>(UI_WIDTH),height=global<double>(UI_HEIGHT);
    const double s=global<double>(UI_SCALE),gap=5*s,inset=20*s;
    double extra=0,tallest=rects[0].h;
    for(int i=1;i<count;++i){extra+=gap+rects[i].w;tallest=std::max(tallest,rects[i].h+inset);}
    Rect primary=placed(policy,rects[0]);
    bool right=true;
    if(width>0 && primary.x+primary.w+extra>width){
        right=primary.x-extra<0 && width-primary.x-primary.w>=primary.x;
    }
    if(policy.clamp && width>0){
        const double group_width=primary.w+extra;
        double left=right?primary.x:primary.x-extra;
        left=std::max(0.0,std::min(width-group_width,left));
        primary.x=right?left:left+extra;
    }
    if(policy.clamp && height>0)primary.y=std::max(0.0,std::min(height-tallest,primary.y));
    rects[0]=primary;
    double edge=right?primary.x+primary.w:primary.x;
    for(int i=1;i<count;++i){
        rects[i].x=right?edge+gap:edge-gap-rects[i].w;
        rects[i].y=primary.y+inset;
        edge=right?rects[i].x+rects[i].w:rects[i].x;
    }
    // Call native setters directly: no re-entry, no stale object cache, and every
    // column is settled before the placement that caused this pass can render.
    tooltip_group_busy=true;
    for(int i=0;i<count;++i){
        auto original=tooltip_hooks[classes[i]-TOOLTIP_CLASSES].original;
        uintptr_t placed_result=original(members[i],&rects[i]);
        if(i==selected)result=placed_result;
    }
    tooltip_group_busy=false;
    return true;
}
uintptr_t tooltip_set_rect(Ptr self,const Rect* requested){
    const TooltipClass* cls=tooltip_class(self);
    if(!cls)return 0;  // only guarded class slots can call this function
    auto original=tooltip_hooks[cls-TOOLTIP_CLASSES].original;
    if(!tooltip_enabled || !requested || tooltip_group_busy)return original(self,requested);
    uintptr_t group_result=0;
    if(in_item_group(self,cls) && place_item_comparison(self,*requested,group_result)){
        ++tooltip_calls;return group_result;
    }
    if(place_map_tooltips(self,*requested,group_result)){
        ++tooltip_calls;return group_result;
    }
    Pin policy=tooltip_policy;policy.target=self;
    if(!cls->context){policy.mode=policy.umode;policy.x=policy.ux;policy.y=policy.uy;}
    ++tooltip_calls;
    Rect wanted=policy.mode<0?*requested:placed(policy,*requested);
    return original(self,&wanted);
}
bool tooltip_slot(void** slot,void* expected,void* replacement){
    if(*slot!=expected)return false;
    DWORD protection=0;
    if(!VirtualProtect(slot,sizeof(void*),PAGE_READWRITE,&protection))return false;
    *slot=replacement;
    DWORD ignored=0;VirtualProtect(slot,sizeof(void*),protection,&ignored);
    return true;
}
void release_tooltips(){
    tooltip_enabled=false;
    for(auto& h:tooltip_hooks){
        if(h.slot && tooltip_slot(h.slot,reinterpret_cast<void*>(&tooltip_set_rect),reinterpret_cast<void*>(h.original)))h={};
    }
    tooltip_policy=Pin{};
}
bool configure_tooltips(const Pin& policy){
    if(policy.wmode<0 && policy.umode<0){release_tooltips();return true;}
    // Lua repeats an unchanged policy on its hold pass. With every class slot
    // still ours, only a cursor-anchored tooltip needs re-placing (it follows
    // the mouse); the class checks and other re-placement ran when it changed.
    bool installed=tooltip_enabled;
    for(const auto& h:tooltip_hooks)installed=installed && h.slot && *h.slot==reinterpret_cast<void*>(&tooltip_set_rect);
    const Pin& p=tooltip_policy;
    if(installed && p.id==policy.id && p.wmode==policy.wmode && p.umode==policy.umode && p.x==policy.x && p.y==policy.y
       && p.ux==policy.ux && p.uy==policy.uy && p.clamp==policy.clamp){
        if(policy.wmode!=4 && policy.umode!=4)return true;
        for(int id=0x1ec;id<=0x1ef;++id){
            Ptr d=dialog(id);
            if(!tooltip_class(d) || !shown(d))continue;
            Rect current=field<Rect>(d,0x50);
            tooltip_set_rect(d,&current);
        }
        return true;
    }
    // Recheck the installed client's RTTI and original entry before any writes. A
    // changed class table is refused, rather than replacing another mod's hook.
    for(size_t i=0;i<TOOLTIP_CLASS_COUNT;++i){
        const auto& cls=TOOLTIP_CLASSES[i];
        auto vt=reinterpret_cast<void**>(game()+cls.vtable);
        auto locator=game()+cls.locator;
        auto type=game()+cls.type;
        if(!readable(vt-1,SET_RECT+2*sizeof(void*)) || vt[-1]!=locator || !readable(locator,20)
           || field<unsigned>(locator,0xc)!=cls.type || !readable(type+16,std::strlen(cls.name)+1)
           || std::strcmp(reinterpret_cast<const char*>(type+16),cls.name)
           || vt[SET_RECT/8]!=(tooltip_hooks[i].slot?reinterpret_cast<void*>(&tooltip_set_rect):game()+0x5ac890))return false;
    }
    for(size_t i=0;i<TOOLTIP_CLASS_COUNT;++i){
        auto& h=tooltip_hooks[i];if(h.slot)continue;
        auto slot=reinterpret_cast<void**>(game()+TOOLTIP_CLASSES[i].vtable+SET_RECT);
        h={slot,reinterpret_cast<SetRectFn>(*slot)};
        if(!tooltip_slot(slot,reinterpret_cast<void*>(h.original),reinterpret_cast<void*>(&tooltip_set_rect))){
            h={};release_tooltips();return false;
        }
    }
    tooltip_policy=policy;tooltip_enabled=true;
    // Also apply an option change to an already-visible tooltip (including alternate map slot 0x1ef).
    // New instances are caught by their class slot on their very first native placement.
    for(int id=0x1ec;id<=0x1ef;++id){
        Ptr d=dialog(id);
        if(!tooltip_class(d) || !shown(d))continue;
        Rect current=field<Rect>(d,0x50);
        tooltip_set_rect(d,&current);
    }
    return true;
}
// Whether the mouse is over a game window (not the world): any shown dialog that is not full-screen,
// not a tooltip and not the window being placed. Asked only when a tooltip is placed.
bool over_ui(Ptr self){
    double cx,cy;cursor_ui(cx,cy);
    double sw=global<double>(UI_WIDTH),sh=global<double>(UI_HEIGHT);
    for(int id=1;id<=int(PLUGIN_LAST);++id){
        Ptr d=dialog(id);
        if(!d || d==self || !shown(d) || tooltip_class(d))continue;
        const Rect& r=field<Rect>(d,0x50);
        if(r.w<8 || r.h<6 || r.w>=sw*.95 || r.h>=sh*.95)continue;
        if(cx<r.x || cx>r.x+r.w || cy<r.y || cy>r.y+r.h)continue;
        const char* name=method<const char*(*)(Ptr)>(d,0xa8)(d);
        if(name && readable(name,8) && !std::strncmp(name,"tooltip",7))continue;
        // Respect click-through regions, especially the spread-out start menu.
        if(method<HitTestFn>(d,HIT_TEST)(d,cx,cy,0,0))return true;
    }
    return false;
}
// Sparse native canvases take the mouse only over their pinned widgets, so the
// space between separated controls stays clickable in the world. Widgets retain
// their own native hover/click handlers (start menu, radar and subzone strip).
int start_hit_test(Ptr self,double x,double y,int a,int b){
    auto original=reinterpret_cast<HitTestFn>(own_table(self)->original[HIT_TEST/8]);
    int id=0;
    for(int i=1;i<=int(DIALOG_LIMIT) && !id;++i)if(gaps[i] && dialog(i)==self)id=i;
    if(!id)return original(self,x,y,a,b);
    for(int i=0;i<pin_count;++i){
        const Pin& p=pins[i];
        if(p.id!=id || !p.widget[0] || p.owner!=self || !pin_live(p)
           || !effectively_shown(p.target))continue;
        Rect r=screen_rect(p.target);
        if(x>=r.x && x<r.x+r.w && y>=r.y && y<r.y+r.h)return original(self,x,y,a,b);
    }
    return 0;
}
// One line through the chat box's own submit; false when the chat input is not the expected window.
bool chat_submit(const wchar_t* line){
    Ptr chat=dialog(int(CHAT_INPUT_ID));
    const char* name=chat?method<const char*(*)(Ptr)>(chat,0xa8)(chat):nullptr;
    if(!name || !readable(name,18) || std::strcmp(name,"chat_input_dialog"))return false;
    native<void(*)(Ptr,const wchar_t*)>(CHAT_SUBMIT)(chat,line);
    return true;
}
// Start-menu buttons of the interface: their commands, as the market-shortcut buttons run theirs.
using CommandFn=int(*)(Ptr,Ptr);
bool aion2_shortcut_command(const char* name);
bool save_file(const char* name,const char* data,size_t n);
void record_start_click(const char* name,const char* command,int rc){
    if(!name)return;
    const char* expect=command;
    if(!expect){
        if(!std::strcmp(name,"central_market_button"))expect="/privatewarehouse";
        else if(!std::strcmp(name,"season_pass_button"))expect="/seasonpass";
        else if(!std::strcmp(name,"companion_menu_button"))expect="/companions";
        else if(!std::strcmp(name,"journey_menu_button"))expect="/journey";
        else if(!std::strcmp(name,"wardrobe_menu_button"))expect="/wardrobe";
        else if(!std::strcmp(name,"item_shop") || !std::strcmp(name,"item_shop_gf") || !std::strcmp(name,"item_ingame_web_shop"))expect="/privatecashshop";
        else return;
    }
    const slash_names::List* list=slash_names::current.load(std::memory_order_acquire);
    const size_t n=list?list->names.size():0;
    const int known=(list && expect && expect[0]=='/')?(slash_names::known(*list,expect)?1:0):-1;
    const auto snap=addon_lifecycle::capture_snapshot();
    char buf[768]{};
    const int len=std::snprintf(buf,sizeof buf,
        "ver=%s\nbtn=%s\ncmd=%s\nrc=%d\naddons=%d\nslash=inst:%llu,list:%llu,stock:%llu,n:%zu,known:%d\n"
        "td=%llu,%llu,%llu,%llu\n"
        "gstate=%d\nchat_push=%d\ndrops=%llu\n"
        "addon=name:%s,lua:%d,q:%llu,tmr:%llu,dlgs:%llu,thr:0x%x,uiq:%llu,subs:%llu\n"
        "lc=%llu,%llu,%llu,%llu,%llu,%llu,%llu,%llu\n"
        "dlgsync=%llu,%llu,%llu,%llu,%llu,%llu,%llu,%llu\n"
        "last_err=%s\n",
        CORE_VERSION,name,expect?expect:"none",rc,snap.active_addons,
        static_cast<unsigned long long>(AetherfallSlashDiagnostics[0]),
        static_cast<unsigned long long>(AetherfallSlashDiagnostics[1]),
        static_cast<unsigned long long>(AetherfallSlashDiagnostics[2]),n,known,
        static_cast<unsigned long long>(AetherfallTeardownGuardDiagnostics[0]),
        static_cast<unsigned long long>(AetherfallTeardownGuardDiagnostics[1]),
        static_cast<unsigned long long>(AetherfallTeardownGuardDiagnostics[2]),
        static_cast<unsigned long long>(AetherfallTeardownGuardDiagnostics[3]),
        snap.gstate,snap.chat_push,static_cast<unsigned long long>(snap.push_drops),
        snap.addon_name[0]?snap.addon_name:"none",
        snap.lua_ok,static_cast<unsigned long long>(snap.q_sz),static_cast<unsigned long long>(snap.tmr_sz),
        static_cast<unsigned long long>(snap.dlgs),snap.thr_exit,
        static_cast<unsigned long long>(snap.ui_q),static_cast<unsigned long long>(snap.ev_subs),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonLifecycleDiagnostics[0]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonLifecycleDiagnostics[1]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonLifecycleDiagnostics[2]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonLifecycleDiagnostics[3]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonLifecycleDiagnostics[4]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonLifecycleDiagnostics[5]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonLifecycleDiagnostics[6]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonLifecycleDiagnostics[7]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonDialogsDiagnostics[0]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonDialogsDiagnostics[1]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonDialogsDiagnostics[2]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonDialogsDiagnostics[3]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonDialogsDiagnostics[4]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonDialogsDiagnostics[5]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonDialogsDiagnostics[6]),
        static_cast<unsigned long long>(addon_lifecycle::AetherfallAddonDialogsDiagnostics[7]),
        snap.last_err[0]?snap.last_err:"none");
    if(len>0)save_file("afui-start-diag.cfg",buf,size_t(std::min<int>(len,int(sizeof buf-1))));
}
int start_command(Ptr self,Ptr event){
    auto original=reinterpret_cast<CommandFn>(own_table(self)->original[START_COMMAND/8]);
    Ptr button=event?*static_cast<Ptr*>(event):nullptr;
    const char* name=button?method<const char*(*)(Ptr)>(button,0xa8)(button):nullptr;
    const char* command=nullptr;
    if(name && aion2_shortcut_command(name))return 1;
    if(name && !std::strcmp(name,"aetherfall_broker_button")){
        const bool ok=chat_submit(L"/say .broker");
        record_start_click(name,"/say .broker",ok?1:0);
        return 1;
    }
    if(name && !std::strcmp(name,"aetherfall_menu_button"))command="/afui";
    if(name && !std::strcmp(name,"aetherfall_codex_button"))command="/codex";
    if(!command){
        const int rc=original(self,event);
        record_start_click(name,nullptr,rc);
        return rc;
    }
    const int rc=native<int(*)(const char*)>(CHAT_COMMAND)(command);
    record_start_click(name,command,rc);
    return 1;
}
// A class vtable's length: consecutive readable entries that point into Game.dll, at most
// VTABLE_SLOTS. (Copying a fixed 8 KiB failed for classes whose vtable lies near the end of a
// memory region: the pin was refused and the window was only put back a tick later.)
size_t vtable_slots(void** vt){
    auto dos=reinterpret_cast<IMAGE_DOS_HEADER*>(game());
    auto nt=reinterpret_cast<IMAGE_NT_HEADERS64*>(game()+dos->e_lfanew);
    unsigned char* end=game()+nt->OptionalHeader.SizeOfImage;
    size_t n=0;
    for(;n<VTABLE_SLOTS;++n){
        if(!readable(vt+n,sizeof(void*)))break;
        auto v=static_cast<unsigned char*>(vt[n]);
        if((v<game() || v>=end) && !teardown_guard::is_guarded_slot(v))break;
    }
    return n;
}
int codex_command(Ptr,Ptr);
int hire_command(Ptr,Ptr);
int help_journal_event(Ptr,int,Ptr);
int help_journal_quest_event(Ptr,int,Ptr);
void help_journal_show(Ptr,uint64_t,int);
void help_journal_visible(Ptr,int);
void hire_show(Ptr,uint64_t,int);
void hire_hide(Ptr,uint64_t,int);
int asmo_body_detail_command(Ptr,Ptr);
int asmo_option_command(Ptr,Ptr);
void asmo_option_load(Ptr,int);
bool hook(Ptr d){
    if(Table* known=own_table(d)){
        if(!known->ready)hook_refusal="native class slot installation was refused";
        return known->ready;
    }
    void** vt=*static_cast<void***>(d);
    auto low=reinterpret_cast<unsigned char*>(vt);
    if(low<game() || !readable(vt-1,sizeof(void*))){hook_refusal="class table not in Game.dll";return false;}
    size_t slots=vtable_slots(vt);
    bool start=low==game()+START_VTABLE;
    // DlgNewMap / DlgTarget button commands for the Codex (loot_codex.h). A changed
    // native slot leaves the class with its other policies and without the Codex.
    bool codex=(low==game()+0xccfb88 || low==game()+0xce9ce8) && slots>START_COMMAND/8
        && vt[START_COMMAND/8]==game()+(low==game()+0xccfb88?0x7ef580:0x4ae9d0);
    // DlgPartyMatch: retain its native class identity and all stock commands.
    bool hire=low==game()+0xcd2ee8;
    // DlgQuestSummary: the help page's in-page buttons (help_journal.h); stock events pass through.
    bool helpJournal=low==game()+0xcd0e78 && slots>0x468/8 && vt[0x450/8]==game()+0x852d00 && vt[0xd0/8]==game()+0x5ac3e0
        && vt[0x468/8]==game()+0x852bb0;
    // DlgQuest (Q): its Collect reward claims a finished help request; stock events pass through.
    bool questJournal=low==game()+0xcd07b8 && slots>0x450/8 && vt[0x450/8]==game()+0x849c30;
    // DlgCreateCharBodyDetail (0x20C) & DlgGlobalOption (0xF8): Asmodian back mane toggle checkboxes.
    bool asmoBodyDetail=low==game()+0xc921b8 && slots>START_COMMAND/8 && vt[START_COMMAND/8]==game()+0x6ab9c0;
    bool asmoGlobalOpt=low==game()+0xca4c48 && slots>START_COMMAND/8 && vt[START_COMMAND/8]==game()+0x6f8650
        && vt[0x468/8]==game()+0x6fca60;
    if(hire && (slots<=START_COMMAND/8 || vt[START_COMMAND/8]!=game()+0x80f7f0
       || vt[0xd0/8]!=game()+0x5ac3e0 || vt[0xd8/8]!=game()+0x5ac4a0)){
        hook_refusal="Find Group native command/visibility slots changed";return false;
    }
    bool separated=low==game()+0xccee98 || low==game()+0xccf518;
    bool party=low==game()+PARTY_VTABLE && slots>PARTY_RECT_CHANGED/8
        && vt[PARTY_RECT_CHANGED/8]==game()+PARTY_NATIVE_LAYOUT;
    size_t adjust=anchor_adjust(low);
    if(table_count==TABLE_LIMIT){hook_refusal="too many window classes held";return false;}
    if(slots<=SET_RECT/8 || (start && slots<=START_COMMAND/8)){hook_refusal="class table too short";return false;}
    if(adjust && (slots<=ADJUST_RECT/8 || vt[ADJUST_RECT/8]!=game()+adjust)){
        hook_refusal="native frame anchor changed";return false;
    }
    if(separated && (slots<=HIT_TEST/8 || vt[HIT_TEST/8]!=game()+0x5af4a0)){
        hook_refusal="native minimap hit test changed";return false;
    }
    struct Redirect {size_t slot;void* replacement;};
    Redirect redirects[12]{};size_t count=0;
    auto add=[&](size_t slot,void* replacement){redirects[count++]={slot,replacement};};
    // Live tooltip classes place through the tooltip policy's own SetRect slot
    // (configure_tooltips). A backdrop or pin on one of them, e.g. a name-link
    // tooltip window, previously took that slot first; the policy then found an
    // unknown entry and refused every tooltip class, so no tooltip option applied.
    if(!tooltip_class(d))add(SET_RECT,reinterpret_cast<void*>(&pinned_set_rect));
    if(slots>DRAW_SKIN_ABSOLUTE/8 && vt[DRAW_SKIN/8]==game()+0x5aed00 && vt[DRAW_SKIN_ABSOLUTE/8]==game()+0x5aed90){
        add(DRAW_SKIN,reinterpret_cast<void*>(&backdrop_draw));
        add(DRAW_SKIN_ABSOLUTE,reinterpret_cast<void*>(&backdrop_draw_absolute));
    }
    if(slots>DRAW_SKIN_BYTES_ABSOLUTE/8 && vt[DRAW_SKIN_BYTES/8]==game()+0x5aee20 && vt[DRAW_SKIN_BYTES_ABSOLUTE/8]==game()+0x5aeee0){
        add(DRAW_SKIN_BYTES,reinterpret_cast<void*>(&backdrop_draw_bytes));
        add(DRAW_SKIN_BYTES_ABSOLUTE,reinterpret_cast<void*>(&backdrop_draw_bytes_absolute));
    }
    if(adjust)add(ADJUST_RECT,reinterpret_cast<void*>(&pinned_aura_adjust));
    if(party)add(PARTY_RECT_CHANGED,reinterpret_cast<void*>(&party_rect_changed));
    if(start || separated)add(HIT_TEST,reinterpret_cast<void*>(&start_hit_test));
    if(start)add(START_COMMAND,reinterpret_cast<void*>(&start_command));
    if(codex)add(START_COMMAND,reinterpret_cast<void*>(&codex_command));
    if(helpJournal){add(0x450,reinterpret_cast<void*>(&help_journal_event));add(0xd0,reinterpret_cast<void*>(&help_journal_show));
        add(0x468,reinterpret_cast<void*>(&help_journal_visible));}
    if(questJournal)add(0x450,reinterpret_cast<void*>(&help_journal_quest_event));
    if(hire){
        add(START_COMMAND,reinterpret_cast<void*>(&hire_command));
        add(0xd0,reinterpret_cast<void*>(&hire_show));
        add(0xd8,reinterpret_cast<void*>(&hire_hide));
    }
    if(asmoBodyDetail)add(START_COMMAND,reinterpret_cast<void*>(&asmo_body_detail_command));
    if(asmoGlobalOpt){
        add(START_COMMAND,reinterpret_cast<void*>(&asmo_option_command));
        add(0x468,reinterpret_cast<void*>(&asmo_option_load));
    }
    Table* t=&tables[table_count];
    *t=Table{};t->native=vt;t->slots=slots;t->copy[0]=vt[-1];
    std::memcpy(t->copy+1,vt,slots*sizeof(void*));t->original=t->copy+1;
    size_t bucket=table_bucket(vt);t->next=table_buckets[bucket];
    table_buckets[bucket]=++table_count;
    // Publish saved native delegates before routing any slot to the bridge.
    // Installation and policy updates occur on the native UI thread.
    for(size_t i=0;i<count;++i){
        const auto& r=redirects[i];
        if(!tooltip_slot(vt+r.slot/8,t->original[r.slot/8],r.replacement)){
            bool restored=true;
            while(i){const auto& prior=redirects[--i];
                if(!tooltip_slot(vt+prior.slot/8,prior.replacement,t->original[prior.slot/8]))restored=false;
            }
            if(restored){table_buckets[bucket]=t->next;--table_count;*t=Table{};}
            hook_refusal="native class slot changed or is not writable";return false;
        }
    }
    t->ready=true;
    return true;
}
// Native class slots stay routed while the bridge is loaded. No selected policy
// means native pass-through, including new objects of the same class. Releasing
// a policy never changes an object's identity or writes into a retired object.
#include "event_assistant.h"
#include "loot_codex.h"
#include "lfg_hire.h"
#include "help_journal.h"
#include "companion_identity.h"
std::wstring win32_long_path(std::wstring path);
#include "login_bgm.h"
#include "asmodian_custom.h"
#include "bust_physics.h"
#include "bust_slider.h"

ULONGLONG codex_view_until=0;
extern "C" __declspec(dllexport) bool AetherfallTakeCodexView(){
    bool wanted=codex_view_until && GetTickCount64()<codex_view_until;
    codex_view_until=0;
    return wanted;
}

void unhook(Ptr d){
    (void)d;
}
// A dialog's children: std::list at +0x2a0 (node: next, prev, widget at +0x10), as find (+0x338) walks it.
Ptr child(Ptr parent,int n){
    if(!parent || n<1)return nullptr;
    auto head=field<unsigned char*>(parent,0x2a0);
    if(!head || !readable(head,0x18))return nullptr;
    auto node=*reinterpret_cast<unsigned char**>(head);
    for(int i=1;node && node!=head && i<=2048;++i,node=*reinterpret_cast<unsigned char**>(node)){
        if(!readable(node,0x18))return nullptr;
        if(i==n)return *reinterpret_cast<Ptr*>(node+0x10);
    }
    return nullptr;
}
// DlgParty's post-SetRect delegate places its six native aura windows. The
// selection is already a native child. Move the passive overlay container here
// as well, so the next paint uses the same party origin for all three.
struct PartyOverlay { int canvasId,childIndex; Ptr canvas; Ptr rows; };
PartyOverlay party_overlay{};
void place_party_overlay(Ptr party){
    const auto& overlay=party_overlay;
    if(dialog(overlay.canvasId)!=overlay.canvas || child(overlay.canvas,overlay.childIndex)!=overlay.rows)return;
    const Rect r=local_rect(overlay.rows,screen_rect(party));
    if(std::memcmp(&field<Rect>(overlay.rows,0x50),&r,sizeof r))
        method<void(*)(Ptr,const Rect*)>(overlay.rows,SET_RECT)(overlay.rows,&r);
}
void party_rect_changed(Ptr self,const Rect* previous){
    using Changed=void(*)(Ptr,const Rect*);
    reinterpret_cast<Changed>(own_table(self)->original[PARTY_RECT_CHANGED/8])(self,previous);
    if(!party_overlay.canvas || !previous || dialog(PARTY_DIALOG)!=self)return;
    if(std::memcmp(&field<Rect>(self,0x50),previous,sizeof(Rect)))place_party_overlay(self);
}
bool set_party_overlay(bool on,bool refresh=false){
    if(on && refresh){
        Ptr party=dialog(PARTY_DIALOG);
        Table* table=party?own_table(party):nullptr;
        if(!party || !table || !table->ready ||
           table->original[PARTY_RECT_CHANGED/8]!=game()+PARTY_NATIVE_LAYOUT ||
           !party_overlay.canvas || dialog(party_overlay.canvasId)!=party_overlay.canvas ||
           child(party_overlay.canvas,party_overlay.childIndex)!=party_overlay.rows)return false;
        // Native 0x807710 always reads the six actual row rectangles and places their auras,
        // even when previous==current. Run once after a changed row-size batch, never per tick.
        // Use the saved original delegate, not a synthetic SetRect or a second layout owner.
        Rect previous=field<Rect>(party,0x50);
        reinterpret_cast<void(*)(Ptr,const Rect*)>(table->original[PARTY_RECT_CHANGED/8])(party,&previous);
        place_party_overlay(party);
        return true;
    }
    party_overlay={};
    if(!on)return true;
    Ptr party=dialog(PARTY_DIALOG);
    if(!party || *static_cast<void***>(party)!=reinterpret_cast<void**>(game()+PARTY_VTABLE))return false;
    auto table=own_table(party);
    void* current=table && table->ready?table->original[PARTY_RECT_CHANGED/8]:
        (*static_cast<void***>(party))[PARTY_RECT_CHANGED/8];
    if(current!=game()+PARTY_NATIVE_LAYOUT)return false;
    for(int id=0x20e;id<=int(PLUGIN_LAST);++id){
        if(!is_plugin_dialog_slot(id))continue;
        Ptr canvas=dialog(id);
        const char* name=canvas?method<const char*(*)(Ptr)>(canvas,0xa8)(canvas):nullptr;
        if(!name || std::strcmp(name,"AFHFrames"))continue;
        Ptr rows=widget(id,"AFHFParty",CONTAINER);
        if(!rows || !hook(party))return false;
        for(int index=1;Ptr node=child(canvas,index);++index){
            if(node!=rows)continue;
            party_overlay={id,index,canvas,rows};
            place_party_overlay(party);
            return true;
        }
        return false;
    }
    return false;
}
// Widget by name, or "#n" (the dialog's n-th child: unnamed containers such as an action bar's),
// or "#n/name" (a named widget inside that child).
Ptr pin_target(int id,const char* name,int type){
    if(!*name)return dialog(id);
    return widget(id,name,type);
}
bool pin_live(const Pin& p){
    // Class slots also receive newly constructed/reused objects during logout.
    // A matching target address alone does not establish that its saved owner
    // still exists. Check the native slot before dereferencing either retained
    // pointer, then require both original classes and the current widget path.
    // In particular, never call screen_rect on the retired owner's heap data.
    if(!p.owner || dialog(p.id)!=p.owner || !p.owner_class || !p.native_class)return false;
    if(!readable(p.owner,sizeof(void*)) || *static_cast<void***>(p.owner)!=p.owner_class)return false;
    if(!readable(p.target,sizeof(void*)) || *static_cast<void***>(p.target)!=p.native_class)return false;
    return pin_target(p.id,p.widget,p.type)==p.target;
}
// Class hooks remain native pass-through after a policy is removed. Retiring a
// pin needs no lookup or access to an object the client may already have deleted.
void unpin(int index){
    pins[index]=pins[--pin_count];
}
// Stock rects. A size or off-screen pin leaves a native rect that nothing puts back by itself, and the
// interface's Lua restarts on a re-login while the dialogs and this bridge live on. Seen in game: each
// re-login measured frames an earlier session had left resized, so a 107% target was 1.07^4 after three.
// The local rect an object had before its first such pin is kept here, beyond the pin, with the UI scale
// it was read at. pinrestore(id) puts those back, so a new session measures the game's own sizes.
struct Stock { Pin key; Rect rect; double scale; bool spot; };
Stock stocks[PIN_LIMIT];int stock_count=0;
void remember_stock(const Pin& p){
    if(!(p.w>0 && p.h>0) && p.mode!=5)return;
    double s=global<double>(UI_SCALE);if(!(s>0))return;
    bool spot=p.widget[0] && p.mode!=7;  // this pin also moves the widget
    Stock* e=nullptr;
    for(int i=0;i<stock_count && !e;++i)if(stocks[i].key.id==p.id && !std::strcmp(stocks[i].key.widget,p.widget))e=&stocks[i];
    if(e && e->key.target==p.target && e->key.native_class==p.native_class && e->key.owner==p.owner){
        e->key=p;e->spot=e->spot || spot;return;  // the same object: its first rect stays
    }
    if(!e){if(stock_count==PIN_LIMIT)return;e=&stocks[stock_count++];}
    *e=Stock{p,field<Rect>(p.target,0x50),s,spot};
}
// Widgets first, then the dialog, as the interface restores them itself. A widget's size or off-screen
// pin is dropped; the dialog's pin keeps its spot and stops sizing. Objects the game has since deleted
// or recreated are only forgotten. Returns how many rects changed.
int restore_stock(int id){
    double s=global<double>(UI_SCALE);int restored=0;
    for(int pass=0;pass<2;++pass)for(int i=0;i<stock_count;++i){
        if(stocks[i].key.id!=id || (stocks[i].key.widget[0]==0)!=(pass==1))continue;
        Stock entry=stocks[i];stocks[i].key.id=0;
        if(!(s>0) || !pin_live(entry.key))continue;
        if(Pin* p=find_pin(id,entry.key.widget))if(p->target==entry.key.target){
            if(entry.key.widget[0])unpin(int(p-pins));else p->w=p->h=0;
        }
        Rect now=field<Rect>(entry.key.target,0x50),want=entry.rect;
        if(entry.scale!=s){double f=s/entry.scale;want.x*=f;want.y*=f;want.w*=f;want.h*=f;}
        if(!entry.spot){want.x=now.x;want.y=now.y;}
        if(std::memcmp(&now,&want,sizeof want)){
            method<void(*)(Ptr,const Rect*)>(entry.key.target,SET_RECT)(entry.key.target,&want);++restored;
        }
    }
    int kept=0;
    for(int i=0;i<stock_count;++i)if(stocks[i].key.id)stocks[kept++]=stocks[i];
    stock_count=kept;
    return restored;
}
int kind_type(const char* kind){
    if(!kind || is_kind(kind,"itemview"))return ITEMVIEW;
    if(is_kind(kind,"any"))return 0;  // "#n": the child itself
    if(is_kind(kind,"static"))return STATIC;
    if(is_kind(kind,"image"))return 0x2021;
    if(is_kind(kind,"button"))return BUTTON;
    if(is_kind(kind,"container"))return CONTAINER;
    if(is_kind(kind,"flygauge"))return FLYGAUGE;
    if(is_kind(kind,"gauge"))return GAUGE;
    return -1;
}
int kind_arg(Ptr L,int index){
    Value* value=arg(L,index);
    if(value && value->tt==3){
        double n=value->v.n;
        return std::isfinite(n) && n>=0x2000 && n<=0x2100 && n==std::floor(n)?int(n):-1;
    }
    return kind_type(text(L,index));
}

// Callers select backdrop layers from the native catalogue. The setting is a
// render multiplier, not a write to the native widget's transient skin colour.
bool backdrop_background(Ptr w){
    if(!w || !readable(w,0x2a8))return false;
    int type=method<int(*)(Ptr)>(w,0x10)(w);
    if(type==BUTTON || type==ITEMVIEW || type==FLYGAUGE)return false;
    const char* name=method<const char*(*)(Ptr)>(w,0xa8)(w);
    if(!name || !readable(name,1))return false;
    size_t size=0;while(size<128 && readable(name+size,1) && name[size])++size;
    if(size==128)return false;
    return !std::strcmp(name,"bg") || !std::strcmp(name,"background") || !std::strcmp(name,"backdrop")
        || !std::strncmp(name,"bg_",3) || (size>=3 && !std::strcmp(name+size-3,"_bg"))
        || std::strstr(name,"_bg_") || (size>=11 && !std::strcmp(name+size-11,"_background"));
}
#include "aion2_atlas.h"
#include "aion2_shortcuts.h"
#include "backdrops.h"

bool is(const char* a,const char* b){return !std::strcmp(a,b);}

std::wstring win32_long_path(std::wstring path){
    if(path.size()<MAX_PATH-12 || path.rfind(L"\\\\?\\",0)==0)return path;
    std::replace(path.begin(),path.end(),L'/',L'\\');
    if(path.rfind(L"\\\\",0)==0)return L"\\\\?\\UNC\\"+path.substr(2);
    return L"\\\\?\\"+path;
}

// Interface files: <client>/Mods/AetherfallUI/<name>, name [A-Za-z0-9_.-] ending in
// .cfg (settings, read and written) or exactly state.json (launcher state, read only).
// Uses 32,768-wchar buffers and \\?\ extended prefixes so installs >= 183 chars do not silently drop saves.
bool mod_file(const char* name,bool writing,std::wstring& path){
    if(!name)return false;
    size_t len=std::strlen(name);
    bool settings=len>=5 && len<=80 && !std::strcmp(name+len-4,".cfg");
    if(!(settings || (!writing && !std::strcmp(name,"state.json"))) || name[0]=='.' || std::strstr(name,".."))return false;
    for(size_t i=0;i<len;++i){
        char c=name[i];
        if(!((c>='a' && c<='z') || (c>='A' && c<='Z') || (c>='0' && c<='9') || c=='-' || c=='_' || c=='.'))return false;
    }
    std::wstring folder(32768,L'\0');
    DWORD got=GetModuleFileNameW(reinterpret_cast<HMODULE>(image),folder.data(),DWORD(folder.size()));
    if(!got || got>=folder.size())return false;
    folder.resize(got);
    for(int up=0;up<2;++up){size_t cut=folder.find_last_of(L"\\/");if(cut==std::wstring::npos)return false;folder.resize(cut);}  // <client>\bin64\Game.dll
    const std::wstring manifest=win32_long_path(folder+L"\\Mods\\AetherfallUI\\manifest.json");
    if(GetFileAttributesW(manifest.c_str())==INVALID_FILE_ATTRIBUTES)return false;
    std::wstring wname(name,name+len);  // already verified ASCII subset above
    path=win32_long_path(folder+L"\\Mods\\AetherfallUI\\"+wname);
    return true;
}

// Small bounded interface files only; reject a truncated read.
template<size_t capacity>
bool read_mod_file(const char* name,char (&buffer)[capacity],DWORD& got){
    std::wstring path;
    if(!mod_file(name,false,path))return false;
    HANDLE f=CreateFileW(path.c_str(),GENERIC_READ,FILE_SHARE_READ|FILE_SHARE_WRITE,nullptr,OPEN_EXISTING,FILE_ATTRIBUTE_NORMAL,nullptr);
    if(f==INVALID_HANDLE_VALUE)return false;
    bool ok=ReadFile(f,buffer,sizeof buffer,&got,nullptr)!=0;
    LARGE_INTEGER size{};
    ok=ok && GetFileSizeEx(f,&size) && size.QuadPart==got;
    CloseHandle(f);
    return ok;
}
int read_file(Ptr L,const char* name){
    static char buffer[65536];
    DWORD got=0;
    return read_mod_file(name,buffer,got)?push(L,buffer,size_t(got)):nil(L);
}

// At most 32 KiB, written to a temporary file and moved over the old one.
bool save_file(const char* name,const char* data,size_t n){
    if(!data || n>32768)return false;
    std::wstring target;
    if(!mod_file(name,true,target))return false;
    const std::wstring temporary=win32_long_path(target+L".tmp");
    HANDLE f=CreateFileW(temporary.c_str(),GENERIC_WRITE,0,nullptr,CREATE_ALWAYS,FILE_ATTRIBUTE_NORMAL,nullptr);
    if(f==INVALID_HANDLE_VALUE)return false;
    DWORD written=0;
    bool ok=WriteFile(f,data,DWORD(n),&written,nullptr) && written==n && FlushFileBuffers(f);
    CloseHandle(f);
    if(ok)ok=MoveFileExW(temporary.c_str(),target.c_str(),MOVEFILE_REPLACE_EXISTING|MOVEFILE_WRITE_THROUGH)!=0;
    if(!ok)DeleteFileW(temporary.c_str());
    return ok;
}

#include "aion2_lobby.h"
#include "camera_turn.h"
#include "plugin_dialogs.h"
#include "native_keymap.h"
#include "action_interact.h"
#include "quest_dialog.h"
#include "mixed_race_ack.h"
#include "weapon_plus_fx.h"

void purge_plugin_slot(int slot,const char*){
    if(slot<=0 || slot>int(DIALOG_LIMIT))return;
    gaps[slot]=false;
    for(int i=0;i<pin_count;){
        if(pins[i].id==slot)unpin(i);
        else ++i;
    }
    for(int i=0;i<stock_count;){
        if(stocks[i].key.id==slot)stocks[i]=stocks[--stock_count];
        else ++i;
    }
    purge_dialog_slot(slot);
    quest_dialog::clear_ui_latches();
}

int dispatch(Ptr L){
    const char* cmd=text(L,1);
    if(cmd && !std::strcmp(cmd,"codex"))return codex::ui(L);
    if(!cmd || is(cmd,"version")){
        char version[64];std::snprintf(version,sizeof version,"AetherfallCore %s",CORE_VERSION);
        push(L,1.0);return 1+push(L,version);  // protocol version, installed build
    }
    if(is(cmd,"modtext")){
        // The launcher passes the composed, owned catalog to this process only (shared reader).
        static const auto data=mod_text::read_catalog();
        return data.empty()?nil(L):push(L,data.data(),data.size());
    }
    if(is(cmd,"money")){long long k=kinah();return k<0?nil(L):push(L,double(k));}
    if(is(cmd,"cameradragfix"))return boolean(L,camera_turn_fix::is_enabled());
    if(is(cmd,"setcameradragfix")){
        Value* v=arg(L,2);
        if(!v)return boolean(L,false);
        const bool on=v->tt==1?v->v.b!=0:v->tt==3?v->v.n!=0:false;
        return boolean(L,camera_turn_fix::set_enabled(on));
    }
    if(is(cmd,"actioninteract"))return action_interact::query_options(L);
    if(is(cmd,"setactioninteract")){
        const char* key=text(L,2);Value* v=arg(L,3);
        if(!key || !v)return boolean(L,false);
        const bool on=v->tt==1?v->v.b!=0:v->tt==3?v->v.n!=0:false;
        return boolean(L,action_interact::set_option(key,on));
    }
    if(is(cmd,"interactprompt"))return action_interact::query_prompt(L);
    if(is(cmd,"botbinds")){
        const auto s=native_keymap::logic::format_bot_binds(native_keymap::read_live());
        return push(L,s.data(),s.size());
    }
    if(is(cmd,"pluginslots")){
        push(L,double(plugin_dialogs::TOTAL_SLOTS));
        push(L,double(plugin_dialogs::installed?1:0));
        return 2;
    }
    if(is(cmd,"pluginslotstats")){
        const auto s=plugin_dialogs::slot_stats();
        push(L,double(s.used));
        push(L,double(s.total));
        push(L,double(s.free));
        push(L,double(s.destroyed));
        return 4;
    }
    if(is(cmd,"destroydialog")){
        return boolean(L,plugin_dialogs::queue_destroy(text(L,2)));
    }
    if(is(cmd,"initaddon")){
        const bool ready=plugin_dialogs::request_init(text(L,2));
        return push(L,ready?"1":"0",1);
    }
    if(is(cmd,"camerasetting") || is(cmd,"setcamerasetting")){
        auto setting=camera_setting(text(L,2));
        Ptr value=setting?camera_variable(*setting):nullptr;
        if(is(cmd,"setcamerasetting")){
            Value* requested=arg(L,3);
            return boolean(L,value && requested && requested->tt==3 && set_camera_setting(*setting,value,requested->v.n));
        }
        if(!value)return nil(L);
        push(L,double(field<float>(value,0xbc)));
        return 1+push(L,double(setting->overridden?setting->original_float:field<float>(value,0xbc)));
    }
    if(is(cmd,"exp")){
        push(L,double(global<long long>(EXP_CURRENT)));push(L,double(global<long long>(EXP_MAX)));
        push(L,double(global<long long>(EXP_RECOVERABLE)));push(L,double(global<long long>(REPOSE_CURRENT)));
        return 4+push(L,double(global<long long>(REPOSE_MAX)));
    }
    if(is(cmd,"fps")){
        Ptr system=global<Ptr>(SYSTEM);if(!system)return nil(L);
        Ptr timer=method<Ptr(*)(Ptr)>(system,0x130)(system);if(!timer)return nil(L);
        float fps=method<float(*)(Ptr)>(timer,0x38)(timer);
        return std::isfinite(fps) && fps>=0 && fps<10000?push(L,double(fps)):nil(L);
    }
    if(is(cmd,"auras")){
        const Aura* list=nullptr;int count=aura_list(text(L,2),list);
        return count<0?nil(L):push(L,double(count));
    }
    if(is(cmd,"aura")){
        const Aura* list=nullptr;int count=aura_list(text(L,2),list),i=int(number(L,3,0));
        if(i<1 || i>count)return nil(L);
        const Aura& a=list[i-1];
        push(L,double(a.skill));push(L,skill_name(a.skill));push(L,double(a.level));push(L,double(a.slot));
        // Native UI 0x57f620 reads effect +0xc directly for its remaining-ms
        // label (0x4f71a0). This is not a GetTickCount deadline or a duration
        // received at first observation. The 18-byte record has no total duration.
        if(a.time>0)push(L,double(a.time)/1000.0);else nil(L);
        nil(L);  // original total duration is unavailable; never synthesize it
        push(L,double(a.time));push(L,double(a.first));return 8+push(L,a.time>0?2.0:0.0);
    }
    if(is(cmd,"aurastate")){
        const char* unit=text(L,2);
        if(unit && !std::strcmp(unit,"party")){
            const char* name=text(L,3);
            if(name && *name){
                int mask=unit_class::party_aura_mask(name);
                return mask<0?nil(L):push(L,double(mask));
            }
            char buf[2048];size_t n=unit_class::party_aura_states(buf,sizeof buf);
            return push(L,buf,n);
        }
        const Aura* list=nullptr;int count=aura_list(unit,list);
        return count<0?nil(L):push(L,double(unit_class::aura_mask(list,count)));
    }
    if(is(cmd,"playerid")){
        // Native actor identity is +0x30 (also copied by target-record 0x17bf2f).
        Ptr p=global<Ptr>(PLAYER);
        return p && readable(p,0x34)?push(L,double(field<int>(p,0x30))):nil(L);
    }
    if(is(cmd,"unitclass")){
        // unitclass('player'|'target'|'targettarget') or unitclass('party', name): class ID 0..16 and its
        // native STR_CLASS_NAME_* text; nil for NPCs, objects and unknown members (unit_class.h).
        const char* unit=text(L,2);int c=unit_class::NONE;
        if(unit && !std::strcmp(unit,"party"))c=unit_class::of_member(text(L,3));
        else if(unit && !std::strcmp(unit,"player")){
            Ptr p=global<Ptr>(PLAYER);
            // PLAYER is a plain record (0x2e60 bytes, built by 0x4413f0) with no class table: 1.3.22 called
            // +0x248 on it, which ran an unrelated function. Resolve the player's own object ID (+0x30, as
            // "playerid") through the same verified entity route as a target.
            if(p && readable(p,0x34))c=unit_class::of_object(field<int>(p,0x30));
        }else if(unit_record(unit))c=unit_class::of_object(field<int>(record,0));
        if(c<0 || c>=unit_class::NONE)return nil(L);
        push(L,double(c));return 1+push(L,localized(unit_class::name_id(c)));
    }
    if(is(cmd,"unit")){
        if(!unit_record(text(L,2)))return nil(L);
        push(L,double(field<int>(record,0)));push(L,reinterpret_cast<const wchar_t*>(record+4),64);
        push(L,double(field<int>(record,0x84)));push(L,double(field<int>(record,0x88)));push(L,double(field<int>(record,0x8c)));
        push(L,double(field<int>(record,0x94)));return 6+push(L,double(field<int>(record,0x98)));
    }
    if(is(cmd,"rect")){
        // Absolute native rectangle in screen pixels (+0x50 x,y,w,h); widget optional.
        int id=int(number(L,2,0));int type=kind_arg(L,4);
        Ptr d=dialog(id);
        Ptr w=text(L,3)?widget(id,text(L,3),type):d;
        if(!w || !d)return nil(L);
        Rect r=screen_rect(w);
        push(L,r.x);push(L,r.y);push(L,r.w);push(L,r.h);
        return 4+boolean(L,effectively_shown(d) && effectively_shown(w));
    }
    if(is(cmd,"hireterms"))return boolean(L,hire_terms::poll());
    if(is(cmd,"identity"))return companion_identity::query(L,text(L,2));
    if(is(cmd,"event"))return event_assistant::query(L);
    if(is(cmd,"portrait")){
        // A numeric source is the expected current target object ID, never a template ID or name.
        // String sources retain the existing cached companion look for party portraits.
        bool numeric=arg(L,4) && arg(L,4)->tt==3;
        const char* name=text(L,4);
        bool create=numeric || (name && *name);
        Ptr host=widget(int(number(L,2,0)),text(L,3),portrait_view::HOST_TYPE);
        int error=0;Ptr view=portrait_view::get(host,create,error);
        if(!view){
            if(!create && !error)return boolean(L,true);
            boolean(L,false);return 1+push(L,double(error));
        }
        if(numeric){
            double id=number(L,4);
            // -1 is the player's own body (core 1.3.23), any other number the selected object's ID.
            // Second result on failure: target_portrait::Result, or 9 for an invalid ID (frame report only).
            int why=id==-1 ? target_portrait::show_self(view)
                : std::isfinite(id) && id>0 && id<=2147483647 && id==std::floor(id)
                ? target_portrait::show(view,int(id)) : 9;
            if(why==target_portrait::READY)return boolean(L,true);
            native<void(*)(Ptr)>(VIEW3D_CLEAR)(view);
            boolean(L,false);
            return 1+push(L,double(why));
        }
        if(!name || !*name){native<void(*)(Ptr)>(VIEW3D_CLEAR)(view);return boolean(L,true);}
        // Party portraits prefer the live spawned character (validated look + real visible gear)
        // via PARTY_RECORD's object ID, falling back to normalized cached server look when out of range.
        // Optional arg 5 (liveOnly): upgrade check for an existing fallback portrait without rebuilding it.
        bool live_only=arg(L,5) && arg(L,5)->tt==1 && arg(L,5)->v.b!=0;
        int member_id=0,member_cls=unit_class::NONE;
        if(unit_class::member_info(name,member_id,member_cls) && member_id>0 &&
           target_portrait::show_object(view,member_id)==target_portrait::READY){
            return boolean(L,true);
        }
        if(live_only)return boolean(L,false);
        int model=0;std::array<uint8_t,0x60> body;
        if(!companion_identity::look(name,model,body)){boolean(L,false);return 1+push(L,double(target_portrait::NO_MODEL));}
        target_portrait::normalize_look(model,member_cls,body);
        native<void(*)(Ptr,int,float,const uint8_t*)>(VIEW3D_MODEL)(view,model,1.0f,body.data());
        if(!field<Ptr>(view,0x470) && !field<Ptr>(view,0x478)){
            native<void(*)(Ptr)>(VIEW3D_CLEAR)(view);
            boolean(L,false);return 1+push(L,double(target_portrait::MESH_NOT_BUILT));
        }
        boolean(L,true);return 1+push(L,1.0);  // 2nd result 1 = out-of-range fallback look (eligible for live upgrade)
    }
    if(is(cmd,"helpview")){help_view_until=GetTickCount64()+30000;return boolean(L,true);}
    if(is(cmd,"codexview")){codex_view_until=GetTickCount64()+30000;return boolean(L,true);}
    if(is(cmd,"slashes"))return boolean(L,slash_names::publish(text(L,2),text_length(L,2),L,find_addon_name_by_lua(L)));
    if(is(cmd,"widget")){
        // Read one live node (optionally its nth child), without opening windows,
        // invoking layout/painting, or retaining object pointers between calls.
        int id=int(number(L,2,0));Ptr owner=dialog(id);
        Ptr w=resolve_widget(owner,text(L,3)?text(L,3):"",0);
        if(arg(L,4) && arg(L,4)->tt==3){
            double index=number(L,4,0);
            if(!std::isfinite(index) || index<1 || index>2048 || index!=std::floor(index))return nil(L);
            w=child(w,int(index));
        }
        if(!w || !readable(w,0x2a8))return nil(L);
        const char* name=method<const char*(*)(Ptr)>(w,0xa8)(w);
        push(L,name?name:"");push(L,double(method<int(*)(Ptr)>(w,0x10)(w)));
        push(L,double(method<int(*)(Ptr)>(w,0xb8)(w)));
        Rect local=field<Rect>(w,0x50),screen=screen_rect(w);
        push(L,local.x);push(L,local.y);push(L,local.w);push(L,local.h);
        push(L,screen.x);push(L,screen.y);push(L,screen.w);push(L,screen.h);
        return 11+boolean(L,effectively_shown(w));
    }
    if(is(cmd,"scale")){
        double scale=global<double>(UI_SCALE),width=global<double>(UI_WIDTH),height=global<double>(UI_HEIGHT);
        push(L,scale);push(L,width);return 2+push(L,height);
    }
    if(is(cmd,"skill"))return push(L,skill_name(int(number(L,2,0))));
    if(is(cmd,"shown"))return boolean(L,shown(dialog(int(number(L,2,0)))));
    if(is(cmd,"dialog")){
        // Native dialog by type id: layout name, absolute pixel rect, shown.
        Ptr d=dialog(int(number(L,2,0)));if(!d)return nil(L);
        const char* name=method<const char*(*)(Ptr)>(d,0xa8)(d);
        push(L,name && readable(name,1)?name:"");
        Rect r=screen_rect(d);
        push(L,r.x);push(L,r.y);push(L,r.w);push(L,r.h);
        int flags=method<int(*)(Ptr)>(d,0xb8)(d);
        boolean(L,(flags&1)!=0);
        auto vt=reinterpret_cast<uintptr_t>(*static_cast<void**>(d));
        if(Table* t=own_table(d))vt=reinterpret_cast<uintptr_t>(t->native);
        push(L,double(vt-reinterpret_cast<uintptr_t>(game())));  // class (vtable RVA)
        push(L,double(reinterpret_cast<uintptr_t>(d)));  // instance identity, never persisted
        return 8+push(L,double(flags));  // native flags: movable is 0x8
    }
    if(is(cmd,"popupowner")){
        // UIPopupMenu::Init (536020) stores its owner's native dialog type
        // at +458; GetOwner (4b0900) resolves that through the dialog table.
        // Read only: no creation, placement, hooks or retained pointers.
        Ptr d=dialog(int(number(L,2,0)));if(!d || !readable(d,0x45c))return nil(L);
        void** vt=*static_cast<void***>(d);if(Table* t=own_table(d))vt=t->native;
        if(reinterpret_cast<unsigned char*>(vt)!=game()+0xc4ada8
           || vt[0x530/8]!=game()+0x4b0900)return nil(L);
        int owner=field<int>(d,0x458);
        return owner>0 && owner<=int(DIALOG_LIMIT) && dialog(owner)?push(L,double(owner)):nil(L);
    }
    if(is(cmd,"move")){
        // Interface placement of a native dialog: top-left in pixels, size kept
        // unless given. Same native SetRect (vtable +0x1a8) the engine uses.
        Ptr d=dialog(int(number(L,2,0)));Value* x=arg(L,3);Value* y=arg(L,4);
        if(!d || !x || !y || x->tt!=3 || y->tt!=3)return boolean(L,false);
        Rect r{x->v.n,y->v.n,number(L,5,field<double>(d,0x60)),number(L,6,field<double>(d,0x68))};
        // Target auras use a native 0x0 canvas; its child itemviews supply the
        // visible bounds. Moving that canvas must preserve its zero size.
        if(!std::isfinite(r.x) || !std::isfinite(r.y) || !std::isfinite(r.w) || !std::isfinite(r.h)
           || r.w<0 || r.h<0 || r.w>16384 || r.h>16384)return boolean(L,false);
        if(Pin* p=find_pin(int(number(L,2,0)),""))if(p->mode==0){p->x=r.x;p->y=r.y;}  // a dragged pinned window keeps its new spot
        r=local_rect(d,r);
        if(std::memcmp(&field<Rect>(d,0x50),&r,sizeof r))method<void(*)(Ptr,const Rect*)>(d,0x1a8)(d,&r);
        return boolean(L,true);
    }
    if(is(cmd,"partyframes")){
        Value* on=arg(L,2);Value* refresh=arg(L,3);
        return boolean(L,on && on->tt==1 && set_party_overlay(on->v.b!=0,refresh && refresh->tt==1 && refresh->v.b!=0));
    }
    if(is(cmd,"backdrop")){
        double a=number(L,3,-1);
        if(!std::isfinite(a) || a<0 || a>1)return boolean(L,false);
        int budget=2048;
        Value* recursive=arg(L,6);
        return boolean(L,backdrop(int(number(L,2,0)),text(L,4)?text(L,4):"",kind_arg(L,5),float(a),0,budget,recursive && recursive->tt==1 && recursive->v.b));
    }
    if(is(cmd,"aion2atlas")){
        const double theme=number(L,2,-1);
        if(theme< -2 || theme>=aion2_atlas::THEME_COUNT || !std::isfinite(theme) || theme!=std::floor(theme))
            return boolean(L,false);
        if(theme<0)clear_opening_motions();
        return boolean(L,theme==-2?aion2_lobby::leave_world():aion2_lobby::apply_profile(int(theme)));
    }
    if(is(cmd,"aion2status")){
        aion2_lobby::sync_aion2_diagnostics();
        boolean(L,InterlockedCompareExchangePointer(&aion2_atlas::active,nullptr,nullptr)!=nullptr);
        boolean(L,aion2_atlas::installed.load(std::memory_order_acquire));
        boolean(L,aion2_atlas::last_render_thread.load(std::memory_order_acquire)>0);
        push(L,double(aion2_lobby::tick_count.load(std::memory_order_acquire)));
        push(L,double(aion2_atlas::last_theme.load(std::memory_order_acquire)));
        push(L,double(aion2_atlas::fail_stage.load(std::memory_order_acquire)));
        push(L,double(aion2_atlas::fail_atlas.load(std::memory_order_acquire)));
        push(L,double(aion2_atlas::last_tex_id.load(std::memory_order_acquire)));
        return 8;
    }
    if(is(cmd,"aion2reveal")){
        const double id=number(L,2,0);
        if(!std::isfinite(id) || id<1 || id>DIALOG_LIMIT || id!=std::floor(id))return boolean(L,false);
        return boolean(L,reveal_backdrop(int(id)));
    }
    if(is(cmd,"backdropprune")){prune_backdrops();return boolean(L,true);}
    if(is(cmd,"backdropclear")){clear_backdrops();return boolean(L,true);}
    if(is(cmd,"pin")){
        // pin(id, x, y[, mode, clamp, w, h, widget, kind]): the game's own re-placing of that dialog
        // (or of its widget, by name and kind) keeps this spot (pixels; modes at struct Pin), applied
        // at once. pin(id, nil, ..., widget): release it. pin(): release all.
        int id=int(number(L,2,0));Value* x=arg(L,3);Value* y=arg(L,4);
        const char* name=text(L,9)?text(L,9):"";
        if(id<=0){release_tooltips();while(pin_count)unpin(0);std::memset(gaps,0,sizeof gaps);return boolean(L,true);}
        if(std::strlen(name)>=sizeof pins[0].widget)return boolean(L,false);
        Pin* p=find_pin(id,name);
        if(!x || !y || x->tt!=3 || y->tt!=3){
            if(!*name && id==tooltip_policy.id)release_tooltips();
            if(p)unpin(int(p-pins));return boolean(L,true);
        }
        int type=kind_arg(L,10);
        Ptr target=pin_target(id,name,type);
        double w=number(L,7,0),h=number(L,8,0);
        if(!target || !std::isfinite(x->v.n) || !std::isfinite(y->v.n) || std::fabs(x->v.n)>16384 || std::fabs(y->v.n)>16384
           || !std::isfinite(w) || !std::isfinite(h) || w>16384 || h>16384)return boolean(L,false);
        if(!p){
            if(pin_count==PIN_LIMIT){refuse(id,name,"pin table full");return boolean(L,false);}
            p=&pins[pin_count++];*p=Pin{};p->id=id;std::memcpy(p->widget,name,std::strlen(name)+1);
        }
        // A target the game recreated replaces the old (deleted) one, which is never touched again.
        if(p->target && p->target!=target)++p->retargets;
        int mode=int(number(L,5,0));Value* clamp=arg(L,6);
        p->type=type;p->target=target;p->owner=dialog(id);p->x=x->v.n;p->y=y->v.n;p->w=w;p->h=h;
        p->native_class=*static_cast<void***>(target);p->owner_class=*static_cast<void***>(p->owner);
        p->mode=(mode>=0 && mode<=5) || mode==7?mode:0;p->clamp=clamp && clamp->tt==1 && clamp->v.b;  // 7: native local position, size only
        if(!hook(target)){refuse(id,name,hook_refusal);unpin(int(p-pins));return boolean(L,false);}
        accept(id,name);
        remember_stock(*p);  // before the first size or off-screen pin changes the rect
        // Applied at once (also each tick, so a cursor-anchored tooltip follows the mouse).
        Rect current=field<Rect>(target,0x50),want=placed(*p,current);
        if(std::memcmp(&current,&want,sizeof want))method<void(*)(Ptr,const Rect*)>(target,SET_RECT)(target,&current);
        return boolean(L,true);
    }
    if(is(cmd,"tippin")){
        // tippin(id, wmode, wx, wy, umode, ux, uy, clamp): a tooltip held by where the mouse is when the
        // game places it (modes as for pin; below 0 = where the game puts it).
        // id 0 installs the class policy without waiting for a named prototype.
        // Fresh accounts may have only a skill template, or no template yet.
        int id=int(number(L,2,0));Ptr d=id?dialog(id):nullptr;
        if(id && !d)return boolean(L,false);
        const char* name=d?method<const char*(*)(Ptr)>(d,0xa8)(d):nullptr;
        if(!id || (name && readable(name,19) && !std::strncmp(name,"tooltip_proto",13))){
            // The shared item/world template supplies both policies. The skill
            // template is only an inner layout: it must never be moved or overwrite
            // the world policy with the skill's UI-only policy.
            if(name && !std::strncmp(name,"tooltip_proto_skill",19))return boolean(L,true);
            Pin policy{};policy.id=id;policy.mode=6;
            policy.wmode=int(number(L,3,-1));policy.x=number(L,4,0);policy.y=number(L,5,0);
            policy.umode=int(number(L,6,-1));policy.ux=number(L,7,0);policy.uy=number(L,8,0);
            Value* clamp=arg(L,9);policy.clamp=clamp && clamp->tt==1 && clamp->v.b;
            if(policy.wmode< -1 || policy.wmode>5 || policy.umode< -1 || policy.umode>5
               || !std::isfinite(policy.x) || !std::isfinite(policy.y) || !std::isfinite(policy.ux) || !std::isfinite(policy.uy))return boolean(L,false);
            bool ok=configure_tooltips(policy);
            if(ok)accept(id,"");else refuse(id,"","live tooltip class changed or could not be held");
            return boolean(L,ok);
        }
        Pin* p=find_pin(id,"");
        if(!p){
            if(pin_count==PIN_LIMIT){refuse(id,"","pin table full");return boolean(L,false);}
            p=&pins[pin_count++];*p=Pin{};p->id=id;
        }
        if(p->target && p->target!=d)++p->retargets;
        p->target=d;p->owner=d;p->mode=6;p->type=0;
        p->native_class=p->owner_class=*static_cast<void***>(d);
        p->wmode=int(number(L,3,-1));p->x=number(L,4,0);p->y=number(L,5,0);
        p->umode=int(number(L,6,-1));p->ux=number(L,7,0);p->uy=number(L,8,0);
        Value* clamp=arg(L,9);p->clamp=clamp && clamp->tt==1 && clamp->v.b;
        if(!hook(d)){refuse(id,"",hook_refusal);unpin(int(p-pins));return boolean(L,false);}
        accept(id,"");
        Rect current=field<Rect>(d,0x50),want=placed(*p,current);
        if(std::memcmp(&current,&want,sizeof want))method<void(*)(Ptr,const Rect*)>(d,SET_RECT)(d,&current);
        return boolean(L,true);
    }
    if(is(cmd,"movable")){
        // movable(id, on): the native "movable" window flag (0x8, layout flag "movable"): drag by its frame.
        Ptr d=dialog(int(number(L,2,0)));Value* v=arg(L,3);if(!d || !v)return boolean(L,false);
        bool on=v->tt==1?v->v.b!=0:v->tt==3?v->v.n!=0:false;
        constexpr int MOVABLE=0x8;
        if(((method<int(*)(Ptr)>(d,0xb8)(d)&MOVABLE)!=0)!=on)method<void(*)(Ptr,int,int)>(d,on?0xd0:0xd8)(d,MOVABLE,0);
        return boolean(L,true);
    }
    if(is(cmd,"hittest")){
        // hittest(id, x, y): whether the dialog takes the mouse at that point (its +0x418, as the dispatcher asks).
        Ptr d=dialog(int(number(L,2,0)));if(!d)return nil(L);
        return boolean(L,method<int(*)(Ptr,double,double,int,int)>(d,HIT_TEST)(d,number(L,3,0),number(L,4,0),0,0)!=0);
    }
    if(is(cmd,"gaps")){
        // gaps(id, on): the dialog takes the mouse only over its pinned widgets (start menu).
        int id=int(number(L,2,0));Value* v=arg(L,3);
        if(id<=0 || id>int(DIALOG_LIMIT) || !v)return boolean(L,false);
        gaps[id]=v->tt==1?v->v.b!=0:v->tt==3?v->v.n!=0:false;
        return boolean(L,true);
    }
    if(is(cmd,"command")){
        // command(text): one line through the chat box, as typed (e.g. "/say .broker"). At most 120 characters.
        const char* c=text(L,2);size_t n=text_length(L,2);
        if(!c || n<2 || n>120 || c[0]!='/')return boolean(L,false);
        for(size_t i=0;i<n;++i)if(static_cast<unsigned char>(c[i])<0x20)return boolean(L,false);
        wchar_t line[128];
        int got=MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,c,int(n),line,127);
        if(got<=0)return boolean(L,false);
        line[got]=0;
        return boolean(L,chat_submit(line));
    }
    if(is(cmd,"pinrestore")){
        // pinrestore(id): the dialog and its widgets get back the size (widgets: and the spot) they had
        // before the first size or off-screen pin on them (restore_stock). Returns how many rects changed.
        int id=int(number(L,2,0));
        return push(L,double(id>0 && id<=int(DIALOG_LIMIT)?restore_stock(id):0));
    }
    if(is(cmd,"pininfo")){
        // pininfo(id[, widget]): pinned, SetRect calls caught, times the game recreated it, shown.
        const char* name=text(L,3)?text(L,3):"";
        if(!*name && tooltip_enabled && int(number(L,2,0))==tooltip_policy.id){
            boolean(L,true);push(L,double(tooltip_calls));push(L,0.0);return 3+boolean(L,true);
        }
        Pin* p=find_pin(int(number(L,2,0)),name);
        if(!p){
            for(auto& r:refusals)if(r.id==int(number(L,2,0)) && !std::strcmp(r.widget,name)){boolean(L,false);push(L,r.why);return 2;}
            return boolean(L,false);
        }
        boolean(L,true);push(L,double(p->calls));push(L,double(p->retargets));
        return 3+boolean(L,p->target && shown(p->target));
    }
    // A Central Market request the server sent instead of the native Broker window
    // (AFW1 version 2, held by the icon bridge). True once per request.
    if(is(cmd,"takemarket")){
        HMODULE bridge=GetModuleHandleW(L"AionIconBridge.dll");
        auto take=bridge?reinterpret_cast<int(__cdecl*)()>(GetProcAddress(bridge,"AionTakeMarketOpen")):nullptr;
        return boolean(L,take && take()!=0);
    }
    // Native Broker state the server sent (AFW1 version 2, held by the icon bridge):
    // 1 enabled, 0 retired, -1 not received yet or no bridge.
    if(is(cmd,"brokerstate")){
        HMODULE bridge=GetModuleHandleW(L"AionIconBridge.dll");
        auto state=bridge?reinterpret_cast<int(__cdecl*)()>(GetProcAddress(bridge,"AionBrokerState")):nullptr;
        return push(L,double(state?state():-1));
    }
    // Aion 2 custom skills state from the server (AFW1 v2 command 3): 1 enabled, 0 disabled, -1 not yet received.
    if(is(cmd,"aion2skillsstate")){
        return push(L,double(aion2_skills_gate::query_bridge_state()));
    }
    // Show or hide one widget of a native dialog by path, through the same flag setters
    // "setshown" uses for whole dialogs. Returns false when the widget does not exist.
    if(is(cmd,"widgetshown")){
        Ptr w=widget(int(number(L,2,0)),text(L,3),0);Value* v=arg(L,4);if(!w || !v)return boolean(L,false);
        bool on=v->tt==1?v->v.b!=0:v->tt==3?v->v.n!=0:false;
        if(shown(w)!=on)method<void(*)(Ptr,int,int)>(w,on?0xd0:0xd8)(w,1,0);
        return boolean(L,true);
    }
    if(is(cmd,"setshown")){
        Ptr d=dialog(int(number(L,2,0)));Value* v=arg(L,3);if(!d || !v)return boolean(L,false);
        bool on=v->tt==1?v->v.b!=0:v->tt==3?v->v.n!=0:false;
        if(shown(d)!=on)method<void(*)(Ptr,int,int)>(d,on?0xd0:0xd8)(d,1,0);
        return boolean(L,true);
    }
    if(is(cmd,"gauge")){
        int id=int(number(L,2,0));Ptr g=widget(id,text(L,3),GAUGE);if(!g)return nil(L);
        push(L,field<double>(g,0x370));push(L,field<double>(g,0x360));
        return 2+boolean(L,effectively_shown(dialog(id)) && effectively_shown(g));
    }
    if(is(cmd,"settext")){
        // The native target's own static text update calls vtable +0x290
        // with UTF-16 (8bc227); its paired getter is +0x298, as in "text".
        // Resolve af_resource labels afresh on the UI thread; no native
        // pointers survive a call, and a skin without these labels is harmless.
        const char* path=text(L,3);const char* value=text(L,4);
        size_t length=text_length(L,4);
        if(!path || !value || length>256)return boolean(L,false);
        const unsigned char setter_dispatch[]={0x48,0x8b,0x01,0xff,0x90,0x90,0x02,0x00,0x00};
        if(std::memcmp(game()+0x8bc227,setter_dispatch,sizeof setter_dispatch))return boolean(L,false);
        Ptr s=widget(int(number(L,2,0)),path,STATIC);
        if(!s)return boolean(L,false);
        wchar_t line[257]{};
        if(length && !MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,value,int(length),line,256))return boolean(L,false);
        const wchar_t* previous=method<const wchar_t*(*)(Ptr)>(s,0x298)(s);
        if(previous && readable(previous,sizeof line) && !std::wcsncmp(previous,line,257))return boolean(L,true);
        method<void(*)(Ptr,const wchar_t*)>(s,0x290)(s,line);
        return boolean(L,true);
    }
    if(is(cmd,"text")){
        Ptr s=widget(int(number(L,2,0)),text(L,3),STATIC);if(!s)return nil(L);
        return push(L,method<const wchar_t*(*)(Ptr)>(s,0x298)(s));
    }
    if(is(cmd,"cursor")){
        // Cursor for addon interaction: x, y in game-window client pixels, client width and
        // height, left down, Shift, right down, Ctrl, Alt. Nil unless the game window is in front.
        HWND hwnd=GetForegroundWindow();DWORD pid=0;
        if(!hwnd || !GetWindowThreadProcessId(hwnd,&pid) || pid!=GetCurrentProcessId())return nil(L);
        POINT p{};RECT client{};
        if(!GetCursorPos(&p) || !ScreenToClient(hwnd,&p) || !GetClientRect(hwnd,&client))return nil(L);
        const bool swapped=GetSystemMetrics(SM_SWAPBUTTON)!=0;
        push(L,double(p.x));push(L,double(p.y));push(L,double(client.right));push(L,double(client.bottom));
        boolean(L,(GetAsyncKeyState(swapped?VK_RBUTTON:VK_LBUTTON)&0x8000)!=0);
        boolean(L,(GetAsyncKeyState(VK_SHIFT)&0x8000)!=0);
        boolean(L,(GetAsyncKeyState(swapped?VK_LBUTTON:VK_RBUTTON)&0x8000)!=0);
        boolean(L,(GetAsyncKeyState(VK_CONTROL)&0x8000)!=0);
        return 8+boolean(L,(GetAsyncKeyState(VK_MENU)&0x8000)!=0);
    }
    if(is(cmd,"wheel"))return push(L,double(quest_dialog::take_ui_wheel(quest_dialog::parse_wheel_owner(text(L,2)))));
    if(is(cmd,"keypoll"))return push(L,double(quest_dialog::take_ui_key_poll(quest_dialog::parse_key_owner(text(L,2)))));
    if(is(cmd,"showlocation")){
        const double m=number(L,2,0),x=number(L,3,0),y=number(L,4,0),z=number(L,5,0);
        if(!std::isfinite(m) || m<=0 || m!=std::floor(m)
           || !std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z))return boolean(L,false);
        return boolean(L,codex::show_location(int(m),float(x),float(y),float(z)));
    }
    if(is(cmd,"triggerinteract"))return boolean(L,action_interact::request_interact_key());
    if(is(cmd,"toggledialog")){
        const double id=number(L,2,0);
        if(!std::isfinite(id) || id<=0 || id>DIALOG_LIMIT || id!=std::floor(id))return boolean(L,false);
        return boolean(L,aion2_shortcuts::toggle_dialog(int(id)));
    }
    if(is(cmd,"clipboard")){
        Value* v=arg(L,2);
        if(v && v->tt==4){
            const char* src=text(L,2);const size_t n=text_length(L,2);
            if(!src || n>32768)return boolean(L,false);
            const int wlen=n?MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,src,int(n),nullptr,0):0;
            if(n && wlen<=0)return boolean(L,false);
            HGLOBAL mem=GlobalAlloc(GMEM_MOVEABLE,size_t(wlen+1)*sizeof(wchar_t));
            if(!mem)return boolean(L,false);
            wchar_t* dst=static_cast<wchar_t*>(GlobalLock(mem));
            if(!dst){GlobalFree(mem);return boolean(L,false);}
            if(wlen)MultiByteToWideChar(CP_UTF8,MB_ERR_INVALID_CHARS,src,int(n),dst,wlen);
            dst[wlen]=0;
            GlobalUnlock(mem);
            if(!OpenClipboard(nullptr)){GlobalFree(mem);return boolean(L,false);}
            const bool ok=EmptyClipboard()!=0 && SetClipboardData(CF_UNICODETEXT,mem)!=nullptr;
            CloseClipboard();
            if(!ok)GlobalFree(mem);
            return boolean(L,ok);
        }
        if(!IsClipboardFormatAvailable(CF_UNICODETEXT) || !OpenClipboard(nullptr))return nil(L);
        std::string out;bool ok=false;
        if(HANDLE data=GetClipboardData(CF_UNICODETEXT)){
            if(const wchar_t* w=static_cast<const wchar_t*>(GlobalLock(data))){
                const size_t wlen=wcsnlen(w,32768);
                if(wlen==0){ok=true;}
                else{
                    const int need=WideCharToMultiByte(CP_UTF8,0,w,int(wlen),nullptr,0,nullptr,nullptr);
                    if(need>0 && need<=32768){
                        out.resize(size_t(need));
                        ok=WideCharToMultiByte(CP_UTF8,0,w,int(wlen),out.data(),need,nullptr,nullptr)==need;
                    }
                }
                GlobalUnlock(data);
            }
        }
        CloseClipboard();
        return ok?push(L,out.data(),out.size()):nil(L);
    }
    if(is(cmd,"save"))return boolean(L,save_file(text(L,2),text(L,3),text_length(L,3)));
    if(is(cmd,"read"))return read_file(L,text(L,2));
    if(is(cmd,"slot")){
        // Native itemview content (shortcut/buff slots): type, template id, id, count, cooldown gauge.
        char name[48];const char* prefix=text(L,4)?text(L,4):"shortcut";
        std::snprintf(name,sizeof name,"%.32s%d",prefix,int(number(L,3,0)));
        Ptr w=widget(int(number(L,2,0)),name,ITEMVIEW);if(!w)return nil(L);
        auto c=static_cast<unsigned char*>(w)+0x380;
        push(L,double(field<int>(c,0x98)));push(L,double(field<int>(c,0x9c)));push(L,double(field<int>(c,0x94)));
        push(L,double(field<long long>(c,0xa8)));
        Ptr cooldown=field<Ptr>(c,0x158);
        if(cooldown){push(L,field<double>(cooldown,0x370));push(L,field<double>(cooldown,0x360));}
        else{nil(L);nil(L);}
        return 6+boolean(L,effectively_shown(dialog(int(number(L,2,0)))) && effectively_shown(w));
    }
    return nil(L);
}

int AetherfallCore(Ptr L){return dispatch(L);}

// Register by renaming the exact duplicate luaL_Reg row in the writable table
// at 0xbacd60; the first row keeps UnregisterPredefinedQuestIndicator. Both
// Lua states that register this table (UI and plugins) receive the function.
// Game.dll is usually mapped away from its preferred base and its protector
// stub relocates these pointers itself when Game.dll's entry point runs, after
// this DllMain. Writing earlier would let that pass add the delta to our
// pointers, so a short-lived thread waits until the row holds its relocated
// value (long before the UI creates its Lua states), then renames it. Any other
// byte pattern keeps waiting; nothing is written unless the row matches exactly.
// The client drops plugin widget calls once more than 4000 are queued ("Too many
// calls from addon"): `cmp r11,0xfa0; jbe` at 0x629070 in front of a growable
// queue. Every plugin window shares that one-pass budget, so raise the bound.
// Only the immediate changes, and only when the exact instruction is present.
constexpr uintptr_t ADDON_QUEUE_CHECK=0x629070;
constexpr uint32_t ADDON_QUEUE_LIMIT=0x100000;
bool install_addon_queue_limit(unsigned char* g){
    static const unsigned char expected[]={0x49,0x81,0xfb,0xa0,0x0f,0x00,0x00,0x76,0x2c};
    unsigned char* site=g+ADDON_QUEUE_CHECK;
    if(!readable(site,sizeof expected))return false;
    uint32_t current=0;std::memcpy(&current,site+3,sizeof current);
    if(current==ADDON_QUEUE_LIMIT && !std::memcmp(site,expected,3) && !std::memcmp(site+7,expected+7,2))return true;
    if(std::memcmp(site,expected,sizeof expected))return false;
    DWORD old=0;
    if(!VirtualProtect(site+3,sizeof current,PAGE_EXECUTE_READWRITE,&old))return false;
    std::memcpy(site+3,&ADDON_QUEUE_LIMIT,sizeof ADDON_QUEUE_LIMIT);
    DWORD unused=0;VirtualProtect(site+3,sizeof current,old,&unused);
    FlushInstructionCache(GetCurrentProcess(),site,sizeof expected);
    return true;
}
struct Reg { const char* name; Ptr fn; };
// Read-only diagnostics for external inspection: state 0 waiting, 1 registered,
// 2 timed out; image base seen; polls; last observed function pointer.
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallCoreDiagnostics[4]={0,0,0,0};
void remove_stale_plugin_cache(unsigned char* g){
    std::wstring folder(32768,L'\0');
    DWORD got=GetModuleFileNameW(reinterpret_cast<HMODULE>(g),folder.data(),DWORD(folder.size()));
    if(!got || got>=folder.size())return;
    folder.resize(got);
    for(int up=0;up<2;++up){size_t cut=folder.find_last_of(L"\\/");if(cut==std::wstring::npos)return;folder.resize(cut);}  // <client>\bin64\Game.dll
    const std::wstring cache_dir=win32_long_path(folder+L"\\Plugin\\Cache");
    RemoveDirectoryW(cache_dir.c_str());  // Non-recursive: clears only an empty leftover from a crash/force-close.
}
bool try_install(){
    auto g=reinterpret_cast<unsigned char*>(GetModuleHandleW(L"Game.dll"));
    if(!g)return false;
    AetherfallCoreDiagnostics[1]=reinterpret_cast<uintptr_t>(g);
    auto previous=reinterpret_cast<Reg*>(g+LUA_TABLE_PREVIOUS),duplicate=reinterpret_cast<Reg*>(g+LUA_TABLE_DUPLICATE);
    if(!readable(previous,sizeof(Reg)*2))return false;
    AetherfallCoreDiagnostics[3]=reinterpret_cast<uintptr_t>(previous->fn);
    if(previous->fn!=g+LUA_DUPLICATE_FN || duplicate->fn!=previous->fn || duplicate->name!=previous->name)return false;
    if(!readable(previous->name,35) || std::strcmp(previous->name,"UnregisterPredefinedQuestIndicator"))return false;
    image=g;
    remove_stale_plugin_cache(g);
    login_bgm::install(g);
    install_quest_targets();
    install_camera_turn();
    install_slash_lookup();
    addon_lifecycle::install();
    asmodian_custom::install();
    bust_physics::install();
    bust_slider::install();
    weapon_plus_fx::install();
    install_membership_icon();
    install_market_tooltip();
    install_teardown_guard();
    nameplate_self_guard::install();
    action_interact::load_preference();
    plugin_dialogs::set_destroy_cleanup(&purge_plugin_slot);
    plugin_dialogs::install();
    native_keymap::install();
    quest_dialog::install();
    mixed_race_ack::install();
    quest_journal::install();
    install_addon_queue_limit(g);
    DWORD old=0;
    if(!VirtualProtect(duplicate,sizeof(Reg),PAGE_EXECUTE_READWRITE,&old))return false;
    duplicate->fn=reinterpret_cast<Ptr>(&AetherfallCore);duplicate->name="AetherfallCore";
    DWORD unused=0;VirtualProtect(duplicate,sizeof(Reg),old,&unused);
    return true;
}
DWORD WINAPI waiter(LPVOID){
    const ULONGLONG started=GetTickCount64();
    constexpr ULONGLONG deadline_ms=120000;  // up to two minutes wall-clock
    for(uintptr_t poll=0;;++poll){
        AetherfallCoreDiagnostics[2]=poll;
        if(try_install()){AetherfallCoreDiagnostics[0]=1;return 0;}
        if(GetTickCount64()-started>=deadline_ms)break;
        // Progressive backoff avoids 1 kHz loader/VAD polling while Game.dll unpacks.
        const DWORD delay=poll<20?1u:poll<60?5u:15u;
        Sleep(delay);
    }
    AetherfallCoreDiagnostics[0]=2;
    return 0;
}
}

// Imported by Game.dll so the loader maps this bridge. 1 once the Lua
// registration is applied, 0 while waiting, 2 when it timed out unapplied.
extern "C" __declspec(dllexport) int AetherfallCoreStatus(){return int(AetherfallCoreDiagnostics[0]);}

extern "C" __declspec(dllexport) bool AetherfallUseAion2Layout(){
    return InterlockedCompareExchangePointer(&aion2_atlas::active,nullptr,nullptr)!=nullptr;
}

// Called by AionIconBridge's browser event pump, which already runs on the native UI thread.
extern "C" __declspec(dllexport) void AetherfallCodexTick(){
    if(!image)return;
    ui_thread::note();
    plugin_dialogs::flush_pending_destroys();
    plugin_dialogs::flush_pending_inits();
    aion2_shortcuts::flush_pending_toggles();
    action_interact::flush_pending_interact();
    camera_turn_fix::tick();
    action_interact::tick();
    quest_dialog::tick();
    aion2_skills_gate::tick();
    aion2_lobby::tick();
    tick_opening_motions();
    weapon_plus_fx::tick();
    login_bgm::tick();
    asmodian_custom::tick();
    bust_physics::tick();
    if(help_quest::poll())if(Ptr tracker=dialog(0xba))native<void(*)(Ptr,int)>(0x856bf0)(tracker,1);
    help_journal::tick();
    event_assistant::tick(codex::map_open());
    market_tooltip::tick();
    codex::flush_pending_show();
    codex::tick();
}
extern "C" __declspec(dllexport) void AetherfallHelpRequestTrack(){
    if(!image)return;
    bool any=false;
    for(int quest:help_quest::QUESTS)if(active_quest(quest)){native<int(*)(Ptr,int,int)>(0x3f6120)(game()+0x13715e0,quest,1);any=true;}
    if(any)if(Ptr tracker=dialog(0xba))native<void(*)(Ptr,int)>(0x856bf0)(tracker,1);
}
extern "C" __declspec(dllexport) void AetherfallCodexAction(int command,int map,float x,float y,float z){
    if(image)codex::action(command,map,x,y,z);
}
extern "C" __declspec(dllexport) bool AetherfallCodexLocate(int map,float x,float y,float z){
    return image && codex::show_location(map,x,y,z);
}
extern "C" __declspec(dllexport) bool AetherfallCodexBrowse(int kind,int id,int world){
    return image && codex::browse(kind,id,world);
}

BOOL WINAPI DllMain(HINSTANCE instance,DWORD reason,LPVOID){
    if(reason==DLL_PROCESS_ATTACH){
        DisableThreadLibraryCalls(instance);
        HANDLE thread=CreateThread(nullptr,0,waiter,nullptr,0,nullptr);  // runs after the loader lock is released
        if(thread)CloseHandle(thread);
    }
    return TRUE;
}
