-- Deferred options owned by ActionInteract (General -> Controls).
AF.Config:Register('ActionInteract', function()
    return {{id='General', name='General', category='General', order=1, tabs={{id='Controls', name='Controls', order=2, status='Status', groups={
        {name='Aion 2 targeting & F interact', order=1, options={
            {kind='toggle', id='aiAutoTarget', label='Aion 2 auto-target in front', order=1,
             desc='Automatically soft-target the mob, NPC or interactable directly in front of your character. Respects manual clicks, Tab and live combat targets.',
             get=function() return AF:Call('ActionInteract', 'Option', 'autotarget') end,
             set=function(value) return AF:Call('ActionInteract', 'SetOption', 'autotarget', value) end},
            {kind='toggle', id='aiNearbyInteract', label='Nearby interact prompt', order=2,
             desc='Show an on-screen interact prompt near friendly NPCs, lootable corpses, gatherables and quest objects, and press your Interact key (default F) to talk, loot, gather or use. Rebind keys in Options -> Key Mapping -> Controls.',
             get=function() return AF:Call('ActionInteract', 'Option', 'interact') end,
             set=function(value) return AF:Call('ActionInteract', 'SetOption', 'interact', value) end},
            {kind='execute', label='Position interact prompt in MoveUI', action='unlock', text='MoveUI', order=3,
             desc='Open the MoveUI overlay to drag and save the interact prompt anywhere on screen.'},
        }},
        {name='BDO-style NPC dialogue', order=2, options={
            {kind='toggle', id='aiDialogKeys', label='Keyboard dialogue controls', order=1,
             desc='Show numbered [1]-[9], confirm key and > selection markers inside NPC dialogue windows. Rebind Interact / Confirm, Dialogue Option Up, Dialogue Option Down and Dialogue Back in Options -> Key Mapping -> Controls.',
             get=function() return AF:Call('ActionInteract', 'Option', 'dialogkeys') end,
             set=function(value) return AF:Call('ActionInteract', 'SetOption', 'dialogkeys', value) end},
            {kind='description', width='full', order=2,
             label='Keys are configured in the game\'s Options -> Key Mapping -> Controls (Interact & NPC Dialogue). 1-9 select numbered options, Enter confirms, and Esc closes.'},
        }},
    }}}}}
end)
