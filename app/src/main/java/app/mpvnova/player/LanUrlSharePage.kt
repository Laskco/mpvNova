package app.mpvnova.player

import android.content.Context
import android.graphics.Color
import java.util.Locale

internal data class LanUrlShareTheme(
    val accent: Int,
    val windowStart: Int,
    val windowCenter: Int,
    val windowEnd: Int,
    val windowGlow: Int,
    val cardStart: Int,
    val cardEnd: Int,
    val inputBg: Int,
    val secondaryBg: Int,
    val border: Int,
    val borderStrong: Int,
    val textPrimary: Int,
    val textDim: Int,
    val textMute: Int,
    val cardRadiusPx: Int,
    val controlRadiusPx: Int,
    val showAmbientGlow: Boolean,
) {
    companion object {
        fun fromContext(context: Context): LanUrlShareTheme {
            val style = AppearanceTheme.currentCustomization(context)
            val accent = AppearanceTheme.resolveColorRes(context, R.attr.mpvAccentHot, R.color.tv_purple_hot)
            val windowStart = AppearanceTheme.resolveColorRes(context, R.attr.mpvWindowStart, R.color.tv_charcoal)
            val windowCenter = AppearanceTheme.resolveColorRes(context, R.attr.mpvWindowCenter, R.color.tv_charcoal)
            val windowEnd = AppearanceTheme.resolveColorRes(context, R.attr.mpvWindowEnd, R.color.tv_charcoal)
            val windowGlow = AppearanceTheme.resolveColorRes(
                context,
                R.attr.mpvWindowGlowStart,
                android.R.color.transparent,
            )
            val cardStart = AppearanceTheme.resolveColorRes(context, R.attr.mpvOverlayStart, R.color.tv_surface)
            val cardEnd = AppearanceTheme.resolveColorRes(context, R.attr.mpvOverlayEnd, R.color.tv_surface)
            val inputBg = AppearanceTheme.resolveColorRes(context, R.attr.mpvSurfaceStart, R.color.tv_charcoal)
            val secondaryBg = AppearanceTheme.resolveColorRes(context, R.attr.mpvChipStart, R.color.tv_surface_soft)
            val border = AppearanceTheme.resolveColorRes(context, R.attr.mpvStroke, R.color.tv_stroke)
            val borderStrong = AppearanceTheme.resolveColorRes(
                context,
                R.attr.mpvStrokeStrong,
                R.color.tv_stroke_strong,
            )
            val textPrimary = AppearanceTheme.resolveColorRes(context, R.attr.mpvTextPrimary, R.color.tv_text)
            val textDim = AppearanceTheme.resolveColorRes(context, R.attr.mpvTextDim, R.color.tv_text_dim)
            val textMute = AppearanceTheme.resolveColorRes(context, R.attr.mpvTextMute, R.color.tv_text_mute)
            val showAmbientGlow = style.windowBackdrop == ColorWindowBackdrop.AMBIENT && Color.alpha(windowGlow) > 0
            return LanUrlShareTheme(
                accent = accent,
                windowStart = windowStart,
                windowCenter = windowCenter,
                windowEnd = windowEnd,
                windowGlow = windowGlow,
                cardStart = cardStart,
                cardEnd = cardEnd,
                inputBg = inputBg,
                secondaryBg = secondaryBg,
                border = border,
                borderStrong = borderStrong,
                textPrimary = textPrimary,
                textDim = textDim,
                textMute = textMute,
                cardRadiusPx = style.cornerStyle.dialogRadiusDp.toInt(),
                controlRadiusPx = style.cornerStyle.controlRadiusDp.toInt(),
                showAmbientGlow = showAmbientGlow,
            )
        }
    }
}

internal object LanUrlSharePage {
    private const val COLOR_MASK = 0xFFFFFF
    private const val LUMINANCE_THRESHOLD = 0.62
    private const val LUMA_R = 0.299
    private const val LUMA_G = 0.587
    private const val LUMA_B = 0.114
    private const val BYTE_MAX = 255.0
    private const val MAX_ALPHA = 255
    private const val PIN_LENGTH = 4
    private const val CARD_MIN_ALPHA = 0.92
    private const val INPUT_ALPHA = 0.84
    private const val GLOW_ALPHA = 0.26

