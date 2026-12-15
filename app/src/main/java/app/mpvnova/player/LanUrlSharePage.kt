package app.mpvnova.player

import android.graphics.Color
import java.util.Locale

internal object LanUrlSharePage {
    private const val COLOR_MASK = 0xFFFFFF
    private const val LUMINANCE_THRESHOLD = 0.62
    private const val LUMA_R = 0.299
    private const val LUMA_G = 0.587
    private const val LUMA_B = 0.114
    private const val BYTE_MAX = 255.0

    fun renderHtml(accentColor: Int, prefilledCode: String?): String {
        val accentHex = String.format(Locale.US, "#%06X", accentColor and COLOR_MASK)
        val accentText = if (isLightColor(accentColor)) "#090A0E" else "#F7F8FB"
        val safeCode = prefilledCode?.filter { it.isDigit() }?.take(PIN_LENGTH).orEmpty()
        val hasPrefilledCode = safeCode.length == PIN_LENGTH
        return HTML_TEMPLATE
            .replace("__ACCENT__", accentHex)
            .replace("__ACCENT_TEXT__", accentText)
            .replace("__CODE_CLASS__", if (hasPrefilledCode) "field code-paired" else "field")
            .replace("__BADGE_DISPLAY__", if (hasPrefilledCode) "inline-flex" else "none")
            .replace("__CODE__", safeCode)
    }

    private const val PIN_LENGTH = 4

    private val HTML_TEMPLATE = """
<!DOCTYPE html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover" />
  <title>mpvNova - Send Stream URL</title>
  <style>
    :root {
      --bg: #090A0E;
      --surface: #13161E;
      --surface-2: #1A1E29;
      --border: rgba(255, 255, 255, 0.11);
      --border-strong: rgba(255, 255, 255, 0.22);
      --text: #F7F8FB;
      --text-dim: #9CA3B2;
      --text-mute: #6E7687;
      --accent: __ACCENT__;
      --accent-text: __ACCENT_TEXT__;
      --danger: #F87171;
      --success: #4ADE80;
    }
    * { box-sizing: border-box; }
    html, body {
      margin: 0;
      min-height: 100%;
      background:
        radial-gradient(900px 420px at 50% -120px, color-mix(in srgb, var(--accent) 16%, transparent), transparent 72%),
        var(--bg);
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
      background: linear-gradient(180deg, rgba(25, 29, 39, 0.94), rgba(16, 19, 26, 0.97));
      border: 1px solid var(--border);
      border-radius: 24px;
      padding: 28px 26px 24px;
      box-shadow: 0 24px 64px rgba(0, 0, 0, 0.55);
    }
    .brand-row {
      display: flex;
      align-items: center;
      justify-content: space-between;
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
    .pill {
      display: inline-flex;
      align-items: center;
      gap: 6px;
      padding: 6px 11px;
      border-radius: 999px;
      background: rgba(255, 255, 255, 0.06);
      border: 1px solid var(--border);
      color: var(--text-dim);
      font-size: 11px;
      font-weight: 700;
      letter-spacing: 0.08em;
      text-transform: uppercase;
    }
    .pill-dot {
      width: 7px;
      height: 7px;
      border-radius: 50%;
      background: var(--accent);
      box-shadow: 0 0 8px var(--accent);
    }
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
      background: rgba(255, 255, 255, 0.06);
      color: var(--text);
      font-size: 12px;
      font-weight: 600;
      padding: 4px 10px;
      border-radius: 999px;
      cursor: pointer;
    }
    .paste-btn:hover { border-color: var(--border-strong); background: rgba(255, 255, 255, 0.11); }
    textarea, input {
      width: 100%;
      background: rgba(9, 10, 14, 0.72);
      border: 1px solid var(--border);
      border-radius: 14px;
      color: var(--text);
      font: inherit;
      font-size: 15px;
      padding: 13px 14px;
      outline: none;
      transition: border-color 140ms ease, box-shadow 140ms ease;
    }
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
      border-radius: 12px;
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
      border-radius: 14px;
      font-size: 15px;
      font-weight: 700;
      cursor: pointer;
      border: 1px solid transparent;
      transition: transform 100ms ease, opacity 140ms ease, background 140ms ease;
    }
    .btn:active { transform: scale(0.985); }
    .btn:disabled { opacity: 0.55; cursor: not-allowed; }
    .btn-primary {
      background: var(--accent);
      color: var(--accent-text);
    }
    .btn-secondary {
      background: rgba(255, 255, 255, 0.07);
      border-color: var(--border);
      color: var(--text);
    }
    .btn-secondary:hover { background: rgba(255, 255, 255, 0.12); border-color: var(--border-strong); }
    .status {
      margin-top: 16px;
      padding: 12px 14px;
      border-radius: 12px;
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
        <div class="pill"><span class="pill-dot"></span>Open URL</div>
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
