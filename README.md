<div align="center">
  <img src="docs/images/icon_read_r.png" width="112" alt="ReadR 图标" />
  <h1>ReadR</h1>
  <p>极简纸感 Android 本地电子书阅读器 · 专注 EPUB 振假名排版、本地 TXT 分章、自定义在线 TTS 与局域网 Web 阅读</p>
  <p>
    <a href="https://github.com/RAMU324E/ReadR/releases/latest">
      <img src="https://img.shields.io/github/v/release/RAMU324E/ReadR?style=flat-square&color=A84432&label=Release" alt="Latest Release" />
    </a>
    <img src="https://img.shields.io/badge/Android-5.0%2B-34A853?style=flat-square" alt="Android 5.0+" />
    <img src="https://img.shields.io/badge/Kotlin-JVM-7F52FF?style=flat-square" alt="Kotlin" />
    <a href="LICENSE">
      <img src="https://img.shields.io/github/license/RAMU324E/ReadR?style=flat-square&color=555555" alt="License" />
    </a>
  </p>
</div>

---

## 界面预览

### 移动端界面

<table>
  <tr>
    <td align="center"><img src="docs/images/ui_bookshelf_light.png" width="200" alt="暖纸朱印浅色书架" /><br /><sub><b>暖纸朱印 · 书架</b><br />莫兰迪精装封面与悬浮胶囊底栏</sub></td>
    <td align="center"><img src="docs/images/ui_bookshelf_dark.png" width="200" alt="静谧墨夜暗色书架" /><br /><sub><b>静谧墨夜 · 书架</b><br />深色画廊质感与暖赤陶强调</sub></td>
    <td align="center"><img src="docs/images/ui_reader_light.png" width="200" alt="暖纸中文沉浸阅读" /><br /><sub><b>暖纸阅读 · 中文精排</b><br />低饱和纸感与沉浸排版</sub></td>
    <td align="center"><img src="docs/images/ui_reader_dark.png" width="200" alt="暗夜阅读器、Ruby 注音与新版悬浮菜单" /><br /><sub><b>暗夜阅读 · Ruby 与底栏</b><br />快捷纸色圆点与横向亮度调节</sub></td>
  </tr>
</table>

### 局域网 Web 阅读端

<div align="center">
  <img src="docs/images/ui_web_reader_dark.png" width="760" alt="局域网 Web 暗夜阅读器与在线朗读控制条" />
  <br />
  <sub><b>局域网 Web 阅读与在线朗读</b> · 对齐手机端曜石暗色视觉，直接复用手机配置的在线 TTS 引擎并支持段落高亮跳读</sub>
</div>

---

## 主要增强

### 外观与交互升级
- **统一视觉体系**：内置「暖纸朱印」「静谧墨夜」「暖纸纯墨」「曜石暖白」现代主题与多套低饱和纸感阅读预设，兼顾墨水屏模式自动降级。
- **书架与导航重塑**：居中悬浮全圆角胶囊底栏 + 重绘双态矢量图标；书架网格与列表态视觉全面统一，无封面本地书自动生成缓存式莫兰迪精装封面（零逐帧重绘）；分组栏升级为圆角胶囊标签，新增可折叠「全部 / 在读 / 未读 / 已读完」进度筛选。
- **阅读器菜单、拖拽弹层与位置回溯**：水平翻页采用物理阻尼缓动（`PathInterpolator`），阅读器菜单改用 RenderThread 硬件属性动画；悬浮圆角底卡集成横向亮度条、4 枚快捷纸色圆点（暖纸 / 素白 / 羊皮 / 墨夜）与快捷操作药丸；6 套阅读底部设置弹层统一配备可拖拽顶部把手；新增**阅读位置回溯栈与悬浮「返回原位置」胶囊**，目录跳转或拖动进度后可一键回到跳转前位置。
- **弹窗、菜单现代化与 Android 16 兼容**：居中弹窗统一升级为 20dp 圆角透明卡片与极细分隔栏，全站右上角三点溢出菜单重构为 16dp 悬浮圆角卡片；修复 Android 15/16 预测性返回手势（Predictive Back）触发的页面假死问题。
- **书架实时搜索与本地封面优先**：搜索页重构胶囊筛选栏，新增**「仅搜书架」实时检索**（支持书名/作者/分组/进度标签即时过滤）与拖拽式底部书源范围弹层；**「更换封面」弹窗不再自动拉取全网书源**，默认优先提供「上传本地图片」（系统相册直选、异步持久化保存），按需手动点击「从书源搜索」。
- **阅读统计与自动备份清理**：「我的」页顶部新增极简阅读时长/已读/藏书统计卡片，全站设置页统一为 Inset Grouped List 分组圆角卡片；本地自动备份支持 **7 份滚动保留**，自动清理过期备份控制存储占用。

