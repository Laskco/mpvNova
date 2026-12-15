local mp = require "mp"

local mpeg2_enabled_property = "user-data/mpvnova/shield-mpeg2-fallback"
local mpeg4_enabled_property = "user-data/mpvnova/shield-mpeg4-fallback"

local function matching_fallback_codec()
    local mpeg2_enabled = mp.get_property_native(mpeg2_enabled_property, "no") == "yes"
    local mpeg4_enabled = mp.get_property_native(mpeg4_enabled_property, "no") == "yes"
    if not mpeg2_enabled and not mpeg4_enabled then
        return nil
    end
    local tracks = mp.get_property_native("track-list", {})
    for _, track in ipairs(tracks) do
        if track.type == "video" and not track.image then
            if mpeg2_enabled and track.codec == "mpeg2video" then
                return "MPEG-2"
            end
            if mpeg4_enabled and track.codec == "mpeg4" then
                return "MPEG-4 / Xvid"
            end
        end
    end
    return nil
end

mp.add_hook("on_preloaded", 50, function()
    local matched = matching_fallback_codec()
    if not matched then
        return
    end

    mp.msg.info(matched .. " software fallback: selecting G-NEXT SW before decoder creation")
    mp.set_property("file-local-options/vo", "gpu-next")
    mp.set_property("file-local-options/hwdec", "no")
end)
