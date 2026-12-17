---
name: opencode
description: 调用 APK 内置的 OpenCode 编程代理（独立第二代理，可读写当前工作区、支持会话续跑）；需要 OpenCode 或委派编码任务时使用
whenToUse: 用户点名要用 OpenCode，或想把一个自包含的编码/分析任务交给另一个代理并行处理、让 OpenCode 给出第二意见时
role: coding
enabled: true
---

# 内置 OpenCode

OpenCode 1.19.6 的 Linux arm64-musl 运行时已打进 APK，不需要 Termux、root 或额外安装。
DSH 工具 `opencode` 会在当前会话工作区里启动它；`opencode_status` 只读检查运行时是否就绪。

## 调用方式

用 `opencode` 工具，必填 `prompt`（自包含任务说明，OpenCode 看不到当前对话）：

- `prompt`：任务正文；把相关文件路径、目标、验收条件写清楚。
- `auto`：默认 `false`。设为 `true` 时 OpenCode 可以自行执行它的文件/命令工具；DSH 仍会在启动前向你弹审批。
  只读分析用 `false`；需要改文件或跑命令时，在用户批准 DSH 的 `opencode` 调用后传 `true`。
- `model`：可选 `provider/model`，例如 `deepseek/deepseek-chat`。
- `agent`：可选 OpenCode agent（如 `plan`、`build`）。
- `session` 或 `continueSession`：传入上次返回的 `sessionId`，或续跑最近会话。
- `title`：新会话标题；`files`：附加文件路径数组（最多 20 个）。

返回 JSON：`ok`、`status`、`sessionId`、`text`（OpenCode 最终答复）、`tools`（工具调用摘要）、
`steps`、`usage`、`errors`、`stderr`。`status` 为 `ok` 时把 `text` 作为结果阅读；失败时先看 `error`/`errors`/`stderr`。

示例参数：

```json
{
  "prompt": "检查当前项目为什么构建失败，定位原因并给出修复补丁；先不要改文件。",
  "model": "deepseek/deepseek-chat",
  "auto": false
}
```

## 模型与配置

OpenCode 用自己的配置。插件会自动把 `$DSH_HOME/opencode.json` 作为 `OPENCODE_CONFIG` 传给子进程；
也可以在项目根目录放 `opencode.json`。配置格式（OpenAI 兼容 / DeepSeek）示例：

```json
{
  "$schema": "https://opencode.ai/config.json",
  "model": "deepseek/deepseek-chat",
  "provider": {
    "deepseek": {
      "npm": "@ai-sdk/openai-compatible",
      "options": {
        "baseURL": "https://api.deepseek.com/v1",
        "apiKey": "{env:DEEPSEEK_API_KEY}"
      },
      "models": { "deepseek-chat": {} }
    }
  }
}
```

`apiKey` 不要写明文，用 `{env:变量名}`。DSH 的第三方模型密钥在引擎环境里以 `DSH_ANDROID_KEY_<ID>`
存在，可直接引用；需要其他变量时在当前 shell/引擎环境里提供。未配置时 OpenCode 会按它自己的默认
provider 选择模型，是否可用取决于 OpenCode 的默认配额。

## 排查

- `status: unavailable`：APK 未带 `libopencode-payload.so` / `libc.musl-aarch64_x.so` / libstdc++/libgcc，
  或 `DSH_NATIVE_DIR` 未设置；重新按仓库 `native/opencode.sh fetch` 构建安装包。
- 首次调用提示缺少模型/密钥：按上面的 `$DSH_HOME/opencode.json` 配置，或调用时传 `model`。
- `auto:false` 但 OpenCode 需要改文件/执行命令：在用户确认后以 `auto:true` 重试；不要绕过 DSH 审批。
- 工作目录不是当前项目：`opencode` 使用当前会话绑定的工作区；若会话未绑定，则用 `$HOME`。