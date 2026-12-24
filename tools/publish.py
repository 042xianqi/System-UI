#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
tools/publish.py —— 工作区 → GitHub 的一条命令发布流水线

    sanitize  →  plan（增量）  →  push  →  verify

任何一步失败立即中止，绝不进入下一步。sanitize 有命中时一个字节都不写。

===========================================================================
一、本机事实（先看这段，别再踩一次）
===========================================================================
1. 没有 git、没有 curl。唯一能发 HTTPS 的是 proot Ubuntu 里的 python3。
   → 走 GitHub Contents API 逐文件 PUT，一个文件一个 commit，天然非原子。

2. 必须用「真 root 启动的 proot」才同时具备两个条件：
     - 读权限：src/ verify/ 属主 root:root 0640，proot 假 root（实际 uid=10418）
       读不了，会 PermissionError
     - DNS：android-system 真 root 里 getaddrinfo 直接失败（gaierror -3）

   本机可用启动方式（在 android-system 终端里执行）：

     RT=/data/user/0/app.operit.yang/files/android-runtime/arm64-v8a
     R=/data/data/app.operit.yang/files/runtime/identities/<identity>/terminal/rootfs/<rootfs-id>
     WS=/data/data/app.operit.yang/files/workspaces/identities/<identity>/状态栏功能
     $RT/proot -r "$R" -0 -w "$WS" -b "$WS" -b /dev -b /proc -b /sys \\
         /usr/bin/python3 tools/publish.py --dry-run

   `-b "$WS"` 不能省：否则 guest 里看不到工作区，proot 会把工作目录退回 "/"，
   脚本路径就解析不到。

3. 仓库用数字 ID 访问（1476166216），改名后不会 307 重定向。

===========================================================================
二、用法
===========================================================================
  python3 tools/publish.py --dry-run
        只做 sanitize + 增量计划，打印将要推送的清单，不发任何写请求。
        token 可省（仓库公开，匿名读 tree 即可）。

  python3 tools/publish.py
        前台跑完整流程。适合少量文件、你愿意盯着看的场景。

  python3 tools/publish.py --background
        后台跑，立刻返回 pid / job id / 日志路径，前台不占着。
        内部用 subprocess + start_new_session（等价 setsid），不依赖 nohup。
        日志与 journal 写在 tools/logs/ 下。

  python3 tools/publish.py --status
        查后台任务：pid 是否存活、日志尾部几行、exit code。

  python3 tools/publish.py --rollback tools/logs/publish-<ts>.jsonl
        按 journal 回滚一次失败的发布（把 update 还原成旧内容、把 add 删掉）。

  printenv GH_TOKEN            # 只在 shell 里 export，绝不写进任何文件
  export GH_TOKEN=<你的 token>

常用选项：
  --exclude research/          排除前缀（可多次）
  --only tools/                只处理某些前缀（可多次）
  --no-map                     关闭 本地→远端 路径映射
  --interval 0.6               写请求间隔秒数（Contents API 有二级限流）
  --no-verify                  跳过推送后的远端校验（不推荐）
  --verbose                    打印每个文件的 SHA 对比

===========================================================================
三、增量怎么做
===========================================================================
不比对 mtime，直接比对内容寻址的 git blob sha1：

    git_blob_sha1(content) = sha1("blob " + str(len(content)) + "\\0" + content)

GitHub 的 tree API 返回的 sha 就是 blob sha1，本地算出来一比就知道该不该推。
好处是不会因为解包、重写、touch 导致的时间戳变化而误推。

一次 GET /git/trees/main?recursive=1 拿到全仓 43 个 blob（不需要逐个 HEAD），
更新时把 tree 的 sha 直接当 Contents API 的 `sha` 字段用，省掉逐文件 GET。

===========================================================================
四、路径映射（重要，需要你确认）
===========================================================================
本地目录树和远端不一样：本地是 src/，远端是 module/src/。

    MAPPINGS = [('src/', 'module/src/')]

不映射会把 module/src/ 之外再建一个 src/，正是 gh_delete.py 注释里记过的
「目录重组只做了写入，旧文件留在原地」那个坑。默认开启映射，dry-run 会
把映射结果打出来；如果你的本意不是这样，用 --no-map。

