# ReadR HTTP & Agent API 参考

核心控制器实现：
- 经典 Web 服务控制器：[app/src/main/java/io/legado/app/api/controller](app/src/main/java/io/legado/app/api/controller)
- HTTP / WebSocket 路由：[HttpServer.kt](app/src/main/java/io/legado/app/web/HttpServer.kt) · [WebSocketServer.kt](app/src/main/java/io/legado/app/web/WebSocketServer.kt)
- Agent / MCP 鉴权路由：[AgentRouter.kt](app/src/main/java/io/legado/app/api/agent/AgentRouter.kt)

> 使用前请先在 ReadR 中启用 **我的 → Web 服务**。ReadR 默认 HTTP 端口为 **`1122`**，WebSocket 端口为 **`1123`**（`webPort + 1`，可在 `我的 → 其他设置 → Web 端口` 中修改）。
> 下列示例假设在本机（或经 `adb forward tcp:1122 tcp:1122`）访问；通过局域网访问时，请将 `127.0.0.1` 替换为手机局域网 IP（如 `192.168.1.42`）。

---

## 对外 Agent / MCP 控制接口（`/api/agent/*`）

> 推荐使用官方桌面端 TypeScript MCP 封装（内置 44 个结构化工具、自动 USB/ADB 转发与凭据脱敏）：详见 **[mcp/README.md](mcp/README.md)**。

### 开启与鉴权

1. 开启 **我的 → Web 服务**。
2. 进入 **我的 → 其他设置 → 对外 Agent / MCP 控制接口**（位于「Web 服务与对外 Agent / MCP 接口」分组），打开开关并点击 **Agent API Token → 复制 Token**。
3. 可按需开启 **仅限本机 USB / ADB 访问**（开启后拒绝非回环来源请求）。
4. 所有 `/api/agent/*` 请求必须携带请求头：

```http
Authorization: Bearer <YOUR_AGENT_API_TOKEN>
```

统一返回 `ReturnData` JSON 结构：`{"isSuccess": true, "errorMsg": "ok", "data": ...}`。

### 端点总览（共 41 个端点）

| 分组 | 方法与路径 | 说明 |
| --- | --- | --- |
| **状态与检索** | `GET /api/agent/status` | 连通性检查、包名（`packageName`）、版本、书库计数与最近阅读书籍 |
| | `POST /api/agent/find` | 跨书架、目录、已缓存正文、书签、书源、规则、TTS 与设置统一检索 |
| **书籍与书签** | `GET /api/agent/books` · `GET /api/agent/toc` | 列出书架书籍与章节目录（默认受防剧透进度上限保护） |
| | `POST /api/agent/chapters` | 批量读取章节正文（默认 `upToCurrentProgress=true`、`cachedOnly=true`） |
| | `POST /api/agent/book/manage` · `book/upload` · `book/delete` | 分组、进度、刷新目录、单书覆写（含翻译/双语朗读与独立音色）、传书与删书 |
| | `GET /api/agent/bookmarks` · `POST /api/agent/bookmark/save` · `bookmark/delete` | 书签与笔记查询、新建与删除 |
| **设置与排版** | `GET /api/agent/settings` · `POST /api/agent/settings/update` | 查询与批量修改受控全局设置（含排版、阅读、TTS/AI 情感与 AI 翻译配置） |
| | `GET /api/agent/readerStyle` · `POST /api/agent/readerStyle/update` | 读取与实时更新阅读器样式预设 |
| **书源与规则** | `GET /api/agent/sources` · `source` · `POST /api/agent/source/save` · `delete` · `debug` | 书源列表、脱敏详情、保存、删除与串行调试日志 |
| | `GET /api/agent/replaceRules` · `POST /api/agent/replaceRule/save` · `delete` · `test` | 替换净化规则管理与实章无副作用试跑 |
| | `GET /api/agent/txtTocRules` · `POST /api/agent/txtTocRule/save` · `delete` · `preview` | TXT 分章规则管理与 512KB 安全预览 |
| **TTS 与诊断** | `GET /api/agent/ttsEngines` · `POST /api/agent/ttsEngine/save` · `delete` · `test` | 在线 HTTP TTS 脱敏管理与合成连通性测试 |
| | `POST /api/agent/ttsEmotion/test` · `GET /api/agent/diagnostics` | AI 情感打标干跑预览与脱敏诊断摘要 |
| **AI 翻译与外部 MCP** | `GET /api/agent/translate/status` | 翻译配置、任务进度、已配外部 MCP 摘要与单书已译章节列表 |
| | `POST /api/agent/translate/start` · `translate/cancel` | 启动按章/按页批量精译或 `termSrc` 定向局部重译、中止当前任务（需先开启 `readr_translate_enabled`） |
| | `GET /api/agent/translate/glossary` · `POST /api/agent/translate/glossary/save` | 查询、编辑、删除、导入、跨书实时共用或拷贝名词表及单书文风 |
| | `POST /api/agent/translate/mcp/save` | 新增、更新、连通校验（`verify: true`）、筛选 `enabledTools` 或删除外部 HTTP/SSE MCP 服务 |
| | `POST /api/agent/translate/chapter` | 读取译文/双语正文、单段精修、章节版本回滚、导出 EPUB/TXT/工程包及导入 `.readr-trans.zip` |

