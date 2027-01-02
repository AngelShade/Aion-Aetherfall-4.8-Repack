#pragma once
namespace enhance_audio {
constexpr const wchar_t* files[]{L"charge.wav",L"press.wav",L"ok.wav",L"fail.wav",L"ward.wav"};
constexpr const char* names[]{"charge","press","ok","fail","ward"};

// One voice owns the current cue. Buffers live as long as that voice.
struct Player {
    IXAudio2* engine = nullptr;
    IXAudio2MasteringVoice* master = nullptr;
    IXAudio2SourceVoice* voice = nullptr;
    std::array<std::vector<unsigned char>,std::size(files)> clips;
    ~Player() {
        if (voice) voice->DestroyVoice();
        if (master) master->DestroyVoice();
        if (engine) engine->Release();
    }
    void stop() { voice->Stop(); voice->FlushSourceBuffers(); }
    void play(size_t index,float gain) {
        stop();
        if (gain <= 0) return;
        XAUDIO2_BUFFER buf{};
        buf.Flags = XAUDIO2_END_OF_STREAM;
        buf.AudioBytes = static_cast<UINT32>(clips[index].size());
        buf.pAudioData = clips[index].data();
        voice->SetVolume(gain);
        if (SUCCEEDED(voice->SubmitSourceBuffer(&buf))) voice->Start();
    }
};

inline std::vector<unsigned char> load_pcm(const std::filesystem::path& path) {
    std::ifstream in(path,std::ios::binary | std::ios::ate);
    if (!in) return {};
    const auto size = in.tellg();
    if (size < 46 || size > 384044) return {};
    in.seekg(0);
    unsigned char header[44]{};
    if (!in.read(reinterpret_cast<char*>(header),sizeof(header))) return {};
    const unsigned char format[]{16,0,0,0,1,0,1,0,0x80,0xbb,0,0,0,0x77,1,0,2,0,16,0};
    uint32_t data_size{};
    std::memcpy(&data_size,header+40,sizeof(data_size));
    if (std::memcmp(header,"RIFF",4) || std::memcmp(header+8,"WAVEfmt ",8)
        || std::memcmp(header+16,format,sizeof(format)) || std::memcmp(header+36,"data",4)
        || data_size != static_cast<uint32_t>(size)-44 || data_size%2) return {};
    std::vector<unsigned char> pcm(data_size);
    if (!in.read(reinterpret_cast<char*>(pcm.data()),pcm.size())) return {};
    return pcm;
}

inline std::unique_ptr<Player> initialize() {
    wchar_t path[MAX_PATH]{};
    const DWORD count = GetModuleFileNameW(own_module,path,DWORD(std::size(path)));
    if (!count || count >= std::size(path)) return {};
    auto root = std::filesystem::path(path).parent_path().parent_path() / L"Sounds/UI/AetherfallEnhance";
    auto player = std::make_unique<Player>();
    for (size_t i=0; i<std::size(files); ++i) {
        player->clips[i] = load_pcm(root / files[i]);
        if (player->clips[i].empty()) return {};
    }
    if (FAILED(CoInitializeEx(nullptr,COINIT_MULTITHREADED))) return {};
    WAVEFORMATEX format{WAVE_FORMAT_PCM,1,48000,96000,2,16,0};
    const bool ready = SUCCEEDED(XAudio2Create(&player->engine,0,XAUDIO2_DEFAULT_PROCESSOR))
        && SUCCEEDED(player->engine->CreateMasteringVoice(&player->master))
        && SUCCEEDED(player->engine->CreateSourceVoice(&player->voice,&format));
    if (!ready) player.reset();
    CoUninitialize();
    return player;
}

// The same console chain as Login Theme. CrySoundSystem reads the master
// float through ICVar+0x10 at CrySoundSystem.dll RVA 0xe435.
template<class Signature>
inline Signature checked_method(Ptr object,size_t offset) {
    if (!object || !memory_span(object,sizeof(Ptr))) return nullptr;
    auto table = *static_cast<Ptr**>(object);
    if (!table || !memory_span(table,offset+sizeof(Ptr))) return nullptr;
    return reinterpret_cast<Signature>(table[offset/sizeof(Ptr)]);
}
inline float ui_gain() {
    auto g = wardrobe::game();
    if (!g || !memory_span(g+0x1311088,sizeof(Ptr))) return 0.f;
    Ptr sys = *reinterpret_cast<Ptr*>(g+0x1311088);
    auto get_console = checked_method<Ptr(*)(Ptr)>(sys,0x138);
    Ptr console = get_console ? get_console(sys) : nullptr;
    auto find_cvar = checked_method<Ptr(*)(Ptr,const char*,int)>(console,0xc0);
    if (!find_cvar) return 0.f;
    auto flag_is = [&](const char* name,bool expected) {
        Ptr var = find_cvar(console,name,1);
        auto get_int = checked_method<int(*)(Ptr)>(var,0x08);
        return get_int && (get_int(var) != 0) == expected;
    };
    if (!flag_is("s_SoundEnable",true) || !flag_is("s_SFXMute_MASTER",false)
        || !flag_is("s_SFXMute_UI",false)) return 0.f;
    float gain = 1.f;
    for (const char* name : {"s_MasterVolume","s_SFXVolume_UI"}) {
        Ptr var = find_cvar(console,name,1);
        auto get_float = checked_method<float(*)(Ptr)>(var,0x10);
        if (!get_float) return 0.f;
        const float value = get_float(var);
        if (!std::isfinite(value)) return 0.f;
        gain *= std::clamp(value,0.f,1.f);
    }
    return gain;
}

std::future<std::unique_ptr<Player>> loading;
std::unique_ptr<Player> player;
bool requested = false;
std::string queued;
ULONGLONG queued_until = 0;
inline void stop() {
    queued.clear();
    if (player) player->stop();
}
inline void tick(Ptr dialog,bool visible,ULONGLONG now) {
    if (visible && !requested) {
        requested = true;
        loading = std::async(std::launch::async,[] {
            try { return initialize(); }
            catch (...) { return std::unique_ptr<Player>{}; }
        });
    }
    if (loading.valid() && loading.wait_for(std::chrono::seconds(0)) == std::future_status::ready) {
        player = loading.get();
        log(player ? "Enhancement: audio cues loaded" : "Enhancement: audio cues unavailable");
    }
    if (!visible) return;
    auto field = wardrobe::lookup(dialog,"EnhanceNativeSound",0x200b);
    auto command = wardrobe::native_ui::read(field,32);
    if (!command.empty()) {
        wardrobe::native_ui::write(field,L"");
        if (command == "stop") stop();
        else { queued = std::move(command); queued_until = now+300; }
    }
    if (queued.empty()) return;
    if (now > queued_until) { queued.clear(); return; }
    if (!player) return;
    for (size_t i=0; i<std::size(names); ++i) {
        if (queued == names[i]) { player->play(i,ui_gain()); break; }
    }
    queued.clear();
}
}
