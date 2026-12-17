# 内置 OpenCode（不依赖 Termux）

本分支把 OpenCode `1.19.6` 的 Linux arm64-musl 运行时直接打进 APK，手机不需要 Termux、root 或 proot。
模型侧通过 DSH 工具 `opencode` 调用，`opencode_status` 只读报告运行时状态。

## 为什么不直接放一个二进制

- 应用私有目录（`files/`）在 Android 10+ 上是 `noexec`，复制到那里的 ELF 不能执行。
- 能执行的位置只有 APK 解压出来的 `applicationInfo.nativeLibraryDir`，而 Android 只会解压名字匹配
  `lib*.so` 的原生库。
- OpenCode 是 `aarch64` 的 musl 动态 ELF，依赖 `ld-musl-aarch64.so.1`、`libstdc++.so.6`、`libgcc_s.so.1`；
  这些 SONAME 以 `.so.1` / `.so.6` 结尾，不会被 Android 当作原生库解压。

因此 `native/opencode.sh fetch` 做四步：

1. 从固定 URL 下载、按 SHA-256 校验 OpenCode 的 npm 包（`opencode-linux-arm64-musl@1.19.6`）
   和 Alpine 3.22 的 `musl`、`libstdc++`、`libgcc` 包；版本与哈希在 `native/opencode.pin`。
2. 解出四个 ELF，以 Android 能解压的名字写入 `toolchains/out/jniLibs/arm64-v8a/`：

   | 产物 | 来源 |
   | --- | --- |
   | `libopencode-payload.so` | OpenCode 1.19.6 可执行文件（219 MB） |
   | `libc.musl-aarch64_x.so` | Alpine `ld-musl-aarch64.so.1` |
   | `libstdc++_x.so` | Alpine `libstdc++.so.6.0.33` |
   | `libgcc_s_x.so` | Alpine `libgcc_s.so.1` |

3. `native/patch-musl-elf.mjs` 只在每个文件的 `.dynstr` 节里等长替换依赖名：

   - `libc.musl-aarch64.so.1`（22 字节）→ `libc.musl-aarch64_x.so`（22 字节）
   - `libstdc++.so.6`（14）→ `libstdc++_x.so`（14）
   - `libgcc_s.so.1`（13）→ `libgcc_s_x.so`（13）

   等长保证 `.dynstr` 的偏移和后缀共享布局不变，也不需要重排程序头或重定位。
4. `native/verify-opencode-runtime.mjs` 解析 ELF 的 `PT_DYNAMIC`，确认四个文件的 `DT_NEEDED` / `DT_SONAME`
   只指向实际存在的四个名字、架构为 AArch64、且都以 `.so` 结尾。

## 运行时怎么启动

`EngineManager` 本来就把 `DSH_NATIVE_DIR` 设为 `applicationInfo.nativeLibraryDir`。插件
`@dsh-android/plugin-opencode` 直接 spawn musl 加载器，不经过 bionic linker：

```
libc.musl-aarch64_x.so --library-path <nativeLibraryDir> \
  <nativeLibraryDir>/libopencode-payload.so run --format json --dir <workspace> -- <prompt>
```

插件把 `opencode run --format json` 的 JSONL 事件折成工具结果：
`text` 取最终回答，`tool_use` 汇总工具名/状态，`step_finish` 汇总 tokens 与 cost，`error` 作为失败信息。
子进程使用独立进程组，超时或 DSH 取消时整组终止。

## DSH 侧接入点

- `js/packages/plugin-opencode/index.js`：`opencode`（执行）与 `opencode_status`（只读）。
- `js/packages/bundle-android/cordis.patch.yml`：挂载 `android-opencode`，并把 `opencode` 加进
  `android-guard` 的 `askTools`，每次运行前由 DSH 审批；`opencode_status` 不触发审批。
- `js/packages/bundle-android/opencode-skill.md`：启动时落到 `$DSH_HOME/skills/opencode/SKILL.md`，
  告诉模型什么时候用、参数怎么填。
- `js/packages/plugin-mode/index.js`：`opencode` 归入 `shell` 类别，只读/聊天模式隐藏它。
- `js/build-engine.sh`：把 `plugin-opencode` 加入引擎树。
- `.github/workflows/android.yml`：构建前 `native/opencode.sh fetch`，并检查 APK 里存在四个 `.so`。
- `js/test/opencode.test.mjs`：运行时解析、参数拼装、JSONL 解析、子进程执行和工具注册的单元测试。

## 配置与使用

- 首次调用前给 OpenCode 配模型。插件会自动加载 `$DSH_HOME/opencode.json`（作为 `OPENCODE_CONFIG`），
  也会读取项目根目录的 `opencode.json`。API key 用 `{env:变量名}` 引用，不写明文。
- 工具参数：`prompt`（必填）、`auto`（默认 `false`）、`model`、`agent`、`session`、`continueSession`、
  `title`、`files`。
- `auto: false` 适合只读分析；需要 OpenCode 自己改文件/执行命令时传 `auto: true`。无论哪种，
  DSH 都会先弹出 `opencode` 工具的审批（由 `android-guard` 的 `askTools` 控制）。
- 返回 JSON 里保留 `sessionId`，可用 `session` 或 `continueSession: true` 续跑。
- 插件为 OpenCode 设置 `OPENCODE_DISABLE_AUTOUPDATE=1`、`OPENCODE_DISABLE_LSP_DOWNLOAD=1`、
  `OPENCODE_DISABLE_TERMINAL_TITLE=1`、`NO_COLOR=1`，避免在手机上自动更新或下载语言服务器。

## 验证与排查

```bash
# 单独抓取并校验（必须在 native/prebuilt.sh fetch 之后）
JNI_DIR=$PWD/toolchains/out/jniLibs bash native/opencode.sh fetch
node native/verify-opencode-runtime.mjs toolchains/out/jniLibs/arm64-v8a
node --test js/test/opencode.test.mjs
```

- `opencode_status` 返回 `ok:false`：APK 缺少上面四个 `.so` 或 `DSH_NATIVE_DIR` 未设置。
- 安装后首次调用提示模型/密钥：配置 `$DSH_HOME/opencode.json`，或在工具参数里传 `model`。
- 返回 `status: timeout`：默认超时 15 分钟，可在 `cordis.patch.yml` 的 `android-opencode.config.timeoutMs` 调整。