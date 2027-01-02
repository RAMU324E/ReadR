# ReadR MCP Server

Node.js 22+ · stdio · 44 tools (19 read-only / 17 write or execute / 8 destructive)

## 设置 / Setup

1. 手机 ReadR：启动 **Web 服务**，进入 **我的 → 其他设置 → 对外 Agent / MCP 控制接口**（位于「Web 服务与对外 Agent / MCP 接口」分组），开启接口，点 **Agent API Token → 复制 Token**。  
   In ReadR, start **Web Service**, enable **Me → Other settings → Agent / MCP API** (under the Web Service & External Agent / MCP API section), then select **Agent API Token → Copy token**.
2. 电脑：在仓库根目录执行 / On the computer, run from the repository root:

   ```sh
   cd mcp
   npm install && npm run build
   npm test
   ```

3. 选择下方一种连接方式，替换 Token、脚本绝对路径、手机 IP 和端口。重启 MCP 客户端，调用 `readr_status`（返回包含 `packageName`，可区分正式包 `io.readr.app` 与 Debug 过渡包）。  
   Choose one mode below, replace the token, absolute script path, phone IP and port as needed, restart the client and call `readr_status` (includes `packageName` to distinguish `io.readr.app` from Debug builds). Keep the token out of source control.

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

- 发布包和 Wi-Fi 模式均需填写 `READR_TOKEN`。`READR_URL` 默认 `http://127.0.0.1:1122`；`READR_TIMEOUT_MS` 默认 `30000`（外部 MCP 校验 `75000`，书源调试 `55000`，语音合成测试 `100000`，情感打标测试 `125000`，翻译导出与工程包导入 `importArchive` 至少 `300000`）。
  Release builds and all Wi-Fi connections require `READR_TOKEN`. `READR_URL` defaults to `http://127.0.0.1:1122`. `READR_TIMEOUT_MS` defaults to `30000`. Overrides: `readr_translate_mcp_save` 75 s, `readr_debug_source` 55 s, `readr_test_tts_engine` 100 s, `readr_test_tts_emotion` 125 s, `readr_translate_export` (export & `importArchive`) ≥ 300 s.
- `readr_status` 返回应用版本、当前 `packageName`（如 `io.readr.app`）、书库统计与最近阅读书籍。  
  `readr_status` returns app version, `packageName` (e.g. `io.readr.app`), library counts, and the last read book.
- 多设备时指定 `READR_ADB_SERIAL`（见 `adb devices`）。仅在回环地址自动转发，连接被拒后重试一次。  
  Set `READR_ADB_SERIAL` from `adb devices` to select a device. A serial or `READR_ADB_AUTO=1` enables same-port forwarding for localhost/127.0.0.1 only, with one retry on refusal.
- `readr_list_books` → `readr_read_chapters`：传入原样的 `bookUrl`。默认只读本地或缓存内容，包含当前整章，不含后续章节。  
  Pass the exact `bookUrl`. Defaults: `upToCurrentProgress=true` includes the **whole current chapter** but no later chapters; `cachedOnly=true` uses local or cached text only.
- `readr_manage_book`（`action: "set_overrides"`）：除净化、注音朗读与原文 TTS 引擎外，支持单书设置 `translateMode`（`off` / `replace` / `bilingual`）、`translateTtsMode`（`translated` / `original` / `bilingual`）及 `translatedTtsEngine`（译文独立音色）。
- `readr_upload_book`：`{"filePath":"C:/Books/example.epub"}`，路径指电脑上的文件。  
  Use an absolute path on the computer running the MCP server. Source debugging and TTS testing can contact external services.
