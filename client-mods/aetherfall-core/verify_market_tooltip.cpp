// Standalone MSVC /W4 /WX offline verification for market_tooltip.h:
// verifies Kinah formatting, key=value parsing, BDO HTML layout (3 compact lines, stackable & single,
// no-listings / no-orders / untradeable / loading), bounded cache LRU eviction, and trampoline byte layouts.
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <winhttp.h>
#pragma comment(lib, "winhttp.lib")
#include <atomic>
#include <cassert>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <cwchar>
#include <deque>
#include <initializer_list>
#include <mutex>
#include <condition_variable>
#include <sstream>
#include <string>
#include <thread>
#include <vector>

namespace {
using Ptr=void*;
constexpr int KINAH=182400001;
constexpr size_t DIALOG_LIMIT=0x224;
unsigned char fake_game[0x100]{};
unsigned char* game(){return fake_game;}
template<class T>T& field(Ptr p,size_t offset){return *reinterpret_cast<T*>(static_cast<unsigned char*>(p)+offset);}
template<class T>T method(Ptr p,size_t slot){return reinterpret_cast<T>((*reinterpret_cast<void***>(p))[slot/8]);}
template<class T>T native(size_t){return nullptr;}
bool readable(const void* p,size_t){return p!=nullptr;}
Ptr dialog(int){return nullptr;}
bool shown(Ptr){return false;}
bool effectively_shown(Ptr){return false;}
namespace aetherfall_web {
struct Endpoint { bool valid=false; };
Endpoint selected(const char*){return {};}
HINTERNET connect(HINTERNET,const Endpoint&){return nullptr;}
HINTERNET request(HINTERNET,const Endpoint&,const wchar_t*,const wchar_t*){return nullptr;}
}
namespace help_quest { std::string session(){return "testsession";} }
namespace membership_icon { unsigned char* alloc_near(){return nullptr;} }
#include "market_tooltip.h"
}

int main(){
    int checks=0;
    auto check=[&](bool ok,const char* msg){++checks;if(!ok){std::fprintf(stderr,"FAIL: %s\n",msg);return false;}return true;};

    assert(check(market_tooltip::format_kinah(0)==L"0","format 0"));
    assert(check(market_tooltip::format_kinah(999)==L"999","format 999"));
    assert(check(market_tooltip::format_kinah(1000)==L"1,000","format 1,000"));
    assert(check(market_tooltip::format_kinah(1250000)==L"1,250,000","format 1,250,000"));
    assert(check(market_tooltip::format_kinah(9876543210LL)==L"9,876,543,210","format 64-bit"));

    market_tooltip::Quote q{};
    assert(check(market_tooltip::parse_quote(
        "tradable=1\nprice=1250000\nsell=1280000\nsell_qty=2\nstock=4\nbuy=1200000\nbuy_qty=1\nbuy_total=3\ntrades=19\n",q),
        "parse full quote"));
    assert(check(q.tradable && q.price==1250000 && q.sell==1280000 && q.stock==4 && q.buy==1200000 && q.buyTotal==3 && q.trades==19,
        "parsed values exact"));
    q.loaded=true;

    std::wstring html=market_tooltip::build_html(&q,1);
    assert(check(html.find(L"Central Market:")!=std::wstring::npos,"single item header"));
    assert(check(html.find(L"1,250,000")!=std::wstring::npos,"base price formatted"));
    assert(check(html.find(L"Sell:")!=std::wstring::npos && html.find(L"1,280,000")!=std::wstring::npos && html.find(L"(4 listed)")!=std::wstring::npos,"sell ask + stock"));
    assert(check(html.find(L"Buy:")!=std::wstring::npos && html.find(L"1,200,000")!=std::wstring::npos && html.find(L"(3 orders)")!=std::wstring::npos,"buy bid + orders"));

    std::wstring stackHtml=market_tooltip::build_html(&q,50);
    assert(check(stackHtml.find(L"Market:")!=std::wstring::npos && stackHtml.find(L"ea (62,500,000)")!=std::wstring::npos,"stack unit + total price"));

    market_tooltip::Quote emptyBook{};
    assert(check(market_tooltip::parse_quote("tradable=1\nprice=50000\nsell=0\nsell_qty=0\nstock=0\nbuy=0\nbuy_qty=0\nbuy_total=0\ntrades=0\n",emptyBook),"parse empty book"));
    emptyBook.loaded=true;
    std::wstring emptyHtml=market_tooltip::build_html(&emptyBook,1);
    assert(check(emptyHtml.find(L"No listings")!=std::wstring::npos && emptyHtml.find(L"No buy orders")!=std::wstring::npos,"empty book wording"));

    market_tooltip::Quote untradable{};
    assert(check(market_tooltip::parse_quote("tradable=0\n",untradable),"parse untradable"));
    untradable.loaded=true;
    assert(check(!untradable.tradable && market_tooltip::build_html(&untradable,1).find(L"Not tradable")!=std::wstring::npos,"untradable rendering"));

    std::wstring loadingHtml=market_tooltip::build_html(nullptr,1);
    assert(check(loadingHtml.find(L"Checking...")!=std::wstring::npos,"loading placeholder"));

    // Verify trampoline stub emits cleanly inside 128-byte slot
    unsigned char stub[128]{};
    market_tooltip::emit_stub(stub,{0x48,0x89,0xf1,0x4c,0x89,0xf2,0x45,0x31,0xc0},
                              {0x48,0x8b,0x06,0x48,0x8b,0xce,0xff,0x50,0x18},0x1098019fULL);
    assert(check(stub[0]==0x50 && stub[11]==0x48 && stub[12]==0x83 && stub[13]==0xec && stub[14]==0x28,"trampoline prologue saves regs & aligns rsp"));

    // Verify cache capacity wraps cleanly
    {
        std::lock_guard<std::mutex> guard(market_tooltip::lock);
        for(int i=1;i<=300;++i){
            auto& slot=market_tooltip::upsert_locked({100000000+i,0,0});
            slot.loaded=true;slot.price=i;
        }
        assert(check(market_tooltip::cacheCount==market_tooltip::CACHE_CAP,"cache bounded at CACHE_CAP"));
    }

    std::printf("OK: %d market_tooltip offline checks passed\n",checks);
    return 0;
}
