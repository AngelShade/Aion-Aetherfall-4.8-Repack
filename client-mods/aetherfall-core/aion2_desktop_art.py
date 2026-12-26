"""Aion 2 desktop control art bound to matching 4.8 skin roles."""

from pathlib import PurePosixPath


COMMON = PurePosixPath('Resource/Sprite/Common')
LOBBY = PurePosixPath('Resource/Sprite/Lobby')
POST = PurePosixPath('Resource/Sprite/FWindow_Post')
MINIMAP = PurePosixPath('Resource/Sprite/HUD_Minimap')

HUD = PurePosixPath('Resource/Sprite/HUD')

SPRITES = {
    'main-menu': HUD / 'UT_HUD_Menu_Sprite.png',
    'party-gauge-back': HUD / 'UT_HUD_Party_GagueBG_Sprite.png',
    'party-frame': HUD / 'UT_HUD_PartyList_BG_Sprite.png',
    'sort-inventory': COMMON / 'UT_Common_Btn_Inventory_Sort_Sprite.png',
    'delete-item': COMMON / 'UT_Common_ItemTooltip_Btn_Delete_Sprite.png',
    'emoji': COMMON / 'UT_Common_Btn_Emoji_Sprite.png',
    'party-leader': COMMON / 'UT_Common_Icon_PartyLeader_Sprite.png',
    'trade-locked': COMMON / 'UT_Common_Exchange_StateLock_Sprite.png',
    'map-undo': COMMON / 'UT_Common_Btn_Undo_Sprite.png',
    'map-redo': COMMON / 'UT_Common_Btn_Redo_Sprite.png',
    'character-delete': LOBBY / 'UT_Lobby_Icon_Delete_Sprite.png',
    'character-restore': LOBBY / 'UT_Lobby_Icon_DeleteCancel_Sprite.png',
    'lobby-quit': LOBBY / 'UT_Lobby_Icon_ShutDown_Sprite.png',
    'mail-unread': POST / 'UT_FWindow_Post_Icon_Char_Post_On_Sprite.png',
    'mail-read': POST / 'UT_FWindow_Post_Icon_Char_Post_Off_Sprite.png',
    'mail-attachment-unread': POST / 'UT_FWindow_Post_Icon_Char_AddItem_On_Sprite.png',
    'mail-attachment-read': POST / 'UT_FWindow_Post_Icon_Char_AddItem_Off_Sprite.png',
    'map-party-member': MINIMAP / 'UT_HUD_Minimap_Party_Member_Sprite.png',
    'map-force-member': MINIMAP / 'UT_HUD_Minimap_Force_Member_Sprite.png',
    'map-merchant': MINIMAP / 'UT_HUD_Minimap_Shop_Sprite.png',
    'map-warehouse': MINIMAP / 'UT_HUD_Minimap_Storage_Sprite.png',
}
BACKGROUND_SPRITES = {'party-gauge-back', 'party-frame'}
TEXTURES = {'tab-line': 'Texture/ETC/UT_GradationBH.png'}

ROLES = {
    'v5_tabline_left': 'tab-line',
    'v5_tabline_middle': 'tab-line',
    'v5_tabline_right': 'tab-line',
    'v5_party_leader_marker': 'party-leader',
    'v5_force_leader': 'party-leader',
    'v5_force_leader_large': 'party-leader',
    'v5_party_ctn': 'party-frame',
    'v5_party_gauge_red_bg': 'party-gauge-back',
    'v5_party_gauge_blue_bg': 'party-gauge-back',
    'v5_party_gauge_abnormal_bg': 'party-gauge-back',
    'v5_exchange_lock_on_my': 'trade-locked',
    'v5_exchange_lock_on_other': 'trade-locked',
    'v5_mb_mail_new': 'mail-unread',
    'v5_mb_mail_read': 'mail-read',
    'v5_mb_mail_new_item': 'mail-attachment-unread',
    'v5_mb_mail_read_item': 'mail-attachment-read',
    'v5_radar_party_icon1': 'map-party-member',
    'v5_radar_party_icon_zonemap': 'map-party-member',
    'v5_radar_force_icon1': 'map-force-member',
    'v5_radar_force_icon_zonemap': 'map-force-member',
    'v5_radar_icon_merchant': 'map-merchant',
    'v5_radar_icon_warehouse': 'map-warehouse',
}

BUTTONS = {
    'v5_start_btn': 'main-menu',
    'af_shortcut_v5_start_btn': 'main-menu',
    'v5_force_close': 'close',
    'v5_inv_sort': 'sort-inventory',
    'v5_inv_trashcan': 'delete-item',
    'v5_emoticon_btn': 'emoji',
    'v5_chat_emoticon': 'emoji',
    'map_paint_undo': 'map-undo',
    'map_paint_redo': 'map-redo',
    'v5_select_delete_button': 'character-delete',
    'v5_select_restore_button': 'character-restore',
    'v5_select_quit_button': 'lobby-quit',
    'v5_select_option_button': 'settings',
}

for control, role in BUTTONS.items():
    for suffix, state in (
        ('up', ''), ('over', '-hover'), ('down', '-pressed'), ('disable', '-disabled'),
    ):
        ROLES[f'{control}_{suffix}'] = role + state

