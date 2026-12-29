// Prolog-guarded native dialog toggle (Game.dll 0x952ce0, g_Dialogs dispatcher).
// Requests arriving off the UI thread (e.g. RelicCalc's WorkerLoop) or before the
// UI thread ID is captured are marshaled onto AetherfallCodexTick() so Game.dll
// dialog/UI mutations never run concurrently with rendering.
namespace aion2_shortcuts {

namespace logic {

constexpr size_t MAX_PENDING_TOGGLES = 16;

inline bool should_run_inline(DWORD current_tid, DWORD ui_tid) {
    return ui_tid != 0 && current_tid == ui_tid;
}

struct PendingToggleQueue {
    std::vector<int> ids;

    bool empty() const { return ids.empty(); }
    size_t size() const { return ids.size(); }

    bool enqueue(int id) {
        for (int existing : ids) {
            if (existing == id) return true;
        }
        if (ids.size() >= MAX_PENDING_TOGGLES) return false;
        ids.push_back(id);
        return true;
    }

    std::vector<int> take() {
        std::vector<int> batch;
        batch.swap(ids);
        return batch;
    }
};

} // namespace logic

inline bool allowed_toggle_dialog(int id){
    switch(id){
    case 27:   // inventory_dialog
    case 30:   // player_info_dialog
    case 31:   // system_menu_dialog
    case 174:  // skill_dialog
    case 184:  // quest_dialog
    case 193:  // guild_info_dialog (Legion)
    case 229:  // new_map_dialog (0xe5, World Map)
    case 322:  // indun_colltime_dialog (Instance Info)
    case 333:  // party_match_dialog (Find Group / LFG)
        return true;
    default:
        return false;
    }
}

#ifndef AION2_SHORTCUTS_LOGIC_ONLY

inline std::mutex toggle_mutex;
inline logic::PendingToggleQueue pending_toggles;

inline bool toggle_abi_ok(unsigned char* g){
    if(!g)return false;
    constexpr size_t dispatcher=0x952ce0;
    constexpr unsigned char prolog[]={0x48,0x83,0xec,0x28,0x48,0x89,0x5c,0x24,0x40,0x48,0x63,0xda};
    return readable(g+dispatcher,sizeof prolog) && !std::memcmp(g+dispatcher,prolog,sizeof prolog);
}

inline bool toggle_dialog_ui_thread(int id){
    if(!allowed_toggle_dialog(id))return false;
    auto* g=game();
    if(!toggle_abi_ok(g))return false;
    constexpr size_t dispatcher=0x952ce0;
    native<void(*)(Ptr,int)>(dispatcher)(g+DIALOGS,id);
    return true;
}

inline bool toggle_dialog(int id){
    if(!allowed_toggle_dialog(id))return false;
    if(!toggle_abi_ok(game()))return false;
    if(ui_thread::is_current())return toggle_dialog_ui_thread(id);
    std::lock_guard<std::mutex> lock(toggle_mutex);
    return pending_toggles.enqueue(id);
}

inline void flush_pending_toggles(){
    ui_thread::note();
    std::vector<int> batch;
    {
        std::lock_guard<std::mutex> lock(toggle_mutex);
        if(pending_toggles.empty())return;
        batch=pending_toggles.take();
    }
    for(int id:batch)toggle_dialog_ui_thread(id);
}

#endif // AION2_SHORTCUTS_LOGIC_ONLY

}

#ifndef AION2_SHORTCUTS_LOGIC_ONLY
// The stock DlgStart menu resolves these names to the same dispatcher
// used by the game's native menu items.
bool aion2_shortcut_command(const char* name){
    if(!aion2_atlas::active)return false;
    struct ShortcutCommand {const char* widget;int dialog;};
#include "aion2_shortcut_catalog.h"
    for(const auto& command:commands){
        if(std::strcmp(name,command.widget))continue;
        return aion2_shortcuts::toggle_dialog(command.dialog);
    }
    return false;
}
#endif
