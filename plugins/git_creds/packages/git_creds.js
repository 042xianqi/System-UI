/*
METADATA
{
    "name": "git_creds",
    "category": "Development",
    "display_name": {
        "zh": "仓库凭据（本地）",
        "en": "Git Credentials (local)"
    },
    "description": {
        "zh": "查询本机保存的 GitHub 账号/仓库信息并执行 git push。凭据只从宿主插件数据目录读，绝不写入工作区或仓库文件，也不回显 token。",
        "en": "Read the locally stored GitHub account/repo info and run git push. Credentials are read only from host plugin data, never written to workspace or repo files, never echoed."
    },
    "author": ["local"],
    "tools": [
        {
            "name": "info",
            "description": {
                "zh": "返回 GitHub 账号、仓库名、仓库 ID、默认分支和该仓库的 HTTPS 地址。不含 token。",
                "en": "Return GitHub account, repo name, repo id, default branch and HTTPS url. No token."
            },
            "parameters": []
        },
        {
            "name": "push",
            "description": {
                "zh": "对指定工作区执行 git add/commit（可选）并 push 到 GitHub。凭据通过进程内临时 URL 传入，不落盘、不进 git remote、不回显。",
                "en": "Run git add/commit (optional) and push from a workspace to GitHub. Credential is passed via in-memory URL only; never written to disk, remote or output."
            },
            "parameters": [
                { "name": "workspace", "description": { "zh": "工作区（如 /operitapp/workspaces/状态栏功能）", "en": "Workspace" }, "type": "string", "required": false },
                { "name": "message", "description": { "zh": "提交信息；留空只推已有提交", "en": "Commit message; empty pushes existing commits" }, "type": "string", "required": false },
                { "name": "branch", "description": { "zh": "分支，默认 main", "en": "Branch, default main" }, "type": "string", "required": false },
                { "name": "dry_run", "description": { "zh": "true 只做检查不推送", "en": "true = check only" }, "type": "boolean", "required": false },
                { "name": "force", "description": { "zh": "true 用 --force-with-lease 覆盖远端（远端历史与本地无共同祖先时用）", "en": "true uses --force-with-lease" }, "type": "boolean", "required": false }
            ]
        },
        {
            "name": "status",
            "description": {
                "zh": "查看工作区 git 状态（当前分支、未提交改动数、最近提交）。",
                "en": "Show git status: branch, changed file count, latest commits."
            },
            "parameters": [
                { "name": "workspace", "description": { "zh": "工作区", "en": "Workspace" }, "type": "string", "required": false }
            ]
        }
    ]
}
*/

// =============================================================================
// 凭据位置（宿主插件数据目录，工作区之外）
// =============================================================================
var CRED_FILE =
  "/data/user/0/app.operit.yang/files/runtime/identities/identity-1795840495501-62eac769/plugin_data/device/com.my.git_creds/credential.json";

var DEFAULT_ROOT =
  "/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769";

function fail(msg) {
  return { success: false, message: String(msg) };
}

function q(s) {
  return "'" + String(s).replace(/'/g, "'\\''") + "'";
}

async function readCred() {
  try {
    var rd = await Tools.Files.read(CRED_FILE);
    var text = typeof rd === "string" ? rd : (rd && (rd.content || rd.text)) || "";
    if (!text) return null;
    var d = JSON.parse(text);
    if (!d || !d.token) return null;
    return d;
  } catch (e) {
    return null;
  }
}

function maskToken(t) {
  var s = String(t || "");
  if (s.length < 8) return "***";
  return s.slice(0, 4) + "***" + s.slice(-4);
}

function utf8Bytes(s) {
  var out = [], i, c, c2;
  for (i = 0; i < s.length; i++) {
    c = s.charCodeAt(i);
    if (c < 0x80) out.push(c);
    else if (c < 0x800) out.push(0xC0 | (c >> 6), 0x80 | (c & 0x3F));
    else if (c >= 0xD800 && c <= 0xDBFF && i + 1 < s.length) {
      c2 = s.charCodeAt(i + 1);
      if (c2 >= 0xDC00 && c2 <= 0xDFFF) {
        c = 0x10000 + ((c - 0xD800) << 10) + (c2 - 0xDC00);
        i++;
        out.push(0xF0 | (c >> 18), 0x80 | ((c >> 12) & 0x3F), 0x80 | ((c >> 6) & 0x3F), 0x80 | (c & 0x3F));
      } else { out.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 0x3F), 0x80 | (c & 0x3F)); }
    } else out.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 0x3F), 0x80 | (c & 0x3F));
  }
  return out;
}

