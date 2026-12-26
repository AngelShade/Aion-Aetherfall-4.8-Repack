#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <winhttp.h>
#include <algorithm>
#include <atomic>
#include <cassert>
#include <cmath>
#include <cstdio>
#include <mutex>
#include <sstream>
#include <string>
#include <system_error>
#include <thread>
#include <vector>
#include "../shared/web_endpoint.h"

namespace {
using Ptr = void*;
bool g_activeQuest = false;
int boolean(Ptr, bool) { return 1; }
int push(Ptr, const char*) { return 1; }
int push(Ptr, double) { return 1; }
bool active_quest(int) { return g_activeQuest; }
namespace help_quest {
std::string session() { return {}; }
}
}

#include "event_assistant.h"

static bool approx(float a, float b) {
    return std::abs(a - b) < 0.01f;
}

int main() {
    // 1. Parse scalar limits (240), list limits (512), malformed rows, and invalid numbers.
    {
        event_assistant::Data d;
        std::string longObjective(300, 'x');
        std::string body =
            "active=1\r\n"
            "chain=Ambush on the Road\r\n"
            "stage=boss_stage\r\n"
            "objective=" + longObjective + "\r\n"
            "count=3/6\r\n"
            "medal=G\r\n"
            "icon=boss\r\n"
            "group=1\r\n"
            "progress=1500\r\n"
            "seconds=-5\r\n"
            "shield=1\r\n"
            "map=210040000\r\n"
            "x=100.5\r\n"
            "y=200.25\r\n"
            "z=30.0\r\n"
            "unknown_key=ignored\r\n"
            "bosses=210040000:500:600:10;0:1:2:3;bad;210020000:700:800:20\r\n"
            "events=210040000:900:1000:15;210040000:1100:1200:25\r\n";
        assert(event_assistant::parse(body, d));
        assert(d.active);
        assert(d.chain == "Ambush on the Road");
        assert(d.objective.size() == 240);
        assert(d.progress == 1000);
        assert(d.seconds == 0);
        assert(d.group == 1 && d.shield == 1);
        assert(d.map == 210040000 && approx(d.x, 100.5f) && approx(d.y, 200.25f) && approx(d.z, 30.0f));
        assert(d.bosses.size() == 2);
        assert(d.events.size() == 2);
        assert(d.bosses[0].map == 210040000 && d.bosses[0].boss && d.bosses[1].map == 210020000 && d.bosses[1].boss);
        assert(!d.events[0].boss && !d.events[1].boss);
    }

    // 2. Parse cap at 512 bytes for bosses/events and 24 spots max.
    {
        std::vector<event_assistant::Spot> out;
        std::string list;
        for (int i = 0; i < 30; ++i) {
            if (!list.empty()) list += ';';
            list += "210040000:" + std::to_string(i * 20) + ":100:10";
        }
        event_assistant::parse_bosses(list, out);
        assert(out.size() == 24);

        event_assistant::Data d;
        std::string hugeEvents;
        for (int i = 0; i < 40; ++i) {
            hugeEvents += "210040000:" + std::to_string(1000 + i * 25) + ":2000:50;";
        }
        assert(hugeEvents.size() > 512);
        assert(event_assistant::parse("events=" + hugeEvents + "\n", d));
        assert(!d.events.empty());
        assert(d.events.size() <= 24);
    }

    // 3. spot() and markers(shownWorld) priority, deduplication (8 m), max 4 pins, and outcome fallback.
    {
        std::lock_guard<std::mutex> guard(event_assistant::lock);
        event_assistant::Data d;
        d.active = true;
        d.chain = "Test";
        d.outcome = "";
        d.map = 210040000;
        d.x = 100.0f;
        d.y = 200.0f;
        d.z = 10.0f;
        d.bosses = {
            {true, 210040000, 104.0f, 203.0f, 10.0f, true},  // distance 5m < 8m -> dedup against active, upgrades boss=true
            {true, 210040000, 300.0f, 400.0f, 15.0f, true},  // distinct boss on 210040000
            {true, 210020000, 500.0f, 600.0f, 20.0f, true},  // different map
        };
        d.events = {
            {true, 210040000, 305.0f, 402.0f, 15.0f, false},  // within 8m of boss -> dedup
            {true, 210040000, 700.0f, 800.0f, 25.0f, false},  // spot #3 on 210040000
            {true, 210040000, 900.0f, 950.0f, 30.0f, false},  // spot #4 on 210040000
            {true, 210040000, 1100.0f, 1200.0f, 35.0f, false}, // capped at 4!
        };
        d.at = GetTickCount64();
        event_assistant::data = d;
    }

    auto sTop = event_assistant::spot(210040000);
    assert(sTop.active && approx(sTop.x, 100.0f) && approx(sTop.y, 200.0f));
    auto sOther = event_assistant::spot(210020000);
    assert(sOther.active && sOther.boss && approx(sOther.x, 500.0f));
    assert(!event_assistant::spot(220020000).active);

    auto m21004 = event_assistant::markers(210040000);
    assert(m21004.size() == 4);
    assert(approx(m21004[0].x, 100.0f) && m21004[0].boss);
    assert(approx(m21004[1].x, 300.0f) && m21004[1].boss);
    assert(approx(m21004[2].x, 700.0f) && !m21004[2].boss);
    assert(approx(m21004[3].x, 900.0f) && !m21004[3].boss);

    auto mOther = event_assistant::markers(210020000);
    assert(mOther.size() == 1 && approx(mOther[0].x, 500.0f));
    assert(event_assistant::markers(220040000).empty());

    // 4. Linger state (outcome non-empty) falls through spot() to bosses/events on map.
    {
        std::lock_guard<std::mutex> guard(event_assistant::lock);
        event_assistant::data.outcome = "victory";
        event_assistant::data.bosses.clear();
    }
    auto fallbackEvent = event_assistant::spot(210040000);
    assert(fallbackEvent.active && approx(fallbackEvent.x, 305.0f));
    auto mFallback = event_assistant::markers(210040000);
    assert(mFallback.size() == 4 && approx(mFallback[0].x, 305.0f) && approx(mFallback[1].x, 700.0f));

    // 5. tick(false) clears stale events when neither quest nor map is open.
    {
        std::lock_guard<std::mutex> guard(event_assistant::lock);
        event_assistant::data.active = false;
        event_assistant::data.bosses.clear();
        event_assistant::data.at = GetTickCount64() - event_assistant::MAP_POLL_MS - 100;
    }
    event_assistant::questSeen = 0;
    g_activeQuest = false;
    event_assistant::tick(false);
    assert(event_assistant::markers(210040000).empty());

    std::printf("OK: verify_event_assistant passed all assertions\n");
    return 0;
}
