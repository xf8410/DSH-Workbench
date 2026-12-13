#!/usr/bin/env node
/**
 * install.mjs — 幂等地把输出纪律 + 上下文瘦身规则写进 prompt-inject.md
 * App 覆盖更新后重跑一次即可恢复。用标记块包住，重复跑不会重复追加。
 */
import fs from 'node:fs';

const DSH = process.env.DSH_HOME || '/data/user/0/io.github.jackwener.dsh.wb/files/dsh-home';
const TARGET = `${DSH}/prompt-inject.md`;
const BEGIN = '<!-- CTX-SLIM:BEGIN -->';
const END = '<!-- CTX-SLIM:END -->';

const BLOCK = `${BEGIN}
# 输出纪律（硬性）

零 emoji。默认 10 行内。禁止编号小标题、"下一步建议"清单、重抄工具输出、结尾追问。表格列≤4行≤8。日志只贴关键几行，中间用 ... 。大输出重定向到文件，回复给路径+1行结论。陈述句结尾，不写总结段。

# 去重（硬性）

同一个字、词、句子不许重复。写完检查：连续重复的字符/短语、同一句话说两遍、同一个结论出现两次 —— 出现即删。禁止 "做做做"、"好好好"、"对对对" 这类叠字填充。

# 上下文瘦身

要查 token 分布：调 skill ctx-slim。大工具输出先落盘再引用。
${END}`;

if (!fs.existsSync(TARGET)) { console.log(`找不到 ${TARGET}`); process.exit(1); }
let s = fs.readFileSync(TARGET, 'utf8');

// 去掉旧的标记块
const re = new RegExp(`${BEGIN.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}[\\s\\S]*?${END.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}`, 'g');
const had = re.test(s);
s = s.replace(re, '');

// 去掉之前无标记追加的旧规则段（精确匹配那 3 行）
s = s.replace(/\n*---\n\n# 输出纪律（硬性）\n\n零 emoji。默认 10 行内。禁止编号小标题、"下一步建议"清单、重抄工具输出、结尾追问。表格列≤4行≤8。日志只贴关键几行，中间用 \.\.\. 。大输出重定向到文件，回复给路径\+1行结论。陈述句结尾，不写总结段。\n*/g, '\n');

s = s.trimEnd() + '\n\n---\n\n' + BLOCK + '\n';
fs.writeFileSync(TARGET, s);
console.log(`${had ? '已替换' : '已注入'}规则块 → ${TARGET}  ${fs.statSync(TARGET).size} B`);
