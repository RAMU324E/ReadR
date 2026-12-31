# ReadR MCP Server

Node.js 22+ · stdio · 34 tools (16 read-only / 12 write or execute / 6 delete)

## 设置 / Setup

1. 手机 ReadR：启动 **Web 服务**，进入 **我的 → 其他设置 → Agent / MCP 接口**，开启接口，点 **Agent API Token → 复制 Token**。  
   In ReadR, start **Web Service**, enable **Me → Other settings → Agent / MCP API**, then select **Agent API Token → Copy token**.
2. 电脑：在仓库根目录执行 / On the computer, run from the repository root:

   ```sh
   cd mcp
   npm install && npm run build
   npm test
   ```

3. 选择下方一种连接方式，替换 Token、脚本绝对路径、手机 IP 和端口。重启 MCP 客户端，调用 `readr_status`。  
   Choose one mode below, replace the token, absolute script path, phone IP and port as needed, restart the client and call `readr_status`. Keep the token out of source control.

## Antigravity / Claude Code / Cursor

将对应 JSON 的 `readr` 条目合并到 `mcpServers`。  
Merge the chosen `readr` entry into `mcpServers` in Antigravity **Manage MCP Servers → View raw config** (`mcp_config.json`), Claude Code (`.mcp.json`) or Cursor (`~/.cursor/mcp.json`).

### Wi-Fi / 局域网

手机与电脑连接同一可信网络，关闭「仅限本机 USB / ADB 访问」。  
Use the same trusted LAN, turn off **Local device and USB / ADB only** and use the phone's Web Service address.

```json
{
  "mcpServers": {
    "readr": {
      "command": "node",
      "args": ["C:/Users/Admin/Desktop/小说/legado-r/mcp/dist/src/index.js"],
      "env": {
        "READR_URL": "http://192.168.1.42:1122",
        "READR_TOKEN": "YOUR_TOKEN"
      }
    }
  }
}
```

### USB / ADB（推荐，免手抄 Token）

开启 USB 调试并授权电脑。使用官方发布包（`io.legado.app.debug`）时，**可不填 `READR_TOKEN`**——MCP 会自动通过 `adb` 读取手机里的 Token 并自动建立端口转发（手机上重置 Token 后也会自动刷新）。多台设备时填上 `READR_ADB_SERIAL`。  
Enable USB debugging and authorize the computer. With the standard debug-signed ReadR APK (`io.legado.app.debug`), **`READR_TOKEN` can be omitted**—MCP auto-reads the token and forwards the port over ADB (and refreshes automatically if you reset the token). Set `READR_ADB_SERIAL` if multiple devices are attached.

```json
{
  "mcpServers": {
    "readr": {
      "command": "node",
      "args": ["C:/Users/Admin/Desktop/小说/legado-r/mcp/dist/src/index.js"],
      "env": {
        "READR_ADB_AUTO": "1"
      }
    }
  }
}
```

## Codex

Codex 使用 `~/.codex/config.toml`，从下面两段中选一段。  
Codex uses TOML. Choose one block for `~/.codex/config.toml`.

```toml
# Wi-Fi
[mcp_servers.readr]
command = "node"
args = ["C:/Users/Admin/Desktop/小说/legado-r/mcp/dist/src/index.js"]
env = { READR_URL = "http://192.168.1.42:1122", READR_TOKEN = "YOUR_TOKEN" }
```

```toml
# USB / ADB
[mcp_servers.readr]
command = "node"
args = ["C:/Users/Admin/Desktop/小说/legado-r/mcp/dist/src/index.js"]
env = { READR_URL = "http://127.0.0.1:1122", READR_TOKEN = "YOUR_TOKEN", READR_ADB_AUTO = "1" }
```

也可复制上方任一完整 JSON 到剪贴板，在 PowerShell 中导入 Codex：  
Alternatively, copy either complete JSON example above to the clipboard and import it into Codex with PowerShell:

```powershell
$readr = (Get-Clipboard -Raw | ConvertFrom-Json).mcpServers.readr
$readrEnv = foreach ($entry in $readr.env.PSObject.Properties) {
  '--env'
  "$($entry.Name)=$($entry.Value)"
}
codex mcp add readr @readrEnv -- node $readr.args[0]
```

## 使用 / Usage

- Wi-Fi 模式 `READR_TOKEN` 必填；USB/ADB 回环模式（`READR_ADB_AUTO=1` 或 `READR_ADB_SERIAL`）可省略以自动读取 Token。`READR_URL` 默认 `http://127.0.0.1:1122`；`READR_TIMEOUT_MS` 默认 `30000`（`readr_debug_source` / `readr_test_tts_engine` 为 `55000`）。  
  `READR_TOKEN` is required for Wi-Fi, and optional for loopback ADB mode (`READR_ADB_AUTO=1` or `READR_ADB_SERIAL`). `READR_URL` defaults to `http://127.0.0.1:1122`. `READR_TIMEOUT_MS` defaults to `30000` (`55000` for `readr_debug_source` and `readr_test_tts_engine`).
- 多设备时指定 `READR_ADB_SERIAL`（见 `adb devices`）。仅在回环地址自动转发，连接被拒后重试一次。  
  Set `READR_ADB_SERIAL` from `adb devices` to select a device. A serial or `READR_ADB_AUTO=1` enables same-port forwarding for localhost/127.0.0.1 only, with one retry on refusal.
- `readr_list_books` → `readr_read_chapters`：传入原样的 `bookUrl`。默认只读本地或缓存内容，包含当前整章，不含后续章节。  
  Pass the exact `bookUrl`. Defaults: `upToCurrentProgress=true` includes the **whole current chapter** but no later chapters; `cachedOnly=true` uses local or cached text only.
- `readr_upload_book`：`{"filePath":"C:/Books/示例.epub"}`，路径指电脑上的文件。  
  Use an absolute path on the computer running the MCP server. Source debugging and TTS testing can contact external services.
- `readr_list_settings` / `readr_update_settings`（`tts`）：`ttsEmotionEnabled`, `ttsEmotionLlmUrl`, `ttsEmotionLlmModel`, `ttsEmotionLlmApiKey`, `ttsEmotionLlmReasoningEffort`, `ttsEmotionLlmMaxTokens`, `ttsEmotionLlmTemperature`, `ttsEmotionLlmTimeoutSec`.
  密钥只写，`***` 保留，`""` 清除。The write-only key reads as `***` (keep) or `""` (clear).
- `readr_save_tts_engine` → `engine.emotionTagMode`: `off`, `mimo`, `elevenlabs`, `style_var` (候选风格 / styles: `emotionStyleOptions`).
- `readr_test_tts_emotion`：调用已配置的 LLM 预览打标，不播放音频。Sends 1–15 paragraphs to the configured LLM (125 s timeout). Omit `mode`, `styleOptions` and `paragraphs` to use the default engine mode (fallback: `elevenlabs`) and three samples.