    fun renderHtml(theme: LanUrlShareTheme, prefilledCode: String?): String {
        val accentHex = toHexRgb(theme.accent)
        val accentText = if (isLightColor(theme.accent)) "#090A0E" else "#F7F8FB"
        val safeCode = prefilledCode?.filter { it.isDigit() }?.take(PIN_LENGTH).orEmpty()
        val hasPrefilledCode = safeCode.length == PIN_LENGTH
        val glowCss = if (theme.showAmbientGlow) {
            toRgba(theme.windowGlow, forcedAlpha = GLOW_ALPHA)
        } else {
            "transparent"
        }
        return HTML_TEMPLATE
            .replace("__WINDOW_START__", toHexRgb(theme.windowStart))
            .replace("__WINDOW_CENTER__", toHexRgb(theme.windowCenter))
            .replace("__WINDOW_END__", toHexRgb(theme.windowEnd))
            .replace("__WINDOW_GLOW__", glowCss)
            .replace("__CARD_START__", toRgba(theme.cardStart, minAlpha = CARD_MIN_ALPHA))
            .replace("__CARD_END__", toRgba(theme.cardEnd, minAlpha = CARD_MIN_ALPHA))
            .replace("__INPUT_BG__", toRgba(theme.inputBg, forcedAlpha = INPUT_ALPHA))
            .replace("__SECONDARY_BG__", toRgba(theme.secondaryBg))
            .replace("__BORDER__", toRgba(theme.border))
            .replace("__BORDER_STRONG__", toRgba(theme.borderStrong))
            .replace("__TEXT__", toHexRgb(theme.textPrimary))
            .replace("__TEXT_DIM__", toHexRgb(theme.textDim))
            .replace("__TEXT_MUTE__", toHexRgb(theme.textMute))
            .replace("__ACCENT__", accentHex)
            .replace("__ACCENT_TEXT__", accentText)
            .replace("__CARD_RADIUS__", "${theme.cardRadiusPx}px")
            .replace("__CONTROL_RADIUS__", "${theme.controlRadiusPx}px")
            .replace("__CODE_CLASS__", if (hasPrefilledCode) "field code-paired" else "field")
            .replace("__BADGE_DISPLAY__", if (hasPrefilledCode) "inline-flex" else "none")
            .replace("__CODE__", safeCode)
    }

    private fun toHexRgb(color: Int): String =
        String.format(Locale.US, "#%06X", color and COLOR_MASK)

    private fun toRgba(
        color: Int,
        minAlpha: Double? = null,
        forcedAlpha: Double? = null,
    ): String {
        val rawAlpha = Color.alpha(color) / BYTE_MAX
        val effectiveAlpha = when {
            forcedAlpha != null -> forcedAlpha
            minAlpha != null && Color.alpha(color) > 0 -> maxOf(rawAlpha, minAlpha)
            else -> rawAlpha
        }.coerceIn(0.0, 1.0)
        if (Color.alpha(color) == MAX_ALPHA && forcedAlpha == null) {
            return toHexRgb(color)
        }
        return String.format(
            Locale.US,
            "rgba(%d, %d, %d, %.3f)",
            Color.red(color),
            Color.green(color),
            Color.blue(color),
            effectiveAlpha,
        )
    }

