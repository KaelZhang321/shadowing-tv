#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鹦鹉跟读 TV 实机端到端自动化测试 v1.4.0（Sony BRAVIA 4K VH22 · Android 12 / SDK 31）。

v1.3.0：仅重做绘制层（Theme/Kit/Pages 的配色、图标、焦点环、按钮与键帽提示条），业务逻辑与节点 action/顺序不变。

通过 adb 向真实电视发送遥控器按键 / 系统意图，解析 logcat 中应用输出的 STATE / EVT 结构化日志做断言，
并在关键节点抓取实机截图；结果写入 build/e2e/report.json 与 build/e2e/summary.txt。

覆盖：
  0 安装 / 清数据 / 冷启动（全量在线目录 + 健康检查 LLM 代理状态）
  1 在线语料册：全量视频、单行筛选条、16:9 完整封面、滚动
  2 跟读主屏：4 个常用胶囊（重听 / 播放 / 跟读评分 / 更多）+ 上下句，自动 7 步推进
  3 更多菜单（二级功能）：字幕 / 语速 / 选词查词(+单词卡+生词本+LLM 单词解析) / AI 讲整句 / 复读次数 / 快练 3 步 / 语音助手
  4 难点屏 → 第 5 步（新预设 3 遍）→ 第 7 步确认
  5 跟读评分：一听一录 → OK 结束 → 本地信号评分 → 评分页（总分 / 等级 / 5 分项 / 对照 / 建议 / 包络）→ 再读一次 → 小结
  6 小结词块复习 → 下一节（易/难交替）
  7 语音打通：V 键打开语音浮层（电视系统 RecognitionService）、交给电视助手（ACTION_ASSIST）、
    MEDIA_PLAY_FROM_SEARCH 意图执行「跟读评分 / 查词 abandon / 打开电视助手」、未匹配指令提示
  8 设置 / 学习记录 / 生词本 / shadowingtv:// 深链 / 重启持久化 / 设置页 LLM 连接测试
  9 PRD v1.2.0：听力自测定级 + 语料册按档位隐藏/显示全部、泛听连续播放与专注计时、快练 3 步、
    今日复习（原声带读 / 记住了 / 忘了 / 4 轮掌握）、LLM 整句解析来源标注、语音新指令、8 周计划与基线（按本机麦克风有效性如实断言）
