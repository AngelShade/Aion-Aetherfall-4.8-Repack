-- Deferred options owned by Camera.
AF.Config:Register('Camera', function()
    return {{name='Camera',order=9,status='Status',hint='Applies now. Scroll to zoom out. Native restores your original value. Smooth right-drag can be turned off at any time.',rows={
 {order=1,label='Field of view',k='camfov',kind='choice',format='FormatOption'},
 {order=2,label='Maximum zoom distance',k='camdist',kind='choice',format='FormatOption'},
 {order=3,id='camdrag',label='Smooth right-drag & camera',kind='toggle',
  desc='Use raw mouse input when right-dragging in world and Character Select to prevent cursor-warp snaps and stutter. Turn off for stock Aion input.',
  get=function() return AF:Call('Camera','DragFix') end,
  set=function(value) return AF:Call('Camera','SetDragFix',value) end}}}}
end)
