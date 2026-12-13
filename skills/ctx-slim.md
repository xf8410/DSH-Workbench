---
name: ctx-slim
description: 上下文瘦身：分析 DSH 会话的 token 分布，找出膨胀点，给出可执行的压缩方案（纯 node，读 session 日志）
whenToUse: 用户说"上下文不够""1M 太少""token 花太多""怎么省 token"，或回复开始变长需要自查时
role: utility
enabled: true
---

# 上下文瘦身

脚本：与本文件同目录的 `ctx.mjs`（Node 22+，零依赖，读 `$DSH_HOME/sessions/*.jsonl.zstd`）

## 命令

```bash
C="<本技能目录>/ctx.mjs"

node "$C"                    # 分析最新 session
node "$C" --all              # 全部 session
node "$C" --top 50           # 列最大 50 个事件
```

## 输出

```
=== 总量 ===
  事件 39,308 / 字符 101,343,823 (96.65 MB) / 估算 token 26,927,143
  时间跨度 67.0 小时 / 平均 401,644 token/小时

=== 按类型 ===
  assistant/message   3912 次  61.2 MB  60.4%  ~16.4M tok
  request/header       202 次   7.4 MB   7.3%  ~1.95M tok
  job/settled         2950 次   5.4 MB   5.3%  ~1.39M tok
  job/registered      2951 次   5.1 MB   5.0%  ~1.31M tok
  approval/asked      2867 次   3.5 MB   3.4%  ~0.89M tok
  ...

=== 最大的 N 个事件 ===
  ...

=== 压缩建议 ===
  ⚠ 工具输出占 X% —— 最大优化点
  ⚠ N 个 >16KB 的事件共 X MB
```

## 判定口径

| 膨胀点 | 阈值 | 处理 |
|---|---|---|
| `assistant/message` | > 40% | 回复太长 → 按 prompt-inject 的 CTX-SLIM 规则删减 |
| `job/settled` + `job/registered` | > 8% | 后台任务日志 → 少用 `run_in_background`，或任务完立刻 `job_kill` |
| `approval/asked` | > 3% | 审批开销 → 换 `danger-full-access` 模式（用户选） |
| `tool/result` 单项 > 16 KB | — | 改存文件，回复给路径 + 3 行摘要 |
| `request/header` | > 7% | 工具 schema → 用 `load_tools` 按需加载，不一次全开 |

## 关键算式

**每次请求重读全部历史（cacheRead）。所以：**

```
省 1 MB 历史 ≈ 每轮省 28 万 token
省 1000 字回复 ≈ 每轮省 285 token
省 1 个后台任务日志 ≈ 每轮省 1.7 KB ≈ 490 token
```

**实测：67 小时 session 96.65 MB，`cacheRead / input = 101.7`，平均每轮读 35 万 token cache。**

## 原则

1. **先量再改** —— 不跑 `ctx.mjs` 就下结论都是猜
2. **只信 session 日志** —— 不估算、不推测
3. **改完复测** —— 再跑一次对比

## 三个脚本

```bash
S="<本技能目录>"

node "$S/ctx.mjs"                # 分析 token 分布（默认最新 session）
node "$S/ctx.mjs" --all --top 50

node "$S/apply.mjs"                        # 扫描可剪多少
node "$S/apply.mjs" --apply                # 实际剪：>2KB 文本保留头 1500 字，全文落 /sdcard/umameta/out/ctx-spill/
node "$S/apply.mjs" --apply --id <sid>     # 只剪指定会话
node "$S/apply.mjs" --restore --id <sid>   # 还原（.orig 备份）

node "$S/install.mjs"            # 幂等注入输出纪律/去重/瘦身规则到 prompt-inject.md
```

App 覆盖更新后一键恢复：

```bash
sh /sdcard/umameta/dsh-plugin/restore.sh
```

## 剪裁口径

- 只剪 `session.v4.jsonl.zstd` 里 **>2KB** 的文本字段（`content`/`text`/`output`/`message`/`result`/`stdout`/`stderr`）
- 保留头部 1500 字符 + `…[余 N 字符已剪，全文 路径]`
- 5 分钟内被写过的会话视为活跃，跳过
- 每个文件先备份 `.orig`，`--restore` 可还原