- `readr_list_settings` / `readr_update_settings`（`typography`）：支持 `quoteColorPreset`（含 `custom`），以及浅/深色自定义对话色 `quoteCustomColorLight`、`quoteCustomColorDark`（`#RRGGBB` 十六进制颜色）。
- `readr_list_settings` / `readr_update_settings`（`tts`）：`ttsEmotionEnabled`, `ttsEmotionLlmUrl`, `ttsEmotionLlmModel`, `ttsEmotionLlmApiKey`, `ttsEmotionLlmReasoningEffort`, `ttsEmotionLlmMaxTokens`, `ttsEmotionLlmTemperature`, `ttsEmotionLlmTimeoutSec`, `ttsEmotionContextBefore`（前文参考段数 `10..200`，默认 `60`）, `ttsEmotionContextAfter`（后看参考段数 `5..100`，默认 `25`）, `ttsEmotionBatchSize`（单批打标段数 `10..60`，默认 `30`）, `ttsSynthesisConcurrency`（在线语音并发预合成路数 `1..8`，默认 `3`）.
  URL 和模型名必填。无需认证的服务可将密钥设为 `""`。同源时 `***` 保留密钥，更换来源时自动清除旧密钥。温度可填 `0.3` 或 `"0.3"`。
  Set a valid HTTP(S) URL and model. For a keyless endpoint, set `ttsEmotionLlmApiKey` to `""` to omit Authorization. `***` preserves a stored key on the same origin. Changing scheme, host or port clears it unless you supply a new key. Temperature accepts a number or numeric string from 0 to 2, or `""` to omit it. `ttsEmotionContextBefore` (`10..200`, default `60`), `ttsEmotionContextAfter` (`5..100`, default `25`), `ttsEmotionBatchSize` (`10..60`, default `30`), and `ttsSynthesisConcurrency` (`1..8`, default `3`) tune emotion context/batching and online TTS parallel pre-synthesis.
- `readr_save_tts_engine` → `engine.emotionTagMode`: `off`, `mimo`, `elevenlabs`, `style_var` (候选风格 / styles: `emotionStyleOptions`).
- `readr_test_tts_emotion`：调用已配置的 LLM 预览打标，不播放音频。Sends 1–15 paragraphs to the configured LLM (125 s timeout). Omit `mode`, `styleOptions` and `paragraphs` to use the default engine mode (fallback: `elevenlabs`) and three samples.

## AI 翻译与外部 MCP / Translation & External MCPs

使用 `readr_list_settings`（`{"category":"translation"}`）与 `readr_update_settings` 管理翻译全局配置。关键开关：

- `readr_translate_enabled`：**默认 `false`**，必须先启用为 `true` 才能调用 `readr_translate_start` 启动翻译或定向重译。
- `readr_translate_split_long_bilingual`：**默认 `true`**，控制双语对照阅读时是否按句群自动拆分超长段落（修改后即时刷新活跃阅读页，不影响底层落盘译文）。
- `readr_translate_style_presets` 与 `readr_translate_active_preset_name`：管理自定义翻译风格预设 JSON 数组（最多 50 项，`{"name","prompt"}`，不可与内置预设重名）与当前启用预设名；选中预设时会同步更新 `readr_translate_custom_prompt`，可在单次 `readr_update_settings` 中原子同时更新。
- 默认共用 AI 情感接口（`readr_translate_use_shared_endpoint: true`）；如需开启总开关并配置独立接口，示例：

```json
{
  "updates": {
    "readr_translate_enabled": true,
    "readr_translate_use_shared_endpoint": false,
    "readr_translate_api_url": "https://api.deepseek.com/v1",
    "readr_translate_api_key": "sk-...",
    "readr_translate_main_model": "deepseek-chat",
    "readr_translate_sub_model": "",
    "readr_translate_split_long_bilingual": true,
    "readr_translate_target_lang": "简体中文"
  }
}
```

`readr_translate_api_key` 遵循与情感密钥相同的 `***` 同源保留与换源自动清除规则；`readr_translate_sub_model` 留空则继承主控模型。所有工具中的 `bookUrl` 需使用 `readr_list_books` 返回的原值，章节序号与原文段落序号均从 `0` 开始。

