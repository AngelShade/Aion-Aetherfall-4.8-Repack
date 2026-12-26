#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <cstring>
#include <cmath>
using Ptr=void*;
extern "C" __declspec(dllexport) volatile DWORD AionMarketDiagnostics[4]={3,0,0,0};
template<class T> T method(Ptr o,size_t n){return reinterpret_cast<T>((*reinterpret_cast<void***>(o))[n/8]);}
#ifdef MARKET_TEST
unsigned char* testGame;
extern "C" __declspec(dllexport) void AionMarketTestBase(unsigned char* p){testGame=p;}
unsigned char* game(){return testGame;}
#else
unsigned char* game(){return reinterpret_cast<unsigned char*>(GetModuleHandleW(L"Game.dll"));}
#endif
struct Rect { double x,y,w,h; };
Ptr find(Ptr dialog,const char* name,int type){return method<Ptr(*)(Ptr,const char*,int)>(dialog,0x338)(dialog,name,type);}
extern "C" __declspec(dllexport) int AionMarketCommand(Ptr,Ptr event) {
    if (!event) return 0;
    Ptr button=*static_cast<Ptr*>(event);
    if (!button) return 0;
    const char* name=method<const char*(*)(Ptr)>(button,0xa8)(button);
    if (!name) return 0;
    const char* command=nullptr;
    if (!std::strcmp(name,"central_market_button")) command="/privatewarehouse";
    else if (!std::strcmp(name,"season_pass_button")) command="/seasonpass";
    else if (!std::strcmp(name,"companion_menu_button")) command="/companions";
    else if (!std::strcmp(name,"journey_menu_button")) command="/journey";
    else if (!std::strcmp(name,"wardrobe_menu_button")) command="/wardrobe";
    else if (!std::strcmp(name,"aetherfall_codex_button")) command="/codex";
    else if (!std::strcmp(name,"item_shop") || !std::strcmp(name,"item_shop_gf") || !std::strcmp(name,"item_ingame_web_shop")) command="/privatecashshop";
    if (!command) return 0;
    ++AionMarketDiagnostics[3];
    reinterpret_cast<int(*)(const char*)>(game()+0x628270)(command);
    return 1;
}
extern "C" __declspec(dllexport) void AionMarketLayout(Ptr dialog) {
    if (!dialog) return;
    ++AionMarketDiagnostics[1];
    Ptr button=find(dialog,"central_market_button",0x2001);
    Ptr container=find(dialog,"item_shop_container",0x2008);
    if (!button || !container) return;
    const char* names[]={"item_ingame_web_shop","item_shop_gf","item_shop"};
    Ptr shop=nullptr;
    for (auto name:names) {
        Ptr candidate=find(dialog,name,0x2001);
        if (candidate && (method<int(*)(Ptr)>(candidate,0xb8)(candidate)&1)) {shop=candidate;break;}
    }
    if (!shop) shop=find(dialog,"item_ingame_web_shop",0x2001);
    if (!shop) return;
    auto parent=*reinterpret_cast<Rect*>(static_cast<unsigned char*>(container)+0x50);
    auto anchor=*reinterpret_cast<Rect*>(static_cast<unsigned char*>(shop)+0x50);
    double scale=*reinterpret_cast<double*>(game()+0x1378ec8);
    if (!std::isfinite(scale) || scale<=0 || scale>4) return;
    Rect desired={parent.x+anchor.x-40*scale,parent.y+anchor.y,34*scale,36*scale};
    auto current=*reinterpret_cast<Rect*>(static_cast<unsigned char*>(button)+0x50);
    if (std::memcmp(&desired,&current,sizeof desired)) {
        method<void(*)(Ptr,const Rect*)>(button,0x1a8)(button,&desired);
        ++AionMarketDiagnostics[2];
    }
    // Wardrobe and Codex follow Journey on the same row above Market.
    const char* shortcuts[]={"season_pass_button","companion_menu_button","journey_menu_button","wardrobe_menu_button","aetherfall_codex_button"};
    const double offsets[]={0,-40,40,80,120};
    for (size_t i=0;i<5;++i) {
        Ptr shortcut=find(dialog,shortcuts[i],0x2001);
        if (!shortcut) continue;
        Rect above={desired.x+offsets[i]*scale,desired.y-34*scale,34*scale,32*scale};
        auto previous=*reinterpret_cast<Rect*>(static_cast<unsigned char*>(shortcut)+0x50);
        if (std::memcmp(&above,&previous,sizeof above)) {
            method<void(*)(Ptr,const Rect*)>(shortcut,0x1a8)(shortcut,&above);
            ++AionMarketDiagnostics[2];
        }
    }
}
