-- Browser methods come from the client's bundled Widget.lua.
local function privateMenuText(text)
    return AFTranslate and AFTranslate(text) or text
end
local function registerPrivateMenu(label, command, icon)
    return RegisterMenu(privateMenuText(label), command, icon)
end
function PrivateCashShop_OnLoad()
    PrivateCashShopBrowser:CreateWebView();
    PrivateCashShop:Hide();
end

function PrivateCashShop_Open()
    PrivateCashShop:Show();
    PrivateCashShop:SetText(privateMenuText("Black Cloud Marketplace"));
    PrivateCashShop:SetRect(0, 0, 1280, 960);
    PrivateCashShopBrowser:LoadUrlWithWebAuth(PRIVATE_CASH_SHOP_URL);
end

function PrivateWarehouse_OnLoad()
    PrivateWarehouseBrowser:CreateWebView();
    PrivateWarehouse:Hide();
end

function PrivateWarehouse_Open()
    PrivateWarehouse:Show();
    PrivateWarehouse:SetText(privateMenuText("Central Market"));
    -- Queue a native layout pass after Show. The market-specific resize hook
    -- replaces this XML seed with the current viewport and sizes its browser.
    PrivateWarehouse:SetRect(0, 0, 1280, 960);
    PrivateWarehouseBrowser:LoadUrlWithWebAuth(PRIVATE_CENTRAL_MARKET_URL);
end

function PrivateSeasonPass_Open()
    if SeasonPassNative_Open then SeasonPassNative_Open() end
end

function PrivateEnhance_Open()
    if EnhanceNative_Open then EnhanceNative_Open() end
end

function PrivateAccount_Open()
    PRIVATE_COMPANIONS_MODE = "account";
    PrivateCompanions_Open(PRIVATE_ACCOUNT_URL, "Aetherfall Account", "account");
end
function PrivateCompanions_Open(url, title, mode)
    if type(url) ~= "string" or not url:match("^https?://") then url = nil end
    if type(title) ~= "string" or title == "" then title = nil end
    if type(mode) ~= "string" or mode == "" then mode = nil end
    PRIVATE_COMPANIONS_MODE = mode or "companions";
    PRIVATE_COMPANIONS_ACTIVE_URL = url or PRIVATE_PLAYERBOTS_URL;
    local target = _G.PrivateCompanions or _G.PrivateWarehouse;
    local browser = _G.PrivateCompanionsBrowser or _G.PrivateWarehouseBrowser;
    if not target or not browser then return end
    target:Show();
    target:SetText(privateMenuText(title or "Player Companions"));
    if target == _G.PrivateWarehouse then target:SetRect(0, 0, 1280, 960); end
    browser:LoadUrlWithWebAuth(PRIVATE_COMPANIONS_ACTIVE_URL);
end

function PrivateHelpRequests_Open()
    -- Game.dll only authenticates exact window addresses, so this opens the normal
    -- Companions page; the native bridge adds the help section to that navigation.
    if AetherfallCore then AetherfallCore('helpview') end
    PrivateCompanions_Open();
end

function PrivateCodex_Open()
    -- Game.dll only authenticates exact window addresses, so this opens the normal
    -- Central Market route; the native bridge rewrites that navigation to /market/codex.
    if AetherfallCore then AetherfallCore('codexview') end
    PrivateWarehouse:Show();
    PrivateWarehouse:SetText(privateMenuText("Aetherfall Codex"));
    PrivateWarehouse:SetRect(0, 0, 1280, 960);
    PrivateWarehouseBrowser:LoadUrlWithWebAuth(PRIVATE_CENTRAL_MARKET_URL);
end

function PrivateWardrobe_OnLoad()
    WardrobeNative_OnLoad();
end

function PrivateWardrobe_Open()
    WardrobeNative_Open();
end

function PrivateJourney_OnLoad()
    PrivateJourneyBrowser:CreateWebView();
    PrivateJourney:Hide();
    this:RegisterEvent("PLAYER_ENTERING_WORLD");
end

