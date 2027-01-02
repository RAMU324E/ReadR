# ReadR

[简体中文](README.md) · [MCP Server](mcp/README.md) · [API Reference](api.md) · [Latest Release](https://github.com/RAMU324E/ReadR/releases/latest) · [Issues](https://github.com/RAMU324E/ReadR/issues)

ReadR (`io.readr.app`) is an open-source, paper-inspired Android reader focused on local EPUB/TXT typography, Japanese furigana (`<ruby>`) and EPUB3 footnotes, `pi-like` AI literary translation with cross-book glossaries, form-based online HTTP TTS with LLM emotion tagging, a zero-dependency LAN Web Reader, and an authenticated desktop MCP server. It includes no books or bundled book sources.

---

## Key Features

- **Japanese `<ruby>` Furigana & EPUB3 Bidirectional Footnotes**:
  - Accurate multi-pair `<ruby>` rendering across line breaks, inline images, and page margins, with customizable furigana scale (30%–70%) and soft tinting.
  - Global and per-book furigana speech overrides (**Follow global / Prefer furigana / Always original**), hot-swappable during active playback.
  - Instant rounded popup cards for EPUB3 `noteref` / `<aside epub:type="footnote">` and EPUB2 cross-file footnotes without accidental page turns; footnotes are automatically skipped during TTS playback and preserved in AI translations and the LAN Web Reader.
- **`pi-like` Two-Tier AI Literary Translation, Cross-Book Glossaries & External Search MCPs**:
  - Off by default (`Enable AI Translation` master switch ensures zero background requests). One-tap top-bar **`文A`** entry in both the reader and book details; **long-press `文A`** in the reader to switch instantaneously between **Off (Original) / Full Translation / Bilingual**.
  - 4 pinned built-in style presets (**Default Literal / Japanese Light Novel / Uncensored Faithful / Serious Fantasy**) plus user-defined custom presets and per-book style directives.
  - Two-tier `pi-like` architecture: a Director Agent handles terminology extraction and optional native web search or external remote HTTPS/SSE MCP tool calls, while an isolated Translator Subagent maintains strict `1:1` paragraph alignment and preserves `<ruby>` furigana, illustrations, and `⟦FNk⟧` footnotes.
  - Automatic sentence-group splitting for long bilingual paragraphs (`Split Long Bilingual Paragraphs`, on by default) for comfortable mobile side-by-side reading without mutating stored translations or exports.
  - First-row text-selection **AI Translate** for quick lookups, locking glossary terms, single-paragraph manual editing (`manualEdited` protected from batch overwrites), single-paragraph retranslation, and 3-revision chapter rollback.
  - Editing a glossary term detects affected translated paragraphs and offers targeted partial retranslation (`termSrc`). Supports live cross-book glossary sharing across multi-volume series, one-time book-to-book merging, JSON/TSV import/export, and exporting illustrated bilingual/translated **EPUB**, **TXT**, or lossless **`.readr-trans.zip`** project archives.
- **Form-Based Online HTTP TTS, AI Emotion Tagging & Bilingual Read-Aloud**:
  - Centralized **Me → Speech settings** hub with global vs. per-book engine scoping and live hot-swap without losing character-level cursor position.
  - Modern form-based HTTP TTS editor with 6 quick templates (`Generic /v1/tts`, `xAI TTS`, `OpenAI TTS`, `MiMo TTS`, `ElevenLabs v4 Turbo`, `Simple GET`), built-in preview testing, Save-as-New cloning, and lossless Raw Mode fallback.
  - Optional LLM emotion pre-tagging (`ElevenLabs`, `MiMo`, or `{{speakStyle}}` variable styles) via any OpenAI-compatible endpoint, controlled from the reader's **`AI Emotion`** pill.
  - Bilingual read-aloud modes (**Translated Only / Original Only / Bilingual Sequential**) with an optional dedicated **Translated TTS Engine** per book. Long-press **Stop after this chapter** in the read-aloud panel while in bilingual mode to cycle through the three modes.
- **Paper Typography Suite & Reorganized Settings**:
  - Dialogue quote coloring (4 presets + day/night HEX picker with WCAG ≥ 4.5:1 contrast validation), automatic CJK–Latin spacing, chapter title decorations, and scene divider styling — configurable globally or live inside the reader via **Interface → Typography**.
  - Reorganized **Me** screen with four clear grouped cards (**Reading & Appearance** including a dedicated top-level **Reading & Page Turning** screen, **AI & Speech**, **Library & Rules**, **Sync & System**).
- **Local TXT Smart TOC & Live Preview**:
  - Scoring-based chapter detection for web novels and light novels with zero-side-effect 512 KB live regex preview in the TXT TOC rule editor.
- **LAN Web Reader & Wireless Book Transfer**:
  - Zero-dependency single-file Web Reader at `http://<phone-ip>:1122` with synced themes/layout, drag-and-drop book upload, `<ruby>` and footnote popups, and desktop audio playback proxied through the phone's configured HTTP TTS engines.
- **One-Tap Cross-Package Migration & Encrypted Backups**:
  - 7-slot rolling local auto-backups with custom cover bundling and `BackupAES` encryption for `httpTTS.json` (protecting TTS API keys in cloud/WebDAV backups).
  - One-tap encrypted `Debug ↔ Release` migration over `FileProvider` + random 256-bit AES-GCM keys without touching WebDAV.
- **Desktop `readr-mcp` Server (44 Tools)**:
  - Authenticated `/api/agent/*` local HTTP API (41 endpoints) paired with a Node.js TypeScript `stdio` MCP server in [`mcp/`](mcp/README.md) for Claude Code, Codex, Antigravity, and Cursor.

---

## Quick-Start Tutorials

### 1. Getting Started & Local Books

1. Download `ReadR_release_*.apk` from [Latest Release](https://github.com/RAMU324E/ReadR/releases/latest) and install it on Android 5.0 or later.
2. Open the bookshelf menu to import local TXT, EPUB, PDF, or comic archives and grant file/folder access.
3. Open a book and tap the center of the screen to adjust typography, jump chapters, or start reading aloud. Key bindings, volume-key page turning, and tap zones are directly accessible under **Me → Reading & Page Turning**.

### 2. AI Literary Translation & External Search MCPs

1. Open **Me → AI Translation & MCP** and enable **Enable AI Translation**.
2. Keep **Reuse AI Emotion endpoint & key** enabled, or disable it to enter a dedicated OpenAI-compatible `API URL` (e.g., `https://api.openai.com/v1` or `https://api.deepseek.com/v1`), `API Key` (`sk-...`), **Main Model** (director/glossary), and optional **Translation Model** (blank inherits Main Model). Tap **Test Connection** and **Save**.
3. *(Optional)* Scroll to **External MCP Tools → Add Server** to connect remote HTTPS search MCPs (e.g., `https://mcp.exa.ai/mcp` or `https://search.parallel.ai/mcp` with `Authorization: Bearer ...`). Tap **Test Connection & Select Enabled Tools** and enable only lightweight search/fetch tools to avoid expensive async agent calls.
4. Open any book, tap **`文A`** in the top bar, pick a style preset, and start a chapter or page batch. **Long-press `文A`** while reading to flip between Original, Full Translation, and Bilingual views.

### 3. Online HTTP TTS, AI Emotion Tagging & Bilingual Read-Aloud

1. Go to **Me → Speech settings → New online TTS engine**, choose a quick template, paste your API key, customize `voice` / `voice_id`, test playback, and save.
2. To enable emotion tagging, turn on **AI Emotion Read-Aloud** under **Speech settings**, configure an OpenAI-compatible LLM, and pick a matching tag mode (`ElevenLabs`, `MiMo`, or `{{speakStyle}}`) on your HTTP TTS engine.
3. For bilingual books, open **`文A`** to select **Translated Only / Original Only / Bilingual Sequential** and optionally assign a separate **Translated TTS Engine**.

### 4. Connecting Desktop `readr-mcp`

1. On the phone, start **Me → Web service**, then open **Me → Other settings → Agent / MCP API**, enable it, and copy the **Agent API Token** (enable **Local device and USB / ADB only** if connecting exclusively over USB).
2. On your computer, build the MCP server:
   ```sh
   cd mcp
   npm install && npm run build
   ```
3. Add the `readr` entry to Antigravity, Claude Code, Cursor, or Codex as documented in [mcp/README.md](mcp/README.md) (supports both LAN Wi-Fi at `http://192.168.1.42:1122` and automatic USB/ADB forwarding via `READR_ADB_AUTO=1`), restart your client, and call `readr_status`.

---

## Backups, Updates & Privacy

- Configure local backups or WebDAV under **Me → Backup and restore**. Keep a separate copy of your original local book files before switching devices. Sensitive LLM/MCP API keys and Agent API tokens are excluded from backups; `httpTTS.json` is encrypted with `BackupAES`.
- Check for GitHub releases under **Me → About → Check for Updates**. The release package (`io.readr.app`) and legacy debug package (`io.legado.app.debug`) install side-by-side and support one-tap migration.
- Online speech, AI emotion tagging, AI translation, and external MCP tools only contact the endpoints you explicitly configure.
- Full HTTP/WebSocket reference: [api.md](api.md) · Desktop MCP reference: [mcp/README.md](mcp/README.md).