各端点完整请求参数与校验约束参见 [mcp/README.md](mcp/README.md) 与 [mcp/src/tools.ts](mcp/src/tools.ts)。

---

## 经典 Web 服务接口（局域网阅读器 / 写源端）

下列接口由内置 `HttpServer`（默认 `1122`）与 `WebSocketServer`（默认 `1123`）提供，受同源 `Origin` 校验保护。

### 书源与订阅源

#### 插入单个书源或订阅源

请求 Body 为 `JSON` 字符串，结构参考 [BookSource.kt](app/src/main/java/io/legado/app/data/entities/BookSource.kt) / [RssSource.kt](app/src/main/java/io/legado/app/data/entities/RssSource.kt)。

```text
URL = http://127.0.0.1:1122/saveBookSource
URL = http://127.0.0.1:1122/saveRssSource
Method = POST
```

#### 批量插入书源或订阅源

请求 Body 为 `JSON` 数组。

```text
URL = http://127.0.0.1:1122/saveBookSources
URL = http://127.0.0.1:1122/saveRssSources
Method = POST
```

#### 获取单个或全部书源 / 订阅源

```text
URL = http://127.0.0.1:1122/getBookSource?url=xxx
URL = http://127.0.0.1:1122/getRssSource?url=xxx
URL = http://127.0.0.1:1122/getBookSources
URL = http://127.0.0.1:1122/getRssSources
Method = GET
```

#### 删除多个书源或订阅源

请求 Body 为 `JSON` 数组。

```text
URL = http://127.0.0.1:1122/deleteBookSources
URL = http://127.0.0.1:1122/deleteRssSources
Method = POST
```

#### 调试源（WebSocket）

`key` 为书源搜索关键词，`tag` 为源链接。

```text
URL = ws://127.0.0.1:1123/bookSourceDebug
URL = ws://127.0.0.1:1123/rssSourceDebug
Message = { "key": "<String>", "tag": "<String>" }
```

### 替换净化规则

结构参考 [ReplaceRule.kt](app/src/main/java/io/legado/app/data/entities/ReplaceRule.kt)。

```text
# 获取所有替换规则
URL = http://127.0.0.1:1122/getReplaceRules
Method = GET

# 保存规则（Body = ReplaceRule）
URL = http://127.0.0.1:1122/saveReplaceRule
Method = POST

# 删除规则（Body = [ReplaceRule]）
URL = http://127.0.0.1:1122/deleteReplaceRule
Method = POST

# 测试规则（Body = { "rule": ReplaceRule, "text": "<String>" }）
URL = http://127.0.0.1:1122/testReplaceRule
Method = POST
```

### 书架、阅读与无线传书

书籍结构参考 [Book.kt](app/src/main/java/io/legado/app/data/entities/Book.kt)，进度结构参考 [BookProgress.kt](app/src/main/java/io/legado/app/data/entities/BookProgress.kt)。

```text
# 搜索在线书籍（WebSocket）
URL = ws://127.0.0.1:1123/searchBook
Message = { "key": "<String>" }

# 获取所有书籍
URL = http://127.0.0.1:1122/getBookshelf
Method = GET

# 插入或删除书籍（Body = Book JSON）
URL = http://127.0.0.1:1122/saveBook
URL = http://127.0.0.1:1122/deleteBook
Method = POST

# 上传本地电子书（multipart/form-data）
URL = http://127.0.0.1:1122/addLocalBook
Method = POST

# 获取目录 / 刷新目录 / 获取章节正文
URL = http://127.0.0.1:1122/getChapterList?url=xxx
URL = http://127.0.0.1:1122/refreshToc?url=xxx
URL = http://127.0.0.1:1122/getBookContent?url=xxx&index=0
Method = GET

# 获取书架封面与正文插图
URL = http://127.0.0.1:1122/cover?path=xxxxx
URL = http://127.0.0.1:1122/image?url=${bookUrl}&path=${picUrl}&width=${width}
Method = GET

# 保存阅读进度（Body = BookProgress JSON）
URL = http://127.0.0.1:1122/saveBookProgress
Method = POST

# 读取 / 同步网页阅读器外观配置
URL = http://127.0.0.1:1122/getReadConfig
Method = GET
URL = http://127.0.0.1:1122/saveReadConfig
Method = POST
```

### 在线 TTS 代理（供局域网 Web 阅读器复用）

```text
# 获取手机已配置的在线 HTTP TTS 引擎列表（已脱敏）
URL = http://127.0.0.1:1122/getHttpTTSList
Method = GET

# 代理合成音频（Body 包含引擎 ID、文本与语速参数）
URL = http://127.0.0.1:1122/tts
Method = POST
```