function PrivateJourney_OnEvent(this, event, ...)
    if event == "PLAYER_ENTERING_WORLD" then
        PrivateJourney:Hide();
        -- A hidden, authenticated state request shows the choice only for an
        -- eligible character who has not already chosen to play Poeta.
        PrivateJourneyBrowser:LoadUrlWithWebAuth(PRIVATE_JOURNEY_URL);
    end
end

function PrivateJourney_Open()
    PrivateJourney:Show();
    PrivateJourney:SetText(privateMenuText("Choose Your Journey"));
    PrivateJourney:SetRect(0, 0, 1280, 960);
    PrivateJourneyBrowser:LoadUrlWithWebAuth(PRIVATE_JOURNEY_URL);
end

function PrivateMenus_Register()
    if PRIVATE_MENUS_REGISTERED then return end
    PRIVATE_MENUS_REGISTERED = true;
    SlashCmdList["PRIVATEACCOUNT"] = PrivateAccount_Open;
    SLASH_PRIVATEACCOUNT1 = "/account";
    SLASH_PRIVATEACCOUNT2 = "/boons";
    SlashCmdList["PRIVATECOMPANIONS"] = PrivateCompanions_Open;
    SLASH_PRIVATECOMPANIONS1 = "/companions";
    SlashCmdList["PRIVATEHELPREQUESTS"] = PrivateHelpRequests_Open;
    SLASH_PRIVATEHELPREQUESTS1 = "/helprequests";
    SlashCmdList["PRIVATECODEX"] = PrivateCodex_Open;
    SLASH_PRIVATECODEX1 = "/codex";
    registerPrivateMenu("Aetherfall Codex", SLASH_PRIVATECODEX1, "aetherfall_codex_up");
    registerPrivateMenu("Player Companions", SLASH_PRIVATECOMPANIONS1, "v5_start_menu_relic_up");
    SlashCmdList["PRIVATESEASONPASS"] = PrivateSeasonPass_Open;
    SLASH_PRIVATESEASONPASS1 = "/seasonpass";
    SlashCmdList["PRIVATEENHANCE"] = PrivateEnhance_Open;
    SLASH_PRIVATEENHANCE1 = "/enhance";
    registerPrivateMenu("Enhancement", SLASH_PRIVATEENHANCE1, "v5_start_menu_relic_up");
    -- The incremental pass package supplies its own ticket skin/registration.
    -- The general menu builder can also target clients without that resource.
    registerPrivateMenu("Aetherfall Season Pass", SLASH_PRIVATESEASONPASS1, PRIVATE_SEASON_PASS_ICON or "v5_start_menu_relic_up");
    SlashCmdList["PRIVATEJOURNEY"] = PrivateJourney_Open;
    SLASH_PRIVATEJOURNEY1 = "/journey";
    registerPrivateMenu("Choose Your Journey", SLASH_PRIVATEJOURNEY1, "v5_start_menu_relic_up");
    SlashCmdList["PRIVATECASHSHOP"] = PrivateCashShop_Open;
    SLASH_PRIVATECASHSHOP1 = "/privatecashshop";
    SlashCmdList["PRIVATEWAREHOUSE"] = PrivateWarehouse_Open;
    SLASH_PRIVATEWAREHOUSE1 = "/privatewarehouse";
    SlashCmdList["PRIVATEWARDROBE"] = PrivateWardrobe_Open;
    SLASH_PRIVATEWARDROBE1 = "/wardrobe";
    for _, entry in ipairs(PRIVATE_SERVER_MENUS) do
        if entry.command == "transmog" then
            registerPrivateMenu(entry.label, SLASH_PRIVATEWARDROBE1, entry.icon);
        elseif entry.command == "warehouse" then
            registerPrivateMenu(entry.label, SLASH_PRIVATEWAREHOUSE1, entry.icon);
        else
            registerPrivateMenu(entry.label, "/say ." .. entry.command, entry.icon);
        end
    end
    -- The native HUD Shop shortcut opens PRIVATECASHSHOP directly.
end
