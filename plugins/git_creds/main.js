/*
 * 仓库凭据（本地）—— ToolPkg 主入口（main 上下文）
 *
 * 凭据保存位置（宿主插件数据目录，不在任何工作区/仓库里）：
 *   /data/user/0/app.operit.yang/files/runtime/identities/<identity>/plugin_data/device/com.my.git_creds/credential.json
 *
 * 这个文件里存的是 GitHub 账号 + token。它绝对不进 git、不进工作区、不进任何导出包。
 * 子包和脚本一律通过本插件的工具读取，不要在代码里写死任何 token。
 */

var path = require("path");

var CRED_FILE =
  "/data/user/0/app.operit.yang/files/runtime/identities/identity-1795840495501-62eac769/plugin_data/device/com.my.git_creds/credential.json";

ToolPkg.ipc.on("gitcreds.path", async function () {
  return { path: CRED_FILE };
});

function registerToolPkg() {
  // 让 AI 在系统提示里知道这个插件存在，以及仓库信息在哪。
  try {
    if (typeof ToolPkg.registerSystemPromptComposeHook === "function") {
      ToolPkg.registerSystemPromptComposeHook({
        id: "git_creds_prompt",
        function: onSystemPromptCompose
      });
    }
  } catch (e) { }
  return true;
}

function onSystemPromptCompose(event) {
  var payload = (event && event.eventPayload) || {};
  if (payload.stage && payload.stage !== "after_compose_system_prompt") return null;
  var prompt = String(payload.systemPrompt || "");
  if (prompt.indexOf("[GIT-CREDS]") > -1) return null;
  var hint =
    "[GIT-CREDS] 本机已装「仓库凭据」插件（com.my.git_creds，子包 git_creds）。" +
    "GitHub 账号 042xianqi，仓库 System-UI。推送/查询用 git_creds 工具（或 DEVKIT 读取其凭据），" +
    "不要把 token 写进任何工作区文件、脚本或提交。";
  if (payload.useEnglish) {
    hint =
      "[GIT-CREDS] Local \"Git Credentials\" package (com.my.git_creds, subpackage git_creds) is installed. " +
      "GitHub account 042xianqi, repo System-UI. Use git_creds tools to push/query. " +
      "Never write the token into workspace files, scripts or commits.";
  }
  return { systemPrompt: prompt + "\n\n" + hint };
}

exports.registerToolPkg = registerToolPkg;
