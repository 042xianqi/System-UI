#!/usr/bin/env bash
# 工作区版本控制（git 仓放在工作区外，绕开 Operit 文件层对 .git 的干扰）
#
# 为什么把 GIT_DIR 放外面：
#   Operit 的文件层会往 .git/objects 里写 .l2s.tmp_obj_* 临时文件，
#   并且让部分 loose object 变成 "Operation not permitted"。
#   fsck 会报 bad sha1 / object corrupt，虽然 cat-file 仍能读，
#   但不可靠。把仓放到工作区外（runtime 的 vcs 目录）就没这问题。
#
# 用法: vcs.sh <工作区绝对路径> <命令> [参数...]
#   init | status | log [N] | diff | save [消息] | undo | revert [N] | check
set -u
WS="${1:-}"; shift || true
CMD="${1:-}"; shift || true

if [ -z "$WS" ] || [ ! -d "$WS" ]; then echo "ERR:工作区不存在 $WS"; exit 2; fi

# 仓位置：工作区名的 hash → 稳定的目录名，放 runtime 下
NAME=$(basename "$WS")
REPO_ROOT="${VCS_HOME:-/data/user/0/app.operit.yang/files/runtime/vcs}"
GIT_DIR="$REPO_ROOT/$NAME.git"
export GIT_DIR GIT_WORK_TREE="$WS"

g() { git -c user.email=ai@operit.local -c user.name="Operit AI" -c core.quotepath=false "$@"; }

# 清掉文件层产生的临时垃圾（不影响真实对象）
scrub() { find "$GIT_DIR" -name '.l2s.*' -delete 2>/dev/null; }

ensure() {
  if [ ! -d "$GIT_DIR" ]; then
    mkdir -p "$REPO_ROOT" || exit 3
    # 必须临时取消 GIT_DIR/GIT_WORK_TREE，否则 git init --bare 会自己报冲突
    env -u GIT_DIR -u GIT_WORK_TREE git init -q --bare "$GIT_DIR" || exit 3
    cat > "$WS/.gitignore" <<'EOF'
_out/
__pycache__/
*.pyc
.operit/backup_*/
.operit/backups/
归档/
_merge/
research/flux_dec/
*_smali/
*_java/
*.jar
*.apk
*.apk.*
*.so
*.tar.gz
*.zip
*.keystore
*.jks
.env
EOF
    g add -A >/dev/null 2>&1
    g commit -q -m "初始提交" >/dev/null 2>&1
    scrub
    echo "已初始化：$GIT_DIR  ←  工作区 $WS"
  else
    scrub
  fi
}

case "$CMD" in
  init)   ensure; echo OK ;;
  status) ensure; g status --short ;;
  log)    ensure; g log --oneline -n "${1:-20}" ;;
  diff)   ensure; g diff --stat ;;
  save)
    ensure
    MSG="${1:-自动提交}"
    if [ -z "$(g status --porcelain)" ]; then echo "无改动，跳过"; exit 0; fi
    g add -A || exit 4
    g commit -q -m "$MSG" || exit 5
    scrub
    echo "已提交：$(g log --oneline -n1)"
    ;;
  undo)   ensure; g checkout -- . && echo "已撤销未提交改动" ;;
  revert)
    ensure
    N="${1:-1}"
    g reset --hard "HEAD~$N" || exit 6
    scrub
    echo "已回滚 $N 个提交，当前：$(g log --oneline -n1)"
    ;;
  check)
    ensure
    OUT=$(g fsck --no-progress 2>&1 | grep -v '.l2s.' | head -10)
    if [ -z "$OUT" ]; then echo "仓库完整"; else echo "$OUT"; fi
    ;;
  show)
    ensure
    g show "HEAD:${1:?需要文件路径}" 2>&1 | head -50
    ;;
  *) echo "用法: vcs.sh <工作区> init|status|log|diff|save [消息]|undo|revert [N]|check|show <文件>"; exit 1 ;;
esac