-- Optional Aion 2 brushes for the existing AFUI controls and mover editor.
local root = 'Textures/UI/AetherfallAion2/'
local function brush(name) return root .. 'controls/' .. name .. '.dds' end
local function states(normal, hover, pressed, disabled)
    return {[0]=normal, [1]=hover, [2]=pressed, [256]=normal, [1024]=disabled}
end
local function variants(normal, hover, pressed, selected, selectedHover, disabled)
    local off = brush(disabled)
    return {
        normal = states(normal, brush(hover), brush(pressed), off),
        selected = states(brush(selected), brush(selectedHover), brush(pressed), off),
        disabled = states(off, off, off, off),
    }
end

local title = root .. 'options-title-strip.dds'
local action = root .. 'options-button-face.dds'
local actionFaces = variants(action, 'button-hover', 'button-pressed', 'button-selected', 'button-selected-hover', 'button-disabled')
local dropPanel = brush('dropdown-panel')
AF.Skin.RegisterOptionsStyle('Aion2', {
    title = {normal=states(title, title, title, brush('button-disabled'))},
    action = actionFaces,
    button = actionFaces,
    tab = variants(brush('tab-normal'), 'tab-hover', 'tab-pressed', 'tab-selected', 'tab-selected-hover', 'button-disabled'),
    combo = variants(dropPanel, 'dropdown-hover', 'dropdown-pressed', 'dropdown-selected', 'dropdown-hover', 'dropdown-disabled'),
    dropBackdrop = {normal=states(dropPanel, dropPanel, dropPanel, dropPanel)},
    dropChoice = variants(dropPanel, 'dropdown-hover', 'dropdown-pressed', 'dropdown-selected', 'dropdown-selected-hover', 'dropdown-disabled'),
    window = brush('window'),
    panel = brush('panel'),
    editorPanel = brush('editor-panel'),
    field = brush('input'),
    fieldDisabled = brush('input-disabled'),
    dropdownOpen = brush('dropdown-open'),
    dropdownClosed = brush('dropdown-closed'),
    checkOff = states(brush('check-off'), brush('check-off-hover'), brush('check-off-pressed'), brush('check-off-disabled')),
    checkOn = states(brush('check-on'), brush('check-on-hover'), brush('check-on-pressed'), brush('check-on-disabled')),
    sliderTrack = brush('slider-track'),
    sliderFill = brush('slider-fill'),
    sliderThumb = brush('slider-thumb'),
    mover = {normal=brush('mover-normal'), selected=brush('mover-selected'), hover=brush('mover-hover'), pressed=brush('mover-pressed')},
    borders = {Line=brush('edge'), Aether=brush('edge-focus'), Gold=brush('edge-mover')},
    guide = brush('edge-focus'),
})