    private val HTML_TEMPLATE = """
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
  <title>mpvNova - Send Stream URL</title>
  <style>
    :root {
      --bg-start: __WINDOW_START__;
      --bg-center: __WINDOW_CENTER__;
      --bg-end: __WINDOW_END__;
      --bg-glow: __WINDOW_GLOW__;
      --card-start: __CARD_START__;
      --card-end: __CARD_END__;
      --input-bg: __INPUT_BG__;
      --secondary-bg: __SECONDARY_BG__;
      --border: __BORDER__;
      --border-strong: __BORDER_STRONG__;
      --text: __TEXT__;
      --text-dim: __TEXT_DIM__;
      --text-mute: __TEXT_MUTE__;
      --accent: __ACCENT__;
      --accent-text: __ACCENT_TEXT__;
      --card-radius: __CARD_RADIUS__;
      --control-radius: __CONTROL_RADIUS__;
      --danger: #F87171;
      --success: #4ADE80;
    }
    * { box-sizing: border-box; }
    html, body {
      margin: 0;
      min-height: 100%;
      background:
        radial-gradient(900px 420px at 50% -120px, var(--bg-glow), transparent 72%),
        linear-gradient(180deg, var(--bg-start), var(--bg-center) 52%, var(--bg-end));
      color: var(--text);
      font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Inter, sans-serif;
      -webkit-font-smoothing: antialiased;
    }
    .wrap {
      min-height: 100vh;
      display: flex;
      align-items: center;
      justify-content: center;
      padding: 24px 16px;
    }
    .card {
      width: 100%;
      max-width: 520px;
      background: linear-gradient(180deg, var(--card-start), var(--card-end));
      border: 1px solid var(--border);
      border-radius: var(--card-radius);
      padding: 28px 26px 24px;
      box-shadow: 0 24px 64px rgba(0, 0, 0, 0.55);
    }
    .brand-row {
      display: flex;
      align-items: center;
      gap: 12px;
      margin-bottom: 18px;
    }
    .brand {
      font-size: 26px;
      font-weight: 800;
      letter-spacing: -0.03em;
      line-height: 1;
    }
    .brand .nova { color: var(--accent); }
    h1 {
      margin: 0 0 6px;
      font-size: 20px;
      font-weight: 700;
      letter-spacing: -0.01em;
    }
    .subtitle {
      margin: 0 0 22px;
      color: var(--text-dim);
      font-size: 14px;
      line-height: 1.45;
    }
    .field { margin-bottom: 16px; }
    .label-row {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 8px;
      margin-bottom: 7px;
    }
    label {
      font-size: 12px;
      font-weight: 700;
      letter-spacing: 0.05em;
      text-transform: uppercase;
      color: var(--text-dim);
    }
    .paste-btn {
      appearance: none;
      border: 1px solid var(--border);
      background: var(--secondary-bg);
      color: var(--text);
      font-size: 12px;
      font-weight: 600;
      padding: 4px 10px;
      border-radius: 999px;
      cursor: pointer;
    }
    .paste-btn:hover { border-color: var(--border-strong); filter: brightness(1.15); }
    textarea, input {
      width: 100%;
      background: var(--input-bg);
      border: 1px solid var(--border);
      border-radius: var(--control-radius);
      color: var(--text);
      font: inherit;
      font-size: 15px;
      padding: 13px 14px;
      outline: none;
      transition: border-color 140ms ease, box-shadow 140ms ease;
    }
    textarea::placeholder, input::placeholder { color: var(--text-mute); }
    textarea {
      min-height: 88px;
      resize: vertical;
      line-height: 1.4;
      word-break: break-all;
    }
    textarea:focus, input:focus {
      border-color: var(--accent);
      box-shadow: 0 0 0 3px color-mix(in srgb, var(--accent) 22%, transparent);
    }
    .code-input {
      font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
      font-size: 20px;
      font-weight: 700;
      letter-spacing: 0.35em;
      text-align: center;
      max-width: 190px;
    }
    .code-paired .code-input { display: none; }
    .paired-badge {
      display: __BADGE_DISPLAY__;
      align-items: center;
      gap: 8px;
      padding: 9px 13px;
      border-radius: var(--control-radius);
      background: rgba(74, 222, 128, 0.10);
      border: 1px solid rgba(74, 222, 128, 0.28);
      color: #BBF7D0;
      font-size: 13px;
      font-weight: 600;
    }
    .actions {
      display: grid;
      grid-template-columns: 1fr 1fr;
      gap: 10px;
      margin-top: 20px;
    }
    @media (max-width: 440px) {
      .actions { grid-template-columns: 1fr; }
    }
    .btn {
      appearance: none;
      display: inline-flex;
      align-items: center;
      justify-content: center;
      gap: 8px;
      height: 48px;
      border-radius: var(--control-radius);
      font-size: 15px;
      font-weight: 700;
      cursor: pointer;
      border: 1px solid transparent;
      transition: transform 100ms ease, opacity 140ms ease, filter 140ms ease;
    }
    .btn:active { transform: scale(0.985); }
    .btn:disabled { opacity: 0.55; cursor: not-allowed; }
    .btn-primary {
      background: var(--accent);
      color: var(--accent-text);
    }
    .btn-secondary {
      background: var(--secondary-bg);
      border-color: var(--border);
      color: var(--text);
    }
    .btn-secondary:hover { filter: brightness(1.15); border-color: var(--border-strong); }
    .status {
      margin-top: 16px;
      padding: 12px 14px;
      border-radius: var(--control-radius);
      font-size: 13.5px;
      font-weight: 600;
      display: none;
    }
    .status.ok {
      display: block;
      background: rgba(74, 222, 128, 0.12);
      border: 1px solid rgba(74, 222, 128, 0.30);
      color: #BBF7D0;
    }
    .status.err {
      display: block;
      background: rgba(248, 113, 113, 0.12);
      border: 1px solid rgba(248, 113, 113, 0.32);
      color: #FECACA;
    }
    .footer {
      margin-top: 18px;
      padding-top: 14px;
      border-top: 1px solid var(--border);
      color: var(--text-mute);
      font-size: 12px;
      text-align: center;
    }
  </style>
</head>
<body>
  <main class="wrap">
    <section class="card">
      <div class="brand-row">
        <div class="brand">mpv<span class="nova">Nova</span></div>
      </div>
      <h1>Send stream link to TV</h1>
      <p class="subtitle">Paste a stream URL below to start playing immediately or save it to your Open URL list.</p>

      <div class="field">
        <div class="label-row">
          <label for="urlInput">Stream URL</label>
          <button type="button" id="pasteBtn" class="paste-btn">Paste</button>
        </div>
        <textarea id="urlInput" placeholder="https://example.com/stream.m3u8" autocomplete="off" spellcheck="false" autofocus></textarea>
      </div>

      <div class="field">
        <div class="label-row">
          <label for="labelInput">Label (optional)</label>
        </div>
        <input id="labelInput" type="text" placeholder="e.g. Live Sports or Movie Stream" maxlength="120" autocomplete="off" />
      </div>

      <div id="codeField" class="__CODE_CLASS__">
        <div class="label-row">
          <label for="codeInput">Pairing code shown on TV</label>
        </div>
        <input id="codeInput" class="code-input" type="text" inputmode="numeric" pattern="[0-9]{4}" maxlength="4" placeholder="0000" value="__CODE__" autocomplete="off" />
        <div class="paired-badge">Paired via QR code (__CODE__)</div>
      </div>

      <div class="actions">
        <button type="button" id="playBtn" class="btn btn-primary">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M8 5v14l11-7z"/></svg>
          Play on TV
        </button>
        <button type="button" id="saveBtn" class="btn btn-secondary">
          <svg width="16" height="16" viewBox="0 0 24 24" fill="currentColor" aria-hidden="true"><path d="M12 17.27L18.18 21l-1.64-7.03L22 9.24l-7.19-.61L12 2 9.19 8.63 2 9.24l5.46 4.73L5.82 21z"/></svg>
          Save URL
        </button>
      </div>

      <div id="statusBox" class="status" role="status" aria-live="polite"></div>

      <div class="footer">Local Wi-Fi only &middot; Direct connection to mpvNova on your TV</div>
    </section>
  </main>
  <script>
    (function() {
      var urlEl = document.getElementById('urlInput');
      var labelEl = document.getElementById('labelInput');
      var codeEl = document.getElementById('codeInput');
      var codeField = document.getElementById('codeField');
      var playBtn = document.getElementById('playBtn');
      var saveBtn = document.getElementById('saveBtn');
      var pasteBtn = document.getElementById('pasteBtn');
      var statusBox = document.getElementById('statusBox');

      function showStatus(msg, ok) {
        statusBox.textContent = msg;
        statusBox.className = 'status ' + (ok ? 'ok' : 'err');
      }

      if (!navigator.clipboard || !navigator.clipboard.readText) {
        pasteBtn.style.display = 'none';
      } else {
        pasteBtn.addEventListener('click', function() {
          navigator.clipboard.readText().then(function(text) {
            if (text) {
              urlEl.value = text.trim();
              urlEl.focus();
            }
          }).catch(function() {
            showStatus('Clipboard permission blocked by browser. Long-press or Ctrl+V to paste.', false);
          });
        });
      }

      function submit(action) {
        var url = (urlEl.value || '').trim();
        var label = (labelEl.value || '').trim();
        var code = (codeEl.value || '').replace(/[^0-9]/g, '');
        if (!url) {
          showStatus('Please enter a stream URL first.', false);
          urlEl.focus();
          return;
        }
        if (code.length !== 4) {
          codeField.classList.remove('code-paired');
          showStatus('Enter the 4-digit pairing code shown on your TV.', false);
          codeEl.focus();
          return;
        }
        playBtn.disabled = true;
        saveBtn.disabled = true;
        fetch('/api/send', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ url: url, label: label, code: code, action: action })
        }).then(function(res) {
          return res.json().catch(function() { return { ok: false, message: 'Unexpected server response.' }; })
            .then(function(data) { return { status: res.status, data: data }; });
        }).then(function(result) {
          if (result.data && result.data.ok) {
            showStatus(result.data.message || 'Sent to mpvNova!', true);
            if (action === 'save') {
              urlEl.value = '';
              labelEl.value = '';
              urlEl.focus();
            }
          } else {
            if (result.status === 403) {
              codeField.classList.remove('code-paired');
              codeEl.value = '';
              codeEl.focus();
            }
            showStatus((result.data && result.data.message) || 'Could not send link.', false);
          }
        }).catch(function() {
          showStatus('Could not reach mpvNova. Make sure the QR screen is still open on your TV.', false);
        }).finally(function() {
          playBtn.disabled = false;
          saveBtn.disabled = false;
        });
      }

      playBtn.addEventListener('click', function() { submit('play'); });
      saveBtn.addEventListener('click', function() { submit('save'); });
      urlEl.addEventListener('keydown', function(e) {
        if (e.key === 'Enter' && !e.shiftKey) {
          e.preventDefault();
          submit('play');
        }
      });
    })();
  </script>
</body>
</html>
        """.trimIndent()

    private fun isLightColor(color: Int): Boolean {
        val r = Color.red(color) / BYTE_MAX
        val g = Color.green(color) / BYTE_MAX
        val b = Color.blue(color) / BYTE_MAX
        return (LUMA_R * r + LUMA_G * g + LUMA_B * b) >= LUMINANCE_THRESHOLD
    }
}
