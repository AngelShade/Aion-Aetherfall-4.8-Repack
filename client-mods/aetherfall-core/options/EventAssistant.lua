AF.Config:Register('EventAssistant', function()
    return {{id='General', name='General', category='General', order=1, tabs={{id='World Events', name='World Events', order=9, groups={
        {name='World Event assistant', options={
            {kind='toggle', key='enabled', label='Show the World Event assistant', order=1,
             desc='A panel with the world event around you: its part, objective, progress, time left and your medal so far.'},
            {kind='execute', label='Position in MoveUI', action='unlock', text='MoveUI', order=2,
             desc='Open the MoveUI overlay to drag and save the World Event tracker anywhere on screen.'},
            {kind='range', key='offsetX', label='Left/right', unit=' px', order=3, desc='Negative moves left, positive right. 0 is the automatic place (resets any MoveUI drag).'},
            {kind='range', key='offsetY', label='Up/down', unit=' px', order=4, desc='Negative moves up, positive down. 0 is the automatic place (resets any MoveUI drag).'},
            {kind='description', label='You can always drag the World Event box in /moveui while enabled (a live preview appears while unlocked), or via MoveUI above.', width='full', order=5},
        }},
    }}}}}
end)
