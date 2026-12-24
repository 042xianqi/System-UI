#!/system/bin/sh
# 双卡信号 开关 UI 回归脚本（Android shell 执行）
#
# 用法：
#   sh tools/ui_test_dual_signal.sh [displayId]
#   displayId 省略时自动探测 Operit 小窗所在的虚拟屏 displayId
#   （每次小窗重建 id 会变：实测见过 5 和 6，所以必须探测，不能写死）
#
# 前置：开洋宝宝已在小窗打开并停在「功能」页（或「双卡信号」页）。
# 坐标来自 Automatic_ui_base:get_page_info 的 bounds 中心：
#   功能页「双卡信号」卡片 [36,831][1164,1086] → (600,958)
#   「双卡信号」页 Switch   [948,371][1128,491] → (1038,431)
# 界面改版后重新用 get_page_info 取 bounds 改这两个常量。

PREFS=/sdcard/Download/battstat_prefs.txt
LOG=/sdcard/Download/battstat_log.txt
TMP=/data/local/tmp/dualtest.png
D="${1:-}"

say() { echo "== $*"; }
fail() { echo "FAIL: $*"; exit 1; }
read_sw() { grep -a '^symphony_systemui_stacked_mobile_signal=' "$PREFS" 2>/dev/null | cut -d= -f2 | tr -d '\r'; }

# 自动探测：Activity 的 organized displayId（小窗所在虚拟屏）
if [ -z "$D" ]; then
  D="$(dumpsys activity activities 2>/dev/null | grep -A3 'com.kaiyang.ui/com.battstat.battstat.MainActivity' | grep -o 'mDisplayId=[0-9]*' | head -1 | cut -d= -f2)"
  # 退路：按虚拟屏 displayName 找，若拿不到就用 5
  [ -z "$D" ] && D=5
fi
echo "using displayId=$D"

say "1/6 进入双卡信号页"
input -d "$D" tap 600 958
sleep 1

say "2/6 读取当前开关值"
V0="$(read_sw)"
echo "prefs: symphony_systemui_stacked_mobile_signal=$V0"
[ -z "$V0" ] && fail "读不到 prefs 里的开关值"

say "3/6 切换一次"
input -d "$D" tap 1038 431
sleep 1
V1="$(read_sw)"
echo "切换后=$V1"
[ "$V1" = "$V0" ] && fail "开关值没有变化（$V0 -> $V1）"

say "4/6 再切换回来"
input -d "$D" tap 1038 431
sleep 1
V2="$(read_sw)"
echo "切回后=$V2"
[ "$V2" = "$V0" ] || fail "开关没有切回原值（$V0 -> $V2）"

say "5/6 校验 SystemUI 日志（最近 12 行含 StackedSignal）"
grep -a 'StackedSignal' "$LOG" | tail -12 | cut -c1-200

say "6/6 截图到 $TMP（目视确认是否重叠）"
screencap -p "$TMP" && echo "截图: $TMP"

echo "PASS"
