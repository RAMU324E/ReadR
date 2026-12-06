<div align="center">
  <img src="docs/images/icon_read_r.png" width="112" alt="阅读R 图标" />
  <h1>阅读R</h1>
  <p>基于 <a href="https://github.com/gedoor/legado">gedoor/legado</a> 的本地阅读与在线 TTS 增强版</p>
  <p>
    <a href="https://github.com/RAMU324E/legado-r/releases/latest">
      <img src="https://img.shields.io/github/v/release/RAMU324E/legado-r?style=flat-square&color=A84432&label=Release" alt="Latest Release" />
    </a>
    <img src="https://img.shields.io/badge/Android-5.0%2B-34A853?style=flat-square" alt="Android 5.0+" />
    <img src="https://img.shields.io/badge/Kotlin-JVM-7F52FF?style=flat-square" alt="Kotlin" />
    <a href="LICENSE">
      <img src="https://img.shields.io/github/license/RAMU324E/legado-r?style=flat-square&color=555555" alt="License" />
    </a>
  </p>
</div>

---

## 界面预览

<table>
  <tr>
    <td align="center"><img src="docs/images/ui_bookshelf_light.png" width="200" alt="暖纸朱印浅色书架" /><br /><sub><b>暖纸朱印 · 书架</b><br />莫兰迪精装封面与悬浮胶囊底栏</sub></td>
    <td align="center"><img src="docs/images/ui_bookshelf_dark.png" width="200" alt="静谧墨夜暗色书架" /><br /><sub><b>静谧墨夜 · 书架</b><br />深色画廊质感与暖赤陶强调</sub></td>
    <td align="center"><img src="docs/images/ui_reader_light.png" width="200" alt="暖纸阅读器与日语 Ruby 注音" /><br /><sub><b>沉浸阅读 · Ruby 注音</b><br />暖纸排版与原生振假名渲染</sub></td>
    <td align="center"><img src="docs/images/ui_reader_dark.png" width="200" alt="暗夜阅读器与零黑边悬浮底栏" /><br /><sub><b>暗夜阅读 · 悬浮菜单</b><br />零黑边底栏与横向亮度调节</sub></td>
  </tr>
</table>

---

## 主要增强

### 外观与交互升级
- **统一视觉体系**：内置「暖纸朱印」「静谧墨夜」「暖纸纯墨」「曜石暖白」现代主题与多套低饱和纸感阅读预设，兼顾墨水屏模式自动降级。
- **书架与导航重塑**：居中悬浮全圆角胶囊底栏 + 重绘双态矢量图标；书架封面升级为 `8dp` 硬件圆角、纸感投影与书脊微高光，无封面本地书自动生成莫兰迪精装排版封面；分组栏升级为圆角胶囊标签。
- **阅读器菜单与零黑边弹层**：贴顶无缝阅读顶栏，悬浮大圆角底部控制卡整合横向亮度条（拖动自动切手动亮度）与快捷操作药丸；全部底部设置弹层采用透明窗口与圆角拖拽条，消除圆角黑边并配轻量流畅过渡动画。
- **目录层级与全局设置**：目录页强化分卷区块、章节缩进与当前章左指示条高亮；全站设置页统一为 Inset Grouped List 分组圆角卡片与现代胶囊开关/滑块；全新极简衬线 `Read + R` 图标与启动欢迎页。

### 日语 EPUB 与注音排版
- 修复复合 `<ruby>` 逐对拆分、跨行注音不丢失、图文混排注音偏移对齐、单字长注音防压扁与页边距裁剪保护。
- 新增阅读更多设置「注音字号比例（30%-70%）」「注音柔和显示」与朗读设置「朗读优先使用注音」开关。
- 优化 EPUB3 `nav.xhtml` 目录解析（按 `epub:type="toc"` 定位、修复无链接卷标题 NPE、同 URL 卷标题自动防吞首话）、DOM 范围 `#fragmentId` 切章、HTML 实体解码、SVG2 `href` 插图兼容与超大单 XHTML 二次拆章。

### 本地 TXT 智能目录拆解
- 重构中文网文与轻小说 TXT 目录匹配与评分（规则置信度、序号递增校验、正文误伤过滤、盗版双标题去重）。
- 兼容无空格 `第1章xxx`、小数话数 `第9.5话`、复合编号 `第2章1话`、`EP0001`、分隔线标题、书名前缀与无编号排版自适应兜底。
- 新增目录页「刷新」与书架「刷新本地目录」批量重解析入口，保留原有阅读进度。

### 自定义在线 TTS 增强
- 保留单章预下载，新增 HTTP 状态码校验、429/5xx 指数退避重试、长段落按句末标点切分无缝拼接、缓存 Key 隔离、原子写入与坏缓存自动清理，兼容 `JSON + base64` 与音频 URL 响应。
- 单击「朗读」改为先打开控制面板（便于切换引擎/调语速后再播放），长按「朗读」可一键直接开播。
- 支持 `MiMo TTS`、`xAI / Grok TTS` 及常见自定义 HTTP TTS 引擎。

---

## 在线 TTS 快速配置

进入路径：`阅读页菜单 → 朗读 → 设置 → 朗读引擎 → 新建/编辑`（未提及字段留空即可）。

<details>
<summary><b>MiMo TTS 配置示例</b></summary>

```text
URL：
https://api.xiaomimimo.com/v1/chat/completions,{"method":"POST","body":{"model":"mimo-v2-tts","messages":[{"role":"assistant","content":{{JSON.stringify(speakText)}}}],"audio":{"format":"wav","voice":"default_zh"}}}

请求头（Header）：
{"Authorization":"Bearer 你的 MIMO_API_KEY","Content-Type":"application/json"}
```

</details>

<details>
<summary><b>xAI / Grok TTS 配置示例</b></summary>

```text
URL：
https://api.x.ai/v1/tts,{"method":"POST","body":{"text":{{JSON.stringify(speakText)}},"voice_id":"eve","language":"auto"}}

Content-Type：
audio/mpeg

请求头（Header）：
{"Authorization":"Bearer 你的 xAI API Key","Content-Type":"application/json"}
```

</details>

---

## 下载

- 最新安装包请前往右侧 [Releases](https://github.com/RAMU324E/legado-r/releases/latest) 页面下载。

## 免责声明

- 本项目仅供本地阅读器相关的 UI 设计与技术学习交流，请勿用于任何违法犯罪行为。
- 由使用者造成的任何违法犯罪活动均与作者无关，请于下载后 24 小时内删除。
