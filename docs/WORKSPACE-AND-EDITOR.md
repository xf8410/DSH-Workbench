# 工作区 · 代码编辑器 · 签名固定

这一版把 DSH-Workbench 往 Codex 的形状推了一步：**工作区**（多项目目录）、**手机上的代码编辑器**、
**签名固定**（构建产物永远同一张证书）。

## 1. 工作区

设置路径：侧栏 → 工作区。

- **两种工作区**
  - 本地目录：手机上的绝对路径（`/sdcard/Projects/...`）。它就是引擎 `initialize` 的 `cwd`，
    Agent 的所有相对路径、`bash` 起始目录、`git` 仓库都落在这里。
  - 远程主机：`user@host` + 远端目录。用作"从手机驱动电脑/服务器上的项目"的锚点，
    引擎自身 cwd 仍留在本机 home（远程工作只能通过 SSH 工具访问）。
- **切换语义**：工作区是进程级配置（和模型路由一样），切换后引擎在**下一条消息前**重启一次；
  会话记录、历史、附件都在 `filesDir` 里，不受影响。
- **删除**只移除列表条目，不动目录里的任何文件。

数据落在 `SettingsRepository`：`workspaces`（JSON 列表）+ `activeWorkspaceId`。
`EngineManager.workspaceCwd()` 决定真正传给 `initialize` 的目录，
`profileFingerprint()` 把目录也算进指纹 —— 所以切目录后不需要手动清缓存，下一次提问自动按新目录重启。

## 2. 代码编辑器

入口：工作区 → 浏览文件。

- 目录浏览：目录在前、文件在后，可显示隐藏文件（`.` 开头），显示文件大小。
- 打开文件：等宽字体、行号、脏标记（标题栏 `•`）、右上角保存；返回时若有未保存修改会二次确认。
- 大于 200K 字符的文件不整份载入：只读分页预览（16K 字符一页），避免手机 OOM。
- 保存用 `AtomicFile`（先写临时文件再替换），编码无法表示的新字符会拒绝写入而不是静默替换成 `?`。

## 3. 签名固定（signature pinning）

目标：**任何来源**（本地、CI、fork）构建出的 release APK 都带同一张证书，
以后覆盖升级永远不需要卸载。

- 证书：`signing/release.keystore`（alias `hualuo`，v1 + v2 + v3 全开）。
- 口令来源优先级：`-Pdsh.signing.<key>` › 环境变量 `DSH_SIGNING_<KEY>` › 仓库默认值。
  CI 上建议把口令放进 secrets，用 `DSH_SIGNING_STORE_PASSWORD` / `DSH_SIGNING_KEY_PASSWORD` 注入。
- 构建时把证书 SHA-256 算进 `BuildConfig.SIGNING_CERT_SHA256`（`./gradlew :app:printSigningCert` 可单独查看）。
- 运行期 `core/platform/SigningCheck.kt` 用 PackageManager 取本 APK 的签名证书，与上面的值比对；
  不一致会打 `SigningCheck` 警告日志（说明这个包被重签过，下个 CI 包将无法覆盖安装）。
- CI 的 `Assert fixed signature` 步骤：`apksigner verify --print-certs` 的证书摘要必须与
  keystore 的证书摘要一致，并确认 v1/v2/v3 都在，否则构建直接失败。

## 4. 验收清单

1. `./gradlew :app:printSigningCert` 打印的 `signing.certSha256` 与 `keytool -list -v` 一致。
2. 安装新包覆盖旧包，不需要卸载（同 `applicationId`）。
3. 设置 → 诊断里能看到引擎状态正常；`adb logcat -s SigningCheck` 无警告。
4. 工作区切换到 `/sdcard/Projects/xxx` 后，新会话里让 Agent `pwd`，输出即该目录。
5. 编辑器里改一行保存，`adb shell cat` 同一文件能看到修改。
