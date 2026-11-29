"""用 GitHub Contents API 把工作区文件推上去。

没有 git 二进制，走 REST：
- 已存在的文件先 GET 拿 sha，再 PUT 带 sha 更新
- 不存在的文件直接 PUT
"""
import base64
import json
import os
import ssl
import sys
import time
import urllib.error
import urllib.request

TOKEN = os.environ.get('GH_TOKEN') or sys.argv[1]
OWNER = '042xianqi'
REPO = 'statusbar-feature'
BRANCH = 'main'
API = f'https://api.github.com/repos/{OWNER}/{REPO}/contents'

ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE

SKIP_DIRS = {'.operit', '.git', 'node_modules', 'build', 'dist'}
# 二进制或体积过大的不进仓库
SKIP_EXT = {'.dex', '.class', '.so', '.apk', '.zip', '.tar', '.gz'}
MAX_BYTES = 3 * 1024 * 1024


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
            return r.status, json.load(r)
    except urllib.error.HTTPError as e:
        body = e.read().decode('utf-8', 'replace')
        return e.code, body


def get_sha(path):
    st, body = call('GET', f'{API}/{urllib.parse.quote(path)}?ref={BRANCH}')
    if st == 200 and isinstance(body, dict):
        return body.get('sha')
    return None


def put_file(path, content_bytes, message):
    enc = base64.b64encode(content_bytes).decode()
    payload = {'message': message, 'content': enc, 'branch': BRANCH}
    sha = get_sha(path)
    if sha:
        payload['sha'] = sha
    st, body = call('PUT', f'{API}/{urllib.parse.quote(path)}', payload)
    ok = st in (200, 201)
    if not ok:
        print(f'  FAIL {st} {path}: {str(body)[:160]}')
    return ok


def walk(root):
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
        for fn in filenames:
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, root).replace(os.sep, '/')
            ext = os.path.splitext(fn)[1].lower()
            if ext in SKIP_EXT:
                continue
            try:
                size = os.path.getsize(full)
            except OSError:
                continue
            if size > MAX_BYTES:
                print(f'  SKIP big ({size}) {rel}')
                continue
            yield rel, full


def main():
    root = sys.argv[2] if len(sys.argv) > 2 else 'push_src'
    files = sorted(walk(root))
    print(f'{len(files)} files to push')
    ok = bad = 0
    for rel, full in files:
        with open(full, 'rb') as f:
            data = f.read()
        if put_file(rel, data, f'add {rel}'):
            ok += 1
        else:
            bad += 1
        time.sleep(0.25)
    print(f'done: ok={ok} fail={bad}')


if __name__ == '__main__':
    import urllib.parse  # noqa: E402
    main()