# 阅读R

基于原项目 [gedoor/legado](https://github.com/gedoor/legado) 修改的本地阅读器版本。

## 说明

- 仅保留当前可用的最新版本快照
- 主要面向本地阅读与自定义朗读使用
- 适合日语 EPUB、注音显示与在线 TTS 场景

## 主要修改

- 修复日语 EPUB `ruby / 注音` 显示（支持复合 `<ruby>` 逐对拆分、跨行注音不丢失、图文混排注音对齐、单字长注音防压扁与页边距裁剪保护）
- 新增阅读更多设置「注音字号比例（30%-70%）」「注音柔和显示」与朗读设置「朗读优先使用注音」开关；单击「朗读」先打开控制面板（长按直接开播），便于切换 TTS 引擎后再开始朗读
- 全面升级 Apple 暖纸极简风界面（暖纸极简与静谧深空主题、经典阅读纸色预设、书架拟纸圆角封面与无封面精装自动生成、全套设置页 Inset Grouped List 分组卡片、目录分卷层级高亮、零黑边圆角底部弹窗与轻量顺滑过渡动画，以及全新极简 `Read + R` 应用图标）
- 优化 EPUB 解析与目录拆解（EPUB3 `nav.xhtml` 按 `epub:type="toc"` 定位、修复无链接卷标题 NPE、同 URL 卷标题自动防吞首话、DOM 范围 `#fragmentId` 切章、正文 HTML 实体解码、SVG2 `href` 插图兼容、`cover` 路径防误杀、超大单 XHTML 按标题二次拆章）
- 重构本地 TXT 中文与轻小说目录拆解（规则置信度与序号递增评分、防正文误伤过滤、盗版双标题去重、兼容 `第X章/话/卷` 无空格直连、小数话数、复合编号、`EP0001`、分隔线标题、书名前缀及无编号排版自适应兜底），新增目录页「刷新」与书架「刷新本地目录」
- 增强在线 TTS 稳定性（保留单章预下载；新增 HTTP 状态码校验与 429/5xx 指数退避重试、长段落按标点切句并无缝拼接、缓存 Key 按引擎与请求头隔离、原子写入与流式坏缓存清理、兼容 `JSON + base64` 与音频 URL 响应）
- 支持 `MiMo TTS`、`xAI / Grok TTS` 及常见自定义在线 TTS 引擎

## 在线 TTS 示例

## 简单教程

进入：

- 朗读
- 朗读设置
- 在线朗读引擎
- 新建或编辑一个引擎

没写到的项目直接留空。

### MiMo TTS

填写示例：

```text
url：
https://api.xiaomimimo.com/v1/chat/completions,{"method":"POST","body":{"model":"mimo-v2-tts","messages":[{"role":"assistant","content":{{JSON.stringify(speakText)}}}],"audio":{"format":"wav","voice":"default_zh"}}}

请求头（header）：
{"Authorization":"Bearer 你的 MIMO_API_KEY","Content-Type":"application/json"}
```

### xAI / Grok TTS

填写示例：

```text
url：
https://api.x.ai/v1/tts,{"method":"POST","body":{"text":{{JSON.stringify(speakText)}},"voice_id":"eve","language":"auto"}}

Content-Type：
audio/mpeg

请求头（header）：
{"Authorization":"Bearer 你的 xAI API Key","Content-Type":"application/json"}
```

## 下载

- 安装包见仓库右侧 `Releases`

## 免责声明

仅供本地阅读器相关的 UI 设计学习交流，请勿用于任何违法犯罪行为。

由使用者造成的任何违法犯罪活动均与作者无关。

请于下载后 24 小时内删除。