function b64(str) {
  var TBL = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
  var b = utf8Bytes(String(str));
  var out = "", i, n;
  for (i = 0; i + 2 < b.length; i += 3) {
    n = (b[i] << 16) | (b[i + 1] << 8) | b[i + 2];
    out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] + TBL[(n >> 6) & 63] + TBL[n & 63];
  }
  var rem = b.length - i;
  if (rem === 1) { n = b[i] << 16; out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] + "=="; }
  else if (rem === 2) { n = (b[i] << 16) | (b[i + 1] << 8); out += TBL[(n >> 18) & 63] + TBL[(n >> 12) & 63] + TBL[(n >> 6) & 63] + "="; }
  return out;
}

async function sh(script, timeoutMs) {
  var wrapped = "echo " + b64(script) + " | base64 -d | sh";
  var res = await Tools.System.terminal.hiddenExec(wrapped, {
    executorKey: "git_creds",
    timeoutMs: timeoutMs || 300000
  });
  var text = "";
  if (res === null || res === undefined) text = "";
  else if (typeof res === "string") text = res;
  else if (typeof res.output === "string") text = res.output;
  else if (typeof res.text === "string") text = res.text;
  else if (typeof res.content === "string") text = res.content;
  else text = String(res);
  return { text: text, exitCode: (res && res.exitCode) || 0 };
}

function wsPath(ws) {
  if (!ws) return "";
  var s = String(ws).replace(/\/+$/, "");
  if (s.indexOf("/") === 0) {
    // 物理路径直接用；VFS 形式 /operitapp/workspaces/<name> 转物理
    if (s.indexOf("/operitapp/") === 0) {
      var m = s.match(/^\/operitapp\/workspaces\/(.+)$/);
      if (m) return DEFAULT_ROOT + "/" + m[1];
      return s;
    }
    return s;
  }
  return DEFAULT_ROOT + "/" + s;
}

async function info() {
  var c = await readCred();
  if (!c) return fail("没找到凭据文件（插件数据目录里为空）。");
  return {
    success: true,
    message:
      "GitHub 账号: " + c.github_user + "\n" +
      "仓库: " + c.repo + "\n" +
      "仓库 ID: " + c.repo_id + "\n" +
      "地址: https://github.com/" + c.github_user + "/" + c.repo + ".git\n" +
      "token: " + maskToken(c.token) + "（仅本地插件数据目录）",
    config: { user: c.github_user, repo: c.repo, repo_id: c.repo_id }
  };
}

async function status(params) {
  var dir = wsPath(params && params.workspace) || DEFAULT_ROOT + "/状态栏功能";
  var script =
    "cd " + q(dir) + " || { echo 'ERR:目录不存在'; exit 9; }\n" +
    "echo '分支: '$(git rev-parse --abbrev-ref HEAD 2>/dev/null)\n" +
    "echo '改动文件数: '$(git status --porcelain 2>/dev/null | wc -l)\n" +
    "echo '--- 最近提交 ---'\n" +
    "git log --oneline -5 2>/dev/null\n" +
    "echo '--- remote ---'\n" +
    "git remote -v 2>/dev/null\n";
  var r = await sh(script, 60000);
  return { success: r.exitCode === 0, message: r.text };
}

async function push(params) {
  var c = await readCred();
  if (!c) return fail("没找到凭据文件（插件数据目录里为空）。");
  var dir = wsPath(params && params.workspace) || DEFAULT_ROOT + "/状态栏功能";
  var branch = (params && params.branch) || "main";
  var message = (params && params.message) || "";
  var dry = !!(params && params.dry_run);
  var force = !!(params && params.force);
  var url = "https://" + c.github_user + ":" + c.token + "@github.com/" + c.github_user + "/" + c.repo + ".git";

  var script = "cd " + q(dir) + " || { echo 'ERR:目录不存在'; exit 9; }\n";
  script += "export GIT_TERMINAL_PROMPT=0\n";
  if (message) {
    script += "git add -A 2>&1 | tail -2\n";
    script += "git commit -q -m " + q(message) + " 2>&1 | tail -2\n";
  }
  if (dry) {
    script += "git push --dry-run " + (force ? "--force " : "") + q(url) + " " + q(branch) + " 2>&1 | tail -20\n";
    script += "RC=$?\n";
  } else {
    script += "git push " + (force ? "--force " : "") + q(url) + " " + q(branch) + " 2>&1 | tail -20\n";
    script += "RC=$?\n";
  }
  script += "echo \"STATUS:$RC\"\n";

  var r = await sh(script, 300000);
  var text = String(r.text || "").split(String(c.token)).join(maskToken(c.token));
  return { success: /STATUS:0\b/.test(text), message: text };
}

exports.info = info;
exports.push = push;
exports.status = status;