===========================================================================
五、失败回滚（Contents API 没有事务，必须手动）
===========================================================================
每个文件是一次独立 commit，推到一半失败 → 远端处于「部分更新」状态。
所以 push 阶段对每个文件**先写 journal 再发 PUT**（write-ahead），
journal 是 tools/logs/publish-<ts>.jsonl，每行一条：

    {"op":"update","remote":"module/src/x.java","prev_sha":"<旧 blob sha>",...}
    {"op":"add","remote":"docs/new.md","prev_sha":null,...}

失败时脚本会打印现成的回滚命令。回滚语义：
  - op=add    → DELETE 该远端文件（GET 404 就跳过，说明本来没写进去）
  - op=update → 用 prev_sha 从 /git/blobs/<sha> 取回旧内容，再 PUT 覆盖
回滚本身也是逐文件写，同样可能半途失败，失败可重复执行（幂等）。

更快的兜底：GitHub 上每次 PUT 都是一个 commit，
https://github.com/042xianqi/System-UI/commits/main 里 revert 掉连续几个
publish: 提交即可，效果等价。

===========================================================================
六、退出码
===========================================================================
  0  成功，或没有变化
  1  sanitize 命中凭据，拒绝推送
  2  环境/参数错误（token 缺失、文件读不了、已有实例在跑）
  3  push 中途失败（已写 journal，可 --rollback）
  4  推送后校验失败（远端 sha 与本地不符）
