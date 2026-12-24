# -*- coding: utf-8 -*-
import io

P = "plugins/devkit/packages/devkit.js"
PHYS = "/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769"

s = io.open(P, encoding="utf-8").read()

pairs = [
    ('"${OPERIT_ANDROID_WORKSPACE_ROOT:-' + PHYS + '}/" + ws + "/_out/devkit/apk"',
     'wsRoot(ws) + "/_out/devkit/apk"'),
    ('"${OPERIT_ANDROID_WORKSPACE_ROOT:-' + PHYS + '}/" + ws + "/_out/devkit/decode/PLACEHOLDER"',
     'wsRoot(ws) + "/_out/devkit/decode/PLACEHOLDER"'),
    ('"${OPERIT_ANDROID_WORKSPACE_ROOT:-' + PHYS + '}/" + ws + "/_out/devkit/java/PLACEHOLDER"',
     'wsRoot(ws) + "/_out/devkit/java/PLACEHOLDER"'),
]

for old, new in pairs:
    c = s.count(old)
    print("count", c, "->", new)
    s = s.replace(old, new)

io.open(P, "w", encoding="utf-8").write(s)
print("残留:", s.count("OPERIT_ANDROID_WORKSPACE_ROOT:-"))