### 局域网 Web 阅读端与在线朗读
- **零依赖单文件网页阅读器 (`/`)**：在「我的 → Web 服务」开启后，电脑/平板浏览器访问根地址即可直达新版阅读器（无外部 CDN 依赖，局域网离线即开），配色与圆角卡片完全对齐手机端 ReadR；支持书架列表/封面视图、全部/本地/在读筛选、目录检索抽屉、四套纸感主题（暖纸 / 纯白 / 羊皮 / 曜石）、字号/行距/宋黑体切换、EPUB 插图渲染、原生 `<ruby><rt>` 日文振假名开关以及阅读进度自动回传。
- **电脑端复用手机在线 TTS (`HttpTTS`)**：通过 `/getHttpTTSList` 与 `/tts` 代理接口，在网页阅读页底部浮出 20dp 朗读控制条，自动读取手机端配置的全部在线朗读引擎（兼容 MiMo、Hugging Face Space 自建 TTS、GPT-SoVITS、xAI、OpenAI 等，并提供浏览器语音兜底）；朗读自动去除 `<ruby>` 振假名防重复读音、长段按句切分、后台预加载下一段实现无缝衔接，支持当前段高亮居中、点击任意段落跳读、空格播放/暂停、倍速调节与读完自动切章。
- **内置无线传书与经典端保留**：顶栏点击「传书」直接弹出 20dp 圆角上传卡片，支持拖拽与多选上传 TXT/EPUB 并自动刷新书架；三点菜单保留经典端 `/vue/` 书源与订阅源管理入口，清理旧版无用静态资源。
- **服务端稳定性与传输优化**：修复 Android 12–16 锁屏或退后台访问时触发的 `BackgroundServiceStartNotAllowedException` 崩溃，消除正文图片并发竞态与无效章节 30 秒阻塞，封面改用 JPEG 压缩并补充 `Cache-Control` 缓存头，修复无扩展名路径异常并拦截路径穿越。

### 日语 EPUB 与注音排版
- 修复复合 `<ruby>` 逐对拆分、跨行注音不丢失、图文混排注音偏移对齐、单字长注音防压扁与页边距裁剪保护。
- 新增阅读更多设置「注音字号比例（30%-70%）」「注音柔和显示」与朗读设置「朗读优先使用注音」开关。
- 优化 EPUB3 `nav.xhtml` 目录解析（按 `epub:type="toc"` 定位、修复无链接卷标题 NPE、同 URL 卷标题自动防吞首话）、DOM 范围 `#fragmentId` 切章、HTML 实体解码、SVG2 `href` 插图兼容与超大单 XHTML 二次拆章。

### 本地 TXT 智能目录拆解
- 重构中文网文与轻小说 TXT 目录匹配与评分（规则置信度、序号递增校验、正文误伤过滤、盗版双标题去重）。
- 兼容无空格 `第1章xxx`、小数话数 `第9.5话`、复合编号 `第2章1话`、`EP0001`、分隔线标题、书名前缀与无编号排版自适应兜底。
- 新增目录页「刷新」与书架「刷新本地目录」批量重解析入口，保留原有阅读进度。

### 自定义在线 TTS 增强
- **现代化表单式 TTS 编辑器**：告别 `url,{"method":"POST","body":...}` 手工拼接——拆分纯净接口地址、POST/GET 切换、独立 API Key（`Bearer` / `api-key`）、音频格式快选、格式化多行 JSON 请求体（带 `+ 文本` / `+ 语速` / `美化` 快捷按钮）；内置 `通用 /v1/tts`、`xAI TTS`、`OpenAI TTS`、`MiMo TTS`、`GET 简易` 5 套一键模板；支持编辑器内 **试听测试**、**另存为新引擎** 与 **原始模式** 双向无损切换（100% 兼容旧配置）。
- 保留单章预下载，新增 HTTP 状态码校验、429/5xx 指数退避重试、长段落按句末标点切分无缝拼接、缓存 Key 隔离、原子写入与坏缓存自动清理，兼容 `JSON + base64` 与音频 URL 响应。
- 单击「朗读」改为先打开控制面板（便于切换引擎/调语速后再播放），长按「朗读」可一键直接开播。

### 启动与滚动性能优化
- 移除调试期协程追踪开销，启动期维护任务延迟执行并增加 12 小时节流与异常隔离，降低冷启动耗时与堆内存占用。
- 封面加载启用 `RGB_565` 轻量解码、同路径短路复用并关闭书架局部闪烁动画；正文解析管线改用单遍扫描与正则缓存，将阅读页与朗读配置中的主线程数据库读写迁移至后台协程。

---

## 在线 TTS 快速配置

进入路径：`阅读页菜单 → 朗读 → 设置 → 朗读引擎 → 新建/编辑`

1. 在顶部「快捷模板」直接点选 **`通用 /v1/tts`**、**`xAI TTS`**、**`OpenAI TTS`**、**`MiMo TTS`** 或 **`GET 简易`**；
2. 粘贴自己的 **API Key**（自动生成 `Bearer` 或 `api-key` 请求头，无需手写 JSON Header）；
3. 按需微调多行 JSON 请求体里的 `voice_id` / `voice` / `language` 等字段；
4. 点击底部 **「试听测试」** 验证声音与延迟，满意后点 **「保存」**（同服务多音色可直接点 **「另存为新引擎」** 克隆修改）；
5. 开启「我的 → Web 服务」后，上述已配置的在线引擎会自动同步至局域网网页阅读器，可在电脑浏览器直接收听。

> 仍支持点击右上角「原始模式」查看或编辑传统 `url,{"method":...}` 与 `@js:` 脚本格式，完全兼容历史配置。

---

## 下载

- 最新安装包请前往右侧 [Releases](https://github.com/RAMU324E/ReadR/releases/latest) 页面下载。

## 免责声明

- ReadR 仅为本地电子书阅读与语音朗读工具，不内置、不存储也不提供任何书籍内容或第三方书源。
- 本项目仅供本地阅读器相关的 UI 设计与技术学习交流，请仅用于阅读合法持有的本地文档与公版书籍，切勿用于任何侵权或违法行为。
