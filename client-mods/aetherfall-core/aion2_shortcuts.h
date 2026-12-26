// Prolog-guarded native dialog toggle (Game.dll 0x952ce0, g_Dialogs dispatcher).
namespace aion2_shortcuts {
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
inline bool toggle_dialog(int id){
    if(!allowed_toggle_dialog(id))return false;
    auto* g=game();
    if(!g)return false;
    constexpr size_t dispatcher=0x952ce0;
    constexpr unsigned char prolog[]={0x48,0x83,0xec,0x28,0x48,0x89,0x5c,0x24,0x40,0x48,0x63,0xda};
    if(!readable(g+dispatcher,sizeof prolog) || std::memcmp(g+dispatcher,prolog,sizeof prolog))return false;
    native<void(*)(Ptr,int)>(dispatcher)(g+DIALOGS,id);
    return true;
}
}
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
