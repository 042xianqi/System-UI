#!/system/bin/sh
# 双卡信号 开关 UI 回归脚本（Android shell 执行）
#
# 用法：
#   sh tools/ui_test_dual_signal.sh [displayId]
#   默认 displayId=5（Automatic_ui_base 小窗所在虚拟屏）
#
# 前置：开洋宝宝已在小窗打开并停在「双卡信号」页。
# 坐标来自 Automatic_ui_base:get_page_info 的 bounds 中心：
#   「双卡信号」卡片 [36,831][1164,1086] → (600,958)
#   Switch            [948,371][1128,491] → (1038,431)
# 如果界面改版，重新用 get_page_info 取 bounds 填下面两个变量。

D="${1:-5}"
TAP_DUAL="600 958"
TAP_SWITCH="1038 431"
PREFS=/sdcard/Download/battstat_prefs.txt
LOG=/sdcard/Download/battstat_log.txt
TMP=/data/local/tmp/dualtest.png

say() { echo "== $*"; }
fail() { echo "FAIL: $*"; exit 1; }
read_sw() { grep -a '^symphony_systemui_stacked_mobile_signal=' "$PREFS" 2>/dev/null | cut -d= -f2 | tr -d '\r'; }

say "1/6 进入双卡信号页"
input -d "$D" tap $TAP_DUAL
sleep 1

say "2/6 读取当前开关值"
V0="$(read_sw)"
echo "prefs: symphony_systemui_stacked_mobile_signal=$V0"

say "3/6 切换一次"
input -d "$D" tap $TAP_SWITCH
sleep 1
V1="$(read_sw)"
echo "切换后=$V1"
[ "$V1" = "$V0" ] && fail "开关值没有变化（$V0 -> $V1）"

say "4/6 再切换回来"
input -d "$D" tap $TAP_SWITCH
sleep 1
V2="$(read_sw)"
echo "切回后=$V2"
[ "$V2" = "$V0" ] || fail "开关没有切回原值（$V0 -> $V2）"

say "5/6 校验 SystemUI 日志（最近 40 行含 StackedSignal）"
grep -a 'StackedSignal' "$LOG" | tail -12 | cut -c1-200

say "6/6 截图到 $TMP（目视确认是否重叠）"
screencap -p "$TMP" && echo "截图: $TMP"

echo "PASS"
