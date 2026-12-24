# -*- coding: utf-8 -*-
"""把 card_section_devkit_v11.md 追加进 5 张角色卡（去重：已含「十五、devkit v1.1.0」就跳过）。"""
import io
import json
import os
import shutil
import time

CARDS = "/data/user/0/app.operit.yang/files/runtime/identities/identity-1795840495501-62eac769/plugin_data/space/com.operit.character_cards/cards.preferences.json"
SEC = "/data/user/0/app.operit.yang/files/workspaces/identities/identity-1795840495501-62eac769/状态栏功能/.operit/card_section_devkit_v11.md"
MARK = "十五、devkit v1.1.0"

sec = io.open(SEC, encoding="utf-8").read()
assert MARK in sec, "章节文件里没有标记"

bak = CARDS + ".bak_before_v11_" + time.strftime("%Y%m%d-%H%M%S")
shutil.copy2(CARDS, bak)
before = os.path.getsize(CARDS)
print("备份:", bak, before, "字节")

with io.open(CARDS, encoding="utf-8") as f:
    obj = json.load(f)


def walk(node):
    """递归找所有字符串字段，替换包含「十四、开发套件 devkit」的卡内容"""
    hits = 0
    if isinstance(node, dict):
        for k, v in node.items():
            if isinstance(v, str) and "十四、开发套件 devkit" in v:
                if MARK in v:
                    print("  跳过（已含）:", len(v))
                else:
                    node[k] = v.rstrip() + "\n\n" + sec.lstrip()
                    print("  追加:", len(v), "->", len(node[k]))
                    hits += 1
            else:
                hits += walk(v)
    elif isinstance(node, list):
        for i, v in enumerate(node):
            if isinstance(v, str) and "十四、开发套件 devkit" in v:
                if MARK in v:
                    print("  跳过（已含）:", len(v))
                else:
                    node[i] = v.rstrip() + "\n\n" + sec.lstrip()
                    print("  追加:", len(v), "->", len(node[i]))
                    hits += 1
            else:
                hits += walk(v)
    return hits


n = walk(obj)
print("改动卡数:", n)

with io.open(CARDS, "w", encoding="utf-8") as f:
    json.dump(obj, f, ensure_ascii=False, indent=2)

after = os.path.getsize(CARDS)
print("大小:", before, "->", after)

# 校验
with io.open(CARDS, encoding="utf-8") as f:
    obj2 = json.load(f)


def check(node):
    ok = 0
    if isinstance(node, dict):
        for k, v in node.items():
            if isinstance(v, str) and "十四、开发套件 devkit" in v:
                if MARK in v:
                    ok += 1
                else:
                    print("  FAIL 缺标记:", len(v))
            else:
                ok += check(v)
    elif isinstance(node, list):
        for v in node:
            if isinstance(v, str) and "十四、开发套件 devkit" in v:
                if MARK in v:
                    ok += 1
                else:
                    print("  FAIL 缺标记:", len(v))
            else:
                ok += check(v)
    return ok


print("校验通过卡数:", check(obj2))