#!/system/bin/sh
# App 覆盖更新后跑这个恢复上下文插件
D=${DSH_HOME:-/data/user/0/io.github.jackwener.dsh.wb/files/dsh-home}
mkdir -p "$D/skills/ctx-slim"
cp /sdcard/umameta/dsh-plugin/ctx.mjs    "$D/skills/ctx-slim/"
cp /sdcard/umameta/dsh-plugin/apply.mjs  "$D/skills/ctx-slim/"
cp /sdcard/umameta/dsh-plugin/install.mjs "$D/skills/ctx-slim/"
cp /sdcard/umameta/dsh-plugin/SKILL.md   "$D/skills/ctx-slim/"
node "$D/skills/ctx-slim/install.mjs"
echo "恢复完成"
