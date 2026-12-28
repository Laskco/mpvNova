# mpvNova Settings Guide

This guide covers the settings and custom panels added by mpvNova. Some controls expose existing mpv features through a TV-friendly interface; those are included so you can understand the complete panel. It is not a reference for every mpv.conf option.

This describes the source on main, which may be ahead of the latest published APK. Defaults below are for a new installation. Saved preferences and imported presets can differ.

## Contents

- [Where to find settings](#where-to-find-settings)
- [Appearance](#appearance)
- [Player controls and remote navigation](#player-controls-and-remote-navigation)
- [Player bar customization](#player-bar-customization)
- [Clock and title customization](#clock-and-title-customization)
- [Title lookup](#title-lookup)
- [Subtitles](#subtitles)
- [Subtitle customization](#subtitle-customization)
- [Audio tools](#audio-tools)
- [HDMI audio passthrough](#hdmi-audio-passthrough)
- [Network and buffering](#network-and-buffering)
- [Decoders and device compatibility](#decoders-and-device-compatibility)
- [Video adjustments and shaders](#video-adjustments-and-shaders)
- [Skipping, seeking, and resume](#skipping-seeking-and-resume)
- [Screensaver](#screensaver)
- [Updates, backups, and support](#updates-backups-and-support)

## Where To Find Settings

Open Settings from the home screen for the full settings pages. During playback, the Settings button opens the player drawer. The Audio and Subtitles buttons open their own panels. **Color Theme Studio**, **Player UI customization**, and **Clock & title customization** have separate live editors in the player drawer's **Interface** tab.

The settings drawer shares stored preferences with the main settings pages; it is not a separate profile. Live appearance changes are visible during editing. Decoder changes can interrupt playback while the pipeline is reconfigured. Network controls marked for the next stream do not change an already-open connection.

The color theme, player bar, and clock/title editors provide **Editor actions** for undo, redo, reverting to the state when the editor opened, and preset import/export. Saving a named preset gives you a reusable setup; copying a surface in the player bar or clock/title editors copies appearance, not the other panel's position or layout.

## Appearance

Open **Settings > Appearance**, or **Color Theme Studio** in the player drawer's **Interface** tab. All color theme controls are shared live between both screens.

The live **Color Theme Studio** organizes controls into **Presets**, **Accent & Focus**, **Surfaces**, and **Text** tabs with a live sample card, built-in and saved custom presets, **Editor actions** (undo, redo, revert, export/import), and **Reset all** (restores the default **Obsidian Cinema** preset).

| Setting | What it changes |
| --- | --- |
| Color preset | 39 built-in presets (20 non-OLED cinema, glass, matte, and borderless presets starting with **Obsidian Cinema** default, plus 19 OLED presets including **OG OLED**, **OG OLED Outline**, smoked OLED, solid OLED, and **OLED Borderless**) and your saved custom presets. |
| Color Theme (Accent palette) | The accent used across the app: 20 calibrated tones (White, Crimson, Coral, Amber, Gold, Copper, Lime, Emerald, Teal, Cyan, Glacier, Ocean, Indigo, Violet, Rose, Blush, Slate, Chrome, Oyster, Ivory), plus **Custom color** to pick any `#RRGGBB` hex color with quick swatches, D-pad Hue/Saturation/Brightness sliders, and a 4x4 hex keypad. |
| Surface base | Panel and card material: Obsidian (default), Pitch Graphite, Warm Carbon, Cool Slate, Accent Subtle, Accent Rich, Pure Black (smoked black glass), OG Pure Black (original black glass rows and smoked panels), OLED Black (deeper near-opaque black), or OLED Void (solid `#000000` surfaces). |
| Panel depth | Dialog glass opacity: Glass, Airy, Standard (default), Deep, or Solid. |
| Panel borders | Border hairline style: None (removes panel, card, and unfocused row borders while keeping D-pad focus rings visible), Minimal, Standard (default), Defined, or Accent Tint. |
| Panel corners | Global corner shape for dialogs, drawer panels, cards, rows, buttons, and toasts: Sharp, Subtle, or Rounded (default). Player bar and clock/title keep their own independent corner radius sliders. |
| Dialog dim | Controls how much the playing video dims behind open dialogs and drawers: Off, Light, Standard (default), or Heavy. |
| Window backdrop | Background behind settings and launcher screens: Ambient Glow (default), Clean Dark, or AMOLED Black. |
| Focus outline | D-pad focus ring color: Match Accent (default), Pure White, Soft Silver, or Warm White. |
| Focus wash | Inner fill strength on focused items: Outline Only (keeps normal row fill and draws only the outline), Subtle, Standard (default), or Vivid. |
| Active indicator | Color for active filter dots and status icons: Match Accent (default), White, Gold, Emerald, Glacier, or Crimson. |
| Text tone | Interface text palette: Crisp White (default, neutral white and gray), Warm White, Cool Ice, or Soft Paper. |
| Secondary contrast | Brightness of secondary labels and muted hints: Soft, Balanced (default), or High. |
| Interface font | The typeface used by the app interface, independently of subtitle fonts and title/clock styling. Also available directly in the player drawer's **Interface** tab. |
| UI scale | Overall interface sizing. Default is 100%. Large values, especially 125% or above, can make panels too large for the screen. |

## Player Controls And Remote Navigation

Open **Settings > Player UI**, or the interface controls in the player drawer.

| Setting | What it changes |
| --- | --- |
| Auto-hide player controls | How long the controls remain visible after interaction. |
| Keep controls visible while paused | Keeps controls visible when paused until you hide them or resume. Default off. |
| Pause when controls show | Pauses while the controls overlay is open. Default off. This is separate from the Hi10P-only option below. |
| Place Settings and PiP in player bar | Moves the top-right actions into the bar. This placement setting defaults off. When moved into the bar, PiP is hidden by default; enable it under Player UI customization > Button order to show it. |
| D-pad up jumps to top controls | Up from the seekbar reaches the top-right actions. Default off; unavailable when those actions are in the bar. |
| Back hides player UI first | The first Back press hides visible controls instead of starting the exit sequence. Default off. |
| Exit with double back press | Requires two Back presses within two seconds to exit. Default on. |
| Hide controls while seeking | Left/Right seeks without opening the normal controls. Default off. |
| Minimal seekbar while seeking | Shows a slim seekbar/time display instead of the full controls. Default off. This and Hide controls while seeking are alternative modes. |
| Remote button for next chapter | Assigns a remote key to the next-chapter action. Unassigned by default. |
| Reset player UI settings | Resets the UI preference group without resetting playback, audio, or subtitle settings. |

The chapter button skips on a short press; holding it with the remote opens the chapter picker. With the seekbar below the control row, Down from the row reaches it; with the seekbar above, Up reaches it.

## Player Bar Customization

Open **Player UI customization** during playback. The tabs are **Presets**, **Player bar style**, **Seekbar and layout**, and **Button order**. These settings change the bar, not the video's resolution or subtitle appearance.

### Presets And Surface

| Setting | What it changes |
| --- | --- |
| Built-in presets | 17 built-in presets (including Default, Minimal, Cinema, Compact, Dock, Edge to edge, Sleek, and more) provide starting layouts. |
| Saved presets | Save and reuse your customized bar. The editor shows when you have modified a saved preset. |
| Surface style | Glass, Flat, or Transparent panel treatment. |
| Panel opacity | How opaque the bar background is. |
| Backdrop strength | Darkening behind the controls, separate from panel opacity. |
| Gradient | The panel's gradient treatment. |
| Panel outline / outline width | Whether the panel border is drawn and its thickness. |
| Corner radius | How rounded the panel corners are. |
| Elevation | The panel's raised/shadow appearance. |
| Button treatment | Minimal, Soft, or Block backgrounds for controls. |
| Icon/text outline | Adds contrast around control icons and labels. |

### Layout, Seekbar, And Time

| Setting | What it changes |
| --- | --- |
| Panel width | How much of the available horizontal space the bar occupies. |
| Density | Compact, Standard, or Comfortable spacing. |
| Vertical offset | Moves the bar vertically. |
| Horizontal, top, and bottom padding | Space between the panel edge and its contents. |
| Row spacing | Space between the seekbar and the control row. |
| Seekbar size | Thin, Standard, or Thick track. |
| Seekbar position | Above or below the buttons; remote navigation follows that placement. |
| Seekbar inset | Horizontal inset of the track. |
| Seekbar visibility | Shows or hides the normal seekbar. |
| Played, buffered, and unplayed colors | Independent colors for the track's three portions. Step Left/Right through built-in colors or press OK on the value pill to open the custom hex color picker. |
| Chapter markers | Show or hide chapter positions. |
| Chapter marker color, shape, and size | Color (built-in or custom `#RRGGBB`), Ticks or Dots, and marker sizing. |
| Current chapter emphasis | Emphasizes the current chapter marker. |
| Seekbar thumb size, shape, glow, center color, outline, and outline color | The seek position indicator: Small/Standard/Large; Ring/Solid/Diamond/Vertical pill; optional glow; independent center color (built-in or custom `#RRGGBB`); **Thumb outline** toggle (On/Off); and **Thumb outline color** (Theme default, App color, White, Black, any accent color, or custom `#RRGGBB`). |
| Time visibility | Shows or hides the playback-time readout. |
| Time mode | Player default, elapsed/total, elapsed/remaining, or remaining only. |
| Time text size | Size of the playback-time text, not the clock. |
| Time position | Places the readout at Start or End. |
| Time presentation | Pill, Outline, or Plain treatment. |
| Time/control gap | Space between the readout and controls. |
| Control alignment | Start, Center, or End alignment of the buttons. |
| Control size / spacing | Button footprint and distance between buttons. |
| Play icon size / other icon size | Independent icon scaling. 100% uses the baseline sizing, not a 100-pixel icon. |
| Focus outline width | Border thickness on the focused button. |
| Focus highlight opacity | Strength of the focused button's background. |
| Focus enlargement | Additional focused-button scaling. |

### Button Order And Editor Actions

Reorder the controls and hide optional ones: Previous, Next, Speed, Decoder, Color filters, Vertical Scale, Subtitle Adjust, Auto frame-rate matching, HDR tone-mapping, Sleep timer, Video zoom, A-B loop, Frame back, Frame forward, Stats, Voice Boost, Volume Boost, DRC, and PiP. Play, Chapters, Audio, Subtitles, and Settings are protected. Settings/PiP placement also depends on **Place Settings and PiP in player bar**.

Vertical Scale, Subtitle Adjust, Auto frame-rate matching, HDR tone-mapping, Sleep timer, Video zoom, A-B loop, Frame back, Frame forward, and PiP are all hidden by default; turn any of them on in the **Button order** tab.

Vertical Scale adjusts picture height in 0.01 steps (or Reset to 1.00x). Video zoom adjusts magnification from -25% to +50% with a live slider (or Reset to 0%). Changes apply to the current file; enable **Remember choice** to persist your choice for future playback.

Subtitle Adjust provides quick live adjustments to subtitle vertical position (1% steps), subtitle size (0.05x steps), and subtitle wrap (40% to 90% or Default) without leaving playback, or Reset all three to Default. Enable **Remember choice** to persist your subtitle settings for future playback.

On the player bar, **A-B loop** cycles Point A -> Point B -> Clear on a short press, and opens the A-B loop dialog on a long press. **Frame back** and **Frame forward** step one frame at a time without blocking playback controls.

PiP is hidden by default in the player bar. Moving the actions into the bar does not automatically enable PiP; turn it on in the Button order tab.

Editor actions include copying the title or clock panel's surface to the bar, undo/redo, reverting this editing session, and preset import/export. Surface copying leaves geometry and control order alone.

## Clock And Title Customization

The overlay visibility switches are in Player UI settings and the drawer. Individual element visibility (Season, Episode number, Show title, Episode title, Date, Clock, and Ends at) and styling are controlled inside the live **Clock and title customization** editor.

| Visibility setting | Behavior |
| --- | --- |
| Show clock overlay | Displays the clock and end-time estimate with the controls. Default on. |
| Show clock while paused | Keeps the clock visible after controls hide while paused. Default off. |
| Show title while paused | Keeps the title visible after controls hide while paused. Default off. |
| Use 24-hour time | Forces 24-hour formatting. When off, the device time format is used; off does not force 12-hour time. |

Select the part to edit before adjusting the following controls. Part-specific controls are available where applicable.

| Editor setting | What it changes |
| --- | --- |
| Font, size, weight, italic | Typography for the selected element. |
| Letter spacing | Space between characters. |
| Color / opacity | Text color (step built-in colors or press OK on the value pill for the custom `#RRGGBB` color picker) and transparency. |
| Text case | Original, uppercase, lowercase, or title case. |
| Position | Reorders the selected text element within its group. Use Content alignment for alignment inside the panel. |
| Long text | Default handling, Wrap, Ellipsis, or Marquee. |
| Maximum lines | Line limit for long text. |
| Wrapped line spacing | Distance between wrapped lines. |
| Horizontal / vertical text offset | Fine positioning of the selected text. |
| Metadata format | Worded, padded, or compact season/episode formatting. |
| Shadow / shadow strength | Shadow treatment and intensity. |
| Outline thickness / color | Border around the letters, supporting built-in colors or a custom `#RRGGBB` hex color. |
| Background plate / strength | Background immediately behind the text, separate from the enclosing panel. |
| Panel mode | Separate title and clock panels, or a combined panel. |
| Panel surface, opacity, accent strength, gradient | Background treatment of the relevant panel. |
| Panel outline / outline width | Panel border and thickness. |
| Corner radius / elevation | Panel shape and shadow. |
| Horizontal / vertical padding | Inner spacing around content. |
| Content spacing | Space between the panel's text rows. |
| Panel alignment | Where the panel sits horizontally. |
| Content alignment | Where its contents align inside it. |
| Panel width | Width of the enclosing panel. |
| Panel vertical offset | Vertical placement of the panel. |
| Visibility | Shows or hides the selected text element. |
| Separator | Changes the season/episode separator: dot, dash, bar, slash, or none. |
| Move panel / Reset position | Positions the title, clock, or combined panel with the remote, or restores its default position. |
| Reset selected part / Reset all | Restores one element's styling or the whole title/clock style. |

17 built-in presets (including **Split glass**) and your saved custom presets can be applied from the top-right **Presets** button or the bottom preset stepper. Editor actions also copy title appearance to clock or clock appearance to title, copy the player bar surface, and import/export presets. Appearance copying does not copy visibility or positions.

## Title Lookup

Open **Settings > Player UI > Title lookup**.

| Setting | Behavior |
| --- | --- |
| Look up titles online | Online title correction; default on. Uses TMDB when an API key is set, or Cinemeta (no key needed) as fallback. Uses cleaned titles with season/episode context, or a known movie year. |
| TMDB API Key (optional) | Optionally enter your TMDB API key to use TMDB as primary. Saving it triggers a verification request. When unset, Cinemeta is used automatically if title lookup is enabled. |

TMDB lookup uses your own credential (not an app-wide key); if no TMDB key is set, or if TMDB finds no match, mpvNova falls back to Cinemeta (which requires no API key). A matching episode can replace an incorrect local episode name. When an anime or single-season show has an episode number without a season, mpvNova can resolve single-season shows and TMDB Absolute Order episode groups automatically; if a Season 0 special does not match a TV special (such as a TVDB-numbered movie special), it can also fall back to a matching movie using the filename title and year. If no clear match is found, the local parsed title is retained. Episode ordering and season numbering can differ between a release and TMDB/Cinemeta, so a lookup is not a guarantee of the correct episode.

Without lookup, filename cleanup and Anitomy-ng parsing still work locally. They remove recognized release information but cannot invent an episode name that is absent from the source. Title text shown by the app is not proof that an online lookup succeeded.

Online title lookup sends the cleaned title and available year/season/episode context to TMDB (when configured) and/or Cinemeta. Any TMDB credential is stored on the device and excluded from mpvNova's full backups and support exports. Do not post it in screenshots or bug reports.

## Subtitles

Open the player's **Subtitles** panel for tracks, **Open external subtitle**, and **Subtitle track & size**. The language defaults and automatic-selection preferences are also in **Settings > General**.

| Control | Behavior |
| --- | --- |
| Default subtitle language | Preferred language for automatic selection. |
| Prefer forwarded external subtitles | Gives subtitles supplied by a launching app priority over embedded subtitles. Default off. |
| Prefer forced and Signs & Songs | With preferred-language audio, automatically selects forced or Signs & Songs subtitles; otherwise leaves full subtitles off. Default off. Full subtitles remain manually selectable. Foreign-language audio retains normal subtitle selection. |
| Preserve Signs & Songs / forced styling | Temporarily bypasses custom styling when the primary subtitle track is identified as Signs & Songs or forced. Default off. Works with automatic and manual track selection, independently of the selection preference above. |
| Primary / secondary track | Selects the main subtitle and an optional second subtitle. |
| Swap primary and secondary | Exchanges the selected tracks. |
| Size, position, and delay / auto-sync | Adjusts subtitle scale, vertical placement, and synchronization. **Subtitle delay / auto-sync** opens a live unpaused HUD with `-500 ms`/`-50 ms`/`+50 ms`/`+500 ms` nudges, live Play/Pause, **Sync line now** (1-tap sync to the visible line), **Voice heard** / **Text seen** 2-tap sync, **Auto-sync** (matches external text subtitles against an embedded text subtitle track in local or HTTP MKV/MP4 containers, applying offset or drift retiming), and **Save global** or **Save for series** delay memory. Secondary controls are separate where offered. |
| Auto-sync downloaded subtitles | Automatically runs embedded-reference subtitle auto-sync when an external subtitle is downloaded from online subtitle search. Default off (**Settings > General**). |
| Subtitle wrap | Wraps long subtitle lines sooner using a narrower centered width from 40% to 90% (or Default), placed above Secondary track. Works on plain text and native ASS subtitles while respecting preserved Signs & Songs / forced styling, and is also available inside the optional Subtitle Adjust player bar dialog. |
| Persist subtitle settings | Keeps subtitle tweaks and remembered manual track choices for following files. Matching uses language and track identity/title information rather than assuming track numbers stay the same. |

In **Settings > Advanced > Remembered tracks**, clear all saved audio or subtitle track choices independently. This keeps playback positions, preferred languages, and subtitle styling.

A manual choice can override automatic selection. Remembered choices depend on matching available tracks; missing or inconsistently labeled tracks cannot always be matched. Forced flags and Signs & Songs labels are hints, not an analysis of the subtitle dialogue.

### Online Subtitle Search (OpenSubtitles.com, SubDL, And Wyzie)

Open **Settings > General > Online subtitles** to configure one or more providers (**OpenSubtitles.com**, **Wyzie**, and **SubDL**). Enter an API key for the providers you want to use and enable them. Search defaults off; **Search subtitles** stays hidden in the player until at least one provider is configured and enabled.

During playback, open **Subtitles > Search subtitles**. Check the title and language, then select **Search**.
**Movie** hides the season and episode fields; **Episode** includes them. The initial mode follows the
resolved playback title and can be changed. Choose a result to download and select that subtitle.
**More** loads another page.
Local videos also supply a file hash to help find matching releases; the video is not uploaded.

Account sign-in is optional when your API key permits guest downloads. Download limits come from
OpenSubtitles; signing in uses your account's allowance. Sign out keeps the API key. Clear the key to
remove the saved account and disable search. Keys and account tokens are encrypted on the device,
excluded from backups and support exports; passwords are not saved.

mpvNova does not rewrite downloaded subtitle timing or styling. Use **Subtitle delay** if a result is
out of sync, or choose another release. Files are kept in a small temporary cache, not alongside your video.
Results already downloaded for the current video are marked **Downloaded**. Selecting one again
uses the cached file without spending another download. Open **Subtitles > Downloads** and select
the subtitle you want to remove. This unloads it from the player and deletes its cached file.

## Subtitle Customization

Open **Subtitle customization** from the subtitle controls. **Enabled** turns the custom style on or off, and the **Presets** button next to it opens 10 built-in subtitle presets alongside your saved user presets. The separate preview is a sample of your style, not a full rendering of every authored ASS effect or an image subtitle.

mpvNova bundles 7 static subtitle font families (**Atkinson Hyperlegible**, **Fira Sans**, **IBM Plex Mono**, **Lato**, **Open Sans**, **Roboto Condensed**, and **Tinos**) in addition to Android system fonts and any fonts you import yourself. Built-in presets show which font they use (for example, **Anime Stream** uses Trebuchet MS when imported, falling back automatically to Fira Sans).

With **Preserve Signs & Songs / forced styling** enabled, matching tracks use their original styling and the subtitle controls show **Original (auto)**. Switching to a full-subtitle track restores your usual style setting without changing your saved design or presets. Detection uses track labels and forced flags; ASS/SSA format alone does not identify a Signs & Songs track.

### Text

| Setting | What it changes |
| --- | --- |
| Font | Subtitle typeface, including imported fonts. |
| Font size | Base subtitle size. Player default clears the explicit size override; pressing OK on the size value resets it directly. |
| Text color / text opacity | Text color and transparency. |
| Letter spacing | Space between characters. |
| Font hinting | Player default, Light, Normal, or Native font rasterization hints. |
| Bold / Italic | Text emphasis. |

### Edges And Background

| Setting | What it changes |
| --- | --- |
| Edge style | Selects the outline/shadow treatment. |
| Outline color, size, and opacity | Appearance of the text border. |
| Blur | Softens subtitle edges. |
| Shadow size, color, and opacity | Appearance of the shadow. |
| Background color / opacity | Background behind the subtitle text. |

### Layout

| Setting | What it changes |
| --- | --- |
| Scale | Multiplier on subtitle size, separate from the base font size. |
| Line spacing | Space between lines. |
| Side margin | Horizontal space kept free at the sides. Adjusting this resets Subtitle wrap back to Default so the custom editor margin takes effect directly. |
| Alignment | Placement of the subtitle block. |
| Justify | Alignment of individual lines inside that block. |
| Position | Vertical placement. |

### Advanced And Presets

| Setting / action | Behavior |
| --- | --- |
| Apply to advanced (ASS) subtitles | Applies your style to ASS/SSA. It can change signs and typesetting. |
| Keep inline typesetting | Keeps authored positioning and inline tags while applying style definitions. Named sign styles can still inherit your chosen font/colors. |
| Force on all subtitles | Strips authored text styling so your style can apply more broadly. Can remove sign positioning and carefully authored layouts. |
| Image subtitle grayscale | Makes image-based subtitles grayscale; text font settings cannot restyle bitmap lettering. |
| Add / remove font | Manages imported subtitle fonts. |
| Preset selection / Save as preset | Applies or saves a subtitle style. |
| Edit / delete preset | Manages saved user presets. |
| Reset style | Returns the custom style controls to their defaults. |

The three ASS choices are override modes, not three effects to stack together. Embedded and external text subtitles can be styled; how much changes depends on their format and selected override mode. Try the least aggressive ASS mode first when preserving signs matters.

## Audio Tools

Open the player's **Audio** panel. These are audio-processing tools, not separate dialogue stems: they cannot perfectly isolate speech from every soundtrack.

| Control | Behavior |
| --- | --- |
| Voice boost | Speech-focused EQ presets: **Light**, **Clear**, and **Strong** (10 presets in Alternative filters mode). |
| Volume boost | Raises overall loudness (`+3` to `+18 dB` in `3 dB` steps) after dynamics processing, with a safe peak limiter (`+2` to `+20 dB` in `2 dB` steps in Alternative filters mode). |
| DRC | Unified dynamics control with **Leveler** (smooth real-time leveling), **DRC**, **DRC+** (E-AC3 native DRC / peak compression), and **DRC Voice** (dialogue-focused compression and bass cut), or 10 research-backed presets (including Anime/Dialogue presets) in Alternative filters mode. |
| Surround downmix | Dialogue-weighted surround-to-stereo downmixing (**Balanced**, **Dialogue**, **Strong center**, and **Max center**, or 10 presets in Alternative filters mode). Active on multichannel sources. |
| Alternative filters | Opt-in toggle at the bottom of the Audio panel that switches all four categories to the expanded 10-preset Alternative filter set and resets active levels cleanly when toggling. |
| Persist filters | Keeps the current filter setup for the next file. |
| Audio delay | Adjusts audio synchronization. |

Processing applies to decoded audio, not an untouched compressed passthrough bitstream. Start with one tool at a time and avoid stacking boosts unnecessarily. See [AUDIO_FILTERS.txt](AUDIO_FILTERS.txt) for exact filter chains.

## HDMI Audio Passthrough

Open **Settings > General > Audio passthrough**, or adjust it live during playback in the player drawer's **Audio** tab. The default is **Off**. Changes made in the player drawer apply immediately to the active track, and live HDMI hotplug / headset route changes automatically re-evaluate passthrough during playback.

| Setting | Behavior |
| --- | --- |
| HDMI audio passthrough | **Off** decodes everything to PCM. **Automatic** verifies both the active HDMI IEC61937 carrier and per-codec receiver EDID/direct-profile support (so Dolby-only TVs and soundbars are not sent DTS bitstreams), and stays off on Bluetooth, wired/USB headset, and speaker outputs. **Manual codec selection** uses the chosen codecs directly when Android's capability reporting is incomplete. Manual selection can still fail on a receiver or route that rejects the format. |
| Passthrough codecs | Enabled in Manual mode (also available directly in the player drawer's Audio tab when Manual is selected): Dolby Digital (AC-3), Dolby Digital Plus (E-AC-3), Dolby TrueHD, DTS, and DTS-HD Master Audio. Dolby Atmos is carried inside TrueHD or E-AC-3 and follows that codec. |

Pass-through sends the original compressed frames over HDMI for the AVR to decode. While a bitstream is active (or pending during a file or track switch), audio filters and decoded-audio processing are bypassed: downmix, DRC/night mode, voice/volume boost, speed/pitch changes, interpolation resampling, and audio-focus ducking are unavailable. The audio panel labels those rows **Bypassed**, and audio-focus duck requests pause instead of changing the bitstream. Audio delay remains available as a timing offset. The player keeps the prior filter levels, playback speed, video-sync mode, and interpolation setting, then restores them on PCM tracks, codec fallback, video-only files, disabled audio (`aid=no`), or switching back to PCM.

**Off** leaves `audio-spdif` untouched, so an explicit `audio-spdif` line in `mpv.conf` still works and is handled with the same bypass/restore behavior. Automatic and Manual take precedence over `mpv.conf` while enabled and stay off without an eligible HDMI output. Bitstream support still depends on the HDMI chain, receiver EDID, and the selected audio track; Jellyfin or another server must direct-play the original codec rather than transcode it. Use a PCM or AAC track to confirm normal playback at any time.

## Network And Buffering

Open **Settings > Network**, or the player's **Network** drawer tab. The controls are shared and saved across streams.

| Preset | Forward / rewind buffer | Buffer ahead | Refill wait |
| --- | --- | --- | --- |
| Default | Original app or mpv.conf values | Original value | Original value |
| Low memory | 32 / 8 MiB | 30 seconds | 2 seconds |
| Balanced | 64 / 16 MiB | 120 seconds | 3 seconds |
| Unsteady connection | 96 / 16 MiB | 180 seconds | 5 seconds |
| High-bitrate video | 256 / 32 MiB | 180 seconds | 3 seconds |

Non-default presets enable waiting for the buffer to refill. Values are limited by the device's memory budget; the largest preset may be reduced on 32-bit or low-memory devices. Large buffers (such as High-bitrate video or custom values of 128 MiB and up) can push 3 GB or lower Android TV boxes into memory pressure stalls, A/V drift, or frame drops, especially during heavy ASS subtitles; switch back to Default or Balanced if playback stalls. Individual changes display as Custom. Default removes the app's network overrides rather than replacing your mpv.conf with a hard-coded preset.

| Control | Purpose and timing |
| --- | --- |
| Video buffer size | Forward cache memory limit (`demuxer-max-bytes`). Live in the drawer. |
| Rewind buffer size | Already-played data retained for backward seeking (`demuxer-max-back-bytes`). Live. |
| Buffer ahead | Target cache duration (`cache-secs`). Live. The memory cap can be reached before the time target. |
| Wait for the buffer to refill | Whether playback pauses for rebuffering (`cache-pause`). Live. |
| Refill before resuming | Buffered time required before resuming (`cache-pause-wait`). Live. |
| Local file read-ahead | Read-ahead duration (`demuxer-readahead-secs`). Live. Network caching uses the larger of this and Buffer ahead within memory limits. |
| Stream read buffer | Low-level I/O buffer (`stream-buffer-size`). Applies when a stream is opened again. |
| Connection timeout | Network timeout (`network-timeout`). Applies when a stream is opened again; protocol support varies. |

Numeric controls offer suggested values, custom values, and Default. More cache can absorb brief stalls; it cannot fix insufficient sustained bandwidth, an overloaded decoder, or incorrect HDR rendering.

## Decoders And Device Compatibility

Open **Settings > Advanced** for startup preferences, or the player decoder picker for the current playback path.

### Decoder Modes

| Mode / setting | Behavior |
| --- | --- |
| Automatic decoder fallback | Allows mpvNova's known-problem fallback rules to override the selected path temporarily. Default on. This is different from mpv's Auto mode. |
| Preferred decoder mode | Startup choice used when automatic decoder fallback is off. |
| Auto (safe) | Uses mpv's safe automatic hardware-decoding selection and software fallback. |
| HW+ (direct) | MediaCodec direct hardware path, available on supported Android versions. |
| HW (copy) | MediaCodec copy hardware path. |
| SW (software) | Software decoding on the normal renderer. |
| G-NEXT Direct (direct) | gpu-next with direct MediaCodec decoding. Available on Android 8.0 and later. |
| G-NEXT Copy (copy) | gpu-next rendering with MediaCodec copy decoding. |
| G-NEXT SW (software) | Manually selects gpu-next software decoding. |
| Custom mpv.conf | Uses the decoder options from your configuration. |
| Use gpu-next | Chooses the libplacebo-based rendering backend where the active decoder mode does not override it. |
| Hardware decoding | Enables the ordinary hardware-decoding preference; explicit modes can override it. |

The bar badge follows the active path, for example G+SW when gpu-next is software-backed. A renderer and a decoder are different components: software decoding can still use gpu-next to render the result.

### Device Toggles

| Setting | Behavior |
| --- | --- |
| Hi10P fallback on this device | Automatically uses G-NEXT SW for 10-bit H.264 when mpvNova's automatic fallback is enabled. Defaults on for Shield, off elsewhere; saved choices persist. Does not mean all 10-bit codecs use this rule. |
| Software decode fallbacks | Selects which formats (such as MPEG2, MPEG4/Xvid/DivX, or interlaced 1080i) automatically switch to G-NEXT software decoding on this device. Defaults on for Shield, off elsewhere. |
| Pause Hi10P while controls are open | Pauses Hi10P while the controls are visible to reduce contention. Defaults on for Shield, off elsewhere. Independent of the general Pause when controls show toggle. |
| Bottom-edge artifact cleanup | Default Off. Automatic uses the Fire TV workaround; manual 8/16/24/32-row choices crop the bottom on this device across videos. This hides an edge artifact, not its decoder cause. Existing independent custom crops are left alone. |
| Dolby Vision FEL decoding | Default Off. Decodes Profile 7 enhancement layers instead of base layer and RPU only. Reopen playback to apply. Leave off if Profile 7 videos fail to play. |

### ASS Subtitle Rendering

Open **Settings > Advanced > ASS rendering mode** to choose how `libass` renders complex ASS/SSA signs, vector drawings, and blur. Reopen playback to apply changes.

| Mode | Behavior |
| --- | --- |
| Off (Exact) | Pixel exact ASS rendering with full precision curves and blur. Highest visual accuracy, slowest on heavy signs and typesetting. |
| Performance | Default. Faster rendering for complex ASS drawings and animations with minimal visual difference. Recommended for most devices. |
| Ultra Performance | Maximum speed for lower end Android TV boxes. Uses coarser blur scaling, faster small blurs, integer positioning, and stronger curve simplification to prevent frame drops on heavy signs. Fine edges and blur may look softer. |

### Dolby Vision FEL

**FEL decoding is disabled by default, not Dolby Vision as a whole.** For interleaved Profile 7 sources, the patch prevents the extra enhancement-layer decoder from starting and removes enhancement video packets while retaining the base video and RPU metadata. Separate enhancement tracks are not automatically paired when FEL is disabled.

This does not perform DV7-to-DV8.1 conversion or add Dolby Vision output capability to a display or rendering path.

To enable upstream enhancement-layer decoding intentionally, turn on **Settings > Advanced > Device compatibility > Dolby Vision FEL decoding** (or add `vd-lavc-dovi-fel=yes` under **Settings > Advanced > Edit mpv.conf**):

```ini
vd-lavc-dovi-fel=yes
```

Reopen the video after changing it. Turn the toggle off (and remove any `mpv.conf` override) to return to default-off. An old saved legacy `dolby_vision_fel` preference does not enable it. Keep it off on devices where enabling it causes playback failures.

For separate-track sources whose RPU exists only in the enhancement track, skipping that track leaves base-layer playback without that metadata. Other Dolby Vision profiles are not targeted by this Profile 7 packet filter.

## Video Adjustments And Shaders

In the player's **Video > Aspect ratio** menu, **Remember per series** saves your selected ratio for that series. It defaults off. When enabled, another episode of a recognized series restores its saved choice; an uncached series or movie starts at Original. Choosing Original also saves that choice. Series recognition uses the same title identification as audio/subtitle track memory, but this option is independent of those settings. Turning it off stops saving and restoring series ratios without changing the current picture.

Open **Settings > Video**, or the video/advanced controls in the player.

| Control | Behavior |
| --- | --- |
| Color filter presets | Applies a preset combination of video adjustments. |
| Brightness, contrast, gamma, saturation | Individual picture adjustments; use the panel's persistence option to keep them where offered. |
| Video zoom | Fine-tunes video magnification from -25% to +50% with a live slider, Reset (0%), and **Remember choice** for future files. Available in the player drawer's **Video** tab and as an optional player bar button. |
| Auto frame-rate matching | Located under **Settings > Video > Display & HDR**, the player drawer's **Video** tab, and as an optional player bar button. Default **Off**. **Seamless only** (Android 12+) switches only when the display supports seamless rate changes without HDMI blackouts. **Always (Match display mode)** switches the TV display mode at the current resolution to match exact cadence (1x or integer multiples for 23.976, 24, 25, 29.97, 50, or 59.94 fps) and restores the original display mode when playback exits or when turned off. |
| Refresh-rate switch delay | Located under **Settings > Video > Display & HDR** and inside the in-player Auto frame-rate matching panel. Pauses playback briefly during an HDMI mode switch (`Off (0s)`, `1s`, `2s` default, `3s`, or `4s`) so you do not miss the start during TV re-sync. |
| HDR tone-mapping | Located under **Settings > Video > Display & HDR**, the player drawer's **Video** tab, and as an optional player bar button. Controls **Tone-mapping algorithm** (Default, Auto, BT.2446a, Hable, Reinhard, Mobius, Clip, plus `gpu-next`-only **Spline** and **ST2094-40**), **Target peak brightness** (Default, Auto, or 100 to 1000 nits), and **Dynamic peak detection** (Default, Auto, On, Off), plus **Reset to Default**. Leaving all three at Default respects `mpv.conf`. |
| Upscaling / downscaling filter | Chooses the scaler for enlarging/reducing video. More demanding choices can reduce performance. |
| Debanding | Reduces visible color banding with the selected processing mode. |
| Interpolation / temporal interpolation filter | Frame interpolation and its filter. Availability and cost depend on rendering mode. |
| Low-quality video decoding | Trades significant image quality for decoding speed. Default off. |
| Shaders: Enabled | Master switch for the managed shader list. |
| Import file / folder | Adds shaders to the app-managed library. |
| Refresh folder | Rechecks a remembered import folder. |
| Per-shader toggle / order | Enables individual shaders and controls their application order. |
| Remove shader | Removes an entry from the managed collection. |

Managed shaders update during playback when supported by the active path. Shaders configured separately in mpv.conf remain separate from this collection. Their contents determine performance and visual effects; a powerful shader can overload a TV device even if decoding itself is fast.

## Skipping, Seeking, And Resume

Open **Settings > General**, or the player's playback controls.

| Setting | Behavior |
| --- | --- |
| Segment skipping | Opens separate Intro, Outro, Recap, End Credits, and Post-Credits choices. Each supports Off, Auto-skip, or Skip button. Uses timestamps supplied by a launching app or fetched via [IntroDB](https://introdb.app) for local and network files; it does not analyze video to discover segments. |
| IntroDB lookup | Inside Segment skipping. Default on. Fetches intro, recap, outro, and credits timestamps from [IntroDB](https://introdb.app) for local and network files. |
| Skip button duration | Inside Segment skipping. Shows the button throughout the segment, or for 10 or 30 seconds. |
| Seek step | Seconds per Left/Right press. Default 10 seconds; presets 5/10/15/30, or custom 1-3600 seconds. Holding accelerates seeking. |
| Fast (keyframe) seeking | Faster but less precise seeks. Default off, which follows the original/configured behavior. |
| Respect input.conf key bindings | With controls hidden, sends Left/Right to mpv instead of mpvNova's built-in seek handling. Default off. |
| Playlist exit confirmation | Confirms exit when a playlist is loaded. Default on. |
| Auto-next local files | Default on. Opening a local audio/video file queues the same media type from its folder in mpv's filename order, starting at the selected file. Subfolders are excluded. Requires readable folder access; single-document grants may not provide it. External-player sessions managed by another app and explicitly opened playlists are unchanged. Changes apply when opening a file, not to an existing queue. |
| Sleep timer | Available in the player drawer's **Playback** tab and as an optional player bar button. Set a countdown (15, 30, 45, 60, 90, or 120 minutes, with `+15 minutes` while active) or **End of current video**, and choose whether the timer pauses playback or exits the player. Shows a 1-minute warning before triggering. |
| A-B loop | Available in the player drawer's **Playback** tab and as an optional player bar button. Repeats a section between Point A and Point B. From the drawer or on a long press of the bar button, set Point A, set Point B, or clear the loop; a short press on the bar button cycles Point A -> Point B -> Clear. |
| Frame back / Frame forward | Available as separate optional player bar buttons (**Player UI customization > Button order**). Steps one frame backward or forward cleanly without blocking playback controls. |

Automatic skips display a notification. After rewinding into an already-skipped segment, the app offers a skip button instead of automatically skipping it again.

Existing intro/outro/recap preferences carry over to the three separate choices. On a fresh install, those three default to Auto-skip; End Credits and Post-Credits default to Skip button. Existing movie choices are preserved. Movie End Credits is independent of episode Outro, and an end-credits skip stops before a separately supplied post-credits scene. Post-Credits controls skipping the scene itself.

The nearby Save position on quit, Play new files immediately, background-playback, and popup-playback preferences are inherited playback controls. Resume behavior also depends on launch information from the calling app; an automatic intro skip is not the same thing as restoring a saved position.

## Screensaver

Open **Settings > General > Screensaver**.

| Setting | Behavior |
| --- | --- |
| Mode | Idle behavior while paused, including dimming and the logo screensaver choices offered by the app. Default Dim. |
| Screensaver idle time | Delay before activation while paused. Default 10 minutes. |
| Screensaver logo | Uses the mpvNova logo or an imported custom image. |
| Colour-shift the logo | Changes color on bounces. Default on; disable to retain an imported image's original colors. |

Any remote button wakes the screensaver.

## Updates, Backups, And Support

| Setting / action | Behavior |
| --- | --- |
| App updates / Check for updates | Checks published GitHub releases. The updater chooses a compatible APK using Android compatibility and device ABI, then hands installation to Android. |
| Release history | Shows published release notes. |
| Copy debug info | Copies app, native library, Android, device, and decoder information for troubleshooting. |
| Export config bundle | Exports configuration and support diagnostics. Review the contents before sharing; configuration can contain private URLs or credentials you added yourself. |
| Export full backup | Backs up preferences and supported user files, including config files, fonts, screensaver artwork, and managed shaders. Encrypted credentials (TMDB, subtitle providers, and network server passwords) are stored outside cloud Auto Backup and excluded from backups. |
| Import full backup | Replaces the current installation's supported settings and user files with the backup. |
| Open-source licenses | View licenses and notices for mpvNova and its bundled libraries (**Settings > Support**). |
| GitHub Sponsor | Top-right **GitHub Sponsor** button on **Settings > Support** opens the GitHub Sponsors QR code dialog alongside the other support options. |
| Privacy summary | Summary of what data stays on-device and when optional online services are contacted (**Settings > Support**). |
| Show stats | Selects the playback-statistics display. This is useful for checking the actual codec/decoder and dropped frames. |
| Enable OpenGL debugging | Extra graphics diagnostics; normally leave off. |
| Edit mpv.conf / Edit input.conf | Advanced native playback options and key bindings. Incorrect options can override or conflict with UI settings. |

Update prompts are kept out of active playback. A missing compatible APK is reported rather than silently selecting an incompatible build; that does not ask you to uninstall the app.

For a playback report, include the build, device, decoder badge, codec/profile, and a support bundle if possible. Do not assume that buffering, decoding, and rendering problems have the same cause.
