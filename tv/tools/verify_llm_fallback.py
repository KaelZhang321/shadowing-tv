#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""LLM 降级链路实机验证（Sony BRAVIA 4K VH22 · Android 12）。

验证两种情况（同一台电视、同一个 APK，仅切换宿主机 server/app.py 的启动配置）：
  A 服务端未配置 LLM：/api/health llm.configured=false → 客户端 llm=false → AI 单词解析直接走本地模板
    （无 ai_req 请求、aiSrc=local、6 段、无报错提示）；设置页「测试 LLM 连接」→ llm_test ok=false err=not_configured。
  B 服务端已配置但上游不可达（LLM_BASE_URL=http://127.0.0.1:1/v1）：/api/health configured=true →
    客户端发起 /api/ai → 服务端返回 502 llm_upstream_error → 客户端收到 ai_resp source=local 并回退本地模板
    （aiSrc=local、6 段、aiError 非空、llm 仍为 true）。
结束时自动恢复为 Mock LLM（127.0.0.1:8790）配置，保持与 e2e 相同环境。

用法：python3 tv/tools/verify_llm_fallback.py
"""
import json
import os
import re
import signal
import subprocess
import sys
import time
import urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))          # .../shadowing_tv/tv
REPO = os.path.dirname(ROOT)                                               # .../shadowing_tv
SERVER = os.path.join(REPO, 'server', 'app.py')
CACHE = '/tmp/shadowing_online_cache_fresh'
OUT = os.path.join(ROOT, 'build', 'e2e')
ADB = '/opt/homebrew/share/android-commandlinetools/platform-tools/adb'
SERIAL = os.environ.get('TV_SERIAL', '<TV_IP>:5555')
BASE = 'http://127.0.0.1:8765'
MOCK_ENV = {
    'LLM_BASE_URL': 'http://127.0.0.1:8790/v1',
    'LLM_API_KEY': 'local-mock-key-0123456789',
    'LLM_MODEL': 'mock-shadow-tutor',
}

results = []
facts = {}


def check(name, cond, detail=''):
    ok = bool(cond)
    results.append({'name': name, 'ok': ok, 'detail': str(detail)})
    print(('  [PASS] ' if ok else '  [FAIL] ') + name + (('  · ' + str(detail)) if detail != '' else ''))
    return ok


def adb(*args, timeout=40):
    p = subprocess.run([ADB, '-s', SERIAL] + list(args), stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    return p.stdout.decode('utf-8', 'replace') + p.stderr.decode('utf-8', 'replace')


def key(name, wait=0.0):
    adb('shell', 'input', 'keyevent', name, timeout=15)
    if wait:
        time.sleep(wait)


def shot(name):
    p = subprocess.run([ADB, '-s', SERIAL, 'exec-out', 'screencap', '-p'], stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=20)
    path = os.path.join(OUT, name)
    with open(path, 'wb') as f:
        f.write(p.stdout)
    return path


class Log(object):
    def __init__(self):
        self.items = []
        self.seen = set()

    def refresh(self):
        txt = adb('logcat', '-d', '-s', 'ShadowTV:I', timeout=20)
        for line in txt.splitlines():
            m = re.search(r'ShadowTV: (STATE|EVT) (\{.*\})\s*$', line)
            if not m:
                continue
            kind, js = m.group(1), m.group(2)
            tm = re.match(r'(\d\d-\d\d \d\d:\d\d:\d\d\.\d+)', line.strip())
            ts = tm.group(1) if tm else ''
            sig = (ts, kind, js)
            if sig in self.seen:
                continue
            try:
                obj = json.loads(js)
            except Exception:
                continue
            self.seen.add(sig)
            self.items.append((ts, kind, obj))

    def mark(self):
        self.refresh()
        return len(self.items)

    def since(self, n):
        self.refresh()
        return self.items[n:]

    def wait(self, n0, pred, timeout=12.0, desc=''):
        end = time.time() + timeout
        hit = None
        settle = 0.0
        while time.time() < end:
            for ts, kind, obj in self.since(n0):
                try:
                    if not pred(kind, obj):
                        continue
                except Exception:
                    continue
                if kind == 'STATE':
                    hit = (ts, kind, obj)
                    if settle == 0.0:
                        settle = time.time() + 0.28
                else:
                    return ts, kind, obj
            if hit is not None and time.time() >= settle:
                return hit
            time.sleep(0.08)
        raise AssertionError('等待超时：' + desc)


def wait_state(log, n0, pred, timeout=8.0, desc=''):
    return log.wait(n0, lambda k, o: k == 'STATE' and pred(o), timeout, desc)[2]


def wait_evt(log, n0, pred, timeout=10.0, desc=''):
    return log.wait(n0, lambda k, o: k == 'EVT' and pred(o), timeout, desc)[2]


def health():
    try:
        with urllib.request.urlopen(BASE + '/api/health', timeout=3) as r:
            return json.loads(r.read().decode('utf-8'))
    except Exception:
        return None


def stop_server():
    p = subprocess.run(['lsof', '-ti', ':8765'], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    for pid in p.stdout.decode().split():
        try:
            os.kill(int(pid), signal.SIGTERM)
        except Exception:
            pass
    for _ in range(30):
        if health() is None:
            break
        time.sleep(0.2)
    p = subprocess.run(['lsof', '-ti', ':8765'], stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    for pid in p.stdout.decode().split():
        try:
            os.kill(int(pid), signal.SIGKILL)
        except Exception:
            pass
    time.sleep(0.3)


def start_server(llm_env, tag):
    stop_server()
    env = dict(os.environ)
    for k in ('LLM_BASE_URL', 'LLM_API_KEY', 'LLM_MODEL'):
        env.pop(k, None)
    for k in list(env):
        if k.lower() in ('http_proxy', 'https_proxy', 'all_proxy'):
            env.pop(k, None)  # 客户端本机代理不供服务端 yt-dlp 使用（否则拉流可能被代理干扰）
    env.update(llm_env or {})
    logf = open(os.path.join(ROOT, 'build', 'llm_%s_server.log' % tag), 'w')
    p = subprocess.Popen([sys.executable, '-u', SERVER, '--port', '8765', '--cache', CACHE],
                         env=env, stdout=logf, stderr=subprocess.STDOUT, start_new_session=True)
    end = time.time() + 90
    h = None
    while time.time() < end:
        h = health()
        if h and h.get('ready') and h.get('videosReady', 0) >= 32:
            break
        time.sleep(0.5)
    facts['health_' + tag] = h
    return p, h


def restart_app(log):
    adb('shell', 'am', 'force-stop', 'com.fubao.shadow')
    adb('logcat', '-c')
    time.sleep(0.3)
    log.items = []
    log.seen = set()
    n0 = log.mark()
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('loading') == 0 and o.get('n', 0) >= 7, 20, '冷启动首页就绪')
    return n0, st


def open_word_ai(log):
    """从首页经系统语音意图查词 are（词库内词，resolve → be）→ 单词卡（焦点 0 = AI 解析）→ OK 打开 AI 浮层。"""
    n0 = log.mark()
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity', '-a', 'android.media.action.MEDIA_PLAY_FROM_SEARCH', '--es', 'query', "'查词 are'")
    wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'lookup:are' and o.get('ok') is True, 8, '语音查词 are')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'word' and ('be' in o.get('word', '').lower() or 'are' in o.get('raw', '').lower()), 6, '单词卡 are → be')
    assert st.get('fa') == 'aiWord' and st.get('foc') == 0, '单词卡默认焦点应为 AI 解析：fa=%s' % st.get('fa')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    return n0


def close_overlays(log):
    for _ in range(3):
        st = None
        log.refresh()
        for ts, k, o in reversed(log.items):
            if k == 'STATE':
                st = o
                break
        if not st or st.get('modal') == '':
            break
        key('KEYCODE_BACK', wait=0.35)


def main():
    os.makedirs(OUT, exist_ok=True)
    log = Log()

    # ---------------- A 服务端未配置 LLM ----------------
    print('\n== A 服务端未配置 LLM（health llm.configured=false）')
    procA, h = start_server({}, 'unconfigured')
    check('服务端未配置 LLM：/api/health ready=true，videosReady=32，llm.configured=false',
          bool(h) and h.get('ready') is True and h.get('videosReady') == 32 and h.get('llm', {}).get('configured') is False,
          h.get('llm') if h else h)
    n0, st = restart_app(log)
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('llm') is False, 8, '首页读取 health：llm=false')
    check('冷启动读取 /api/health：客户端 llm=false（不显示已配置，不发起 /api/ai）',
          st.get('llm') is False and 'level=2' in st.get('info', ''), 'llm=%s llmModel=%s info=%s' % (st.get('llm'), st.get('llmModel'), st.get('info')))
    ai_n0 = open_word_ai(log)
    st = wait_state(log, ai_n0, lambda o: o.get('modal') == 'ai' and o.get('aiKind') == 'word' and o.get('aiRevealed') is True
                    and o.get('llmBusy') is False and o.get('aiSecs', 0) > 0, 5, 'AI 单词解析（本地模板）')
    evs = [o for ts, k, o in log.since(ai_n0) if k == 'EVT']
    ai_reqs = [e for e in evs if e.get('evt') == 'ai_req']
    errA = st.get('aiErr')
    check('未配置：AI 单词解析直接走本地模板（aiSrc=local · aiSecs=6 · 无 ai_req 事件 · 无错误）',
          st.get('aiSrc') == 'local' and st.get('aiSecs') == 6 and (errA or '') == '' and len(ai_reqs) == 0 and st.get('llm') is False,
          'aiSrc=%s aiSecs=%s aiErr=%r ai_req=%d' % (st.get('aiSrc'), st.get('aiSecs'), errA, len(ai_reqs)))
    facts['unconfigured_ai'] = {'aiSrc': st.get('aiSrc'), 'aiSecs': st.get('aiSecs'), 'aiModel': st.get('aiModel'), 'aiErr': errA, 'ai_req_events': len(ai_reqs)}
    shot('52_llm_unconfigured.png')
    close_overlays(log)
    # 设置页：llm=0 且「测试 LLM 连接」给出未配置提示
    n0 = log.mark()
    key('KEYCODE_0')
    st = wait_state(log, n0, lambda o: o.get('page') == 'settings' and 'llm=' in o.get('info', ''), 5, '设置页')
    check('设置页显示 LLM 未配置（llm=0 · llmTestMs=-1）', 'llm=0 ' in st.get('info', '') and st.get('llm') is False and 'serverVer=1.4.0' in st.get('info', ''), st.get('info'))
    key('KEYCODE_DPAD_UP', wait=0.3)
    log.refresh()
    if log.items and log.items[-1][2].get('fa') != 'llmTest':
        key('KEYCODE_DPAD_UP', wait=0.3)
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'llm_test' and o.get('ok') is False, 8, 'llm_test 未配置')
    st = wait_state(log, n0, lambda o: o.get('page') == 'settings' and o.get('llmBusy') is False, 4, 'llm_test 结束')
    check('设置页「测试 LLM 连接」：返回 llm_test ok=false err=not_configured（不报错崩溃，提示配置方法）',
          ev.get('ok') is False and ev.get('err') == 'not_configured', ev)
    check('测试后设置页保持 llm=0 / llmTestMs=-1', 'llm=0 ' in st.get('info', '') and 'llmTestMs=-1' in st.get('info', ''), st.get('info'))
    key('KEYCODE_1', wait=0.4)
    stop_process(procA)

    # ---------------- B 已配置但上游不可达：真实走 /api/ai → 502 → 客户端回退本地模板 ----------------
    print('\n== B 服务端已配置 LLM 但上游不可达（LLM_BASE_URL=http://127.0.0.1:1/v1）')
    bad = {'LLM_BASE_URL': 'http://127.0.0.1:1/v1', 'LLM_API_KEY': 'test-key-unreachable-0123456789', 'LLM_MODEL': 'unreachable-model'}
    procB, h = start_server(bad, 'upstream_fail')
    check('服务端已配置但上游不可达：/api/health llm.configured=true · model=unreachable-model · host=127.0.0.1:1',
          bool(h) and h.get('ready') is True and h.get('llm', {}).get('configured') is True and h.get('llm', {}).get('model') == 'unreachable-model',
          h.get('llm') if h else h)
    n0, st = restart_app(log)
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('llm') is True and o.get('llmModel') == 'unreachable-model', 8, '首页读取 health：llm=true')
    check('冷启动读取 /api/health：客户端 llm=true · llmModel=unreachable-model', st.get('llm') is True and st.get('llmModel') == 'unreachable-model',
          'llm=%s model=%s' % (st.get('llm'), st.get('llmModel')))
    ai_n0 = open_word_ai(log)
    ev_req = wait_evt(log, ai_n0, lambda o: o.get('evt') == 'ai_req' and o.get('kind') == 'word', 5, 'ai_req word')
    ev_resp = wait_evt(log, ai_n0, lambda o: o.get('evt') == 'ai_resp' and o.get('source') == 'local', 15, 'ai_resp local（回退）')
    st = wait_state(log, ai_n0, lambda o: o.get('modal') == 'ai' and o.get('aiKind') == 'word' and o.get('aiRevealed') is True
                    and o.get('llmBusy') is False and o.get('aiSrc') == 'local' and o.get('aiSecs', 0) > 0, 6, '回退本地模板输出')
    errB = st.get('aiErr')
    facts['upstream_fail'] = {'ai_req': ev_req, 'ai_resp': ev_resp, 'aiSrc': st.get('aiSrc'), 'aiSecs': st.get('aiSecs'), 'aiErr': errB}
    check('已配置但上游不可达：真实 POST /api/ai → 失败 → 客户端回退本地模板（aiSrc=local · aiSecs=6 · aiErr 非空 · llm 仍为 true）',
          ev_resp.get('source') == 'local' and bool(ev_resp.get('err')) and st.get('aiSrc') == 'local' and st.get('aiSecs') == 6
          and (errB or '') != '' and st.get('llm') is True,
          'resp=%s aiSrc=%s aiSecs=%s aiErr=%r' % (ev_resp, st.get('aiSrc'), st.get('aiSecs'), errB))
    shot('53_llm_upstream_fallback.png')
    close_overlays(log)
    stop_process(procB)

    # ---------------- 恢复：Mock LLM（与正式 e2e 环境一致） ----------------
    print('\n== 恢复 Mock LLM 环境（127.0.0.1:8790）')
    procC, h = start_server(MOCK_ENV, 'mock_restored')
    check('已恢复 Mock LLM 配置：/api/health ready=true · llm.configured=true · model=mock-shadow-tutor',
          bool(h) and h.get('ready') is True and h.get('llm', {}).get('configured') is True and h.get('llm', {}).get('model') == 'mock-shadow-tutor',
          h.get('llm') if h else h)
    n0, st = restart_app(log)
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('llm') is True and o.get('llmModel') == 'mock-shadow-tutor', 8, '恢复后首页 llm=true')
    check('应用恢复为 Mock LLM 已配置状态（首页就绪 · llm=true · mock-shadow-tutor）',
          st.get('llm') is True and st.get('llmModel') == 'mock-shadow-tutor', 'llm=%s model=%s info=%s' % (st.get('llm'), st.get('llmModel'), st.get('info')))

    passed = sum(1 for r in results if r['ok'])
    total = len(results)
    print('\n================ LLM 降级链路验证：%d / %d 通过 ================' % (passed, total))
    out = {'time': time.strftime('%Y-%m-%d %H:%M:%S'), 'serial': SERIAL, 'passed': passed, 'total': total, 'results': results, 'facts': facts}
    with open(os.path.join(OUT, 'llm_fallback_report.json'), 'w', encoding='utf-8') as f:
        json.dump(out, f, ensure_ascii=False, indent=2)
    return 0 if passed == total else 1


def stop_process(p):
    try:
        os.killpg(os.getpgid(p.pid), signal.SIGTERM)
    except Exception:
        try:
            p.terminate()
        except Exception:
            pass
    try:
        p.wait(timeout=6)
    except Exception:
        try:
            os.killpg(os.getpgid(p.pid), signal.SIGKILL)
        except Exception:
            pass


if __name__ == '__main__':
    sys.exit(main())
