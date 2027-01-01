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
      "args": ["<path-to-ReadR>/mcp/dist/src/index.js"],
      "env": {
        "READR_URL": "http://192.168.1.42:1122",
        "READR_TOKEN": "YOUR_TOKEN"
      }
    }
  }
}
```

### USB / ADB（自动端口转发 / Automatic port forwarding）

开启 USB 调试并授权电脑。发布包 `io.readr.app` 需要手动填写 `READR_TOKEN`，重置后请更新。MCP 会自动建立 ADB 端口转发。

Enable USB debugging and authorize the computer. For the release package `io.readr.app`, copy the Agent API Token into `READR_TOKEN` and update it after a reset. MCP forwards the port automatically.

仅 Debug 过渡包 `io.legado.app.debug` 可在下方 USB 配置中省略 `READR_TOKEN`，由 MCP 通过 `adb shell run-as` 读取并在 401 时刷新。

Only the Debug transition package `io.legado.app.debug` supports omitting `READR_TOKEN` in the USB examples. MCP then reads the token with `adb shell run-as` and refreshes it on HTTP 401.

```json
{
  "mcpServers": {
    "readr": {
      "command": "node",
      "args": ["<path-to-ReadR>/mcp/dist/src/index.js"],
      "env": {
        "READR_ADB_AUTO": "1",
        "READR_TOKEN": "YOUR_TOKEN"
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
args = ["<path-to-ReadR>/mcp/dist/src/index.js"]
env = { READR_URL = "http://192.168.1.42:1122", READR_TOKEN = "YOUR_TOKEN" }
```

```toml
# USB / ADB
[mcp_servers.readr]
command = "node"
args = ["<path-to-ReadR>/mcp/dist/src/index.js"]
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

- 发布包和 Wi-Fi 模式均需填写 `READR_TOKEN`。`READR_URL` 默认 `http://127.0.0.1:1122`；`READR_TIMEOUT_MS` 默认 `30000`（书源调试 `55000`，语音合成测试 `100000`，情感打标测试 `125000`）。
  Release builds and all Wi-Fi connections require `READR_TOKEN`. `READR_URL` defaults to `http://127.0.0.1:1122`. `READR_TIMEOUT_MS` defaults to `30000`. Overrides: `readr_debug_source` 55 s, `readr_test_tts_engine` 100 s, `readr_test_tts_emotion` 125 s.
- 多设备时指定 `READR_ADB_SERIAL`（见 `adb devices`）。仅在回环地址自动转发，连接被拒后重试一次。  
  Set `READR_ADB_SERIAL` from `adb devices` to select a device. A serial or `READR_ADB_AUTO=1` enables same-port forwarding for localhost/127.0.0.1 only, with one retry on refusal.
- `readr_list_books` → `readr_read_chapters`：传入原样的 `bookUrl`。默认只读本地或缓存内容，包含当前整章，不含后续章节。  
  Pass the exact `bookUrl`. Defaults: `upToCurrentProgress=true` includes the **whole current chapter** but no later chapters; `cachedOnly=true` uses local or cached text only.
- `readr_upload_book`：`{"filePath":"C:/Books/示例.epub"}`，路径指电脑上的文件。  
  Use an absolute path on the computer running the MCP server. Source debugging and TTS testing can contact external services.
- `readr_list_settings` / `readr_update_settings`（`tts`）：`ttsEmotionEnabled`, `ttsEmotionLlmUrl`, `ttsEmotionLlmModel`, `ttsEmotionLlmApiKey`, `ttsEmotionLlmReasoningEffort`, `ttsEmotionLlmMaxTokens`, `ttsEmotionLlmTemperature`, `ttsEmotionLlmTimeoutSec`.
  URL 和模型名必填。无需认证的服务可将密钥设为 `""`。同源时 `***` 保留密钥，更换来源时自动清除旧密钥。温度可填 `0.3` 或 `"0.3"`。
  Set a valid HTTP(S) URL and model. For a keyless endpoint, set `ttsEmotionLlmApiKey` to `""` to omit Authorization. `***` preserves a stored key on the same origin. Changing scheme, host or port clears it unless you supply a new key. Temperature accepts a number or numeric string from 0 to 2, or `""` to omit it.
- `readr_save_tts_engine` → `engine.emotionTagMode`: `off`, `mimo`, `elevenlabs`, `style_var` (候选风格 / styles: `emotionStyleOptions`).
- `readr_test_tts_emotion`：调用已配置的 LLM 预览打标，不播放音频。Sends 1–15 paragraphs to the configured LLM (125 s timeout). Omit `mode`, `styleOptions` and `paragraphs` to use the default engine mode (fallback: `elevenlabs`) and three samples.
