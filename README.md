<div align="center">

<img src="docs/screenshots/hero.webp" width="100%" alt="DSH-Workbench：在手机上写代码、跑 Agent">

<br />

在安卓手机上运行 [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)（dsh），
并在这个分支里补上「在手机上改代码」需要的那一圈：编辑器、项目差异、按项目分家的会话、手动 SSH 工作区。

![Android](https://img.shields.io/badge/Android-10%2B-34A853?style=flat-square&logo=android&logoColor=white)
![ABI](https://img.shields.io/badge/ABI-arm64--v8a-555?style=flat-square)
![Engine](https://img.shields.io/badge/engine-dsh%200.3.0%20%C2%B7%20Node%2024-4D6BFE?style=flat-square)
![Version](https://img.shields.io/badge/version-0.6.0-4D6BFE?style=flat-square)
![License](https://img.shields.io/badge/license-Apache--2.0-blue?style=flat-square)

**[下载 APK](../../releases)** • **[本分支新增](#这个分支加了什么)** • **[已知限制](#已知限制)** • **[从源码构建](#开发者)**

</div>

---

## 这是什么

上游是 [jackwener/DSH-Android](https://github.com/jackwener/DSH-Android)：把 dsh 和一个 Node 24 运行时塞进一个 APK，
不用 root、不用 Termux，Agent 能读屏、点按、改设置、跑脚本。
**本仓库是它的个人分支**，保留上游全部能力，另加一组面向「在手机上写代码」的功能。版本号从本分支自己的 `version.properties` 走，当前 **0.6.0（versionCode 44）**。

## 这个分支加了什么

| 功能 | 现在能做什么 | 证据 / 边界 |
| --- | --- | --- |
| 手机编辑器 | 浏览本地项目、行号、中文输入、选区替换、查找（前 500 个非重叠匹配）、跳行、符号工具条；50,000 字符内着色，超 200,000 走只读分页；保存前比对磁盘文本，不一致就保留草稿 | 纯逻辑与返回路径有单测；真实输入法、系统返回手势需要设备验收 |
| 文件差异 | 打开时文本 vs 当前草稿，按行显示，保留 CR/LF 与末尾换行 | `FileDiffTest` |
| 项目差异（基线） | 手动建立基线存在应用私有目录；按目录身份与扫描规则校验，换了一棵目录就要求重建；被排除的路径不会被判成「删除」 | `ProjectReviewTest`、`ProjectSessionsTest` 等 |
| 按项目分家的会话 | 每个本地目录绑定自己的会话；改路径即丢弃旧绑定；**有任务在跑时切项目不会杀掉引擎**，直接说明等它结束 | `ProjectSessionBindingsTest` |
| 手动 SSH 工作区 | 点「连接」才连；首次显示主机指纹，确认后才发口令；指纹变化直接拒绝；SFTP 浏览、读取、编辑、保存 | 传输层与冲突规则有测试；**没有真机/真实主机验收** |
| 固定签名与两个包名 | 主版 `io.github.jackwener.dsh.wb`、双开版 `io.github.jackwener.dsh.dual`，同一张证书，CI 校验实际成品 | 证书 SHA-256 `e957d35f…bae`；不证明可覆盖安装 |
| 内置 OpenCode | APK 直接打包 OpenCode 1.19.6 的 Linux arm64-musl 运行时（musl 加载器 + libstdc++/libgcc 改名为 `.so` 放进 `jniLibs`），通过 `opencode` / `opencode_status` 工具在会话工作区运行；不需要 Termux、root 或外部安装 | `native/opencode.sh fetch` 按 SHA-256 抓取并校验；`js/test/opencode.test.mjs` 覆盖运行时解析与事件解析；[docs/OPENCODE.md](docs/OPENCODE.md) |

远端保存的语义是**尽力而为**：SFTP 没有条件写，只能比较读取时的时间与大小；同一秒内被改过检测不到，确认不了就报「结果未知」，不重试也不假装成功。

## 快速开始

1. 从 [Releases](../../releases) 下载对应架构的 APK（arm64-v8a，Android 10 及以上）。
2. 登录 DeepSeek 账号，或填 [API key](https://platform.deepseek.com/api_keys)；其他服务商在 设置 → 模型服务 里加。
3. 工作区页面新建本地项目 → 「浏览文件」进编辑器；或选远端条目 → 「连接」走 SSH。
4. 用到屏幕、通知等能力时，App 会引导开启；Shizuku 可选，能解锁更多系统开关。
5. 想在 App 里用 OpenCode：在 `$DSH_HOME/opencode.json` 配好模型后，让 Agent 调用 `opencode` 工具，或直接说「用内置 OpenCode 看一下这个项目」。详见 [docs/OPENCODE.md](docs/OPENCODE.md)。

## 继承自上游的能力

文件读写（含 PDF / Word / Excel / PPT 文字）、读屏点击输入、系统设置与通知、自动化触发、悬浮球呼起、
多服务商模型（OpenAI 兼容）、技能 / MCP / 子 agent、内置 Linux 环境。这块的细节以上游文档为准。

## 已知限制

- **引擎的 `initialize.cwd` 仍是进程级**：会话绑定保证「这个目录的会话不会被另一个目录顶替」，但真正的逐会话目录核对还没做——它要改 dsh SDK 补丁，而当前 CI 只能验证补丁能干净应用，跑不了 JS 侧行为测试。在没有那层验证前不盲改会话恢复路径。
- **SSH 是手动的**：不自动重连、不注册给 Agent、不做密钥代理；口令不落地，断开即关会话。写回是尽力而为（见上）。
- **锁屏后不能操作其他 App**；系统 API 类任务照常。
- **第三方模型**只支持 OpenAI 兼容接口，推理强度按模型家族列出；联网搜索仍需 DeepSeek key。
- **引擎按需运行**：默认任务结束 5 分钟后停止；需要常驻时在 设置 → 关于 → 后台保活 打开「引擎常驻」。
- 远端与真机相关的行为（输入法、返回手势、覆盖安装、真实 SSH 主机）都需要设备实测，CI 不覆盖。

## 开发者

<details>
<summary><b>从源码构建</b></summary>

需要 JDK 21、Android SDK（compileSdk 37.2）、NDK r29。arm64 Linux 主机上额外传 `-Pandroid.aapt2FromMavenOverride=<arm64 aapt2>`。

```bash
native/prebuilt.sh fetch                 # 预编译 libnode 等，校验哈希
bash native/opencode.sh fetch            # 抓取并校验 OpenCode 运行时 → jniLibs（须在 prebuilt.sh 之后）
OUT_DIR=<engineOut> js/build-engine.sh   # dsh + 插件 + 补丁 → engine.zip
./gradlew :app:assembleDebug -Pdsh.engineOut=<engineOut>
```

CI（`.github/workflows/android.yml`）做三件事：跑 `:app:testDebugUnitTest`、构建主版与双开版并按固定证书与包名校验成品、把 Gradle 的首批错误写进检查注释。
提交信息带 `[verify only]` 时只验证，不发布、不刷新结果分支。

</details>

<details>
<summary><b>目录结构</b></summary>

```text
app/        Android App（Kotlin · Compose · Hilt · Room）
  core/engine/     引擎进程、JNI 启动、崩溃恢复
  core/remote/     手动 SSH：目标解析、主机指纹、SFTP、版本校验写入
  core/session/    会话状态、提示、审批
  feature/workspace/  工作区、编辑器、项目差异、远端工作区页面
js/         dsh 的 android profile、插件、补丁
native/     Node 24 安卓构建、JNI 包装、预编译脚本
tools/      CI 校验脚本（APK 签名报告、Gradle 诊断注释）
docs/       架构、引擎契约、工作区与编辑器说明
```

</details>

<details>
<summary><b>测试与验收现状</b></summary>

- `:app:testDebugUnitTest`：约 500 个用例，覆盖编辑器文本运算、差异、项目基线、会话绑定、SSH 规则与写入冲突。
- `js/test/*.mjs`：上游的手动端到端脚本（需要完整引擎与 arm64 宿主原生绑定），**没有接进 CI**。
- 真机验收（输入法、系统返回、覆盖安装、真实 SSH 主机）目前未做，README 不宣称已通过。

</details>

## 致谢

- [jackwener/DSH-Android](https://github.com/jackwener/DSH-Android)：本分支的上游
- [DeepSeek Harness](https://github.com/deepseek-ai/deepseek-harness)：agent 引擎
- [Node.js](https://nodejs.org)、[Termux](https://github.com/termux/termux-packages)、[nodejs-mobile](https://github.com/nodejs-mobile/nodejs-mobile)
- [Shizuku](https://github.com/RikkaApps/Shizuku)（Apache-2.0）、[ripgrep](https://github.com/BurntSushi/ripgrep)
- [JSch](https://github.com/mwiede/jsch)（BSD 风格许可，`com.github.mwiede:jsch:0.2.26`）：手动 SSH 的传输层
- [dsh-llm-service-lite](https://github.com/snnh/dsh-llm-service-lite)（MIT）

## 声明与许可

个人分支，与 DeepSeek 官方及上游作者无隶属或背书关系；商标归各自所有者。
[Apache License 2.0](LICENSE)，内置第三方组件遵循各自许可证。