| Tool | 示例 / Example arguments |
| --- | --- |
| `readr_translate_status` | `{"bookUrl":"A"}` 查看已译章索引与进度；`{}` 查看全部活跃任务、模型配置与已配外部 MCP 摘要 |
| `readr_translate_mcp_save` | `{"server":{"name":"Exa","url":"https://mcp.exa.ai/mcp","headers":{"Authorization":"Bearer sk-..."},"enabled":true,"enabledTools":["web_search_exa","web_fetch_exa"]},"verify":true}` 或 `{"deleteName":"Exa"}` / `{"deleteId":"ID"}` |
| `readr_translate_start` | `{"bookUrl":"A","startChapterIndex":0,"chapterCount":5}`、按页预算 `{"bookUrl":"A","startChapterIndex":0,"approxPages":20,"charsPerPage":500}`，或按已修订词条定向局部重译 `{"bookUrl":"A","termSrc":"Alice"}` |
| `readr_translate_cancel` | `{"bookUrl":"A"}` 中止当前任务并保留已完成章节 |
| `readr_translate_glossary` | `{"bookUrl":"A"}` 或 `{"sharedId":"ID"}` |
| `readr_translate_glossary_save` | `{"bookUrl":"A","entry":{"src":"Alice","dst":"爱丽丝","type":"person","note":"主人公"}}` |
| `readr_translate_glossary_delete` | `{"sharedId":"ID","deleteSrc":"Alice"}` |
| `readr_translate_chapter` | `{"bookUrl":"A","chapterIndex":0,"bilingual":true}` |
| `readr_translate_chapter_edit` | `{"bookUrl":"A","chapterIndex":0,"action":"editParagraph","paragraphIndex":2,"newDst":"译文"}` 或 `{"bookUrl":"A","chapterIndex":0,"action":"rollback"}` |
| `readr_translate_export` | `{"bookUrl":"A","format":"epub","bilingual":true,"onlyTranslatedChapters":true,"exportDirPath":"/sdcard/Download"}`；归档工程包用 `"format":"archive"`，导入用 `{"bookUrl":"A","action":"importArchive","archivePath":"/sdcard/Download/book.readr-trans.zip"}` |

### 关键行为说明 / Notes

- **外部 MCP 管理（`readr_translate_mcp_save`）**：支持新增、更新、校验与删除手机端挂载的远程 HTTP/SSE MCP 服务。传入 `verify: true` 会在保存前实测连接并返回 `verifiedTools`；通过 `enabledTools` 白名单仅暴露轻量搜索/抓取工具（省略或留空表示启用全部）；更新同源服务时在 `headers` 中传 `"***"` 可保留原密钥，更换协议/主机/端口时须提供完整新值；删除时传入 `deleteId` 或 `deleteName`（不可与 `server` 同时传入）。
- **批量翻译与词条定向重译（`readr_translate_start`）**：`chapterCount`、`approxPages` 与 `termSrc` 三选一。批量翻译默认跳过已译章节（除非 `forceRetranslate: true`），并自动保留手工精修段落（除非 `overwriteManual: true`）；`termSrc` 模式会仅对包含该词条的已译段落执行精准局部重译（自动跳过手工锁定段落）。批量翻译会向配置的模型及启用的外部 MCP 发送原文。
- **跨书名词表共享**：实时共用调用 `{"bookUrl":"A","shareLiveWithBookUrl":"B"}`（后续可用返回的 `sharedId` 编辑共享表）；一次性拷贝调用 `{"bookUrl":"B","copyFromBookUrl":"A"}`。也可传 `importRaw`（TSV/JSON）或设置单书 `styleDirective`。手工录入词条默认锁定。
- **导出与工程包**：导出路径接受 Android 路径，支持 `epub`（默认，保留原书彩插）、`txt` 与 `archive`（`.readr-trans.zip` 无损工程包，含全部已译章节与词表），以及 `action: "importArchive"` 导入工程包；默认未译章节保留原文，导出与 `importArchive` 导入超时均至少 5 分钟（300 s）。