"""

import argparse
import base64
import errno
import fcntl
import hashlib
import json
import os
import ssl
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

# ---------------------------------------------------------------- 仓库常量
OWNER = '042xianqi'
REPO = 'System-UI'
REPO_ID = '1476166216'
BRANCH = 'main'

API = 'https://api.github.com'
CONTENTS = '%s/repositories/%s/contents' % (API, REPO_ID)
TREE_URL = '%s/repositories/%s/git/trees/%s?recursive=1' % (API, REPO_ID, BRANCH)
BLOB_URL = '%s/repositories/%s/git/blobs' % (API, REPO_ID)

# 本地前缀 -> 远端前缀。长前缀优先，避免 src/ 抢掉 src_x/ 之类。
MAPPINGS = [
    ('src/', 'module/src/'),
]

# ---------------------------------------------------------------- 扫描范围
# logs/ 存本脚本自己的日志与 journal，含运行痕迹，绝不入库
SKIP_DIRS = {'.operit', '.git', 'logs', 'node_modules', 'build', 'dist',
             '.gradle', '__pycache__', '.idea'}
SKIP_EXT = {'.dex', '.class', '.so', '.apk', '.zip', '.tar', '.gz', '.jar',
            '.keystore', '.jks', '.bin', '.png', '.jpg', '.jpeg', '.gif',
            '.webp', '.ttf', '.otf', '.woff', '.woff2', '.mp4', '.mp3'}
# 无 SKIP_NAMES：sanitize.py / publish.py 自身也要被扫描和推送。
# 曾经为了「扫自己不误报」把这两个文件整个跳过，代价是规则表本身绕过了检查、
# 而且它们永远推不上去（远端 tools/sanitize.py 一直是旧版）。
# 正确做法是让正则字面量本身不自匹配（用拼接构造），而不是跳过文件。
MAX_BYTES = 3 * 1024 * 1024

# 二进制不参与文本脱敏扫描
BINARY_EXT = {'.dex', '.class', '.so', '.apk', '.zip', '.jar', '.png', '.jpg',
              '.jpeg', '.gif', '.webp', '.mp3', '.mp4', '.ttf', '.otf',
              '.woff', '.woff2', '.keystore', '.jks', '.bin'}

WRITE_INTERVAL = 0.6     # 写请求之间的最小间隔，秒
HTTP_TIMEOUT = 60
USER_AGENT = 'operit-publish/1.0'

# ---------------------------------------------------------------- 凭据规则
# 规则只有一份，在 tools/sanitize.py 里。这里 import 而不是复制，避免两处
# 规则漂移（曾经漂移过：sanitize.py 补了 github_pat_，gh_push.py 没补）。
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import sanitize as _sanitize  # noqa: E402

SECRET_RULES = [(name, pat) for name, pat, _repl in _sanitize.RULES]


# ================================================================ 基础工具
def blob_sha1(data):
    """git blob sha1 = sha1("blob " + len + "\\0" + content)。"""
    h = hashlib.sha1()
    h.update(b'blob %d\0' % len(data))
    h.update(data)
    return h.hexdigest()


def mask(secret):
    """日志里只留 4 个字符 + 长度，不还原明文。"""
    return _sanitize.mask(secret)


def now_iso():
    return time.strftime('%Y-%m-%dT%H:%M:%S')


class Log(object):
    """打日志到 stdout，并（在需要时）额外落一份到文件。

    后台模式里父进程已经把子进程 stdout 重定向到同一个日志文件，
    如果这里再 open 一次写，同一行会出现两遍。所以先比较两者是否同一 inode，
    是就只 print，不再自写。
    """

    def __init__(self, path=None):
        self.path = path
        self.fh = None
        if path:
            d = os.path.dirname(path)
            if d and not os.path.isdir(d):
                os.makedirs(d)
            if not _stdout_is(path):
                self.fh = open(path, 'a', encoding='utf-8')

    def __call__(self, msg='', level='INFO'):
        line = '[%s][%s] %s' % (time.strftime('%H:%M:%S'), level, msg)
        print(line)
        sys.stdout.flush()
        if self.fh:
            self.fh.write(line + '\n')
            self.fh.flush()
            os.fsync(self.fh.fileno())

    def close(self):
        if self.fh:
            self.fh.close()
            self.fh = None


def _stdout_is(path):
    """stdout 是否已经指向 path 这个文件（比较 st_dev + st_ino）。"""
    try:
        a = os.fstat(sys.stdout.fileno())
        b = os.stat(path)
    except (OSError, ValueError):
        return False
    return (a.st_dev, a.st_ino) == (b.st_dev, b.st_ino)


# ================================================================ HTTP
def make_ctx(insecure=False):
    if insecure:
        c = ssl.create_default_context()
        c.check_hostname = False
        c.verify_mode = ssl.CERT_NONE
        return c
    return ssl.create_default_context()


class Api(object):
    def __init__(self, token=None, insecure=False, log=None):
        self.token = token
        self.ctx = make_ctx(insecure)
        self.log = log or (lambda *a, **k: None)

    def call(self, method, url, payload=None, retries=3, allow_404=False):
        """返回 (status, body)。4xx 不重试（429 除外），5xx 退避重试。"""
        data = None
        if payload is not None:
            data = json.dumps(payload).encode('utf-8')
        headers = {
            'Accept': 'application/vnd.github+json',
            'User-Agent': USER_AGENT,
            'X-GitHub-Api-Version': '2022-11-28',
        }
        if data is not None:
            headers['Content-Type'] = 'application/json'
        if self.token:
            # token 只进请求头，绝不进日志
            headers['Authorization'] = 'Bearer ' + self.token

        last = None
        for attempt in range(retries):
            req = urllib.request.Request(url, data=data, method=method,
                                         headers=headers)
            try:
                with urllib.request.urlopen(req, context=self.ctx,
                                            timeout=HTTP_TIMEOUT) as r:
                    raw = r.read()
                    if not raw:
                        return r.status, None
                    try:
                        return r.status, json.loads(raw.decode('utf-8'))
                    except ValueError:
                        return r.status, raw.decode('utf-8', 'replace')
            except urllib.error.HTTPError as e:
                body = e.read().decode('utf-8', 'replace')
                if e.code == 404 and allow_404:
                    return 404, body
                if e.code == 429 or 500 <= e.code < 600:
                    last = (e.code, body)
                    wait = 2 ** attempt * 2
                    self.log('  %s %s -> %d，%ds 后重试' %
                             (method, _short(url), e.code, wait), 'WARN')
                    time.sleep(wait)
                    continue
                return e.code, body
            except urllib.error.URLError as e:
                # DNS / TLS / 连接问题：退避重试，最后一次抛出可读错误
                last = (0, str(e))
                if attempt == retries - 1:
                    raise RuntimeError('网络不可达：%s（检查是否用真 root 启动 '
                                       'proot，proot 假 root 无 DNS）' % e)
                wait = 2 ** attempt * 2
                self.log('  网络异常 %s，%ds 后重试' % (e, wait), 'WARN')
                time.sleep(wait)
        status, body = last if last else (0, 'unknown')
        return status, body


def _short(url):
    """日志里的 URL 去掉查询串，够定位就行。"""
    return url.split('?')[0]


# ================================================================ 收集本地文件
def map_remote(rel, mappings):
    for local_pre, remote_pre in mappings:
        if rel.startswith(local_pre):
            return remote_pre + rel[len(local_pre):]
    return rel


def collect_local(root, only, excludes, mappings):
    """返回 (files, skipped)。files 项：dict(rel, remote, full, size)。"""
    files, skipped = [], []
    for dirpath, dirnames, filenames in os.walk(root):
        dirnames[:] = sorted(d for d in dirnames if d not in SKIP_DIRS)
        for fn in sorted(filenames):
            full = os.path.join(dirpath, fn)
            rel = os.path.relpath(full, root).replace(os.sep, '/')
            ext = os.path.splitext(fn)[1].lower()
            if ext in SKIP_EXT:
                skipped.append((rel, '扩展名 ' + ext))
                continue
            if any(rel == e.rstrip('/') or rel.startswith(e) for e in excludes):
                skipped.append((rel, '--exclude'))
                continue
            if only and not any(rel.startswith(o) for o in only):
                continue
            try:
                size = os.path.getsize(full)
            except OSError as e:
                skipped.append((rel, 'stat 失败 %s' % e))
                continue
            if size > MAX_BYTES:
                skipped.append((rel, '超过 %d 字节' % MAX_BYTES))
                continue
            files.append({'rel': rel, 'remote': map_remote(rel, mappings),
                          'full': full, 'size': size})
    files.sort(key=lambda x: x['rel'])
    return files, skipped


def read_bytes(full):
    with open(full, 'rb') as f:
        return f.read()


# ================================================================ sanitize
def scan_secrets(files, log):
    """扫描待推送文件。返回命中列表；空列表表示干净。"""
    hits = []
    unreadable = []
    for item in files:
        full, rel = item['full'], item['rel']
        if os.path.splitext(full)[1].lower() in BINARY_EXT:
            continue
        try:
            raw = read_bytes(full)
        except PermissionError:
            unreadable.append(rel)
            continue
        except OSError as e:
            unreadable.append('%s (%s)' % (rel, e))
            continue
        try:
            text = raw.decode('utf-8')
        except UnicodeDecodeError:
            # 非 UTF-8 文本无法可靠判定，保守跳过但记一笔
            log('  [sanitize] %s 非 UTF-8，按二进制跳过' % rel, 'WARN')
            continue
        seen = set()
        for name, pat in SECRET_RULES:
            for m in pat.finditer(text):
                key = (rel, m.start())
                if key in seen:      # 一条凭据被多条规则命中，只报一次
                    continue
                seen.add(key)
                hits.append((rel, name, m.start(), mask(m.group())))
    return hits, unreadable


# ================================================================ 增量计划
def fetch_tree(api):
    st, body = api.call('GET', TREE_URL)
    if st != 200 or not isinstance(body, dict):
        raise RuntimeError('拉远端 tree 失败：HTTP %s %s' %
                           (st, str(body)[:200]))
    if body.get('truncated'):
        raise RuntimeError('远端 tree 被截断（>10 万条目），本脚本不支持；'
                           '请改用逐文件 GET')
    remote = {}
    for e in body.get('tree', []):
        if e.get('type') == 'blob':
            remote[e['path']] = e['sha']
    return remote


def build_plan(files, remote, log, verbose=False):
    push, same = [], []
    for item in files:
        data = read_bytes(item['full'])
        sha = blob_sha1(data)
        item['sha'] = sha
        item['data'] = data
        prev = remote.get(item['remote'])
        if prev == sha:
            same.append(item)
            if verbose:
                log('  same  %s  %s' % (sha[:10], item['remote']))
        else:
            item['action'] = 'update' if prev else 'add'
            item['prev_sha'] = prev
            push.append(item)
            if verbose:
                log('  %-6s %s  %s' % (item['action'], sha[:10], item['remote']))
    remote_set = set(remote)
    local_set = set(i['remote'] for i in files)
    remote_only = sorted(remote_set - local_set)
    return push, same, remote_only


# ================================================================ journal
class Journal(object):
    """write-ahead：先落盘再发请求，崩溃后可回滚。"""

    def __init__(self, path):
        self.path = path
        d = os.path.dirname(path)
        if d and not os.path.isdir(d):
            os.makedirs(d)
        self.fh = open(path, 'a', encoding='utf-8')

    def write(self, rec):
        rec['ts'] = now_iso()
        self.fh.write(json.dumps(rec, ensure_ascii=False) + '\n')
        self.fh.flush()
        os.fsync(self.fh.fileno())

    def close(self):
        self.fh.close()


def load_journal(path):
    recs = []
    with open(path, encoding='utf-8') as f:
        for line in f:
            line = line.strip()
            if line:
                recs.append(json.loads(line))
    return recs


# ================================================================ push
def do_push(api, push, journal, log, interval):
    total = len(push)
    ok = 0
    for i, item in enumerate(push, 1):
        journal.write({'op': item['action'], 'remote': item['remote'],
                       'local': item['rel'], 'prev_sha': item.get('prev_sha'),
                       'new_sha': item['sha']})
        payload = {
            'message': 'publish: %s' % item['remote'],
            'content': base64.b64encode(item['data']).decode('ascii'),
            'branch': BRANCH,
        }
        if item.get('prev_sha'):
            payload['sha'] = item['prev_sha']
        url = '%s/%s' % (CONTENTS, urllib.parse.quote(item['remote'], safe='/'))
        st, body = api.call('PUT', url, payload)
        if st not in (200, 201):
            log('FAIL [%d/%d] %s -> HTTP %s %s' %
                (i, total, item['remote'], st, str(body)[:200]), 'ERROR')
            log('已成功 %d 个，剩余 %d 个未推' % (ok, total - i + 1), 'ERROR')
            return False, ok
        ok += 1
        log('[%d/%d] %s %s' % (i, total, item['action'].upper(), item['remote']))
        if i < total:
            time.sleep(interval)
    return True, ok


# ================================================================ verify
def do_verify(api, pushed, log, attempts=3):
    want = {i['remote']: i['sha'] for i in pushed}
    for n in range(1, attempts + 1):
        remote = fetch_tree(api)
        bad = [p for p, s in want.items() if remote.get(p) != s]
        if not bad:
            log('校验通过：%d 个文件远端 sha 与本地一致' % len(want))
            return True
        log('校验第 %d 次：%d 个文件不一致（API 可能还没刷新）'
            % (n, len(bad)), 'WARN')
        for p in bad[:10]:
            log('  %s 本地=%s 远端=%s' %
                (p, want[p][:10], (remote.get(p) or '缺失')[:10]))
        if n < attempts:
            time.sleep(3)
    return False


# ================================================================ rollback
def do_rollback(api, journal_path, log, insecure):
    recs = load_journal(journal_path)
    if not recs:
        log('journal 为空，无事可做：%s' % journal_path, 'ERROR')
        return 2
    log('回滚 %d 条记录（倒序）' % len(recs))
    failed = 0
    for rec in reversed(recs):
        path = rec['remote']
        url = '%s/%s' % (CONTENTS, urllib.parse.quote(path, safe='/'))
        st, body = api.call('GET', '%s?ref=%s' % (url, BRANCH), allow_404=True)
        if st == 404:
            log('  skip %s（远端已不存在）' % path)
            continue
        if st != 200:
            log('  FAIL %s GET HTTP %s' % (path, st), 'ERROR')
            failed += 1
            continue
        cur_sha = body.get('sha') if isinstance(body, dict) else None
        if rec['op'] == 'add':
            st, b = api.call('DELETE', url, {'message': 'rollback: remove %s' % path,
                                             'sha': cur_sha, 'branch': BRANCH})
            log('  %s %s %s' % ('del ' if st == 200 else 'FAIL', path, st))
            if st != 200:
                failed += 1
        else:
            prev = rec.get('prev_sha')
            if not prev:
                log('  skip %s（没有 prev_sha，无法还原）' % path, 'WARN')
                failed += 1
                continue
            st, blob = api.call('GET', '%s/%s' % (BLOB_URL, prev))
            if st != 200 or not isinstance(blob, dict):
                log('  FAIL %s 取旧 blob HTTP %s' % (path, st), 'ERROR')
                failed += 1
                continue
            content = base64.b64decode(blob['content'].replace('\n', ''))
            st, b = api.call('PUT', url, {
                'message': 'rollback: restore %s' % path,
                'content': base64.b64encode(content).decode('ascii'),
                'sha': cur_sha, 'branch': BRANCH})
            log('  %s %s %s' % ('restored' if st in (200, 201) else 'FAIL',
                                path, st))
            if st not in (200, 201):
                failed += 1
        time.sleep(WRITE_INTERVAL)
    log('回滚结束：失败 %d 条' % failed)
    return 0 if failed == 0 else 3


# ================================================================ 锁 / 进程
class Lock(object):
    def __init__(self, path):
        self.path = path
        self.fh = None

    def acquire(self):
        d = os.path.dirname(self.path)
        if d and not os.path.isdir(d):
            os.makedirs(d)
        self.fh = open(self.path, 'w')
        try:
            fcntl.flock(self.fh.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            return True
        except OSError as e:
            if e.errno in (errno.EACCES, errno.EAGAIN):
                self.fh.close()
                self.fh = None
                return False
            raise

    def release(self):
        if self.fh:
            fcntl.flock(self.fh.fileno(), fcntl.LOCK_UN)
            self.fh.close()
            self.fh = None


def pid_alive(pid):
    try:
        os.kill(pid, 0)
        return True
    except OSError as e:
        return e.errno == errno.EPERM


# 日志与 journal 落在 tools/logs/，不污染工作区根（根下只允许既有目录）。
# 'logs' 已在 SKIP_DIRS 里，不会被当成待推文件，也不会进 sanitize。
LOGS_REL = os.path.join('tools', 'logs')


def default_logs_dir(root):
    return os.path.join(root, LOGS_REL)


def cmd_status(logs_dir):
    state = os.path.join(logs_dir, 'publish.last')
    if not os.path.isfile(state):
        print('没有找到 %s，本机还没跑过 publish。' % state)
        return 0
    rec = json.loads(open(state, encoding='utf-8').read())
    pid, logf = rec.get('pid'), rec.get('log')
    alive = pid_alive(pid) if pid else False
    print('pid     : %s (%s)' % (pid, '运行中' if alive else '已结束'))
    print('日志    : %s' % logf)
    print('journal : %s' % rec.get('journal'))
    if os.path.isfile(logf):
        lines = open(logf, encoding='utf-8', errors='replace').read().splitlines()
        print('--- 日志尾部（%d 行）---' % len(lines))
        for line in lines[-12:]:
            print(line)
    if not alive:
        rc = rec.get('exit_code')
        print('退出码  : %s' % ('未知（进程被 kill 或状态文件未更新）'
                              if rc is None else rc))
    if alive:
        print('--- 停止：kill %s ---' % pid)
    return 0


# ================================================================ 主流程
def run(args):
    root = os.path.abspath(args.root)
    logs_dir = default_logs_dir(root)
    ts = time.strftime('%Y%m%d-%H%M%S')
    log_path = args.log_file or os.path.join(logs_dir, 'publish-%s.log' % ts)
    journal_path = args.journal or os.path.join(logs_dir, 'publish-%s.jsonl' % ts)
    log = Log(log_path)
    log('publish 启动 pid=%d root=%s' % (os.getpid(), root))
    log('日志 %s' % log_path)
    log('journal %s' % journal_path)

    token = os.environ.get('GH_TOKEN', '').strip()
    insecure = args.insecure

    # ---- 0. 前置检查
    if not os.path.isdir(root):
        log('工作区不存在：%s' % root, 'ERROR')
        return 2
    if not token and not args.dry_run:
        log('缺少环境变量 GH_TOKEN。export GH_TOKEN=<token> 后再跑，'
            '不要把 token 写进任何文件。', 'ERROR')
        return 2

    mappings = [] if args.no_map else MAPPINGS
    if mappings:
        log('路径映射：' + ', '.join('%s -> %s' % m for m in mappings))
    else:
        log('路径映射：已用 --no-map 关闭', 'WARN')

    files, skipped = collect_local(root, args.only, args.exclude, mappings)
    log('本地待推 %d 个文件（跳过 %d 个）' % (len(files), len(skipped)))
    for rel, why in skipped:
        log('  skip %s（%s）' % (rel, why))

    # ---- 1. sanitize（本地，任何网络写之前）
    log('--- 阶段 1/3 sanitize ---')
    hits, unreadable = scan_secrets(files, log)
    if unreadable:
        log('%d 个文件读不了：' % len(unreadable), 'ERROR')
        for u in unreadable[:20]:
            log('  ' + u, 'ERROR')
        log('多半是在 proot 假 root 里跑的：src/ verify/ 属主 root:root 0640。'
            '改用「真 root 启动 proot 的 python3」，命令见本文件头部注释。', 'ERROR')
        return 2
    if hits:
        log('检出 %d 处疑似凭据，拒绝推送：' % len(hits), 'ERROR')
        for rel, name, pos, masked in hits:
            log('  %s:%d [%s] %s' % (rel, pos, name, masked), 'ERROR')
        log('处理方式：python3 tools/sanitize.py <目录> --fix 就地替换为占位符，'
            '或人工改掉后重跑。', 'ERROR')
        return 1
    log('sanitize 通过：%d 个文件无凭据命中' % len(files))

    # ---- 2. plan（读远端，判断增量）
    log('--- 阶段 2/3 plan（增量）---')
    api = Api(token, insecure, log)
    try:
        remote = fetch_tree(api)
    except RuntimeError as e:
        if args.dry_run:
            log('%s；dry-run 跳过远端对比' % e, 'WARN')
            log('dry-run 结果：sanitize 通过，%d 个文件待推（未对比远端）'
                % len(files))
            log.close()
            return 0
        log(str(e), 'ERROR')
        log.close()
        return 2
    log('远端 %d 个 blob' % len(remote))

    push, same, remote_only = build_plan(files, remote, log, args.verbose)
    log('增量结果：需推送 %d（新增 %d / 更新 %d），未变化 %d' % (
        len(push),
        sum(1 for i in push if i['action'] == 'add'),
        sum(1 for i in push if i['action'] == 'update'),
        len(same)))
    for i in push:
        log('  %-6s %s  %s -> %s' % (i['action'], i['sha'][:10],
                                     i['rel'], i['remote']))
    if remote_only:
        log('远端存在但本地没有 %d 个（本脚本不删，需要时用 tools/gh_delete.py）：'
            % len(remote_only), 'WARN')
        for p in remote_only[:30]:
            log('  - ' + p, 'WARN')

    if not push:
        log('没有变化，无需推送')
        log.close()
        return 0

    if args.dry_run:
        log('dry-run：以上为将要推送的清单，未发送任何写请求')
        log.close()
        return 0

    # ---- 3. push
    log('--- 阶段 3/3 push ---')
    journal = Journal(journal_path)
    try:
        ok, done = do_push(api, push, journal, log, args.interval)
    finally:
        journal.close()
    if not ok:
        log('push 中止。回滚命令：', 'ERROR')
        log('  python3 tools/publish.py --rollback %s' % journal_path, 'ERROR')
        log.close()
        return 3
    log('push 完成：%d 个文件' % ok)

    # ---- 4. verify
    if args.no_verify:
        log('已跳过校验（--no-verify）', 'WARN')
    else:
        if not do_verify(api, push, log):
            log('校验失败。回滚命令：', 'ERROR')
            log('  python3 tools/publish.py --rollback %s' % journal_path, 'ERROR')
            log.close()
            return 4

    log('全部完成：推送 %d 个，未变化 %d 个' % (len(push), len(same)))
    log.close()
    return 0


def spawn_background(argv, logs_dir, root):
    ts = time.strftime('%Y%m%d-%H%M%S')
    log_path = os.path.join(logs_dir, 'publish-%s.log' % ts)
    journal = os.path.join(logs_dir, 'publish-%s.jsonl' % ts)
    if not os.path.isdir(logs_dir):
        os.makedirs(logs_dir)

    child = [a for a in argv if a not in ('--background', '-b')]
    child += ['--log-file', log_path, '--journal', journal, '--_child']
    cmd = [sys.executable, '-u', os.path.abspath(__file__)] + child

    fh = open(log_path, 'a', encoding='utf-8')
    # start_new_session 等价 setsid：脱离当前进程组，前台退出后子进程不受
    # SIGHUP 影响继续跑。cwd 用工作区根，子进程里相对路径才对得上。
    proc = subprocess.Popen(cmd, stdout=fh, stderr=subprocess.STDOUT,
                            stdin=subprocess.DEVNULL,
                            start_new_session=True, close_fds=True,
                            cwd=root)
    fh.close()

    state = os.path.join(logs_dir, 'publish.last')
    with open(state, 'w', encoding='utf-8') as f:
        json.dump({'pid': proc.pid, 'log': log_path, 'journal': journal,
                   'started': now_iso()}, f, ensure_ascii=False)

    print('后台任务已启动（job id = pid %d）' % proc.pid)
    print('  日志      : %s' % log_path)
    print('  journal   : %s' % journal)
    print('  —— 查进度 ——')
    print('    python3 tools/publish.py --status')
    print('    tail -f %s' % log_path)
    print('    kill -0 %d && echo running || echo done' % proc.pid)
    print('  —— 停止 ——')
    print('    kill %d' % proc.pid)
    return 0


def main(argv=None):
    argv = list(sys.argv[1:] if argv is None else argv)
    here = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

    p = argparse.ArgumentParser(
        prog='publish.py',
        description='工作区 → GitHub：sanitize + 增量 push + 校验，可后台运行')
    p.add_argument('--dry-run', action='store_true',
                   help='只做 sanitize 与增量计划，不发写请求')
    p.add_argument('--background', '-b', action='store_true',
                   help='后台运行，立即返回 pid 与日志路径')
    p.add_argument('--status', action='store_true', help='查后台任务状态')
    p.add_argument('--rollback', metavar='JOURNAL',
                   help='按 journal 回滚一次发布')
    p.add_argument('--root', default=here, help='工作区根目录（默认脚本上一级）')
    p.add_argument('--exclude', action='append', default=[],
                   help='排除前缀，可多次，如 --exclude research/')
    p.add_argument('--only', action='append', default=[],
                   help='只处理该前缀，可多次')
    p.add_argument('--no-map', action='store_true', help='关闭本地→远端路径映射')
    p.add_argument('--no-verify', action='store_true', help='跳过推送后校验')
    p.add_argument('--interval', type=float, default=WRITE_INTERVAL,
                   help='写请求间隔秒数（默认 %.1f）' % WRITE_INTERVAL)
    p.add_argument('--insecure', action='store_true',
                   help='关闭 TLS 证书校验（仅在证书链异常时用）')
    p.add_argument('--verbose', action='store_true', help='打印每个文件的 SHA 对比')
    p.add_argument('--log-file', help=argparse.SUPPRESS)
    p.add_argument('--journal', help=argparse.SUPPRESS)
    p.add_argument('--_child', action='store_true', help=argparse.SUPPRESS)
    args = p.parse_args(argv)

    logs_dir = default_logs_dir(os.path.abspath(args.root))

    if args.status:
        return cmd_status(logs_dir)
    if args.rollback:
        log = Log(os.path.join(logs_dir, 'rollback-%s.log'
                               % time.strftime('%Y%m%d-%H%M%S')))
        try:
            token = os.environ.get('GH_TOKEN', '').strip()
            if not token:
                log('缺少 GH_TOKEN，无法回滚', 'ERROR')
                return 2
            return do_rollback(Api(token, args.insecure, log),
                               args.rollback, log, args.insecure)
        finally:
            log.close()

    if args.background and not args._child:
        # 父进程只做最轻的前置检查，然后立刻返回
        if not os.environ.get('GH_TOKEN', '').strip() and not args.dry_run:
            print('缺少环境变量 GH_TOKEN，未启动后台任务。', file=sys.stderr)
            return 2
        return spawn_background(argv, logs_dir, os.path.abspath(args.root))

    lock = Lock(os.path.join(logs_dir, 'publish.lock'))
    if not lock.acquire():
        print('已有一个 publish 实例在跑（%s）。查进度：'
              'python3 tools/publish.py --status'
              % os.path.join(logs_dir, 'publish.lock'), file=sys.stderr)
        return 2
    try:
        rc = run(args)
    finally:
        lock.release()
    if args._child:
        # 后台子进程：把退出码回写进 state，父进程早已返回，靠这里让
        # --status 能报告真实结果
        _update_state_exit(logs_dir, rc)
    return rc


def _update_state_exit(logs_dir, rc):
    state = os.path.join(logs_dir, 'publish.last')
    try:
        with open(state, encoding='utf-8') as f:
            rec = json.load(f)
    except (OSError, ValueError):
        return
    # 只更新自己的那条记录（pid 必须对得上，避免覆盖新任务的 state）
    if rec.get('pid') != os.getpid():
        return
    rec['exit_code'] = rc
    rec['ended'] = now_iso()
    try:
        with open(state, 'w', encoding='utf-8') as f:
            json.dump(rec, f, ensure_ascii=False)
    except OSError:
        pass


if __name__ == '__main__':
    sys.exit(main())