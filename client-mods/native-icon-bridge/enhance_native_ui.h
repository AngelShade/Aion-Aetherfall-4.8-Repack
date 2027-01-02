// Native BDO-style Enhancement floating dialog bridge (zero HTML, zero CSS, zero Awesomium).
// Reuses the proven Season Pass WinHTTP worker + 16-channel chunked edit-box IPC + native icon
// cropping + native Game.dll item tooltips. Never resizes PrivateEnhance to full screen; Lua/XML
// owns its compact, movable floating geometry.
namespace enhance_native {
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
ULONGLONG visual_poll = 0;
unsigned (*icon_side)(unsigned) = nullptr;

inline Ptr find_dialog() {
    auto g = game();
    if (!g) return nullptr;
    for (int id = 0x20e; id <= 0x221; ++id) {
        if (!is_plugin_slot(id)) continue;
        Ptr p = *reinterpret_cast<Ptr*>(g + 0x13875c0 + id * 8);
        if (!p) continue;
        const char* n = method<const char*(__cdecl*)(Ptr)>(p, 0xa8)(p);
        if (n && !std::strcmp(n, "PrivateEnhance") && lookup(p, "EnhanceNativeTx", 0x200b)) return p;
    }
    return nullptr;
}

inline bool is_icon_widget_name(const std::string& name) {
    return name == "ENAnvilIcon"
        || name == "ENStoneIcon"
        || name == "ENSuppIcon"
        || season_pass_native::check_numbered_name(name, "ENGearIcon", 1, 8);
}

inline bool is_tooltip_widget_name(const std::string& name) {
    return name == "ENAnvilIconBtn"
        || name == "ENStoneIconBtn"
        || name == "ENSuppIconBtn"
        || season_pass_native::check_numbered_name(name, "ENGearRow", 1, 8);
}

inline std::string rx_name(size_t index) {
    return index ? "EnhanceNativeRx" + std::to_string(index) : "EnhanceNativeRx";
}

inline void apply_tooltips(uint8_t* g, Ptr dialog, const std::string& command) {
    if (!season_pass_native::tooltip_abi_ok(g)) return;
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
            season_pass_native::clear_tooltip(g, it->first);
            it = bound_tooltips.erase(it);
        } else {
            ++it;
        }
    }
    for (const auto& kv : desired) {
        auto existing = bound_tooltips.find(kv.first);
        if (existing == bound_tooltips.end() || existing->second != kv.second) {
            season_pass_native::bind_tooltip(g, kv.first, kv.second);
            bound_tooltips[kv.first] = kv.second;
        }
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
    Result result{epoch, sequence, "{\"error\":\"Enhancement could not connect. Click Refresh.\"}"};
    try {
        const auto endpoint = aetherfall_web::selected(session.c_str());
        if (!endpoint.valid) {
            result.body = aetherfall_web::error_json(endpoint.error);
            return result;
        }
        if (!params.empty()) params += "&";
        params += "session_id=" + session;
        native_ui::Internet transport{WinHttpOpen(L"Aion Native Enhancement/1", WINHTTP_ACCESS_TYPE_NO_PROXY, nullptr, nullptr, 0)};
        if (!transport.handle) return result;
        WinHttpSetTimeouts(transport.handle, 2500, 2500, 5000, 10000);
        native_ui::Internet connection{aetherfall_web::connect(transport.handle, endpoint)};
        if (!connection.handle) return result;
        std::wstring path = L"/market/enhance/";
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
            if (body.size() + got > 524288) return result;
            body.append(chunk.data(), got);
        } while (got);
        if (!body.empty()) result.body = std::move(body);
    } catch (...) {}
    return result;
}

inline void reset_active_state() {
    if (active_visible) enhance_audio::stop();
    active = nullptr;
    active_visible = false;
    ++generation;
    previous_meta.clear();
    response_body.clear();
    response_offset = 0;
    icon_widgets.clear();
    bound_tooltips.clear();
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
    if (visible && !active_visible) visual_poll = 0;
    if (!visible && active_visible) enhance_audio::stop();
    active_visible = visible;

    deliver_response();
    const std::string session = native_ui::token();
    const auto now = GetTickCount64();
    enhance_audio::tick(active, visible, now);
    if (visible && session.empty() && now >= auth_retry) {
        auth_retry = now + 10000;
        reinterpret_cast<void(__cdecl*)()>(g + 0x3321c0)();
    }

    Ptr tx = lookup(active, "EnhanceNativeTx", 0x200b);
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
            const std::string msg = std::to_string(parsed_seq) + "|0|1\n{\"error\":\"Invalid enhancement request.\"}";
            native_ui::write(lookup(active, "EnhanceNativeRx", 0x200b), native_ui::wide(msg));
        }
    }

    const double width = *reinterpret_cast<double*>(g + 0x1378ea8);
    const double height = *reinterpret_cast<double*>(g + 0x1378eb0);
    if (!std::isfinite(width) || !std::isfinite(height) || width < 640 || height < 480 || width > 16384 || height > 16384)
        return;

    // Intentionally NOT full-screen: leave PrivateEnhance's compact movable rect under Lua/XML control.
    if (visible) {
        Ptr icons_tx = lookup(active, "EnhanceNativeIcons", 0x200b);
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

        Ptr hover_tx = lookup(active, "EnhanceNativeHover", 0x200b);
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
        native_ui::write(lookup(active, "EnhanceNativeMeta", 0x200b), meta);
        previous_meta = meta;
    }
}

} // namespace enhance_native
