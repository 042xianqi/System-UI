#!/usr/bin/env python3
"""删除 GitHub 仓库里指定路径的文件。

为什么要单独写：这次的坑是「目录重组只做了写入，旧文件留在原地」，
结果 `src/` 和 `module/src/` 两份并存。推送脚本只负责加，不负责删，
必须显式清理。
"""
import json
import os
import ssl
import sys
import urllib.error
import urllib.parse
import urllib.request

TOKEN = os.environ.get('GH_TOKEN') or sys.argv[1]
# 用仓库 ID 而不是名字，改名后不受影响
API = 'https://api.github.com/repositories/1476166216/contents'
BRANCH = 'main'

ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE


def call(method, url, payload=None):
    data = json.dumps(payload).encode() if payload is not None else None
    req = urllib.request.Request(url, data=data, method=method, headers={
        'Authorization': 'token ' + TOKEN,
        'Content-Type': 'application/json',
        'User-Agent': 'op2-push',
        'Accept': 'application/vnd.github+json',
    })
    try:
        with urllib.request.urlopen(req, context=ctx, timeout=60) as r:
            body = r.read().decode('utf-8', 'replace')
            return r.status, (json.loads(body) if body else {})
    except urllib.error.HTTPError as e:
        return e.code, e.read().decode('utf-8', 'replace')


def rm(path):
    st, body = call('GET', f'{API}/{urllib.parse.quote(path)}?ref={BRANCH}')
    if st != 200:
        print(f'  skip {path} (GET {st})')
        return False
    sha = body['sha']
    st, body = call('DELETE', f'{API}/{urllib.parse.quote(path)}',
                    {'message': f'remove {path}', 'sha': sha, 'branch': BRANCH})
    ok = st == 200
    print(f'  {"del" if ok else "FAIL"} {path} {st}')
    return ok


def main():
    # 用法: gh_delete.py <token> path1 path2 ...
    paths = sys.argv[2:]
    if not paths:
        print('need paths')
        return 2
    ok = 0
    for p in paths:
        if rm(p):
            ok += 1
    print(f'done: {ok}/{len(paths)}')
    return 0


if __name__ == '__main__':
    sys.exit(main())