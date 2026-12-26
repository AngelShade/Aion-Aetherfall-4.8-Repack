// Smooth, toggleable right-drag / camera rotation for in-world (0x29c8d) and
// Character Select / Creation (0x29d40), included by aetherfall_core.cpp.
//
// Game.dll rotates the world camera (0x29c8d -> 0x36b90) and lobby character
// pedestal (0x29d40 -> 0x3076a0) from WM_MOUSEMOVE globals (CURSOR_X/Y - PREV_X/Y),
// then centres the OS cursor via SetCursorPos (0x13ed20). On Windows 10/11, queued or
// synthetic WM_MOUSEMOVE events after SetCursorPos and stale PREV_X/Y values after
// EndDrag (0x16d860) cause sudden camera snaps and stuttery, reversed rotation in both
// in-world play and Character Select/Creation.
//
// When enabled (default ON; toggleable immediately via /afui -> Camera or
// Mods/AetherfallUI/camera-drag-fix.cfg = 0/1), this module:
//  - Never hooks PeekMessage, SetCursorPos, SetCursor, or rewrites WM_MOUSEMOVE,
//    so UI clicks, window dragging, inventory, tooltips and MoveUI stay 100% untouched.
//  - Subclasses the game HWND cleanly (SetWindowSubclass, never consuming messages) and
//    registers foreground-only Raw Input mouse (dwFlags = 0) to accumulate hardware
//    relative deltas (lLastX, lLastY) scaled by Windows SPI_GETMOUSESPEED.
//  - Feeds those clean deltas only into the two rotation call sites (0x29c8d & 0x29d40),
//    with a safe anchored GetCursorPos fallback for absolute devices (RDP/tablet/touchpad).
//  - When disabled, unregisters Raw Input / subclass and passes every call straight
//    through to stock Game.dll with untouched native arguments.
#ifndef CAMERA_TURN_LOGIC_ONLY
extern "C" __declspec(dllexport) volatile uintptr_t AetherfallCameraDiagnostics[4]={0,0,0,0};
#endif
// [0] 1 both hooks installed, 2 site differs, 3 relay/protection failed;
// [1] raw-input turns; [2] anchored fallback turns; [3] native pass-through turns (when off).
namespace camera_turn_fix {

namespace logic {
constexpr uint8_t BTN_MASK=uint8_t(MK_LBUTTON|MK_RBUTTON|MK_MBUTTON|MK_XBUTTON1|MK_XBUTTON2);

inline uint8_t button_down_bits(UINT msg,WPARAM wParam){
    uint8_t bits=uint8_t(wParam & BTN_MASK);
    switch(msg){
        case WM_LBUTTONDOWN: bits|=uint8_t(MK_LBUTTON); break;
        case WM_RBUTTONDOWN: bits|=uint8_t(MK_RBUTTON); break;
        case WM_MBUTTONDOWN: bits|=uint8_t(MK_MBUTTON); break;
        case WM_XBUTTONDOWN:
            if(HIWORD(wParam)==XBUTTON1)bits|=uint8_t(MK_XBUTTON1);
            else if(HIWORD(wParam)==XBUTTON2)bits|=uint8_t(MK_XBUTTON2);
            else bits|=uint8_t(MK_XBUTTON1|MK_XBUTTON2);
            break;
        default: break;
    }
    return bits;
}

inline uint8_t button_up_bits(WPARAM wParam){
    return uint8_t(wParam & BTN_MASK);
}
} // namespace logic

#ifndef CAMERA_TURN_LOGIC_ONLY
constexpr size_t CAMERA_TURN_SITE=0x29c8d, CAMERA_TURN=0x36b90;
constexpr size_t LOBBY_ROTATE_SITE=0x29d40, LOBBY_ROTATE=0x3076a0;
constexpr size_t CAMERA_SAVED=0x1520, CAMERA_CENTRED=0x153c;
constexpr size_t DRAG_SAVED_RVA=0x130daf0, DRAG_CENTRED_RVA=0x130db0c;
constexpr size_t GET_HWND_CALL_SITE=0x13ed33;
constexpr UINT_PTR SUBCLASS_ID=0x4146434Du;
constexpr const char* CONFIG_FILE="camera-drag-fix.cfg";

using CameraTurnFn=uintptr_t(*)(Ptr,float,float,bool,bool);
using LobbyRotateFn=void(*)(Ptr,float);

std::atomic<bool> enabled{true};
std::atomic<bool> installed{false};
bool drag_globals_valid=false;
HWND attached_hwnd=nullptr;
bool raw_registered=false;
bool raw_seen_relative=false;
uint8_t held_buttons=0;
long raw_dx=0, raw_dy=0;
uint32_t raw_events=0;
float speed_scale=1.0f;
ULONGLONG speed_checked_ms=0;

void reset_accum(){
    raw_dx=0;
    raw_dy=0;
    raw_events=0;
}

bool is_centred(){
    auto* g=game();
    return drag_globals_valid && g && global<int>(DRAG_CENTRED_RVA)!=0;
}

uint8_t sample_mouse_buttons(){
    uint8_t bits=0;
    if(GetKeyState(VK_LBUTTON)&0x8000)bits|=uint8_t(MK_LBUTTON);
    if(GetKeyState(VK_RBUTTON)&0x8000)bits|=uint8_t(MK_RBUTTON);
    if(GetKeyState(VK_MBUTTON)&0x8000)bits|=uint8_t(MK_MBUTTON);
    if(GetKeyState(VK_XBUTTON1)&0x8000)bits|=uint8_t(MK_XBUTTON1);
    if(GetKeyState(VK_XBUTTON2)&0x8000)bits|=uint8_t(MK_XBUTTON2);
    return bits;
}

bool any_mouse_button_down(){
    return sample_mouse_buttons()!=0;
}

void refresh_mouse_speed(bool force){
    const ULONGLONG now=GetTickCount64();
    if(!force && speed_checked_ms && now-speed_checked_ms<2000)return;
    speed_checked_ms=now;
    UINT speed=10;
    if(!SystemParametersInfoW(SPI_GETMOUSESPEED,0,&speed,0) || speed<1 || speed>20)speed=10;
    // Standard Windows pointer sensitivity multiplier table (1..20; 10 = 6/11 = 1.0x).
    static constexpr float table[21]={
        1.0f,
        1.0f/32.0f, 1.0f/16.0f, 1.0f/8.0f, 2.0f/8.0f, 3.0f/8.0f,
        4.0f/8.0f,  5.0f/8.0f,  6.0f/8.0f, 7.0f/8.0f, 1.0f,
        1.25f, 1.5f, 1.75f, 2.0f, 2.25f, 2.5f, 2.75f, 3.0f, 3.25f, 3.5f
    };
    speed_scale=table[speed];
}

void unregister_raw_input(){
    if(!raw_registered)return;
    RAWINPUTDEVICE rid{};
    rid.usUsagePage=0x01; // HID_USAGE_PAGE_GENERIC
    rid.usUsage=0x02;     // HID_USAGE_GENERIC_MOUSE
    rid.dwFlags=RIDEV_REMOVE;
    rid.hwndTarget=nullptr;
    RegisterRawInputDevices(&rid,1,sizeof rid);
    raw_registered=false;
    raw_seen_relative=false;
    held_buttons=0;
    reset_accum();
}

LRESULT CALLBACK subclass_proc(HWND hwnd,UINT msg,WPARAM wParam,LPARAM lParam,UINT_PTR id,DWORD_PTR){
    if(msg==WM_NCDESTROY){
        unregister_raw_input();
        RemoveWindowSubclass(hwnd,&subclass_proc,id);
        if(attached_hwnd==hwnd)attached_hwnd=nullptr;
        held_buttons=0;
        reset_accum();
        return DefSubclassProc(hwnd,msg,wParam,lParam);
    }
    if(enabled.load(std::memory_order_relaxed)){
        switch(msg){
            case WM_SETTINGCHANGE:
                refresh_mouse_speed(true);
                break;
            case WM_KILLFOCUS:
            case WM_CANCELMODE:
            case WM_CAPTURECHANGED:
                held_buttons=0;
                reset_accum();
                break;
            case WM_ACTIVATEAPP:
                if(!wParam){
                    held_buttons=0;
                    reset_accum();
                }
                break;
            case WM_LBUTTONDOWN:
            case WM_RBUTTONDOWN:
            case WM_MBUTTONDOWN:
            case WM_XBUTTONDOWN:
                held_buttons|=logic::button_down_bits(msg,wParam);
                if(!is_centred())reset_accum();
                break;
            case WM_LBUTTONUP:
            case WM_RBUTTONUP:
            case WM_MBUTTONUP:
            case WM_XBUTTONUP:
                held_buttons=logic::button_up_bits(wParam);
                if(!held_buttons)reset_accum();
                break;
            case WM_INPUT:{
                const bool centred=is_centred();
                if(!centred && !held_buttons)break;
                if(!centred && !any_mouse_button_down()){
                    held_buttons=0;
                    reset_accum();
                    break;
                }
                RAWINPUT raw{};
                UINT size=sizeof raw;
                if(GetRawInputData(reinterpret_cast<HRAWINPUT>(lParam),RID_INPUT,&raw,&size,sizeof(RAWINPUTHEADER))!=UINT(-1)
                   && raw.header.dwType==RIM_TYPEMOUSE){
                    if(raw.data.mouse.usFlags&MOUSE_MOVE_ABSOLUTE){
                        raw_seen_relative=false;
                        reset_accum();
                    }else if(raw.data.mouse.lLastX!=0 || raw.data.mouse.lLastY!=0){
                        raw_seen_relative=true;
                        raw_dx+=raw.data.mouse.lLastX;
                        raw_dy+=raw.data.mouse.lLastY;
                        ++raw_events;
                    }
                }
                break;
            }
            default:
                break;
        }
    }
    return DefSubclassProc(hwnd,msg,wParam,lParam);
}

bool owns_current_thread(HWND hwnd){
    if(!hwnd || !IsWindow(hwnd))return false;
    DWORD pid=0;
    const DWORD tid=GetWindowThreadProcessId(hwnd,&pid);
    return tid==GetCurrentThreadId() && pid==GetCurrentProcessId();
}

HWND find_game_hwnd(){
    auto* g=game();
    static const unsigned char get_hwnd_call[]={0xff,0x90,0x58,0x03,0x00,0x00};
    if(g && readable(g+GET_HWND_CALL_SITE,sizeof get_hwnd_call)
       && !std::memcmp(g+GET_HWND_CALL_SITE,get_hwnd_call,sizeof get_hwnd_call)
       && readable(g+SYSTEM,sizeof(Ptr))){
        Ptr system=global<Ptr>(SYSTEM);
        if(system && readable(system,8) && readable(field<Ptr>(system,0),0x360)){
            HWND hwnd=method<HWND(*)(Ptr)>(system,0x358)(system);
            if(owns_current_thread(hwnd))return hwnd;
        }
    }
    HWND active=GetActiveWindow();
    if(owns_current_thread(active))return active;
    HWND fg=GetForegroundWindow();
    if(owns_current_thread(fg))return fg;
    return nullptr;
}

void detach_window(){
    unregister_raw_input();
    if(attached_hwnd && owns_current_thread(attached_hwnd)){
        RemoveWindowSubclass(attached_hwnd,&subclass_proc,SUBCLASS_ID);
    }
    attached_hwnd=nullptr;
}

void ensure_attached(){
    if(!enabled.load(std::memory_order_relaxed)){
        if(attached_hwnd || raw_registered)detach_window();
        return;
    }
    HWND hwnd=find_game_hwnd();
    if(!hwnd)return;
    if(attached_hwnd==hwnd && raw_registered)return;
    if(attached_hwnd && attached_hwnd!=hwnd)detach_window();
    if(attached_hwnd!=hwnd){
        if(!SetWindowSubclass(hwnd,&subclass_proc,SUBCLASS_ID,0))return;
        attached_hwnd=hwnd;
    }
    if(!raw_registered){
        RAWINPUTDEVICE rid{};
        rid.usUsagePage=0x01;
        rid.usUsage=0x02;
        rid.dwFlags=0; // foreground only; legacy WM_MOUSEMOVE remains completely intact
        rid.hwndTarget=hwnd;
        if(RegisterRawInputDevices(&rid,1,sizeof rid)){
            raw_registered=true;
            held_buttons=sample_mouse_buttons();
            refresh_mouse_speed(true);
            reset_accum();
        }
    }
}

void tick(){
    if(!installed.load(std::memory_order_acquire))return;
    ensure_attached();
}

void load_preference(){
    char buf[16]{};
    DWORD got=0;
    if(read_mod_file(CONFIG_FILE,buf,got) && got>0 && buf[0]=='0'){
        enabled.store(false,std::memory_order_release);
    }else{
        enabled.store(true,std::memory_order_release);
    }
}

bool is_enabled(){
    return enabled.load(std::memory_order_acquire);
}

bool set_enabled(bool on){
    enabled.store(on,std::memory_order_release);
    reset_accum();
    if(on)ensure_attached();
    else detach_window();
    save_file(CONFIG_FILE,on?"1\n":"0\n",2);
    return true;
}

void consume_delta(const POINT* anchor,int centred,float native_dx,float native_dy,float& out_dx,float& out_dy){
    ensure_attached();
    if(raw_registered && raw_seen_relative){
        refresh_mouse_speed(false);
        const long dx=raw_dx, dy=raw_dy;
        reset_accum();
        out_dx=float(dx)*speed_scale;
        out_dy=float(dy)*speed_scale;
        ++AetherfallCameraDiagnostics[1];
        return;
    }
    POINT live{};
    if(anchor && !(anchor->x==-1 && anchor->y==-1) && GetCursorPos(&live)){
        float adx=float(live.x-anchor->x);
        float ady=float(live.y-anchor->y);
        if(!centred && (std::fabs(adx)>200.0f || std::fabs(ady)>200.0f)){
            adx=0.0f;
            ady=0.0f;
        }
        out_dx=adx;
        out_dy=ady;
        ++AetherfallCameraDiagnostics[2];
        return;
    }
    out_dx=native_dx;
    out_dy=native_dy;
    ++AetherfallCameraDiagnostics[3];
}

uintptr_t camera_turn(Ptr self,float dx,float dy,bool apply,bool flag){
    if(!enabled.load(std::memory_order_relaxed)){
        ++AetherfallCameraDiagnostics[3];
        return native<CameraTurnFn>(CAMERA_TURN)(self,dx,dy,apply,flag);
    }
    const POINT* anchor=self?&field<POINT>(self,CAMERA_SAVED):nullptr;
    const int centred=self?field<int>(self,CAMERA_CENTRED):0;
    float out_dx=dx, out_dy=dy;
    consume_delta(anchor,centred,dx,dy,out_dx,out_dy);
    return native<CameraTurnFn>(CAMERA_TURN)(self,out_dx,out_dy,apply,flag);
}

void lobby_rotate(Ptr mgr,float dx){
    if(!enabled.load(std::memory_order_relaxed)){
        ++AetherfallCameraDiagnostics[3];
        native<LobbyRotateFn>(LOBBY_ROTATE)(mgr,dx);
        return;
    }
    auto* g=game();
    const POINT* anchor=(drag_globals_valid && g)?&global<POINT>(DRAG_SAVED_RVA):nullptr;
    const int centred=(drag_globals_valid && g)?global<int>(DRAG_CENTRED_RVA):0;
    float out_dx=dx, unused_dy=0.0f;
    consume_delta(anchor,centred,dx,0.0f,out_dx,unused_dy);
    native<LobbyRotateFn>(LOBBY_ROTATE)(mgr,out_dx);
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

bool check_call(unsigned char* site,size_t site_rva,size_t target_rva){
    unsigned char expected[5]{0xe8};
    const int32_t disp=int32_t(target_rva-site_rva-5);
    std::memcpy(expected+1,&disp,4);
    return readable(site,5) && !std::memcmp(site,expected,5);
}

void emit_relay(unsigned char* slot,const void* target){
    slot[0]=0xff;
    slot[1]=0x25;
    std::memset(slot+2,0,4);
    std::memcpy(slot+6,&target,8);
}

bool install(){
    load_preference();
    auto* g=game();
    auto* world_site=g+CAMERA_TURN_SITE;
    auto* lobby_site=g+LOBBY_ROTATE_SITE;
    if(!check_call(world_site,CAMERA_TURN_SITE,CAMERA_TURN)
       || !check_call(lobby_site,LOBBY_ROTATE_SITE,LOBBY_ROTATE)){
        AetherfallCameraDiagnostics[0]=2;
        return false;
    }
    unsigned char* relay=alloc_near();
    if(!relay){AetherfallCameraDiagnostics[0]=3;return false;}
    unsigned char* world_relay=relay;
    unsigned char* lobby_relay=relay+0x20;
    emit_relay(world_relay,reinterpret_cast<const void*>(&camera_turn));
    emit_relay(lobby_relay,reinterpret_cast<const void*>(&lobby_rotate));
    DWORD prior=0,old_world=0,old_lobby=0,unused=0;
    if(!VirtualProtect(relay,0x10000,PAGE_EXECUTE_READ,&prior)){
        VirtualFree(relay,0,MEM_RELEASE);AetherfallCameraDiagnostics[0]=3;return false;
    }
    FlushInstructionCache(GetCurrentProcess(),relay,0x40);
    if(!VirtualProtect(world_site,5,PAGE_EXECUTE_READWRITE,&old_world)){
        VirtualFree(relay,0,MEM_RELEASE);AetherfallCameraDiagnostics[0]=3;return false;
    }
    if(!VirtualProtect(lobby_site,5,PAGE_EXECUTE_READWRITE,&old_lobby)){
        VirtualProtect(world_site,5,old_world,&unused);
        VirtualFree(relay,0,MEM_RELEASE);AetherfallCameraDiagnostics[0]=3;return false;
    }
    const int32_t wdisp=int32_t(reinterpret_cast<intptr_t>(world_relay)-reinterpret_cast<intptr_t>(world_site)-5);
    world_site[0]=0xe8;std::memcpy(world_site+1,&wdisp,4);
    const int32_t ldisp=int32_t(reinterpret_cast<intptr_t>(lobby_relay)-reinterpret_cast<intptr_t>(lobby_site)-5);
    lobby_site[0]=0xe8;std::memcpy(lobby_site+1,&ldisp,4);
    VirtualProtect(lobby_site,5,old_lobby,&unused);
    VirtualProtect(world_site,5,old_world,&unused);
    FlushInstructionCache(GetCurrentProcess(),world_site,5);
    FlushInstructionCache(GetCurrentProcess(),lobby_site,5);
    drag_globals_valid=readable(g+DRAG_SAVED_RVA,sizeof(POINT)) && readable(g+DRAG_CENTRED_RVA,sizeof(int));
    installed.store(true,std::memory_order_release);
    AetherfallCameraDiagnostics[0]=1;
    return true;
}
#endif // CAMERA_TURN_LOGIC_ONLY
}
#ifndef CAMERA_TURN_LOGIC_ONLY
bool install_camera_turn(){return camera_turn_fix::install();}
#endif
