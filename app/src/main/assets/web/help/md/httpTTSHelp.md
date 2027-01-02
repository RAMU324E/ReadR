# ReadR 在线朗读（HTTP TTS）规则说明

ReadR 支持通过表单模式（Form Mode）与原始模式（Raw Mode）配置任意 HTTP TTS 接口，并可结合 AI 情感打标动态注入情感指令与风格变量。

## 编辑模式

- **表单模式（Form Mode）**：分别填写接口地址、认证方式（无认证 / Bearer / `xi-api-key`）与 JSON 请求体模板，适合标准 REST/JSON TTS 接口。
- **原始模式（Raw Mode）**：使用 `URL,{...}` 格式编写完整请求配置，兼容 `method`、`headers`、`body` 以及自定义 `loginUrl` / `loginCheckJs`。

## 模板变量

可在 URL、请求头或请求体中使用 `{{...}}` 引用以下变量：

- `{{speakText}}`：当前待朗读的文本内容。
- `{{speakSpeed}}`：当前朗读语速（范围 `5`–`50`，默认 `10` 对应 1.0x）。
- `{{speakStyle}}`：当前段落的风格/情感变量值（启用 `style_var` 模式时由 AI 情感打标生成）。
- `{{JSON.stringify(speakText)}}`：将朗读文本安全序列化为带引号与转义的 JSON 字符串，避免引号或换行符破坏 JSON 结构。

### JSON 请求体示例

```json
{
  "model": "tts-1",
  "voice": "alloy",
  "input": {{JSON.stringify(speakText)}},
  "speed": {{(speakSpeed / 10).toFixed(2)}},
  "style": {{JSON.stringify(speakStyle)}}
}
```

## AI 情感打标模式

在「朗读设置」配置 LLM 后，可在引擎编辑页为当前朗读引擎选择情感控制模式：

- `elevenlabs`：为文本生成 ElevenLabs 风格的内联情感标签（如 `[whisper]`、`[excited]` 等），直接随 `{{speakText}}` 发送。
- `mimo`：为文本附加 MiMo 风格的 `<style>...</style>` 情感指令前缀，随 `{{speakText}}` 发送。
- `style_var`：由 LLM 为每段匹配风格值并注入 `{{speakStyle}}` 变量；可在候选风格中填写逗号分隔的可选列表（首项作为默认值），留空则输出自由情绪指令。
