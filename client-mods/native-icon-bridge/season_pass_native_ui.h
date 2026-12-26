// Native Aion Season Pass UI-thread bridge (zero HTML, zero CSS, zero Awesomium).
// Runs async WinHTTP requests on a worker thread (never touches Game.dll/widgets/Lua),
// delivers chunked JSON via 16 acknowledged edit-box channels (900 UTF-8 bytes each,
// well under the client's 1,023-byte GetWidgetText ceiling), crops native DDS item icons
// to 40/64 px via AionIconBridge.index, and binds native Aion item tooltips directly onto
// hoverable UIButton widgets via Game.dll's URI parser (0x131820) + SetTooltipInfo (0x5ad590)
// + ClearTooltipInfo (0x5ad3f0) — never the Awesomium-only 0x12e7e0 browser queue.
namespace season_pass_native {
using namespace wardrobe;

struct Result { unsigned generation, sequence; std::string body; };
std::future<Result> pending;
Ptr active = nullptr;
bool active_visible = false;
unsigned generation = 0;
ULONGLONG auth_retry = 0;
std::wstring previous_meta;
std::string response_body;
unsigned response_sequence = 0;
size_t response_offset = 0;
constexpr size_t response_channels = 16, chunk_bytes = 900;

struct Icon { Ptr widget; unsigned item; };
std::vector<Icon> icon_widgets;
std::unordered_map<Ptr, unsigned> bound_tooltips;
bool tooltips_logged = false;
bool tooltip_abi_logged = false;
ULONGLONG visual_poll = 0;
unsigned (*icon_side)(unsigned) = nullptr;

inline Ptr find_dialog() {
    auto g = game();
    if (!g) return nullptr;
    for (int id = 0x206; id <= 0x221; ++id) {
        if (!is_plugin_slot(id)) continue;
        Ptr p = *reinterpret_cast<Ptr*>(g + 0x13875c0 + id * 8);
        if (!p) continue;
        const char* n = method<const char*(__cdecl*)(Ptr)>(p, 0xa8)(p);
        if (n && !std::strcmp(n, "PrivateSeasonPass") && lookup(p, "SeasonPassNativeTx", 0x200b)) return p;
    }
    return nullptr;
}

inline bool check_numbered_name(const std::string& name, const char* prefix, int lo, int hi) {
    const size_t n = std::strlen(prefix);
    if (name.size() <= n || name.compare(0, n, prefix) != 0) return false;
    int v = 0;
    for (size_t i = n; i < name.size(); ++i) {
        if (name[i] < '0' || name[i] > '9') return false;
        v = v * 10 + (name[i] - '0');
        if (v > hi) return false;
    }
    return v >= lo && v <= hi;
}

inline bool is_icon_widget_name(const std::string& name) {
    return name == "SPModalIcon"
        || check_numbered_name(name, "SPCellIcon", 1, 15)
        || check_numbered_name(name, "SPFinIcon", 1, 3)
        || check_numbered_name(name, "SPPassFinIcon", 1, 3)
        || check_numbered_name(name, "SPHistIcon", 1, 8)
        || check_numbered_name(name, "SPBoxIcon", 1, 12);
}

inline bool is_tooltip_widget_name(const std::string& name) {
    return name == "SPModalIconWell"
        || check_numbered_name(name, "SPCell", 1, 15)
        || check_numbered_name(name, "SPFinBtn", 1, 3)
        || check_numbered_name(name, "SPPassFinBtn", 1, 3)
        || check_numbered_name(name, "SPHistRow", 1, 8)
        || check_numbered_name(name, "SPBoxRow", 1, 12);
}

inline std::string rx_name(size_t index) {
    return index ? "SeasonPassNativeRx" + std::to_string(index) : "SeasonPassNativeRx";
}

// Game.dll native tooltip ABI (verified on 4.8 NA x64 Game.dll, matching evt 0x26 at 0x13281d..0x1328ae):
//  - 0xb7fa28 / 0xb7fa00 / 0xb7fa10: MSVCP80 wstring ctor / assign(const wchar_t*) / dtor (40-byte ABI)
//  - 0x131820(TooltipInfo*, NativeWString*): parses "nc://aion.ItemInfo/ItemTooltip?..." -> type=0x1c, sub=0
//  - 0x5ad590(UIWidget*, const TooltipInfo*): UIWidget::SetTooltipInfo (writes +0x220/+0x230/+0x258..+0x278)
//  - 0x5ad3f0(UIWidget*): UIWidget::ClearTooltipInfo (zeros +0x220 and clears +0x230)
struct NativeWString {
    uint8_t* g;
    alignas(8) unsigned char data[40]{};
    explicit NativeWString(uint8_t* game_base) : g(game_base) {
        (*reinterpret_cast<void(__cdecl**)(Ptr)>(g + 0xb7fa28))(data);
    }
    NativeWString(uint8_t* game_base, const wchar_t* value) : NativeWString(game_base) {
        (*reinterpret_cast<void(__cdecl**)(Ptr, const wchar_t*)>(g + 0xb7fa00))(data, value);
    }
    ~NativeWString() {
        (*reinterpret_cast<void(__cdecl**)(Ptr)>(g + 0xb7fa10))(data);
    }
    NativeWString(const NativeWString&) = delete;
    NativeWString& operator=(const NativeWString&) = delete;
};

struct NativeTooltipInfo {
    int32_t type = 0;
    int32_t sub = 0;
    int32_t delay = 0xc8;
    float scale = 1.0f;
    alignas(8) unsigned char text[40]{};
    uint64_t extra[5]{};
};
static_assert(sizeof(NativeTooltipInfo) == 0x60);
static_assert(offsetof(NativeTooltipInfo, text) == 0x10);
static_assert(offsetof(NativeTooltipInfo, extra) == 0x38);

inline bool tooltip_abi_ok(uint8_t* g) {
    if (!g) return false;
#ifndef AION_SEASON_PASS_TEST_SKIP_PROLOGUE
    static const uint8_t parse_sig[] = {0x48,0x8b,0xc4,0x48,0x83,0xec,0x78,0x48,0x89,0x68,0x10,0x48,0x8b,0xe9,0x48,0x89};
    static const uint8_t set_sig[]   = {0x48,0x83,0xec,0x28,0x48,0x89,0x5c,0x24,0x40,0xc7,0x81,0x20,0x02,0x00,0x00,0x00};
    static const uint8_t clear_sig[] = {0x40,0x53,0x48,0x83,0xec,0x20,0x48,0x8b,0xd9,0xc7,0x81,0x20,0x02,0x00,0x00,0x00};
    if (std::memcmp(g + 0x131820, parse_sig, sizeof(parse_sig)) != 0) return false;
    if (std::memcmp(g + 0x5ad590, set_sig,   sizeof(set_sig))   != 0) return false;
    if (std::memcmp(g + 0x5ad3f0, clear_sig, sizeof(clear_sig)) != 0) return false;
#endif
    return *reinterpret_cast<Ptr*>(g + 0xb7fa28) != nullptr
        && *reinterpret_cast<Ptr*>(g + 0xb7fa00) != nullptr
        && *reinterpret_cast<Ptr*>(g + 0xb7fa10) != nullptr;
}

inline void bind_tooltip(uint8_t* g, Ptr widget, unsigned item) {
    if (!g || !widget || item < 100000000 || item > 199999999) return;
    NativeTooltipInfo info{};
    (*reinterpret_cast<void(__cdecl**)(Ptr)>(g + 0xb7fa28))(info.text);
    struct TextGuard {
        uint8_t* base;
        Ptr text;
        ~TextGuard() { (*reinterpret_cast<void(__cdecl**)(Ptr)>(base + 0xb7fa10))(text); }
    } guard{g, info.text};
    const std::wstring url = L"nc://aion.ItemInfo/ItemTooltip?item="
        + std::to_wstring(item)
        + L"&count=1&enchant_count=0&authorize_count=0";
    NativeWString src(g, url.c_str());
    reinterpret_cast<void(__cdecl*)(Ptr, Ptr)>(g + 0x131820)(&info, src.data);
    reinterpret_cast<void(__cdecl*)(Ptr, const void*)>(g + 0x5ad590)(widget, &info);
    field<int>(widget, 0x224) = info.sub;
}

inline void clear_tooltip(uint8_t* g, Ptr widget) {
    if (!g || !widget) return;
    reinterpret_cast<void(__cdecl*)(Ptr)>(g + 0x5ad3f0)(widget);
}

inline void apply_tooltips(uint8_t* g, Ptr dialog, const std::string& command) {
    if (!tooltip_abi_ok(g)) {
        if (!tooltip_abi_logged) {
            tooltip_abi_logged = true;
            log("SeasonPass: native tooltip ABI mismatch; tooltips disabled");
        }
        return;
    }
    std::unordered_map<Ptr, unsigned> desired;
    if (command != "clear") {
        for (const auto& entry : native_ui::split(command, ',')) {
            if (entry.empty()) continue;
            auto parts = native_ui::split(entry, ':');
            if (parts.size() != 2 || !is_tooltip_widget_name(parts[0])) continue;
            try {
                const unsigned item = native_ui::number(parts[1], 199999999);
                if (item < 100000000) continue;
                Ptr p = lookup(dialog, parts[0].c_str(), 0x2001);
                if (p) desired[p] = item;
            } catch (...) {}
        }
    }
    for (auto it = bound_tooltips.begin(); it != bound_tooltips.end();) {
        if (desired.find(it->first) == desired.end()) {
            clear_tooltip(g, it->first);
            it = bound_tooltips.erase(it);
        } else {
            ++it;
        }
    }
    for (const auto& kv : desired) {
        auto existing = bound_tooltips.find(kv.first);
        if (existing == bound_tooltips.end() || existing->second != kv.second) {
            bind_tooltip(g, kv.first, kv.second);
            bound_tooltips[kv.first] = kv.second;
        }
    }
    if (!tooltips_logged && !bound_tooltips.empty()) {
        tooltips_logged = true;
        log(("SeasonPass: native item tooltips bound (" + std::to_string(bound_tooltips.size()) + ")").c_str());
    }
}

inline void deliver_response() {
    if (response_body.empty() || !active) return;
    std::array<Ptr, response_channels> channels{};
    for (size_t i = 0; i < channels.size(); ++i) {
        channels[i] = lookup(active, rx_name(i).c_str(), 0x200b);
        if (!channels[i] || !native_ui::read(channels[i], 1023).empty()) return;
    }
    for (auto channel : channels) {
        size_t end = (std::min)(response_offset + chunk_bytes, response_body.size());
        while (end < response_body.size() && (uint8_t(response_body[end]) & 0xc0) == 0x80) --end;
        const bool final_chunk = (end == response_body.size());
        std::string packet = std::to_string(response_sequence) + "|"
                           + std::to_string(response_offset) + "|"
                           + (final_chunk ? "1" : "0") + "\n";
        packet += response_body.substr(response_offset, end - response_offset);
        native_ui::write(channel, native_ui::wide(packet));
        response_offset = end;
        if (final_chunk) {
            response_body.clear();
            response_offset = 0;
            break;
        }
    }
}

Result request(unsigned epoch, unsigned sequence, bool post, std::string params, std::string session) {
    Result result{epoch, sequence, "{\"error\":\"Season Pass could not connect. Click Refresh to retry.\"}"};
    try {
        const auto endpoint = aetherfall_web::selected(session.c_str());
        if (!endpoint.valid) {
            result.body = aetherfall_web::error_json(endpoint.error);
            return result;
        }
        if (!params.empty()) params += "&";
        params += "session_id=" + session;
        native_ui::Internet transport{WinHttpOpen(L"Aion Native SeasonPass/1", WINHTTP_ACCESS_TYPE_NO_PROXY, nullptr, nullptr, 0)};
        if (!transport.handle) return result;
        WinHttpSetTimeouts(transport.handle, 3000, 3000, 6000, 12000);
        native_ui::Internet connection{aetherfall_web::connect(transport.handle, endpoint)};
        if (!connection.handle) return result;
        std::wstring path = L"/market/pass/";
        path += post ? L"action" : L"state?" + native_ui::wide(params);
        native_ui::Internet query{aetherfall_web::request(connection.handle, endpoint, post ? L"POST" : L"GET", path.c_str())};
        if (!query.handle) return result;
        DWORD redirects = WINHTTP_OPTION_REDIRECT_POLICY_NEVER;
        WinHttpSetOption(query.handle, WINHTTP_OPTION_REDIRECT_POLICY, &redirects, sizeof(redirects));
        const auto headers = aetherfall_web::form_headers(endpoint);
        if (!WinHttpSendRequest(query.handle, headers.c_str(), DWORD(-1),
                                post ? params.data() : nullptr,
                                post ? DWORD(params.size()) : 0,
                                post ? DWORD(params.size()) : 0, 0)
            || !WinHttpReceiveResponse(query.handle, nullptr)) {
            return result;
        }
        std::string body;
        std::array<char, 16384> chunk{};
        DWORD got = 0;
        do {
            if (!WinHttpReadData(query.handle, chunk.data(), DWORD(chunk.size()), &got)) return result;
            if (body.size() + got > 1048576) return result;
            body.append(chunk.data(), got);
        } while (got);
        if (!body.empty()) result.body = std::move(body);
    } catch (...) {}
    return result;
}

inline void reset_active_state() {
    active = nullptr;
    active_visible = false;
    ++generation;
    previous_meta.clear();
    response_body.clear();
    response_offset = 0;
    icon_widgets.clear();
    bound_tooltips.clear();
    tooltips_logged = false;
    tooltip_abi_logged = false;
    visual_poll = 0;
}

inline void on_destroy(Ptr widget) {
    if (widget && widget == active) reset_active_state();
}

void tick() {
    auto g = game();
    if (!g) return;
    Ptr dialog = find_dialog();
    if (dialog != active) {
        reset_active_state();
        active = dialog;
    }
    if (pending.valid() && pending.wait_for(std::chrono::seconds(0)) == std::future_status::ready) {
        auto result = pending.get();
        if (active && result.generation == generation) {
            response_body = std::move(result.body);
            response_sequence = result.sequence;
            response_offset = 0;
        }
    }
    if (!active) return;

    const bool visible = (field<uint64_t>(active, 0x30) & 1) != 0;
    if (visible && !active_visible) {
        visual_poll = 0;
    }
    active_visible = visible;

    // Always service background HTTP state prefetch & action delivery even when hidden,
    // so opening Season Pass renders cached state on frame 1 with zero wait.
    deliver_response();
    const std::string session = native_ui::token();
    const auto now = GetTickCount64();
    if (visible && session.empty() && now >= auth_retry) {
        auth_retry = now + 10000;
        reinterpret_cast<void(__cdecl*)()>(g + 0x3321c0)();
    }

    Ptr tx = lookup(active, "SeasonPassNativeTx", 0x200b);
    auto command = native_ui::read(tx, 2048);
    if (!command.empty() && !pending.valid() && !session.empty()) {
        native_ui::write(tx, L"");
        unsigned parsed_seq = 0;
        try {
            auto parts = native_ui::split(command, '|');
            if (!parts.empty()) {
                try { parsed_seq = native_ui::number(parts[0]); } catch (...) {}
            }
            if (parts.size() != 3 || (parts[1] != "G" && parts[1] != "P"))
                throw std::runtime_error("Invalid request");
            const unsigned sequence = native_ui::number(parts[0]);
            pending = std::async(std::launch::async, request, generation, sequence, parts[1] == "P", parts[2], session);
        } catch (...) {
            const std::string msg = std::to_string(parsed_seq) + "|0|1\n{\"error\":\"Invalid Season Pass request.\"}";
            native_ui::write(lookup(active, "SeasonPassNativeRx", 0x200b), native_ui::wide(msg));
        }
    }

    const double width = *reinterpret_cast<double*>(g + 0x1378ea8);
    const double height = *reinterpret_cast<double*>(g + 0x1378eb0);
    if (!std::isfinite(width) || !std::isfinite(height) || width < 640 || height < 480 || width > 16384 || height > 16384)
        return;

    if (visible) {
        const Rect r{0, 0, width, height};
        auto old = rect(active);
        if (old.x || old.y || old.w != width || old.h != height) rect(active, r);

        Ptr icons_tx = lookup(active, "SeasonPassNativeIcons", 0x200b);
        auto icon_cmd = native_ui::read(icons_tx, 4096);
        if (!icon_cmd.empty()) {
            native_ui::write(icons_tx, L"");
            icon_widgets.clear();
            visual_poll = 0;
            for (const auto& item_pair : native_ui::split(icon_cmd, ',')) {
                auto parts = native_ui::split(item_pair, ':');
                if (parts.size() != 2 || !is_icon_widget_name(parts[0])) continue;
                try {
                    const unsigned item = native_ui::number(parts[1], 199999999);
                    Ptr p = lookup(active, parts[0].c_str(), 0x2021);
                    if (p && item >= 100000000) icon_widgets.push_back({p, item});
                } catch (...) {}
            }
        }

        Ptr hover_tx = lookup(active, "SeasonPassNativeHover", 0x200b);
        auto hover_cmd = native_ui::read(hover_tx, 4096);
        if (!hover_cmd.empty()) {
            native_ui::write(hover_tx, L"");
            apply_tooltips(g, active, hover_cmd);
        }

        if (now >= visual_poll) {
            visual_poll = now + 50;
            for (const auto& icon : icon_widgets) {
                native_ui::crop_icon(icon.widget, icon_side ? icon_side(icon.item) : 40);
            }
        }
    }

    const std::wstring meta = std::to_wstring(int(width)) + L"|"
        + std::to_wstring(int(height)) + L"|"
        + (session.empty() ? L"0" : L"1") + L"|";
    if (meta != previous_meta) {
        native_ui::write(lookup(active, "SeasonPassNativeMeta", 0x200b), meta);
        previous_meta = meta;
    }
}

} // namespace season_pass_native