用法：python3 tools/e2e_tv.py [--serial <TV_IP>:5555]
"""
import argparse
import json
import os
import re
import subprocess
import sys
import time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APK = os.path.join(ROOT, 'dist', 'shadowing-tv.apk')
ADB = '/opt/homebrew/share/android-commandlinetools/platform-tools/adb'
OUT = os.path.join(ROOT, 'build', 'e2e')


def catalog_stats():
    """从在线服务读取当前语料规模 / CEFR 分布 / 频道数，数量断言不再写死 32（全站同步后语料达数百门）。"""
    try:
        import urllib.request
        op = urllib.request.build_opener(urllib.request.ProxyHandler({}))
        with op.open('http://127.0.0.1:8765/api/catalog', timeout=30) as r:
            d = json.load(r)
        vs = d['videos']
        lv = {}
        for v in vs:
            lv[v['level']] = lv.get(v['level'], 0) + 1
        return len(vs), lv, len(set(v['channel'] for v in vs))
    except Exception as e:
        print('[warn] catalog 读取失败，回退默认规模：', e)
        return 760, {'B1': 363, 'B2': 263, 'A2': 132, 'C1': 2}, 273


CAT_N, CAT_LV, CAT_CH = catalog_stats()
N = CAT_N                       # 全部视频
B2_N = CAT_LV.get('B2', 0)
A2_N = CAT_LV.get('A2', 0)
REFINED_N, REFINED_H = N - B2_N, B2_N          # 精练档：隐藏 B2
EASE_N, EASE_H = A2_N, N - A2_N                 # 暂缓档：只显示 A2

SERIAL = os.environ.get('TV_SERIAL', '<TV_IP>:5555')


def adb(*args, timeout=40, binary=False):
    p = subprocess.run([ADB, '-s', SERIAL] + list(args), stdout=subprocess.PIPE, stderr=subprocess.PIPE, timeout=timeout)
    if binary:
        return p.stdout
    return p.stdout.decode('utf-8', 'replace') + p.stderr.decode('utf-8', 'replace')


def key(name, wait=0.0):
    adb('shell', 'input', 'keyevent', name, timeout=15)
    if wait:
        time.sleep(wait)


def shot(name):
    data = adb('exec-out', 'screencap', '-p', binary=True, timeout=20)
    path = os.path.join(OUT, name)
    with open(path, 'wb') as f:
        f.write(data)
    return path


def focused_window():
    out = adb('shell', 'dumpsys', 'window', timeout=20)
    m = re.search(r'mCurrentFocus=Window\{[^}]*\}', out)
    return m.group(0) if m else ''


class Log(object):
    def __init__(self):
        self.items = []        # (ts_str, kind, obj)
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

    def wait(self, n0, pred, timeout=15.0, desc=''):
        """等待断言条件。STATE 命中后再静置 ~0.28s 取最新命中帧，避免拿到节点重建前的中间态。"""
        end = time.time() + timeout
        hit = None
        settle_until = 0.0
        while time.time() < end:
            for ts, kind, obj in self.since(n0):
                try:
                    if not pred(kind, obj):
                        continue
                except Exception:
                    continue
                if kind == 'STATE':
                    hit = (ts, kind, obj)
                    if settle_until == 0.0:
                        settle_until = time.time() + 0.28
                else:
                    return ts, kind, obj
            if hit is not None and time.time() >= settle_until:
                return hit
            time.sleep(0.08)
        if hit is not None:
            return hit
        raise AssertionError('等待超时：' + desc)

    def last_state(self):
        self.refresh()
        st = None
        for ts, kind, obj in self.items:
            if kind == 'STATE':
                st = obj
        return st


results = []
facts = {}
shots = []


def check(name, cond, detail=''):
    ok = bool(cond)
    results.append({'name': name, 'ok': ok, 'detail': str(detail)})
    print(('  [PASS] ' if ok else '  [FAIL] ') + name + (('  · ' + str(detail)) if detail != '' else ''))
    return ok


def step(title):
    print('\n== ' + title)


def wait_state(log, n0, pred, timeout=8.0, desc=''):
    return log.wait(n0, lambda k, o: k == 'STATE' and pred(o), timeout=timeout, desc=desc)[2]


def cur(log, pred, timeout=4.0, delay=0.35, desc=''):
    """轮询最新 STATE 直到满足 pred。"""
    end = time.time() + timeout
    last = None
    while time.time() < end:
        last = log.last_state()
        if last is not None and pred(last):
            return last
        time.sleep(delay)
    raise AssertionError('等待状态超时：' + desc + ' · last=' + json.dumps(last, ensure_ascii=False)[:400])


def wait_evt(log, n0, pred, timeout=10.0, desc=''):
    return log.wait(n0, lambda k, o: k == 'EVT' and pred(o), timeout=timeout, desc=desc)[2]


def press_focus(log, target_fa, timeout=5.0, desc=''):
    """按当前焦点相对目标的位置用方向键移动（先左右再上下），用于验证按钮可达。"""
    end = time.time() + timeout
    guard = 0
    while time.time() < end and guard < 24:
        guard += 1
        st = log.last_state()
        if st.get('fa') == target_fa:
            return st
        key('KEYCODE_DPAD_RIGHT', wait=0.22)
        st = log.last_state()
        if st.get('fa') == target_fa:
            return st
    raise AssertionError('方向键无法到达按钮：' + target_fa + ' / ' + desc)


def ensure_practice_primary(log):
    """确保处于 practice 且焦点在主操作（primary）。"""
    st = cur(log, lambda o: o.get('page') == 'practice' and o.get('modal') == '' and 'n' in o, 6, 0.35, 'practice ready')
    g = 0
    while st.get('fa') != 'primary' and g < 8:
        g += 1
        key('KEYCODE_DPAD_LEFT', wait=0.25)
        st = log.last_state()
    return st


def key_to(log, target_fa, keyname='KEYCODE_DPAD_RIGHT', tries=8, wait=0.26):
    """沿单一方向键移动焦点直到命中目标 action（用于同一视觉行/列上的相邻卡片/按钮）。"""
    last = log.last_state()
    for i in range(tries):
        last = log.last_state()
        if last is not None and last.get('fa') == target_fa:
            return last
        key(keyname, wait=wait)
    last = log.last_state()
    if last is not None and last.get('fa') == target_fa:
        return last
    raise AssertionError('方向键无法到达按钮：%s · last fl=%s fa=%s' % (target_fa, last.get('fl') if last else '', last.get('fa') if last else ''))


def open_menu_to(log, item_idx, item_name):
    """从主按钮打开「更多」菜单并移动到第 item_idx 项（0..6：字幕/语速/选词/AI/复读/快练/语音）。"""
    st = ensure_practice_primary(log)
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    st = cur(log, lambda o: o.get('fa') == 'menuOpen', 3, 0.25, '焦点 → 更多')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'menu' and o.get('n') == 8, 4, '打开更多菜单')
    check('「更多」二级菜单 7 项 + 返回（n=8）', st.get('na') == ['menuItem'] * 7 + ['menuClose'], st.get('na'))
    for i in range(item_idx):
        key('KEYCODE_DPAD_DOWN', wait=0.22)
    st = cur(log, lambda o: o.get('foc') == item_idx, 3, 0.22, '菜单项 %d' % item_idx)
    check('菜单焦点 %d = %s' % (item_idx, item_name), item_name in st.get('fl', ''), 'fl=%s fa=%s' % (st.get('fl'), st.get('fa')))
    return st


def main():
    global SERIAL
    ap = argparse.ArgumentParser()
    ap.add_argument('--serial', default=SERIAL)
    args = ap.parse_args()
    SERIAL = args.serial
    os.makedirs(OUT, exist_ok=True)

    print('设备：%s   APK：%s' % (SERIAL, APK))
    log = Log()

    # ================================================================ 0. 安装与冷启动
    step(f'0. 安装 / 清数据 / 授权 / 冷启动（在线目录 {N} 视频）')
    adb('shell', 'am', 'force-stop', 'com.fubao.shadow')
    out = adb('install', '-r', APK, timeout=90)
    print('  install:', out.strip().splitlines()[-1] if out.strip() else '')
    adb('shell', 'pm', 'clear', 'com.fubao.shadow')
    adb('shell', 'pm', 'grant', 'com.fubao.shadow', 'android.permission.RECORD_AUDIO')
    adb('logcat', '-c')
    time.sleep(0.4)
    log = Log()
    n_boot = log.mark()
    t_boot = time.time()
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity')
    st = wait_state(log, n_boot, lambda o: o.get('page') == 'home' and o.get('n', 0) >= 7
                    and o.get('loading') == 0 and f'videos={N}' in o.get('info', ''), 25, f'首页节点就绪（videos={N}）')
    boot_s = time.time() - t_boot
    check(f'首页加载完成（在线目录 {N} 视频，全部抓取语料入库）', f'videos={N}' in st.get('info', ''), st.get('info'))
    check('版本号 / 页面信息', '1.4.0' in open(os.path.join(ROOT, 'app', 'AndroidManifest.xml'), encoding='utf-8').read(), 'versionName=1.4.0')
    check('首页默认焦点 = 继续上次', st.get('fa') == 'resume' and '继续上次' in st.get('fl', ''), st.get('fl'))
    check('首页导航节点齐全（新增 泛听 / 今日复习 / 听力自测定级 与 生词本 / 学习记录 / 设置）',
          st.get('na') == ['resume', 'today', 'shelf', 'shelf', 'listen', 'reviewOpen', 'levelTest', 'words', 'stats', 'settings'], st.get('na'))
    check('首页展示 8 周计划进度（第 1 周 · 本周 0/4 · 档位未测 · LLM 状态）',
          'wk=0/4' in st.get('info', '') and 'planWeek=1' in st.get('info', '') and 'level=0' in st.get('info', ''), st.get('info'))
    st = cur(log, lambda o: o.get('page') == 'home' and o.get('llm') is True and o.get('llmModel') == 'mock-shadow-tutor', 8, 0.25, '健康检查：LLM 已配置')
    check('启动即读取 /api/health：LLM 已配置（mock-shadow-tutor），客户端不持有 Key',
          st.get('llm') is True and st.get('llmModel') == 'mock-shadow-tutor', 'llm=%s model=%s' % (st.get('llm'), st.get('llmModel')))
    facts['首页冷启动至目录就绪(ms)'] = int(boot_s * 1000)
    shots.append(shot('01_home.png'))
    time.sleep(0.5)

    # ================================================================ 1. 在线语料册
    step(f'1. 在线语料册：{N} 视频 / {CAT_CH} 频道 / 单行筛选 / 16:9 完整封面')
    n0 = log.mark()
    key('KEYCODE_2')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and f'count={N}' in o.get('info', ''), 6, f'语料册 {N} 视频')
    na = st.get('na', [])
    nac = st.get('nac', {})
    check(f'语料册展示全部 {N} 个视频（src=全部 level=全部 dur=全部 topic=全部）',
          f'count={N}' in st.get('info', '') and 'src=全部' in st.get('info', '') and 'topic=全部' in st.get('info', ''), st.get('info'))
    check('语料册筛选行 = 来源/分级/时长/主题（节点齐全）',
          nac.get('filterSrc', 0) >= 15 and nac.get('filterLevel', 0) == 6 and nac.get('filterDur', 0) >= 4 and nac.get('filterTopic', 0) >= 12,
          'src=%d level=%d dur=%d topic=%d' % (nac.get('filterSrc',0), nac.get('filterLevel',0), nac.get('filterDur',0), nac.get('filterTopic',0)))
    check(f'语料册卡片节点 = openReal × {N}', nac.get('openReal', 0) == N, 'openReal=%d' % nac.get('openReal', 0))
    shots.append(shot('02_shelf_loading.png'))
    time.sleep(2.4)   # 等在线封面（YouTube 缩略图）加载完成再截图
    shots.append(shot('02_shelf.png'))

    # 多渠道：←→ 移动筛选焦点，OK 应用来源筛选，连续 6 个频道都能筛出各自课程
    chans = []
    prev_fl = st.get('fl', '')
    for i in range(6):
        n0 = log.mark()
        key('KEYCODE_DPAD_RIGHT')
        st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and o.get('fa') == 'filterSrc' and o.get('fl') != prev_fl, 4, '焦点移到下一个来源筛选')
        fl = st.get('fl', '')
        n0 = log.mark()
        key('KEYCODE_DPAD_CENTER')
        st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and 'src=' in o.get('info', '') and 'src=全部' not in o.get('info', '')
                        and ('src=' + fl.replace('来源 ', '')) in o.get('info', ''), 4, '应用来源筛选 ' + fl)
        prev_fl = fl
        if not chans or chans[-1] != fl:
            chans.append(fl)
        m = re.search(r'count=(\d+)', st.get('info', ''))
        cnt = int(m.group(1)) if m else 0
        if i == 0:
            facts['首个频道筛选'] = {'fl': fl, 'info': st.get('info')}
            shots.append(shot('03_shelf_channel_filter.png'))
        check('频道筛选生效：' + fl, 1 <= cnt < N and st.get('fa') == 'filterSrc', st.get('info'))
    check('语料来自多个频道（连续切换 6 个来源筛选均不同且各有课程）', len(set(chans)) >= 5, chans)

    # 回到「全部」并应用
    g = 0
    while g < 25:
        g += 1
        st = log.last_state()
        if st.get('fl') == '来源 全部':
            break
        key('KEYCODE_DPAD_LEFT', wait=0.22)
    st = cur(log, lambda o: o.get('fl') == '来源 全部', 3, 0.22, '焦点回到来源 全部')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and f'count={N}' in o.get('info', '') and 'src=全部' in o.get('info', ''), 4, '筛选回到全部')
    check(f'筛选可回到「全部 {N}」', 'src=全部' in st.get('info', '') and f'count={N}' in st.get('info', ''), st.get('info'))

    # ↓ 进入视频卡片，连续下移滚动（封面 16:9 完整展示）
    g = 0
    while g < 8 and log.last_state().get('fa') != 'openReal':
        g += 1
        key('KEYCODE_DPAD_DOWN', wait=0.28)
    st = cur(log, lambda o: o.get('fa') == 'openReal', 3, 0.25, '焦点进入卡片')
    check('方向键可从筛选行进入视频卡片', st.get('fa') == 'openReal', 'fl=%s' % st.get('fl'))
    shots.append(shot('04_shelf_cards.png'))
    first_card = st.get('fl')
    for i in range(5):
        key('KEYCODE_DPAD_DOWN', wait=0.22)
    st = cur(log, lambda o: o.get('page') == 'shelf' and o.get('fa') == 'openReal' and o.get('fl') != first_card, 3, 0.25, '卡片下移滚动')
    check('卡片可连续下移（列表滚动，焦点始终在视频卡片上）', st.get('fa') == 'openReal' and st.get('fl') != first_card, '%s → %s' % (first_card, st.get('fl')))
    shots.append(shot('05_shelf_scrolled.png'))

    # 卡片 OK 直接开练第 1 节 → 跟读主屏；返回键逐级回退：section → video 小节地图 → shelf
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('n', 0) >= 6 and 'streamErr=' in o.get('info', ''), 20, '卡片 OK → 直接开练')
    check('卡片 OK 直接开练第 1 节（在线取字幕 → 跟读主屏自动播放）',
          st.get('page') == 'practice' and st.get('fa') == 'primary' and st.get('step') == 0, 'fa=%s step=%s playing=%s' % (st.get('fa'), st.get('step'), st.get('playing')))
    shots.append(shot('06_practice_from_card.png'))
    ev_ready = wait_evt(log, n0, lambda o: o.get('evt') == 'stream_ready', 45, 'stream_ready（首次在线解析直链 + 播放器准备）')
    check('在线取流成功（/api/stream 解析直链 + prepareAsync；resolveMs / prepareMs 有值）',
          ev_ready.get('resolveMs', -1) >= 0 and ev_ready.get('prepareMs', -1) >= 0,
          'resolveMs=%s prepareMs=%s' % (ev_ready.get('resolveMs'), ev_ready.get('prepareMs')))
    facts['取流 resolveMs/prepareMs(ms)'] = [ev_ready.get('resolveMs'), ev_ready.get('prepareMs')]
    st2 = wait_state(log, n0, lambda o: o.get('page') == 'practice' and 'firstAudioMs=' in o.get('info', '') and 'firstAudioMs=-1' not in o.get('info', '') and 'streamErr= ' in o.get('info', ''), 10, 'firstAudioMs 记录')
    m = re.search(r'resolveMs=(\d+).*prepareMs=(\d+).*firstAudioMs=(\d+)', st2.get('info', ''))
    check('首帧出声时间已记录（firstAudioMs）', bool(m) and int(m.group(3)) >= 0, st2.get('info'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('page') == 'section' and o.get('n', 0) >= 6, 5, '返回小节句子清单')
    check('返回键：跟读主屏 → 小节句子清单（列出本节句子）', st.get('page') == 'section' and 'sents=' in st.get('info', ''), st.get('info'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('page') == 'video' and o.get('n', 0) >= 4, 5, '返回视频分段 / 小节地图')
    check('返回键：句子清单 → 视频分段 / 小节地图（segs / rests 在线加载）',
          st.get('page') == 'video' and 'segs=0 ' not in st.get('info', '') and 'rests=' in st.get('info', ''), st.get('info'))
    shots.append(shot('07_video_map.png'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and o.get('n', 0) >= 40, 5, '返回语料册')
    check('返回键：小节地图 → 语料册', st.get('page') == 'shelf', st.get('page'))

    # ================================================================ 2. 跟读主屏 + 自动 7 步
    step('2. 跟读主屏：4 常用胶囊（重听/播放/跟读评分/更多）+ 上下句；在线取流与 7 步自动推进')
    n0 = log.mark()
    key('KEYCODE_1')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('n', 0) >= 7, 5, '回首页')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('n', 0) >= 6 and 'streamErr=' in o.get('info', ''), 8, '进入跟读主屏')
    check('跟读主屏胶囊精简为 4 个 + 上下句（replay / primary / shadow / menuOpen / prev / next）',
          st.get('na') == ['replay', 'primary', 'shadow', 'menuOpen', 'prev', 'next'], st.get('na'))
    check('跟读主屏默认焦点 = 主操作（播放）', st.get('fa') == 'primary' and st.get('foc') == 1, '%s / foc=%s' % (st.get('fl'), st.get('foc')))
    shots.append(shot('08_practice_main.png'))
    st2 = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('stream') == 'ready' and 'firstAudioMs=' in o.get('info', '')
                    and 'firstAudioMs=-1' not in o.get('info', ''), 15, '在线流就绪（复用或重新取流）并已出声')
    m = re.search(r'resolveMs=(\d+).*prepareMs=(\d+).*firstAudioMs=(\d+)', st2.get('info', ''))
    ev_new = [o for ts, kind, o in log.since(n0) if kind == 'EVT' and o.get('evt') == 'stream_ready']
    check('重进跟读主屏：复用已取好的在线流并立即出声（不重复下载 / 不落地文件）',
          st2.get('stream') == 'ready' and bool(m) and int(m.group(3)) >= 0 and len(ev_new) == 0,
          'stream=%s info=%s 新取流事件=%d' % (st2.get('stream'), st2.get('info'), len(ev_new)))

    laps = []
    got_step3 = False
    end = time.time() + 75
    seen_ids = set()
    while time.time() < end:
        log.refresh()
        for ts, kind, obj in log.items[n0:]:
            if kind == 'EVT' and obj.get('evt') == 'lap' and id(obj) not in seen_ids and obj.get('step', -1) < 3:
                seen_ids.add(id(obj))
                laps.append((obj.get('step'), obj.get('repeat'), obj.get('act')))
        st = log.last_state()
        if st and st.get('page') == 'practice' and st.get('step') == 3 and st.get('playing') is False and len(laps) >= 3:
            got_step3 = True
            break
        time.sleep(0.15)
    s1 = [l for l in laps if l[0] == 1]
    s2 = [l for l in laps if l[0] == 2]
    lap_ok = (got_step3 and len(s1) >= 1 and s1[-1] == (1, 1, 1) and (len(s1) == 1 or s1[-2] == (1, 0, 0))
              and s2 == [(2, 0, 1)])
    check('自动按遍数推进（第 2 步跟读 2 遍：repeat 0 重播 → repeat 1 进下一步；第 3 步同步 1 遍 → 到达第 4 步）', lap_ok, laps)
    st = cur(log, lambda o: o.get('page') == 'practice' and o.get('step') == 3, 3, 0.25, '到达第 4 步')
    check('自动到达第 4 步（确认步）且不自动播放；主按钮变为「进入难点屏」',
          st.get('playing') is False and st.get('fl') == '进入难点屏' and st.get('foc') == 1, 'step=%s playing=%s fl=%s' % (st.get('step'), st.get('playing'), st.get('fl')))
    shots.append(shot('09_practice_step4.png'))

    # ================================================================ 3. 更多菜单（二级功能）
    step('3. 「更多」二级菜单：字幕 / 语速 / 选词查词 / AI 讲整句 / 复读次数 / 语音助手')
    st = open_menu_to(log, 0, '字幕')
    shots.append(shot('10_menu.png'))
    cc0 = st.get('cc')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == '' and o.get('cc') != cc0 and o.get('fa') == 'primary', 4, '字幕开关')
    check('菜单「字幕」：切换字幕开关并返回主屏', st.get('cc') != cc0, 'cc %s → %s' % (cc0, st.get('cc')))

    # 语速：1.0x → 0.8x → 1.0x
    ensure_practice_primary(log)
    open_menu_to(log, 1, '语速')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == '' and abs(o.get('speed', 1.0) - 0.8) < 0.01, 4, '语速 0.8x')
    check('菜单「语速」：1.0x → 0.8x 慢速精听', abs(st.get('speed', 0) - 0.8) < 0.01, 'speed=%s' % st.get('speed'))
    ensure_practice_primary(log)
    open_menu_to(log, 1, '语速')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == '' and abs(o.get('speed', 0) - 1.0) < 0.01, 4, '语速 1.0x')
    check('菜单「语速」：0.8x → 1.0x 原速', abs(st.get('speed', 0) - 1.0) < 0.01, 'speed=%s' % st.get('speed'))

    # 选词查词 → 选词模式 → 单词卡 → 生词本 → AI 单词解析 → 提示词
    ensure_practice_primary(log)
    open_menu_to(log, 2, '选词查词')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == '' and o.get('wordMode') is True, 4, '进入选词模式')
    check('菜单「选词查词」：进入选词模式（隐藏答案词高亮）', st.get('wordMode') is True, 'wordMode=%s fl=%s' % (st.get('wordMode'), st.get('fl')))
    shots.append(shot('11_wordmode.png'))
    w0 = st.get('wIdx')
    s0 = st.get('s')
    n0 = log.mark()
    key('KEYCODE_DPAD_RIGHT')
    st = wait_state(log, n0, lambda o: o.get('wordMode') is True and o.get('wIdx') != w0, 4, '→ 移动词光标')
    check('选词模式 ←→ 只移动词光标（不切句）', st.get('wIdx') != w0 and st.get('s') == s0, 'wIdx %s→%s s=%s' % (w0, st.get('wIdx'), st.get('s')))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'word' and o.get('n', 0) >= 4, 5, '打开单词卡')
    check('OK 打开单词卡（单词 + 原句语境）', bool(st.get('word')) and st.get('ctx') == 1 and st.get('fa') == 'aiWord',
          'word=%s raw=%s ctx=%s fa=%s' % (st.get('word'), st.get('raw'), st.get('ctx'), st.get('fa')))
    shots.append(shot('12_word_modal.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_RIGHT')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'word' and o.get('fa') == 'addWord', 4, '焦点 → 加入生词本')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'word' and o.get('vocab') == 1, 4, '加入生词本')
    check('加入生词本（vocab 0→1，按钮变「移出」）', st.get('vocab') == 1 and '移出' in st.get('fl', ''), 'vocab=%s fl=%s' % (st.get('vocab'), st.get('fl')))
    n0 = log.mark()
    key('KEYCODE_DPAD_LEFT')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'word' and o.get('fa') == 'aiWord', 4, '焦点回 AI 解析')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'ai' and o.get('aiKind') == 'word' and o.get('aiRevealed') is True
                    and o.get('llmBusy') is False and o.get('aiSrc') == 'llm' and o.get('aiSecs', 0) >= 5, 6, 'AI 单词 LLM 解析返回')
    ev_ai_req = wait_evt(log, n0, lambda o: o.get('evt') == 'ai_req' and o.get('kind') == 'word', 4, 'ai_req(word)')
    ev_ai_resp = wait_evt(log, n0, lambda o: o.get('evt') == 'ai_resp' and o.get('source') == 'llm', 4, 'ai_resp(llm)')
    facts['AI 单词 LLM 响应'] = {'ai_req': ev_ai_req, 'ai_resp': ev_ai_resp}
    check('AI 解析 · 单词：经服务端 /api/ai 代理 LLM（mock-shadow-tutor）返回 5 段并标注来源',
          st.get('aiKind') == 'word' and st.get('aiSrc') == 'llm' and st.get('aiModel') == 'mock-shadow-tutor'
          and 5 <= st.get('aiSecs', 0) <= 6 and ev_ai_resp.get('secs', 0) >= 5,
          'aiKind=%s aiSrc=%s aiModel=%s aiSecs=%s resp=%s' % (st.get('aiKind'), st.get('aiSrc'), st.get('aiModel'), st.get('aiSecs'), ev_ai_resp))
    shots.append(shot('13_ai_word.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'ai' and o.get('prompt') is True, 4, '提示词视图')
    check('查看 LLM 提示词（prompt=true）', st.get('prompt') is True, 'prompt=%s' % st.get('prompt'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('prompt') is False, 4, '提示词返回解析')
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'word' and o.get('fa') == 'aiWord', 4, '关闭 AI 浮层回单词卡')
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('modal') == '' and o.get('wordMode') is True, 4, '关闭单词卡回选词')
    check('浮层返回顺序：提示词 → 解析 → 单词卡 → 选词', st.get('wordMode') is True, 'wordMode=%s' % st.get('wordMode'))
    n0 = log.mark()
    key('KEYCODE_DPAD_UP')
    st = wait_state(log, n0, lambda o: o.get('wordMode') is False and o.get('fa') == 'primary', 4, '↑ 退出选词')
    check('↑ 退出选词模式回到主按钮', st.get('wordMode') is False and st.get('fa') == 'primary', 'fa=%s' % st.get('fa'))

    # AI 讲整句
    ensure_practice_primary(log)
    open_menu_to(log, 3, 'AI 讲整句')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'ai' and o.get('aiKind') == 'sent' and o.get('aiSrc') == 'llm'
                    and o.get('llmBusy') is False and o.get('aiSecs') == 5, 6, '整句 LLM 解析返回')
    ev_ai_req = wait_evt(log, n0, lambda o: o.get('evt') == 'ai_req' and o.get('kind') == 'sent', 4, 'ai_req(sent)')
    ev_ai_resp = wait_evt(log, n0, lambda o: o.get('evt') == 'ai_resp' and o.get('source') == 'llm', 4, 'ai_resp(sent llm)')
    facts['AI 整句 LLM 响应'] = {'ai_req': ev_ai_req, 'ai_resp': ev_ai_resp}
    check('菜单「AI 讲整句」：经 /api/ai 代理 LLM 返回 5 段并标注来源（LLM 生成 · mock-shadow-tutor）',
          st.get('aiSecs') == 5 and st.get('aiSrc') == 'llm' and st.get('aiModel') == 'mock-shadow-tutor'
          and ev_ai_resp.get('ms', -1) >= 0 and ev_ai_req.get('promptChars', 0) > 100,
          'aiKind=%s aiSecs=%s aiSrc=%s model=%s req=%s resp=%s' % (st.get('aiKind'), st.get('aiSecs'), st.get('aiSrc'), st.get('aiModel'), ev_ai_req, ev_ai_resp))
    shots.append(shot('14_ai_sent.png'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('modal') == '' and o.get('fa') == 'primary', 4, '关闭整句解析')
    check('关闭 AI 整句解析后焦点回主按钮', st.get('fa') == 'primary', st.get('fa'))

    # 复读次数（菜单 → 浮层 → 加减 → 预设）
    ensure_practice_primary(log)
    open_menu_to(log, 4, '复读次数')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'loop' and o.get('n', 0) == 13, 4, '打开复读次数浮层')
    check('菜单「复读次数」打开浮层（4 行 -/+、4 预设、完成；默认 1,2,1,3 = 7 遍）',
          st.get('loops') == '1,2,1,3' and st.get('total') == 7, '%s = %s' % (st.get('loops'), st.get('total')))
    shots.append(shot('15_loop_modal.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_RIGHT')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'loop' and o.get('fa') == 'loopInc' and '盲听' in o.get('fl', ''), 4, '焦点 → 盲听 +')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('loops') == '2,2,1,3' and o.get('total') == 8, 4, '盲听 +1 → 8 遍')
    check('自定义加减：盲听 1→2，共 8 遍', st.get('total') == 8, '%s = %s' % (st.get('loops'), st.get('total')))
    for i in range(6):
        if log.last_state().get('fa') == 'loopClose':
            break
        key('KEYCODE_DPAD_DOWN', wait=0.26)
    n0 = log.mark()
    key('KEYCODE_DPAD_LEFT', wait=0.2)
    st = wait_state(log, n0, lambda o: o.get('fa') == 'loopPreset' and '12 遍' in o.get('fl', ''), 4, '焦点 → 预设 每步 3 遍')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('loops') == '3,3,3,3' and o.get('total') == 12, 4, '套用预设 3/3/3/3')
    check('快速预设：每步 3 遍（1,2,1,3→3,3,3,3，共 12 遍）', st.get('loops') == '3,3,3,3' and st.get('total') == 12, '%s = %s' % (st.get('loops'), st.get('total')))
    shots.append(shot('16_loop_preset.png'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('modal') == '' and o.get('fa') == 'primary', 4, '关闭复读浮层')
    check('返回键关闭复读浮层回主按钮', st.get('fa') == 'primary', st.get('fa'))

    # 语音助手（菜单入口）
    ensure_practice_primary(log)
    open_menu_to(log, 6, '语音助手')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'voice' and o.get('voice') is True and o.get('listening') is True, 5, '菜单打开语音浮层')
    check('菜单「语音助手」打开语音浮层并开始听写（3 个按钮）',
          st.get('na') == ['voiceRetry', 'voiceSystem', 'voiceClose'] and st.get('fa') == 'voiceRetry', st.get('na'))
    shots.append(shot('17_voice_menu.png'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('modal') == '' and o.get('fa') == 'primary', 4, '关闭语音浮层')
    check('返回键关闭语音浮层回主按钮', st.get('fa') == 'primary', st.get('fa'))

    # ================================================================ 4. 难点屏 → 第 5 步 → 第 7 步
    step('4. 难点屏（第 4 步）→ 第 5 步按新预设 3 遍连播 → 第 7 步确认')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'hard' and o.get('n', 0) >= 2, 5, '进入难点屏')
    mi = re.search(r'items=(\d+) checked=(\d+)', st.get('info', ''))
    items, chk = (int(mi.group(1)), int(mi.group(2))) if mi else (0, 0)
    check('难点屏列出预标音变点（默认勾选前 3）', items >= 1 and chk == min(3, items), st.get('info'))
    check('难点屏默认焦点 = 第 1 个难点', st.get('fa') == 'mark' and st.get('foc') == 0, 'fa=%s' % st.get('fa'))
    shots.append(shot('18_hard.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'hard' and re.search(r'checked=%d' % max(0, chk - 1), o.get('info', '')) is not None, 4, '取消勾选第 1 项')
    check('OK 切换单个难点勾选', True, '%s → %s' % (chk, max(0, chk - 1)))
    for i in range(14):
        if log.last_state().get('fa') == 'hardDone':
            break
        key('KEYCODE_DPAD_DOWN', wait=0.28)
    st = cur(log, lambda o: o.get('fa') == 'hardDone', 3, 0.25, '难点屏「进入下一步」可达')
    check('方向键可到达「进入下一步」按钮', st.get('fa') == 'hardDone', st.get('fl'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('step') == 4, 6, '进入第 5 步')
    check('确认返回后进入第 5 步「不看原文跟读 3 遍」', st.get('step') == 4 and st.get('playing') is True, 'step=%s playing=%s' % (st.get('step'), st.get('playing')))
    evs = []
    seen_laps = set()
    got_step5 = False
    end = time.time() + 40
    while time.time() < end and not got_step5:
        log.refresh()
        for ts, kind, obj in log.items:
            if kind == 'EVT' and obj.get('evt') == 'lap' and obj.get('step') == 4 and id(obj) not in seen_laps:
                seen_laps.add(id(obj)); evs.append((obj.get('repeat'), obj.get('act')))
        st = log.last_state()
        if st and st.get('step') == 5 and st.get('page') == 'practice' and st.get('playing') is False and len(evs) >= 3:
            got_step5 = True
            break
        time.sleep(0.15)
    check('新预设 3 遍生效：第 5 步连播 3 遍（lap act: 0,0,1）后进入第 6 步', evs[:3] == [(0, 0), (1, 0), (2, 1)] and got_step5, evs)
    st = cur(log, lambda o: o.get('page') == 'practice' and o.get('step') == 5, 3, 0.25, '第 6 步停止等待确认')
    check('到第 6 步「单练难点」停止并等待确认', st.get('playing') is False and st.get('fl') == '进入单练', 'step=%s playing=%s fl=%s' % (st.get('step'), st.get('playing'), st.get('fl')))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'hard' and o.get('n', 0) >= 2, 5, '第 6 步难点屏')
    for i in range(14):
        if log.last_state().get('fa') == 'hardDone':
            break
        key('KEYCODE_DPAD_DOWN', wait=0.28)
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('step') == 6, 6, '进入第 7 步确认')
    check('进入第 7 步「录音对比」确认步（不自动播放，主按钮 = 开始录音）',
          st.get('step') == 6 and st.get('playing') is False and st.get('fa') == 'primary' and st.get('fl') == '开始录音',
          'step=%s playing=%s fl=%s' % (st.get('step'), st.get('playing'), st.get('fl')))
    shots.append(shot('19_practice_step7.png'))

    # ================================================================ 5. 跟读评分（听原声 → 自动录音 → OK 评分 → 评分页）
    step('5. 跟读评分：跟读胶囊 → 听原声 → 自动录音 → OK 结束 → 本地评分 → 评分页（总分/分项/包络/建议）')
    n0 = log.mark()
    key('KEYCODE_DPAD_RIGHT')
    st = cur(log, lambda o: o.get('fa') == 'shadow' and o.get('foc') == 2, 3, 0.25, '焦点 → 跟读评分')
    check('焦点 → 跟读评分胶囊', st.get('fa') == 'shadow', 'fl=%s' % st.get('fl'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'shadow_start', 6, 'shadow_start')
    check('OK 触发跟读：shadow_start（先听原声，播完自动录音）', ev.get('step') == 6 and ev.get('s') == 0, ev)
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'rec_start' and o.get('purpose') == 'shadow', 30, '原声播完自动开始跟读录音 rec_start purpose=shadow')
    check('原声播完自动开始跟读录音（rec_start purpose=shadow，不改变当前步骤）', ev.get('purpose') == 'shadow' and ev.get('step') == 6, ev)
    st = cur(log, lambda o: o.get('recording') is True and o.get('recPurpose') == 'shadow', 3, 0.25, '跟读录音中状态')
    check('跟读录音中状态（recording=true purpose=shadow，主按钮 = 结束并评分）', st.get('fa') == 'shadow' and '结束' in st.get('fl', ''), 'fl=%s recording=%s' % (st.get('fl'), st.get('recording')))
    time.sleep(0.8)
    shots.append(shot('20_shadow_recording.png'))
    time.sleep(2.0)
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev_done = wait_evt(log, n0, lambda o: o.get('evt') == 'rec_done', 8, 'rec_done（录音结束）')
    ev_score = wait_evt(log, n0, lambda o: o.get('evt') == 'score', 5, 'score（本地评分事件）')
    facts['跟读评分'] = {'rec_done': ev_done, 'score': ev_score}
    check('OK 结束跟读并生成录音（1.5s–30s）', 1500 <= ev_done.get('durMs', 0) <= 30000,
          'durMs=%s avgDb=%s onsetMs=%s pauseRatio=%s src=%s' % (ev_done.get('durMs'), ev_done.get('avgDb'), ev_done.get('onsetMs'), ev_done.get('pauseRatio'), ev_done.get('src')))
    sc_ok = (ev_score.get('purpose') == 'shadow'
             and ev_score.get('refDurMs', 0) > 0 and ev_score.get('recDurMs', 0) >= 1000
             and all(k in ev_score for k in ('valid', 'total', 'grade', 'rhythm', 'complete', 'fluency', 'volume', 'onset')))
    check('本地信号评分输出完整（总分/等级/节奏/完整/流利/音量/起音/对照时长）', sc_ok, ev_score)
    if ev_score.get('valid'):
        parts_sum = sum(ev_score.get(k, 0) for k in ('rhythm', 'complete', 'fluency', 'volume', 'onset'))
        check('有效评分：5 项分项之和 = 总分，等级合法', parts_sum == ev_score.get('total') and ev_score.get('grade') in ('需加强', '合格', '良好', '优秀') and ev_score.get('total', 0) >= 65,
              'sum=%s total=%s grade=%s' % (parts_sum, ev_score.get('total'), ev_score.get('grade')))
    else:
        check('本机麦克风无有效人声：如实给出「未检测到人声 · 0 分」，不编造分数',
              ev_score.get('total') == 0 and ev_score.get('grade') == '未检测到人声', ev_score.get('grade'))
    n0 = log.mark()
    st = wait_state(log, n0, lambda o: o.get('page') == 'compare' and o.get('n') == 4
                    and o.get('na') == ['cmpListen', 'cmpPlayRec', 'cmpRerecord', 'cmpDone'], 6, '自动进入跟读评分页')
    info = st.get('info', '')
    check('评分后自动进入「跟读评分 · 录音对比」页（4 按钮：重听原句/播放录音/再读一次/完成）',
          st.get('na') == ['cmpListen', 'cmpPlayRec', 'cmpRerecord', 'cmpDone'], st.get('na'))
    check('评分页默认焦点 = 再读一次（foc=2 / cmpRerecord）', st.get('foc') == 2 and st.get('fa') == 'cmpRerecord' and '再读一次' in st.get('fl', ''), 'foc=%s fl=%s' % (st.get('foc'), st.get('fl')))
    m = re.search(r'recOk=(\w+) recMs=(\d+) onsetMs=(-?\d+) pauseRatio=([\d.]+) env=(\d+) score=(-?\d+) valid=(\w+) grade=(\S*) rhythm=(\d+) complete=(\d+) fluency=(\d+) volume=(\d+) onset=(\d+) purpose=(\w+)', info)
    check('评分页数据：录音包络帧 / 总分 / 等级 / 5 分项与评分事件一致',
          bool(m) and m.group(1) == 'true' and int(m.group(5)) > 0 and int(m.group(6)) == ev_score.get('total')
          and m.group(7) == str(ev_score.get('valid')).lower() and int(m.group(9)) == ev_score.get('rhythm')
          and int(m.group(13)) == ev_score.get('onset') and m.group(14) == 'shadow', info)
    shots.append(shot('21_compare.png'))

    # 评分页按钮可达性：← cmpPlayRec ← cmpListen → ... → cmpDone → ← cmpRerecord
    key('KEYCODE_DPAD_LEFT', wait=0.25)
    cur(log, lambda o: o.get('page') == 'compare' and o.get('fa') == 'cmpPlayRec', 3, 0.22, '← 播放我的录音')
    key('KEYCODE_DPAD_LEFT', wait=0.25)
    cur(log, lambda o: o.get('page') == 'compare' and o.get('fa') == 'cmpListen', 3, 0.22, '← 重听原句')
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    st = cur(log, lambda o: o.get('page') == 'compare' and o.get('fa') == 'cmpDone', 3, 0.22, '→ 完成')
    check('评分页 4 个按钮方向键全部可达（重听原句/播放录音/再读一次/完成）', st.get('fa') == 'cmpDone', st.get('fl'))
    key('KEYCODE_DPAD_LEFT', wait=0.25)
    st = cur(log, lambda o: o.get('page') == 'compare' and o.get('fa') == 'cmpRerecord', 3, 0.22, '← 再读一次')

    # 再读一次：重新走「听原声 → 自动录音 → 评分」
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('n') == 6, 6, '再读一次回跟读主屏')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'rec_start' and o.get('purpose') == 'shadow', 30, '再读一次：自动开始跟读录音')
    check('「再读一次」：自动回到跟读主屏并重新听原声 → 开始录音', ev.get('purpose') == 'shadow' and ev.get('step') == 6, ev)
    time.sleep(2.6)
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    wait_evt(log, n0, lambda o: o.get('evt') == 'rec_done', 8, '第二次 rec_done')
    wait_evt(log, n0, lambda o: o.get('evt') == 'score', 5, '第二次 score')
    st = wait_state(log, n0, lambda o: o.get('page') == 'compare' and o.get('n') == 4, 6, '第二次进入评分页')
    check('第二次跟读评分完成并回到评分页（foc=2 再读一次）', st.get('foc') == 2 and st.get('fa') == 'cmpRerecord', 'fa=%s score=%s' % (st.get('fa'), st.get('score')))
    shots.append(shot('22_compare_again.png'))

    # 完成 → 小节小结
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    cur(log, lambda o: o.get('page') == 'compare' and o.get('fa') == 'cmpDone', 3, 0.22, '评分页 → 完成')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'summary' and o.get('n', 0) >= 3, 5, '进入小节小结')
    check('评分页「完成」→ 小节小结（已完成 1 节）', 'done=1' in st.get('info', '') and st.get('fa') == 'summaryNext', st.get('info'))
    shots.append(shot('23_summary.png'))

    # ================================================================ 6. 小结词块 + 下一节
    step('6. 小节小结：词块加入明日复习 → 下一节（小节 2）')
    for i in range(5):
        if log.last_state().get('fa') == 'chunk':
            break
        key('KEYCODE_DPAD_DOWN', wait=0.3)
    st = cur(log, lambda o: o.get('fa') == 'chunk', 3, 0.25, '焦点 → 词块')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: 'reviewed=1' in o.get('info', ''), 4, '词块加入复习')
    check('OK 将高频词块加入明日复习（reviewed 0→1）', 'reviewed=1' in st.get('info', ''), st.get('info'))
    shots.append(shot('24_summary_chunk.png'))
    for i in range(5):
        if log.last_state().get('fa') == 'summaryNext':
            break
        key('KEYCODE_DPAD_UP', wait=0.3)
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('step') == 0 and o.get('s') == 0 and o.get('n', 0) >= 6, 15, '下一节第 1 步开始')
    check('下一节：进入小节 2 第 1 句第 1 步并自动开播（焦点 = 主按钮）', st.get('playing') is True and st.get('foc') == 1 and st.get('fa') == 'primary',
          'playing=%s step=%s s=%s fa=%s' % (st.get('playing'), st.get('step'), st.get('s'), st.get('fa')))
    time.sleep(1.0)
    shots.append(shot('25_next_section.png'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('page') == 'section' and o.get('n', 0) >= 6, 5, '返回小节句子清单')
    check('返回 → 小节句子清单显示当前为小节 2', 'sec=1' in st.get('info', ''), st.get('info'))
    shots.append(shot('26_section.png'))

    # ================================================================ 7. 语音打通（V 键 / 系统语音服务 / 电视助手 / 系统意图）
    step('7. 语音打通：V 键 → 电视系统 RecognitionService；交给电视助手（ACTION_ASSIST）；MEDIA_PLAY_FROM_SEARCH 指令')
    n0 = log.mark()
    key('KEYCODE_V')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'voice' and o.get('voice') is True and o.get('listening') is True, 5, 'V 键打开语音浮层')
    check('V 键打开语音指令浮层（modal=voice，listening=true，焦点 = 重新听 / 交给电视助手 / 关闭）',
          st.get('na') == ['voiceRetry', 'voiceSystem', 'voiceClose'] and st.get('fl') == '重新听', 'na=%s fl=%s' % (st.get('na'), st.get('fl')))
    shots.append(shot('27_voice_modal.png'))
    sr_start = wait_evt(log, n0, lambda o: o.get('voice_sr') == 'start', 6, 'SpeechRecognizer.startListening')
    sr_ready = wait_evt(log, n0, lambda o: o.get('voice_sr') == 'ready', 8, '电视系统语音识别服务就绪 voice_sr=ready')
    sr_begin = wait_evt(log, n0, lambda o: o.get('voice_sr') == 'speech_begin', 6, 'voice_sr=speech_begin')
    facts['系统语音识别'] = {'start': sr_start, 'ready': sr_ready, 'begin': sr_begin}
    check('已接通电视自带语音识别服务（voice_sr: start → ready → speech_begin）',
          sr_start.get('voice_sr') == 'start' and sr_ready.get('voice_sr') == 'ready' and sr_begin.get('voice_sr') == 'speech_begin', 'start/ready/speech_begin')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'voice' and o.get('listening') is False
                    and (bool(o.get('voiceErr')) or bool(o.get('voiceText'))), 15, '听写结束（识别结果或超时提示）')
    check('听写结束后浮层给出明确结果或提示（识别文字 / 未检测到说话 + 示例指令）',
          bool(st.get('voiceErr')) or bool(st.get('voiceText')), 'voiceErr=%s voiceText=%s' % (st.get('voiceErr'), st.get('voiceText')))
    shots.append(shot('28_voice_result.png'))

    # 语音浮层内「交给电视助手」→ ACTION_ASSIST → Sony 系统助手
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    st = cur(log, lambda o: o.get('modal') == 'voice' and o.get('fa') == 'voiceSystem', 3, 0.22, '焦点 → 交给电视助手')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_system', 5, 'voice_system')
    check('「交给电视助手」调用系统 ACTION_ASSIST（voice_system ok=true）', ev.get('ok') is True, ev)
    fw = ''
    end = time.time() + 4
    while time.time() < end:
        fw = focused_window()
        if 'AssistProxyActivity' in fw:
            break
        time.sleep(0.25)
    facts['系统助手窗口'] = fw
    check('电视系统智能助手被真实拉起（前台窗口 = Sony AssistProxyActivity）', 'AssistProxyActivity' in fw, fw)
    shots.append(shot('29_system_assistant.png'))
    # 回到应用
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity')
    st = cur(log, lambda o: o.get('modal') == '' and o.get('page') == 'section', 6, 0.35, '回到应用（语音浮层已随 onPause 关闭）')
    check('从系统助手返回应用，语音浮层已自动收起', st.get('modal') == '' and st.get('page') == 'section', 'page=%s modal=%s' % (st.get('page'), st.get('modal')))

    # 系统语音意图（电视语音搜索 / 助手把识别文本交给本应用）：跟读评分
    n0 = log.mark()
    key('KEYCODE_1')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('n', 0) >= 7, 6, '回首页')
    n0 = log.mark()
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity', '-a', 'android.media.action.MEDIA_PLAY_FROM_SEARCH', '--es', 'query', '跟读评分')
    vr = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_result' and o.get('text') == '跟读评分', 8, '系统意图 voice_result')
    va = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'shadow' and o.get('ok') is True, 8, 'voice_action shadow ok')
    check('系统意图 MEDIA_PLAY_FROM_SEARCH「跟读评分」→ 解析为 shadow 并执行', vr.get('text') == '跟读评分' and va.get('cmd') == 'shadow', 'cmd=%s ok=%s src=%s' % (va.get('cmd'), va.get('ok'), va.get('src')))
    wait_evt(log, n0, lambda o: o.get('evt') == 'shadow_start', 10, '意图触发后 shadow_start')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'rec_start' and o.get('purpose') == 'shadow', 30, '意图触发后自动开始跟读录音')
    check('语音指令「跟读评分」从首页直接进入跟读主屏：听原声 → 自动录音', ev.get('purpose') == 'shadow', ev)
    st = cur(log, lambda o: o.get('page') == 'practice' and o.get('recording') is True and o.get('recPurpose') == 'shadow', 3, 0.25, '语音触发跟读录音中')
    check('语音触发跟读后焦点在主按钮（primary），录音中按 OK 即可结束并评分', st.get('fa') == 'primary' and st.get('recording') is True, 'fa=%s fl=%s' % (st.get('fa'), st.get('fl')))
    time.sleep(1.8)
    shots.append(shot('30_voice_shadow_recording.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    wait_evt(log, n0, lambda o: o.get('evt') == 'rec_done', 8, '语音跟读 rec_done')
    wait_evt(log, n0, lambda o: o.get('evt') == 'score', 5, '语音跟读 score')
    st = wait_state(log, n0, lambda o: o.get('page') == 'compare' and o.get('n') == 4, 6, '语音触发跟读后进入评分页')
    check('语音指令「跟读评分」闭环：录音中按 OK 结束 → 评分 → 评分页', st.get('page') == 'compare' and 'score=' in st.get('info', ''), st.get('info'))
    shots.append(shot('31_voice_shadow_compare.png'))

    # 意图：查词 abandon（从首页直接打开单词卡）
    n0 = log.mark()
    key('KEYCODE_1')
    wait_state(log, n0, lambda o: o.get('page') == 'home', 6, '回首页')
    n0 = log.mark()
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity', '-a', 'android.media.action.MEDIA_PLAY_FROM_SEARCH', '--es', 'query', "'查词 abandon'")
    va = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd', '').startswith('lookup') and o.get('ok') is True, 8, 'voice_action lookup ok')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'word' and bool(o.get('word')), 6, '打开单词卡浮层')
    check('语音指令「查词 abandon」→ 直接打开单词卡（无需先进跟读主屏）',
          va.get('cmd') == 'lookup:abandon' and 'abandon' in (st.get('word', '') + st.get('raw', '')).lower(), 'word=%s raw=%s cmd=%s' % (st.get('word'), st.get('raw'), va.get('cmd')))
    shots.append(shot('32_voice_word.png'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('modal') == '', 4, '关闭单词卡')
    check('返回键关闭单词卡', st.get('modal') == '', 'modal=%s' % st.get('modal'))

    # 意图：未匹配指令 → 语音浮层提示示例（不崩溃）
    n0 = log.mark()
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity', '-a', 'android.media.action.MEDIA_PLAY_FROM_SEARCH', '--es', 'query', '今天天气怎么样')
    st = wait_state(log, n0, lambda o: o.get('modal') == 'voice' and '没有匹配到指令' in o.get('voiceErr', ''), 8, '未匹配指令提示')
    check('未匹配的语音文本：打开语音浮层提示「没有匹配到指令」+ 示例指令', '没有匹配到指令' in st.get('voiceErr', ''), st.get('voiceErr'))
    shots.append(shot('33_voice_unknown.png'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('modal') == '', 4, '关闭未匹配提示')
    check('返回键关闭未匹配提示浮层', st.get('modal') == '', 'modal=%s page=%s' % (st.get('modal'), st.get('page')))

    # 意图：打开电视助手
    n0 = log.mark()
    key('KEYCODE_1')
    wait_state(log, n0, lambda o: o.get('page') == 'home', 6, '回首页')
    n0 = log.mark()
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity', '-a', 'android.media.action.MEDIA_PLAY_FROM_SEARCH', '--es', 'query', '打开电视助手')
    va = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'system', 8, 'voice_action system')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_system' and o.get('ok') is True, 6, 'voice_system ok')
    fw = ''
    end = time.time() + 4
    while time.time() < end:
        fw = focused_window()
        if 'AssistProxyActivity' in fw:
            break
        time.sleep(0.25)
    check('语音指令「打开电视助手」→ 调起 Sony 系统助手', 'AssistProxyActivity' in fw, fw)
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity')
    time.sleep(0.8)

    # ================================================================ 8. 其它页面 / 深链 / 持久化
    step('8. 设置与诊断 / 学习记录 / 生词本 / shadowingtv:// 深链 / 重启持久化')
    n0 = log.mark()
    key('KEYCODE_0')
    st = wait_state(log, n0, lambda o: o.get('page') == 'settings' and 'voice=' in o.get('info', ''), 5, '设置与诊断页')
    info = st.get('info', '')
    m = re.search(r'voice=(\d+)/(\d+) base=(\S+)', info)
    check('设置与诊断页展示在线服务、绘制性能、语音调用计数', bool(m) and int(m.group(1)) >= 1 and m.group(3).startswith('http://'), info)
    m2 = re.search(r'drawMs=(\d+) maxDrawMs=(\d+) frames=(\d+) streamErrCnt=(\d+)', info)
    if m2:
        facts['drawMs(最近/峰值)'] = [int(m2.group(1)), int(m2.group(2))]
        facts['drawFrames'] = int(m2.group(3))
        facts['streamErrCnt'] = int(m2.group(4))
    check('设置页展示 LLM 代理状态：已配置 · mock-shadow-tutor · 服务端 v1.4.0（客户端不持有 Key）',
          'llm=1' in info and 'llmModel=mock-shadow-tutor' in info and 'serverVer=1.4.0' in info and st.get('na') == ['reload', 'llmTest'],
          'na=%s info=%s' % (st.get('na'), info))
    # 设置页「测试 LLM 连接」：UP 到按钮 → OK → /api/health + 一次性 /api/ai 小提示词
    n0 = log.mark()
    key('KEYCODE_DPAD_UP', wait=0.25)
    st = cur(log, lambda o: o.get('page') == 'settings' and o.get('fa') == 'llmTest', 3, 0.22, '焦点 → 测试 LLM 连接')
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'llm_test' and o.get('ok') is True, 8, 'llm_test ok')
    st = wait_state(log, n0, lambda o: o.get('page') == 'settings' and o.get('llmBusy') is False
                    and 'llmTestMs=' in o.get('info', '') and 'llmTestMs=-1' not in o.get('info', ''), 6, 'llmTestMs 记录')
    facts['llm_test'] = ev
    check('设置页「测试 LLM 连接」成功（POST /api/ai 返回 mock-shadow-tutor）',
          ev.get('ok') is True and ev.get('model') == 'mock-shadow-tutor' and ev.get('chars', 0) > 0, ev)
    shots.append(shot('34_settings.png'))

    n0 = log.mark()
    key('KEYCODE_9')
    st = wait_state(log, n0, lambda o: o.get('page') == 'stats' and 'doneSecs=' in o.get('info', ''), 5, '学习记录页')
    check('学习记录页可进入（8 周计划 / 本周目标 / 今日专注 / 复习入口；完成 1 节 · 连续 1 天 · 1 项待复习）',
          st.get('page') == 'stats' and 'doneSecs=1' in st.get('info', '') and 'streak=1' in st.get('info', '')
          and 'wk=1 planWeek=1' in st.get('info', '') and 'reviewN=1' in st.get('info', '')
          and st.get('na') == ['reviewOpen'], 'na=%s info=%s' % (st.get('na'), st.get('info')))
    facts['focusSec_before_v12'] = int(re.search(r'focusSec=(\d+)', st.get('info', '')).group(1))
    shots.append(shot('35_stats.png'))

    # 深链 shadowingtv://words / shelf / home
    n0 = log.mark()
    adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'shadowingtv://words')
    st = wait_state(log, n0, lambda o: o.get('page') == 'words' and 'vocab=' in o.get('info', '') and o.get('n', 0) >= 2, 8, '深链 words')
    check('深链 shadowingtv://words → 生词本 · 词库（含 vocab=1）', 'vocab=1' in st.get('info', ''), st.get('info'))
    shots.append(shot('36_words.png'))
    n0 = log.mark()
    adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'shadowingtv://shelf')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and f'count={N}' in o.get('info', ''), 8, '深链 shelf')
    check(f'深链 shadowingtv://shelf → 在线语料册（{N} 视频）', f'count={N}' in st.get('info', ''), st.get('info'))
    n0 = log.mark()
    adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'shadowingtv://compare')
    st = wait_state(log, n0, lambda o: o.get('page') == 'compare' and o.get('n') == 4, 8, '深链 compare')
    check('深链 shadowingtv://compare → 跟读评分页（上次评分保留）', st.get('foc') == 2 and 'score=' in st.get('info', ''), st.get('info'))
    n0 = log.mark()
    adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'shadowingtv://home')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('n', 0) >= 7, 8, '深链 home')
    check('深链 shadowingtv://home → 首页', st.get('page') == 'home', st.get('page'))

    # ================================================================ 9. PRD v1.2.0 补齐功能
    step('9. PRD v1.2.0：听力自测定级与档位隐藏 · 泛听专注计时 · 快练 3 步 · 今日复习 · 8 周计划 · 语音新指令 · 深链')

    # ---------- 9.1 听力自测定级：3 档选择 → 语料册按档位隐藏 / 显示全部 ----------
    st = cur(log, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, 0.25, '回到首页（继续上次）')
    key('KEYCODE_DPAD_DOWN', wait=0.3)
    st = key_to(log, 'levelTest', 'KEYCODE_DPAD_RIGHT', 6)
    check('首页快捷卡片方向键可达「听力自测定级」（继续上次 ↓ 再 →）', st.get('fa') == 'levelTest' and '自测定级' in st.get('fl', ''), 'fl=%s' % st.get('fl'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'level' and 'userLevel=' in o.get('info', ''), 8, '进入听力自测定级页')
    lv_na = st.get('na', [])
    check('自测定级页：3 个档位 + 3 句试听（levelPlay）+ 回首页 / 语料册',
          lv_na[:3] == ['levelPick'] * 3 and lv_na.count('levelPlay') == 3 and lv_na[-2:] == ['levelBack', 'shelf'], lv_na)
    check('首次进入：档位未测（userLevel=0）· 3 句自测 · 默认焦点 = 档位 1（泛听档）',
          'userLevel=0' in st.get('info', '') and 'sents=3' in st.get('info', '') and st.get('fa') == 'levelPick' and st.get('foc') == 0,
          '%s foc=%s fa=%s' % (st.get('info'), st.get('foc'), st.get('fa')))
    shots.append(shot('38_level_test.png'))

    key('KEYCODE_DPAD_DOWN', wait=0.28)
    st = cur(log, lambda o: o.get('page') == 'level' and o.get('foc') == 1 and '精练档' in o.get('fl', ''), 3, 0.22, '焦点 → 档位 2 精练档')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'level_pick' and o.get('level') == 2, 4, 'level_pick 2')
    st = wait_state(log, n0, lambda o: o.get('page') == 'level' and o.get('userLevel') == 2 and o.get('shelfAll') is False, 4, '档位 → 精练档')
    check('选「精练档（70–90%）」：level_pick=2 即时生效，userLevel 0→2', ev.get('level') == 2 and st.get('userLevel') == 2 and 'userLevel=2' in st.get('info', ''), '%s / ev=%s' % (st.get('info'), ev))
    n0 = log.mark()
    key('KEYCODE_2')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and 'count=' in o.get('info', '') and o.get('userLevel') == 2, 6, '语料册（精练档）')
    m = re.search(r'count=(\d+) hidden=(\d+) userLevel=(\d+) shelfAll=(\w+)', st.get('info', ''))
    check(f'精练档语料册自动隐藏 B2：显示 {REFINED_N} / 隐藏 {REFINED_H}（总 {N}）',
          bool(m) and int(m.group(1)) == REFINED_N and int(m.group(2)) == REFINED_H and m.group(4) == 'false', st.get('info'))
    shots.append(shot('39_shelf_level2.png'))
    key('KEYCODE_DPAD_UP', wait=0.3)
    st = key_to(log, 'shelfAll', 'KEYCODE_DPAD_UP', 3)
    check('语料册档位条「显示全部难度」方向键可达（默认焦点在筛选行，↑ 到档位条）', st.get('fa') == 'shelfAll', 'fl=%s' % st.get('fl'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'shelf_show_all' and o.get('on') is True, 4, 'shelf_show_all on')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and o.get('shelfAll') is True and f'count={N}' in o.get('info', '') and 'hidden=0' in o.get('info', ''), 4, f'显示全部难度 {N}')
    check(f'「显示全部难度（忽略档位）」：shelfAll=true，隐藏 0 / 显示 {N}',
          ev.get('on') is True and st.get('shelfAll') is True and f'count={N} hidden=0' in st.get('info', ''), st.get('info'))
    shots.append(shot('40_shelf_show_all.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and o.get('shelfAll') is False and f'count={REFINED_N} hidden={REFINED_H}' in o.get('info', ''), 4, '恢复按档位隐藏')
    check(f'再按一次恢复按档位隐藏（{REFINED_N} / 隐藏 {REFINED_H}）', st.get('shelfAll') is False and f'count={REFINED_N} hidden={REFINED_H}' in st.get('info', ''), st.get('info'))

    key('KEYCODE_DPAD_RIGHT', wait=0.28)
    st = cur(log, lambda o: o.get('page') == 'shelf' and o.get('fa') == 'levelTest', 3, 0.22, '档位条 → 重新自测定级')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'level' and o.get('userLevel') == 2, 6, '重进自测定级页（当前档位 = 精练档）')
    check('从语料册「听力自测定级」再进：默认焦点落在当前档位（foc=1 精练档）', st.get('foc') == 1 and '精练档' in st.get('fl', ''), 'foc=%s fl=%s' % (st.get('foc'), st.get('fl')))
    key('KEYCODE_DPAD_DOWN', wait=0.28)
    st = cur(log, lambda o: o.get('page') == 'level' and o.get('foc') == 2 and '暂缓档' in o.get('fl', ''), 3, 0.22, '焦点 → 档位 3 暂缓档')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'level_pick' and o.get('level') == 3, 4, 'level_pick 3')
    st = wait_state(log, n0, lambda o: o.get('page') == 'level' and o.get('userLevel') == 3, 4, '档位 → 暂缓档')
    check('选「暂缓档（<70%）」：userLevel 2→3', ev.get('level') == 3 and st.get('userLevel') == 3, st.get('info'))
    n0 = log.mark()
    key('KEYCODE_2')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and o.get('userLevel') == 3 and f'hidden={EASE_H}' in o.get('info', ''), 6, '语料册（暂缓档）')
    check(f'暂缓档语料册只显示 A2：显示 {EASE_N} / 隐藏 {EASE_H}（B1+B2+C1）', f'count={EASE_N} hidden={EASE_H}' in st.get('info', ''), st.get('info'))
    shots.append(shot('41_shelf_level3.png'))

    # 改回精练档（2），作为后续与重启持久化的档位
    key('KEYCODE_DPAD_UP', wait=0.3)
    st = key_to(log, 'shelfAll', 'KEYCODE_DPAD_UP', 3)
    key('KEYCODE_DPAD_RIGHT', wait=0.28)
    cur(log, lambda o: o.get('page') == 'shelf' and o.get('fa') == 'levelTest', 3, 0.22, '→ 重新自测定级')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'level' and o.get('userLevel') == 3, 6, '自测定级页（当前暂缓档 foc=2）')
    key('KEYCODE_DPAD_UP', wait=0.28)
    st = cur(log, lambda o: o.get('page') == 'level' and o.get('foc') == 1 and '精练档' in o.get('fl', ''), 3, 0.22, '↑ 精练档')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'level_pick' and o.get('level') == 2, 4, 'level_pick 2（改回）')
    st = wait_state(log, n0, lambda o: o.get('page') == 'level' and o.get('userLevel') == 2, 4, '档位改回精练档')
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('userLevel') == 2 and 'level=2' in o.get('info', '') and o.get('fa') == 'resume', 4, '返回首页（档位精练档）')
    check('返回首页：档位同步显示「精练档」（level=2）', st.get('userLevel') == 2 and 'level=2' in st.get('info', ''), st.get('info'))

    # ---------- 9.2 泛听模式：连续播放 + 只计专注时间（暂停期间不计时） ----------
    n0 = log.mark()
    key('KEYCODE_9')
    st = wait_state(log, n0, lambda o: o.get('page') == 'stats' and 'focusSec=' in o.get('info', ''), 5, '学习记录页（泛听前基线）')
    m = re.search(r'focusSec=(\d+)', st.get('info', ''))
    F0 = int(m.group(1)) if m else 0
    check('学习记录页可进入（8 周计划 / 复习队列 / 基线卡；记录泛听前专注秒数）', st.get('na') == ['reviewOpen'] and 'planWeek=1' in st.get('info', ''), st.get('info'))
    n0 = log.mark()
    key('KEYCODE_1')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '回首页')
    key('KEYCODE_DPAD_DOWN', wait=0.3)
    st = key_to(log, 'listen', 'KEYCODE_DPAD_RIGHT', 5)
    check('首页快捷卡片方向键可达「泛听模式」', st.get('fa') == 'listen' and '泛听' in st.get('fl', ''), 'fl=%s' % st.get('fl'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'listen' and 'vid=' in o.get('info', ''), 10, '进入泛听页')
    ev1 = wait_evt(log, n0, lambda o: o.get('evt') == 'listen_play', 25, 'listen_play（进入即自动连续播放）')
    st = wait_state(log, n0, lambda o: o.get('page') == 'listen' and o.get('listenOn') is True and o.get('listenPaused') is False
                    and 'on=true paused=false' in o.get('info', ''), 5, '泛听播放中')
    check('进入泛听页即自动播放（listen_play：vid/sec/s/durMs；不进入七步法步骤）',
          bool(ev1.get('vid')) and ev1.get('durMs', 0) > 0 and ev1.get('s') == 0 and st.get('listenOn') is True, ev1)
    check('泛听状态：连续播放中 · 当前句进度锚点 · 专注按播放计（不计遍数 / 不评分）',
          'on=true paused=false' in st.get('info', '') and 'todayMin=' in st.get('info', '') and 'stream=' in st.get('info', ''), st.get('info'))
    shots.append(shot('42_listen.png'))

    time.sleep(2.2)
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'listen' and o.get('listenOn') is True and o.get('listenPaused') is True, 4, '泛听暂停')
    s_paused = st.get('listenS')
    check('OK 暂停泛听（listenPaused=true，仍停留泛听页）', st.get('listenPaused') is True and st.get('fa') == 'listenToggle', 'paused=%s fl=%s' % (st.get('listenPaused'), st.get('fl')))
    pause_mark = log.mark()
    time.sleep(10.0)
    evs_paused = [o for ts, k, o in log.since(pause_mark) if k == 'EVT' and o.get('evt') == 'listen_play']
    st = cur(log, lambda o: o.get('page') == 'listen' and o.get('listenPaused') is True, 2, 0.35, '暂停保持 10 秒')
    check('暂停 10 秒期间不自动切句（无 listen_play，当前句不变）',
          len(evs_paused) == 0 and st.get('listenS') == s_paused, 'listen_play=%d s=%s→%s' % (len(evs_paused), s_paused, st.get('listenS')))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'listen' and o.get('listenOn') is True and o.get('listenPaused') is False, 4, '继续泛听')
    check('OK 继续泛听（listenPaused=false）', st.get('listenPaused') is False and st.get('listenOn') is True, st.get('info'))
    time.sleep(2.6)
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('n', 0) >= 7, 4, '返回键离开泛听页（停止播放）')
    check('返回键离开泛听页 → 首页（停止播放，不改变跟读步数 / 小结）',
          st.get('page') == 'home' and st.get('quick') is False and st.get('stepTotal') == 7,
          'page=%s quick=%s stepTotal=%s' % (st.get('page'), st.get('quick'), st.get('stepTotal')))
    n0 = log.mark()
    key('KEYCODE_9')
    st = wait_state(log, n0, lambda o: o.get('page') == 'stats' and 'focusSec=' in o.get('info', ''), 5, '学习记录页（泛听后）')
    m = re.search(r'focusSec=(\d+)', st.get('info', ''))
    F1 = int(m.group(1)) if m else 0
    delta = F1 - F0
    facts['泛听专注计时'] = {'focusSec_before': F0, 'focusSec_after': F1, 'deltaSec': delta, '暂停测试秒数': 10.0}
    check('泛听只累计真正播放时间：播放约 5–7 秒 → 专注 +%d 秒（暂停 10 秒未计入；若计放应 ≥14 秒）' % delta,
          4 <= delta <= 11 and delta < 12, 'delta=%d (pause 10s)' % delta)
    check('学习记录同步更新（8 周计划第 1 周 · 本周打卡 1/4 · 完成 1 节 · 复习队列 1 项）',
          'doneSecs=1' in st.get('info', '') and 'wk=1 planWeek=1' in st.get('info', '')
          and 'reviewN=1' in st.get('info', ''), st.get('info'))
    shots.append(shot('43_stats_after_listen.png'))
    n0 = log.mark()
    key('KEYCODE_1')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '回首页')

    # ---------- 9.3 快练 3 步：盲听 → 同步朗读 → 录音对比 ----------
    n0 = log.mark()
    key('KEYCODE_5')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and 'quick=' in o.get('info', '') and 'streamErr=' in o.get('info', ''), 8, '进入跟读主屏')
    baseN_before = st.get('baseN')
    check('跟读主屏默认七步法（quick=false · stepTotal=7）', st.get('quick') is False and st.get('stepTotal') == 7 and 'quick=0' in st.get('info', ''),
          'quick=%s stepTotal=%s' % (st.get('quick'), st.get('stepTotal')))
    open_menu_to(log, 5, '快练 3 步')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'quick_toggle' and o.get('quick') is True, 5, 'quick_toggle 开启')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('quick') is True and o.get('stepTotal') == 3
                    and o.get('step') == 0 and 'streamErr=' in o.get('info', ''), 6, '快练第 1 步')
    check('更多 →「快练 3 步」：quick=true，共 3 步（第 1/3 步 盲听），自动播放',
          ev.get('quick') is True and st.get('stepNo') == 1 and 'stepNo=1/3 stepName=盲听' in st.get('info', ''), 'info=%s ev=%s' % (st.get('info'), ev))
    shots.append(shot('44_quick_step1.png'))
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'lap' and o.get('step') == 0 and o.get('quick') is True, 15, '快练盲听 1 遍完成')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('quick') is True and o.get('step') == 2 and 'streamErr=' in o.get('info', ''), 8, '快练第 2 步')
    check('快练自动推进：盲听 1 遍 → 第 2 / 3 步「同步朗读」（step=2，lap act=1）',
          ev.get('act') == 1 and st.get('stepNo') == 2 and 'stepNo=2/3 stepName=同步朗读' in st.get('info', ''), 'info=%s ev=%s' % (st.get('info'), ev))
    shots.append(shot('45_quick_step2.png'))
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'lap' and o.get('step') == 2 and o.get('quick') is True, 15, '快练同步朗读 1 遍完成')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('quick') is True and o.get('step') == 6
                    and o.get('playing') is False and 'streamErr=' in o.get('info', ''), 8, '快练第 3 步')
    check('同步朗读 1 遍 → 第 3 / 3 步「录音对比」确认步（等待 OK 开始录音）',
          ev.get('act') == 1 and st.get('stepNo') == 3 and 'stepNo=3/3 stepName=录音对比' in st.get('info', '') and st.get('fl') == '开始录音',
          'info=%s fl=%s ev=%s' % (st.get('info'), st.get('fl'), ev))
    shots.append(shot('46_quick_step3.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev_rs = wait_evt(log, n0, lambda o: o.get('evt') == 'rec_start' and o.get('purpose') == 'record' and o.get('step') == 6, 5, '快练录音开始')
    check('快练第 3 步 OK 开始录音（rec_start purpose=record）', ev_rs.get('purpose') == 'record', ev_rs)
    time.sleep(2.2)
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev_done = wait_evt(log, n0, lambda o: o.get('evt') == 'rec_done', 8, '快练 rec_done')
    ev_score = wait_evt(log, n0, lambda o: o.get('evt') == 'score', 5, '快练 score')
    st = wait_state(log, n0, lambda o: o.get('page') == 'compare' and 'quick=' in o.get('info', ''), 6, '快练评分页')
    check('快练录音结束 → 本地评分（quick=true）→ 自动进入评分页',
          ev_score.get('quick') is True and 'quick=1' in st.get('info', '') and st.get('page') == 'compare',
          'valid=%s total=%s quick=%s' % (ev_score.get('valid'), ev_score.get('total'), ev_score.get('quick')))
    facts['快练评分'] = {'rec_done': ev_done, 'score': ev_score}
    if ev_score.get('valid'):
        stb = cur(log, lambda o: o.get('page') == 'compare' and o.get('baseN') == baseN_before + 1, 4, 0.3, '基线采样（有效录音）')
        check('有效跟读录音自动采样基线（baseN +1，记录 wpm 与停顿次数）',
              ev_score.get('baseline') is True and ev_score.get('baselines') == baseN_before + 1,
              'baseline=%s baselines=%s baseWpm=%s basePauses=%s' % (ev_score.get('baseline'), ev_score.get('baselines'), stb.get('baseWpm'), stb.get('basePauses')))
        facts['基线采样'] = {'valid': True, 'baseN': stb.get('baseN'), 'baseWpm': stb.get('baseWpm'), 'basePauses': stb.get('basePauses')}
    else:
        stb = st
        check('本机麦克风未检测到有效人声（valid=false）：不编造基线（baseline=false，baseN 保持 %s）' % baseN_before,
              ev_score.get('baseline') is False and ev_score.get('baselines') == baseN_before and stb.get('baseN') == baseN_before,
              'valid=%s baseline=%s baseN=%s baselines=%s' % (ev_score.get('valid'), ev_score.get('baseline'), stb.get('baseN'), ev_score.get('baselines')))
        facts['基线采样'] = {'valid': False, 'baseN': stb.get('baseN'), 'note': '本机麦克风录音未检测到有效人声，基线未采样（如实记录，不编造）'}
    st = cur(log, lambda o: o.get('page') == 'compare' and 'quick=' in o.get('info', ''), 3, 0.25, '评分页就绪')
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    st = cur(log, lambda o: o.get('page') == 'compare' and o.get('fa') == 'cmpDone', 3, 0.22, '→ 完成')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'summary' and 'reviewed=' in o.get('info', ''), 5, '快练闭环 → 小节小结')
    check('快练完成 → 评分页「完成」→ 小节小结（已加入复习 1 项，已完成 2 节）', 'reviewed=1' in st.get('info', '') and 'done=2' in st.get('info', ''), st.get('info'))
    shots.append(shot('47_summary_after_quick.png'))

    # ---------- 9.4 今日复习队列：原声带读 / 记住了 / 忘了 / 4 轮掌握移出 ----------
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    key('KEYCODE_DPAD_RIGHT', wait=0.25)
    st = cur(log, lambda o: o.get('page') == 'summary' and o.get('fa') == 'reviewOpen', 3, 0.22, '小结 → 今日复习按钮')
    check('小节小结「今日复习」按钮可达（→→ 从下一节经回首页到今日复习）', st.get('fa') == 'reviewOpen' and '今日复习' in st.get('fl', ''), 'fl=%s' % st.get('fl'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'review' and 'items=' in o.get('info', ''), 5, '进入今日复习页')
    rv_na = st.get('na', [])
    check('复习页：1 项待复习（今日加入 · 明天到期 due=0 · 第 1 轮间隔 1 天）+ 回首页',
          rv_na == ['reviewPlay', 'reviewKnow', 'reviewForgot', 'reviewBack'] and 'items=1 due=0 shown=1 stage0=1 firstDue=1 firstStage=0' in st.get('info', '')
          and st.get('fa') == 'reviewPlay' and st.get('foc') == 0, 'na=%s info=%s fa=%s' % (rv_na, st.get('info'), st.get('fa')))
    shots.append(shot('48_review_item.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev_rp = wait_evt(log, n0, lambda o: o.get('evt') == 'review_play', 25, 'review_play（原声带读）')
    check('「原声带读」在线播放词块原句（review_play：vid/startMs/durMs/text）',
          ev_rp.get('durMs', 0) > 0 and ev_rp.get('startMs', -1) >= 0 and bool(ev_rp.get('vid')) and bool(ev_rp.get('text', '').strip()), ev_rp)
    rev_text = ev_rp.get('text', '')
    key('KEYCODE_DPAD_RIGHT', wait=0.26)
    st = cur(log, lambda o: o.get('page') == 'review' and o.get('fa') == 'reviewKnow', 3, 0.22, '焦点 → 记住了')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'review_know', 5, 'review_know 1')
    st = wait_state(log, n0, lambda o: o.get('page') == 'review' and 'firstStage=1' in o.get('info', ''), 4, '记住了 → 第 2 轮 3 天后')
    check('「记住了」：+1 档 → 第 2 轮 · 间隔 3 天（firstDue=3 firstStage=1，仍在队列）',
          ev.get('mastered') is False and ev.get('left') == 1 and ev.get('text') == rev_text
          and 'firstDue=3 firstStage=1' in st.get('info', '') and st.get('reviewN') == 1 and st.get('reviewDue') == 0, '%s ev=%s' % (st.get('info'), ev))
    key('KEYCODE_DPAD_RIGHT', wait=0.26)
    st = cur(log, lambda o: o.get('page') == 'review' and o.get('fa') == 'reviewForgot', 3, 0.22, '焦点 → 忘了')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'review_forgot', 5, 'review_forgot')
    st = wait_state(log, n0, lambda o: o.get('page') == 'review' and 'firstStage=0' in o.get('info', '') and 'firstDue=0' in o.get('info', '') and o.get('reviewDue') == 1, 4, '忘了 → 回到今天')
    check('「忘了」：回到今天到期（firstDue=0 firstStage=0 · 今日到期 1 项）',
          ev.get('text') == rev_text and isinstance(ev.get('due'), int) and st.get('reviewDue') == 1 and 'items=1 due=1' in st.get('info', ''), '%s ev=%s' % (st.get('info'), ev))
    key('KEYCODE_DPAD_LEFT', wait=0.26)
    cur(log, lambda o: o.get('page') == 'review' and o.get('fa') == 'reviewKnow', 3, 0.22, '← 记住了')
    prog = []
    for k in range(1, 5):
        n0 = log.mark()
        key('KEYCODE_DPAD_CENTER')
        ev = wait_evt(log, n0, lambda o: o.get('evt') == 'review_know', 5, 'review_know #%d' % k)
        prog.append((ev.get('mastered'), ev.get('left')))
        if k < 4:
            due, stage = [None, 3, 7, 15][k], k
            st = wait_state(log, n0, lambda o: o.get('page') == 'review' and ('firstStage=%d' % stage) in o.get('info', '') and ('firstDue=%d' % due) in o.get('info', ''), 4, '复习推进 k=%d' % k)
        else:
            st = wait_state(log, n0, lambda o: o.get('page') == 'review' and o.get('reviewN') == 0 and 'items=0' in o.get('info', ''), 4, '复习掌握移出')
    check('连续「记住了」按 1 → 3 → 7 → 15 天推进，第 4 轮掌握后移出队列',
          prog == [(False, 1), (False, 1), (False, 1), (True, 0)], prog)
    check('掌握移出后复习页空态：na=[reviewBack] · 焦点回到「回首页」· items=0 firstStage=-1',
          st.get('na') == ['reviewBack'] and st.get('fa') == 'reviewBack' and 'items=0 due=0 shown=0 stage0=0 firstDue=0 firstStage=-1' in st.get('info', ''),
          'na=%s fa=%s info=%s' % (st.get('na'), st.get('fa'), st.get('info')))
    shots.append(shot('49_review_empty.png'))
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('n', 0) >= 7, 4, '复习页空态 OK 回首页')
    check('回首页：今日复习卡片同步为 0 项（reviewN=0 reviewDue=0）', st.get('reviewN') == 0 and st.get('reviewDue') == 0 and 'reviewN=0' in st.get('info', ''), st.get('info'))

    # ---------- 9.5 快练后切回完整七步法 ----------
    n0 = log.mark()
    key('KEYCODE_5')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('quick') is True and o.get('stepTotal') == 3
                    and o.get('step') == 6 and 'streamErr=' in o.get('info', ''), 8, '再进跟读主屏（快练状态保留）')
    check('离开小结再进跟读主屏：快练状态保留（quick=true · 第 3/3 步 录音对比）', 'stepNo=3/3 stepName=录音对比' in st.get('info', ''), st.get('info'))
    open_menu_to(log, 5, '快练 3 步')
    n0 = log.mark()
    key('KEYCODE_DPAD_CENTER')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'quick_toggle' and o.get('quick') is False, 5, 'quick_toggle 关闭')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('quick') is False and o.get('stepTotal') == 7
                    and o.get('step') == 0 and 'streamErr=' in o.get('info', ''), 6, '切回七步法')
    check('更多 →「快练 3 步」再按一次切回完整七步法（quick=false · 7 步 · 从第 1 步盲听开始）',
          ev.get('quick') is False and st.get('stepNo') == 1 and 'stepNo=1/7 stepName=盲听' in st.get('info', ''), 'info=%s ev=%s' % (st.get('info'), ev))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('page') == 'section' and o.get('n', 0) >= 6, 4, '返回小节句子清单')
    n0 = log.mark()
    key('KEYCODE_1')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '回首页')

    # ---------- 9.6 语音新指令（MEDIA_PLAY_FROM_SEARCH 系统意图） ----------
    def send_voice_intent(q):
        adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity', '-a', 'android.media.action.MEDIA_PLAY_FROM_SEARCH', '--es', 'query', q)

    n0 = log.mark()
    send_voice_intent('泛听模式')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'listen' and o.get('ok') is True, 8, '语音：泛听模式')
    wait_evt(log, n0, lambda o: o.get('evt') == 'listen_play', 25, '语音泛听 → listen_play')
    st = cur(log, lambda o: o.get('page') == 'listen' and o.get('listenOn') is True and o.get('modal') == '', 4, 0.3, '语音泛听页播放中')
    check('系统语音意图「泛听模式」→ 直接进入泛听页连续播放（浮层已关闭）',
          'on=true' in st.get('info', '') and st.get('modal') == '', 'cmd=%s info=%s' % (ev.get('cmd'), st.get('info')))
    n0 = log.mark()
    key('KEYCODE_BACK')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 5, '离开泛听回首页')

    n0 = log.mark()
    send_voice_intent('快练')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'quick' and o.get('ok') is True, 8, '语音：快练')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('quick') is True and o.get('stepTotal') == 3
                    and 'streamErr=' in o.get('info', ''), 10, '语音快练开启')
    check('系统语音意图「快练」→ 从首页直接进入跟读主屏并开启快练 3 步（quick=true）',
          st.get('quick') is True and st.get('foc') == 1 and st.get('fa') == 'primary', 'info=%s' % st.get('info'))
    n0 = log.mark()
    send_voice_intent('快练')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'quick' and o.get('ok') is True, 8, '语音：快练（再发一次切回）')
    st = wait_state(log, n0, lambda o: o.get('page') == 'practice' and o.get('quick') is False and o.get('stepTotal') == 7, 6, '语音快练切回七步法')
    check('再说一次「快练」→ 在跟读主屏切回七步法（quick=false · 7 步）', st.get('quick') is False and st.get('stepTotal') == 7, st.get('info'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    wait_state(log, n0, lambda o: o.get('page') == 'section' and o.get('n', 0) >= 6, 4, '返回句子清单')
    n0 = log.mark()
    key('KEYCODE_1')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '回首页')

    n0 = log.mark()
    send_voice_intent('开始复习')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'review' and o.get('ok') is True, 8, '语音：开始复习')
    st = wait_state(log, n0, lambda o: o.get('page') == 'review' and 'items=0' in o.get('info', ''), 6, '语音开始复习 → 复习页空态')
    check('系统语音意图「开始复习」→ 直接进入今日复习页（队列已清空，显示空态）',
          st.get('page') == 'review' and st.get('na') == ['reviewBack'], 'na=%s info=%s' % (st.get('na'), st.get('info')))
    n0 = log.mark()
    key('KEYCODE_BACK')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '返回首页')

    n0 = log.mark()
    send_voice_intent('听力自测')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'level' and o.get('ok') is True, 8, '语音：听力自测')
    st = wait_state(log, n0, lambda o: o.get('page') == 'level' and o.get('userLevel') == 2, 6, '语音听力自测 → 定级页')
    check('系统语音意图「听力自测」→ 打开 3 句自测定级页（当前档位 = 精练档）',
          st.get('page') == 'level' and '精练档' in st.get('fl', '') and st.get('foc') == 1, 'fl=%s foc=%s' % (st.get('fl'), st.get('foc')))
    n0 = log.mark()
    key('KEYCODE_BACK')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '返回首页')

    n0 = log.mark()
    send_voice_intent('8周计划')
    ev = wait_evt(log, n0, lambda o: o.get('evt') == 'voice_action' and o.get('cmd') == 'plan' and o.get('ok') is True, 8, '语音：8周计划')
    st = wait_state(log, n0, lambda o: o.get('page') == 'stats' and 'focusSec=' in o.get('info', ''), 6, '语音 8 周计划 → 学习记录页')
    info_s = st.get('info', '')
    m = re.search(r'focusSec=(\d+) doneSecs=(\d+) streak=(\d+) wk=(\d+) planWeek=(\d+) reviewN=(\d+) reviewDue=(\d+) baseN=(\d+) baseWpm=(\d+) basePauses=(\d+) prevWpm=(\d+)', info_s)
    ok_plan = bool(m) and int(m.group(2)) == 2 and int(m.group(4)) == 1 and int(m.group(5)) == 1 and int(m.group(6)) == 0 and int(m.group(7)) == 0
    check('系统语音意图「8 周计划」→ 学习记录页（第 1 / 8 周 · 本周打卡 1 / 4 次 · 基线采样与对比卡）',
          ok_plan and st.get('na') == ['reviewOpen'], info_s)
    facts['学习记录（v1.2.0）'] = info_s
    shots.append(shot('50_stats_plan.png'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '返回首页')

    # ---------- 9.7 深链：listen / level / review ----------
    n0 = log.mark()
    adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'shadowingtv://listen')
    ev_dl = wait_evt(log, n0, lambda o: o.get('evt') == 'deeplink' and 'listen' in o.get('uri', ''), 5, '深链 listen')
    wait_evt(log, n0, lambda o: o.get('evt') == 'listen_play', 25, '深链 listen → listen_play')
    st = cur(log, lambda o: o.get('page') == 'listen' and o.get('listenOn') is True, 4, 0.3, '深链 → 泛听播放')
    check('深链 shadowingtv://listen → 进入泛听页并自动播放', st.get('page') == 'listen' and st.get('listenOn') is True, st.get('info'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 5, '离开泛听回首页')

    n0 = log.mark()
    adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'shadowingtv://level')
    st = wait_state(log, n0, lambda o: o.get('page') == 'level' and o.get('userLevel') == 2, 8, '深链 level')
    wait_evt(log, n0, lambda o: o.get('evt') == 'deeplink' and 'level' in o.get('uri', ''), 4, '深链 level 事件')
    check('深链 shadowingtv://level → 听力自测定级页（保留档位与默认焦点）',
          st.get('page') == 'level' and st.get('foc') == 1, 'foc=%s fl=%s' % (st.get('foc'), st.get('fl')))
    n0 = log.mark()
    key('KEYCODE_BACK')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '返回首页')

    n0 = log.mark()
    adb('shell', 'am', 'start', '-a', 'android.intent.action.VIEW', '-d', 'shadowingtv://review')
    st = wait_state(log, n0, lambda o: o.get('page') == 'review' and 'items=' in o.get('info', ''), 8, '深链 review')
    wait_evt(log, n0, lambda o: o.get('evt') == 'deeplink' and 'review' in o.get('uri', ''), 4, '深链 review 事件')
    check('深链 shadowingtv://review → 今日复习页（队列已清空显示空态）', st.get('na') == ['reviewBack'] and 'items=0' in st.get('info', ''), st.get('info'))
    n0 = log.mark()
    key('KEYCODE_BACK')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '返回首页')

    # 重启持久化
    n0 = log.mark()
    key('KEYCODE_9')
    st = wait_state(log, n0, lambda o: o.get('page') == 'stats' and 'focusSec=' in o.get('info', ''), 5, '重启前学习记录')
    mb = re.search(r'focusSec=(\d+)', st.get('info', ''))
    F_pre = int(mb.group(1)) if mb else 0
    mb2 = re.search(r'baseN=(\d+)', st.get('info', ''))
    baseN_pre = int(mb2.group(1)) if mb2 else 0
    n0 = log.mark()
    key('KEYCODE_1')
    wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('fa') == 'resume', 4, '重启前回首页')
    adb('shell', 'am', 'force-stop', 'com.fubao.shadow')
    time.sleep(0.6)
    n0 = log.mark()
    adb('shell', 'am', 'start', '-n', 'com.fubao.shadow/.MainActivity')
    st = wait_state(log, n0, lambda o: o.get('page') == 'home' and o.get('n', 0) >= 7 and o.get('loading') == 0, 15, '重启后首页就绪')
    check('重启后复读预设仍为 3/3/3/3 = 12 遍', st.get('loops') == '3,3,3,3' and st.get('total') == 12, '%s = %s' % (st.get('loops'), st.get('total')))
    check('重启后生词本 / 完成小节保留', 'vocab=1' in st.get('info', '') and 'done=2' in st.get('info', ''), st.get('info'))
    check('重启后新状态保留：档位精练档（userLevel=2）· 七步法（非快练）· 复习队列 0 项 · 8 周计划',
          st.get('userLevel') == 2 and 'level=2' in st.get('info', '') and st.get('quick') is False and st.get('stepTotal') == 7
          and st.get('reviewN') == 0 and 'planWeek=1' in st.get('info', '') and 'wk=1/4' in st.get('info', ''), st.get('info'))
    check('重启后基线采样次数一致（baseN=%d）' % baseN_pre, st.get('baseN') == baseN_pre, 'baseN=%s' % st.get('baseN'))
    st = cur(log, lambda o: o.get('page') == 'home' and o.get('llm') is True and o.get('llmModel') == 'mock-shadow-tutor', 8, 0.25, '重启后 /api/health：LLM 已配置')
    check('重启后重新拉取 /api/health：LLM 已配置（mock-shadow-tutor）', st.get('llm') is True and st.get('llmModel') == 'mock-shadow-tutor', 'llm=%s model=%s' % (st.get('llm'), st.get('llmModel')))
    shots.append(shot('51_restart_home.png'))
    n0 = log.mark()
    key('KEYCODE_2')
    st = wait_state(log, n0, lambda o: o.get('page') == 'shelf' and f'count={REFINED_N} hidden={REFINED_H}' in o.get('info', ''), 6, '重启后语料册档位过滤')
    check(f'重启后语料册按精练档隐藏 B2（显示 {REFINED_N} / 隐藏 {REFINED_H} · shelfAll=false）', f'count={REFINED_N} hidden={REFINED_H}' in st.get('info', '') and st.get('shelfAll') is False, st.get('info'))
    n0 = log.mark()
    key('KEYCODE_9')
    st = wait_state(log, n0, lambda o: o.get('page') == 'stats' and 'focusSec=' in o.get('info', ''), 5, '重启后学习记录')
    m = re.search(r'focusSec=(\d+)', st.get('info', ''))
    F_post = int(m.group(1)) if m else -1
    check('重启后学习记录保留：专注秒数 %d → %d · 完成 2 节 · 复习 0 项' % (F_pre, F_post),
          F_post == F_pre and 'doneSecs=2' in st.get('info', '') and 'reviewN=0' in st.get('info', ''), st.get('info'))
    n0 = log.mark()
    key('KEYCODE_1')
    wait_state(log, n0, lambda o: o.get('page') == 'home', 4, '回首页')

    # ================================================================ 汇总
    passed = sum(1 for r in results if r['ok'])
    total = len(results)
    print('\n================ 结果：%d / %d 通过 ================' % (passed, total))
    with open(os.path.join(OUT, 'report.json'), 'w', encoding='utf-8') as f:
        json.dump({'time': time.strftime('%Y-%m-%d %H:%M:%S'), 'serial': SERIAL, 'passed': passed, 'total': total,
                   'results': results, 'facts': facts, 'shots': shots}, f, ensure_ascii=False, indent=2)
    with open(os.path.join(OUT, 'summary.txt'), 'w', encoding='utf-8') as f:
        f.write('Parrot Shadowing TV v1.4.0 实机 e2e · %s · %d/%d 通过\n' % (time.strftime('%Y-%m-%d %H:%M:%S'), passed, total))
        for r in results:
            f.write(('PASS ' if r['ok'] else 'FAIL ') + r['name'] + ('  · ' + r['detail'] if r['detail'] else '') + '\n')
    print('报告：', os.path.join(OUT, 'report.json'))
    return 0 if passed == total else 1


if __name__ == '__main__':
    sys.exit(main())
