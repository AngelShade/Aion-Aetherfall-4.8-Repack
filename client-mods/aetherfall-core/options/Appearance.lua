-- Merge into General > Appearance when the options tree is first opened.
AF.Config:Register('Appearance', function()
    return {{id='General', name='General', category='General', order=1, tabs={
        {id='Appearance', name='Appearance', order=1, groups={
            {name='Interface style', order=3, options={
                {kind='toggle', key='aion2Options', label='Aion 2 interface', width='full',
                 desc='Use Aion 2 artwork on supported interface elements in this profile. Requires Launcher Interface mode set to Full HUD.',
                 set=function(value) return AF:Call('Appearance', 'SetAion2', value) end},
            }},
        }},
    }}}
end)
