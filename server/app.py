#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""鹦鹉跟读 TV · 在线数据与取流服务（C 在线形态的服务端）。

职责（客户端不携带任何语料 / 音频本地文件，全部在运行时向本服务请求）：
  GET /api/health           服务与在线抓取进度
  GET /api/catalog          在线语料册：32 个真实 YouTube 视频（14 频道 / 14 主题）的元数据 + 小节摘要（不含句子正文）
  GET /api/video/<videoId>  单个视频的全文：小节 → 句子 → 词级时间轴 / 音变 / 语块
  GET /api/stream/<videoId> 在线取流：触发服务端内存缓冲拉流（yt-dlp 管道），返回播放代理地址
  GET /api/audio/<videoId>  音频流代理（支持 Range）：服务端把内存缓冲的音频按字节区间发给电视，不落地文件
  POST /api/ai              LLM 解析代理（配置服务端 LLM_BASE_URL / LLM_API_KEY 后启用；Key 不下发客户端、不写日志）

数据抓取复用 tools/fetch_youtube_corpus.py（yt-dlp 抓人工 CC + 自动字幕，按词对齐时间轴并切小节）。
启动后在后台线程向 YouTube 在线抓取；字幕缓存仅存在于服务端（--cache），客户端不做本地持久化。
"""
import argparse
import importlib.util
import json
import os
import re
import subprocess
import sys
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone, timedelta
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = os.path.dirname(os.path.abspath(__file__))
TV_ROOT = os.path.dirname(HERE)
FETCH_PY = os.path.join(TV_ROOT, 'tools', 'fetch_youtube_corpus.py')

_spec = importlib.util.spec_from_file_location('fetch_youtube_corpus', FETCH_PY)
F = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(F)

SERVER_VERSION = '1.4.0'
TZ_CN = timezone(timedelta(hours=8))

# LLM 代理配置（只从服务端环境变量 / 启动参数读取；API Key 绝不下发客户端、不写日志）
LLM = {
    'base': os.environ.get('LLM_BASE_URL', '').strip().rstrip('/'),
    'key': os.environ.get('LLM_API_KEY', '').strip(),
    'model': (os.environ.get('LLM_MODEL', '').strip() or 'gpt-4o-mini'),
}


def llm_status():
    """健康检查里暴露的 LLM 状态：只给是否配置 / 模型 / 上游主机，不含 Key。"""
    base = LLM.get('base', '')
    host = urllib.parse.urlparse(base).netloc if base else ''
    return {
        'configured': bool(base and LLM.get('key')),
        'model': LLM.get('model', ''),
        'endpointHost': host,
        'note': 'API Key 仅保存在服务端环境变量，不下发客户端、不写日志；未配置时客户端回退本地模板',
    }


SYSTEM_PROMPT = ('你是鹦鹉跟读 TV 的英语讲解助手。请用简体中文、口语化、克制；严格按用户要求的分点数分点回答，'
                 '每点以 ①②③… 开头；不评分、不排名、不编造词源。')


def llm_complete(prompt, kind, timeout=25):
    """调用 OpenAI 兼容的 /chat/completions；返回 (text, ms, model, usage)。异常由调用方处理。"""
    cfg = LLM
    url = cfg['base'].rstrip('/') + '/chat/completions'
    payload = {
        'model': cfg['model'],
        'messages': [
            {'role': 'system', 'content': SYSTEM_PROMPT},
            {'role': 'user', 'content': prompt},
        ],
        'temperature': 0.4,
        'max_tokens': 900,
    }
    data = json.dumps(payload, ensure_ascii=False).encode('utf-8')
    req = urllib.request.Request(url, data=data, method='POST', headers={
        'Content-Type': 'application/json',
        'Authorization': 'Bearer ' + cfg['key'],
        'Accept': 'application/json',
    })
    t0 = time.time()
    with urllib.request.urlopen(req, timeout=timeout) as r:
        raw = r.read().decode('utf-8', 'replace')
    ms = int((time.time() - t0) * 1000)
    try:
        obj = json.loads(raw)
    except Exception:
        raise RuntimeError('upstream returned non-JSON')
    if isinstance(obj, dict) and obj.get('error'):
        raise RuntimeError('upstream error: ' + str(obj.get('error'))[:160])
    try:
        text = obj['choices'][0]['message']['content']
    except Exception:
        raise RuntimeError('upstream response missing choices[0].message.content')
    if not isinstance(text, str):
        text = str(text)
    model = obj.get('model', cfg['model']) if isinstance(obj, dict) else cfg['model']
    usage = obj.get('usage') if isinstance(obj, dict) else None
    return text.strip(), ms, str(model), usage if isinstance(usage, dict) else {}

VIDEO_IDS = list(F.DEFAULT_VIDEOS)

STATE = {
    'ready': threading.Event(),
    'cache': '/tmp/shadowing_online_cache',
    'videos': {},          # id -> full video dict
    'errors': {},          # id -> error text
    'building': True,
    'started_at': time.time(),
    'stream_cache': {},    # vid -> {url, mime, expiresAt, resolvedAt, resolveMs, format}
}


def log(*a):
    print(time.strftime('[%H:%M:%S]'), *a, flush=True)


CORPUS_JSON = os.path.join(TV_ROOT, 'data', 'youtube_corpus.json')
_CORPUS_FALLBACK = None


def corpus_fallback(vid):
    """仅自动字幕（无人工 CC）课程的兜底：取 sync_parroto_corpus.py 已装配好的同流水线语料。"""
    global _CORPUS_FALLBACK
    if _CORPUS_FALLBACK is None:
        try:
            with open(CORPUS_JSON, 'r', encoding='utf-8') as f:
                _CORPUS_FALLBACK = {v['id']: v for v in json.load(f)['videos']}
        except Exception as e:  # noqa
            log('预装配语料兜底不可用：', e)
            _CORPUS_FALLBACK = {}
    return _CORPUS_FALLBACK.get(vid)


# ---------------------------------------------------------------- 在线抓取与装配

def warm_up(cache_dir):
    """后台线程：yt-dlp 在线抓字幕/元数据 → 逐视频装配（与 fetch_youtube_corpus.py 同流水线）。"""
    os.makedirs(cache_dir, exist_ok=True)
    try:
        missing = []
        for vid in VIDEO_IDS:
            has_meta = os.path.exists(os.path.join(cache_dir, vid + '.meta.json')) or os.path.exists(os.path.join(cache_dir, vid + '.info.json'))
            has_cc = F.human_sub_path(cache_dir, vid) is not None
            if not (has_meta and has_cc):
                missing.append(vid)
        if missing:
            log('在线抓取字幕/元数据：%d 个视频（%s）' % (len(missing), ', '.join(missing)))
            t0 = time.time()
            try:
                F.download(cache_dir, missing, refresh=False)
            except Exception as e:  # noqa
                log('download 异常：', e)
            log('在线抓取完成 %.1fs' % (time.time() - t0))
        for vid in VIDEO_IDS:
            try:
                meta_p = os.path.join(cache_dir, vid + '.meta.json')
                info_p = os.path.join(cache_dir, vid + '.info.json')
                if os.path.exists(meta_p):
                    slim = F.load_json(meta_p)
                elif os.path.exists(info_p):
                    meta = F.load_json(info_p)
                    slim = {k: meta.get(k) for k in ('id', 'title', 'channel', 'uploader', 'duration', 'view_count',
                                                     'upload_date', 'thumbnail', 'description', 'categories', 'tags',
                                                     'chapters', 'language')}
                else:
                    raise RuntimeError('缺少元数据')
                hp = F.human_sub_path(cache_dir, vid)
                if not hp:
                    v0 = corpus_fallback(vid)
                    if v0:
                        v0 = dict(v0)
                        v0['onlineAt'] = datetime.now(TZ_CN).isoformat(timespec='seconds')
                        STATE['videos'][vid] = v0
                        log('[ready-asr] %s 仅自动字幕（预装配语料兜底）· 句 %d 节 %d' % (vid, v0['totalSentences'], v0['totalSections']))
                        continue
                    raise RuntimeError('缺少英文字幕')
                human = F.read_human_events(hp)
                asr = F.read_asr_words(os.path.join(cache_dir, vid + '.en-orig.json3'))
                v = F.build_video(vid, slim, human, asr, max_preview_sections=3)
                if not v:
                    raise RuntimeError('字幕解析后无有效句子')
                v['onlineAt'] = datetime.now(TZ_CN).isoformat(timespec='seconds')
                STATE['videos'][vid] = v
                log('[ready] %s %s %s wpm | %s | 句 %d 节 %d' % (vid, v['level'], v['wpm'], v['title'][:44], v['totalSentences'], len(v['sections'])))
            except Exception as e:  # noqa
                STATE['errors'][vid] = str(e)
                log('[error] %s: %s' % (vid, e))
    finally:
        STATE['building'] = False
        STATE['ready'].set()
        log('在线语料就绪：%d / %d' % (len(STATE['videos']), len(VIDEO_IDS)))


# ---------------------------------------------------------------- 在线取流

MEDIA = {}             # vid -> 内存会话 {buf: bytearray, done, err, total, cond, ...}
MEDIA_LOCK = threading.Lock()
MEDIA_ORDER = []       # LRU 顺序
MEDIA_MAX = 3          # 内存里最多保留 3 个视频的音频（约 3 × 19 MB）
MEDIA_MAX_BYTES = 64 * 1024 * 1024


def ensure_media(vid):
    """确保 vid 的在线音频正在/已经拉入服务端内存缓冲（yt-dlp 管道 → bytearray，不写磁盘文件）。"""
    with MEDIA_LOCK:
        s = MEDIA.get(vid)
        if s is not None and not s['err']:
            if vid in MEDIA_ORDER:
                MEDIA_ORDER.remove(vid)
            MEDIA_ORDER.append(vid)
            return s
        s = {'buf': bytearray(), 'done': False, 'err': None, 'total': 0,
             'cond': threading.Condition(), 'startedAt': time.time(), 'updatedAt': time.time(),
             'downloadMs': -1, 'hits': 0, 'bytesLogged': 0}
        MEDIA[vid] = s
        MEDIA_ORDER.append(vid)
        # LRU 淘汰已完成且非当前的旧会话
        for old in list(MEDIA_ORDER):
            if len(MEDIA_ORDER) <= MEDIA_MAX:
                break
            o = MEDIA.get(old)
            if old != vid and o is not None and o['done']:
                MEDIA_ORDER.remove(old)
                MEDIA.pop(old, None)
                log('[media] 内存淘汰 %s（保留最近 %d 个）' % (old, MEDIA_MAX))
    threading.Thread(target=_download_media, args=(vid, s), daemon=True, name='media-' + vid).start()
    return s


def _download_media(vid, sess):
    """把在线音频拉入服务端内存缓冲；YouTube 偶发 403（短时抖动）时逐步拉长间隔重试（最多 6 次）。"""
    cmd = ['yt-dlp', '--no-warnings', '--no-playlist', '--quiet', '--no-progress',
           '-f', 'bestaudio[ext=m4a]/bestaudio/best', '-o', '-',
           'https://www.youtube.com/watch?v=' + vid]
    last_err = ''
    total_ms = 0
    backoff = (0.4, 0.8, 1.2, 1.8, 2.5)
    for attempt in range(6):
        t0 = time.time()
        rc = -1
        try:
            p = subprocess.Popen(cmd, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
            err_lines = []

            def _drain():
                try:
                    for ln in p.stderr:
                        err_lines.append(ln.decode('utf-8', 'replace'))
                        del err_lines[:-8]
                except Exception:
                    pass
            threading.Thread(target=_drain, daemon=True).start()
            buf = sess['buf']
            while True:
                chunk = p.stdout.read(65536)
                if not chunk:
                    break
                with sess['cond']:
                    buf.extend(chunk)
                    sess['updatedAt'] = time.time()
                    sess['cond'].notify_all()
                if len(buf) > MEDIA_MAX_BYTES:
                    p.kill()
                    raise RuntimeError('音频超过内存上限')
            rc = p.wait(timeout=30)
            total_ms += int((time.time() - t0) * 1000)
            if rc == 0 and len(buf) > 0:
                with sess['cond']:
                    sess['total'] = len(buf)
                    sess['done'] = True
                    sess['downloadMs'] = total_ms
                    sess['err'] = None
                    sess['attempts'] = attempt + 1
                    sess['cond'].notify_all()
                log('[media] %s 拉流完成 %d KB 用时 %dms 尝试 %d 次' % (vid, len(buf) // 1024, total_ms, attempt + 1))
                return
            last_err = 'rc=%d %s' % (rc, ' | '.join(x.strip() for x in err_lines[-3:])[:240])
        except Exception as e:  # noqa
            last_err = repr(e)[:200]
        log('[media] %s 拉流失败（第 %d 次）：%s' % (vid, attempt + 1, last_err))
        with sess['cond']:
            if sess['buf']:
                sess['buf'] = bytearray()
        time.sleep(backoff[min(attempt, len(backoff) - 1)])
    with sess['cond']:
        sess['err'] = last_err or 'download failed'
        sess['total'] = 0
        sess['done'] = True
        sess['downloadMs'] = total_ms
        sess['cond'].notify_all()
    log('[media] %s 拉流最终失败：%s' % (vid, last_err))


def stream_info(vid):
    """在线取流入口：不解析直链给客户端，而是触发/复用服务端内存缓冲并返回代理地址。"""
    t0 = time.time()
    s = ensure_media(vid)
    ms = int((time.time() - t0) * 1000)
    now = time.time()
    return {
        'videoId': vid,
        'url': '/api/audio/' + vid,
        'proxy': '/api/audio/' + vid,
        'mime': 'audio/mp4',
        'format': 'm4a',
        'resolveMs': ms,
        'requestMs': ms,
        'resolvedAt': now,
        'expiresAt': int(now + 1200),
        'expiresInSec': 1200,
        'cached': bool(s['done']),
        'bufferKB': len(s['buf']) // 1024,
    }


# ---------------------------------------------------------------- HTTP

def lite_video(v):
    """语料册条目：保留全部元数据与小节摘要，去掉句子正文等重字段。"""
    lite = {k: v[k] for k in v if k not in ('sections', 'chapters', 'restSections')}
    lite['sections'] = [{k: s[k] for k in s if k != 'sentences'} for s in v['sections']]
    lite['restSections'] = [{k: s[k] for k in s if k != 'sentences'} for s in v.get('restSections', [])]
    return lite


class Handler(BaseHTTPRequestHandler):
    protocol_version = 'HTTP/1.1'
    server_version = 'ShadowOnline/' + SERVER_VERSION

    def log_message(self, fmt, *args):  # 默认 stderr 太吵；统一走 log()
        pass

    def _send(self, code, obj, ctype='application/json; charset=utf-8'):
        body = obj if isinstance(obj, bytes) else json.dumps(obj, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
        self.send_response(code)
        self.send_header('Content-Type', ctype)
        self.send_header('Content-Length', str(len(body)))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Access-Control-Allow-Origin', '*')
        self.end_headers()
        try:
            self.wfile.write(body)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def _serve_audio(self, vid):
        """音频流代理：等待内存缓冲就绪后按 Range 从内存发送（不落地文件、不再直连 googlevideo）。"""
        if vid not in VIDEO_IDS:
            self._send(404, {'error': 'unknown video', 'videoId': vid}); return 404
        rng = self.headers.get('Range')
        t0 = time.time()
        s = ensure_media(vid)
        with s['cond']:
            if not s['done']:
                s['cond'].wait_for(lambda: s['done'], timeout=45)
        wait_ms = int((time.time() - t0) * 1000)
        if s['err'] or not s['done']:
            log('[media] %s 缓冲未就绪 err=%r wait=%dms' % (vid, s['err'], wait_ms))
            self._send(502, {'error': 'media buffer not ready', 'detail': str(s['err'])})
            self.close_connection = True
            return 502
        with MEDIA_LOCK:
            s['hits'] += 1
            if vid in MEDIA_ORDER:
                MEDIA_ORDER.remove(vid)
            MEDIA_ORDER.append(vid)
        data = s['buf']
        total = len(data)
        start, end, status = 0, total - 1, 200
        if rng:
            m = re.match(r'bytes=(\d*)-(\d*)$', rng.strip())
            if m:
                ga, gb = m.group(1), m.group(2)
                if ga == '' and gb != '':
                    start = max(0, total - int(gb)); end = total - 1
                else:
                    start = int(ga) if ga else 0
                    end = int(gb) if gb else total - 1
                if start >= total or start > end or (gb != '' and end < start):
                    self.send_response(416)
                    self.send_header('Content-Range', 'bytes */%d' % total)
                    self.send_header('Content-Length', '0')
                    self.end_headers()
                    self.close_connection = True
                    log('[media] %s range=%r 416 total=%d wait=%dms' % (vid, rng, total, wait_ms))
                    return 416
                end = min(end, total - 1)
                status = 206
        n = end - start + 1
        log('[media] %s 请求 range=%r ua=%s → %d %d-%d/%d 缓冲等待 %dms (拉流用时 %dms)' % (
            vid, rng, (self.headers.get('User-Agent') or '')[:32], status, start, end, total, wait_ms, s['downloadMs']))
        self.send_response(status)
        self.send_header('Content-Type', 'audio/mp4')
        self.send_header('Content-Length', str(n))
        self.send_header('Accept-Ranges', 'bytes')
        if status == 206:
            self.send_header('Content-Range', 'bytes %d-%d/%d' % (start, end, total))
        self.send_header('Cache-Control', 'no-store')
        self.send_header('Access-Control-Allow-Origin', '*')
        self.end_headers()
        sent = 0
        try:
            pos = start
            while pos <= end:
                chunk = data[pos:pos + 65536]
                self.wfile.write(chunk)
                sent += len(chunk)
                pos += len(chunk)
            try:
                self.wfile.flush()
            except Exception:
                pass
            log('[media] %s 发送完成 %d KB（%d-%d）' % (vid, sent // 1024, start, end))
        except (BrokenPipeError, ConnectionResetError):
            log('[media] %s 客户端断开，已发送 %d KB' % (vid, sent // 1024))
        except Exception as e:  # noqa
            log('[media] %s 发送中断 %r（已发送 %d KB）' % (vid, e, sent // 1024))
        self.close_connection = True
        return status

    def do_GET(self):
        t0 = time.time()
        u = urllib.parse.urlparse(self.path)
        path = u.path.rstrip('/') or '/'
        code = 200
        try:
            if path == '/':
                self._send(200, {'service': 'shadowing-online', 'version': SERVER_VERSION,
                                 'endpoints': ['/api/health', '/api/catalog', '/api/video/<id>', '/api/stream/<id>', '/api/audio/<id>', 'POST /api/ai']})
            elif path == '/api/health':
                self._send(200, {
                    'ok': True, 'service': 'shadowing-online', 'version': SERVER_VERSION,
                    'ready': STATE['ready'].is_set() and not STATE['building'],
                    'building': STATE['building'], 'videosReady': len(STATE['videos']), 'videosTotal': len(VIDEO_IDS),
                    'errors': STATE['errors'], 'uptimeSec': int(time.time() - STATE['started_at']),
                    'serverTime': datetime.now(TZ_CN).isoformat(timespec='seconds'),
                    'llm': llm_status(),
                })
            elif path == '/api/catalog':
                if not STATE['ready'].is_set():
                    STATE['ready'].wait(timeout=120)
                if STATE['building']:
                    code = 503
                    self._send(503, {'error': 'building', 'videosReady': len(STATE['videos']), 'videosTotal': len(VIDEO_IDS)})
                else:
                    vids = [STATE['videos'][v] for v in VIDEO_IDS if v in STATE['videos']]
                    meta = {
                        'source': 'parroto.app 全站课程同步（25 主题 / 1712 门）· 可播课程取 YouTube 人工 CC 英文字幕；在线服务实时装配',
                        'fetchedAt': datetime.now(TZ_CN).isoformat(timespec='seconds'),
                        'tool': 'server/app.py + yt-dlp + tools/fetch_youtube_corpus.py + tools/sync_parroto_corpus.py',
                        'videoCount': len(vids),
                        'totalSentences': sum(v['totalSentences'] for v in vids),
                        'totalDurationSec': sum(v['durationSec'] for v in vids),
                        'totalPreviewSentences': sum(sum(s['sentenceCount'] for s in v['sections']) for v in vids),
                        'captions': '人工 CC 英文字幕（文本/标点/句窗）+ 自动字幕（词级时间戳）对齐；v1.4 整句切分：SBD 句界 + ASR 词级校准 + DP 最优分句',
                        'levelMethod': '启发式估算：语速 wpm + 长词占比 + 平均句长；非官方 CEFR 分级',
                        'usage': '家庭内部语言学习使用；不二次发布视频或字幕，不随客户端分发。',
                        'skipped': [[k, v] for k, v in STATE['errors'].items()],
                        'online': True,
                    }
                    self._send(200, {'meta': meta, 'videos': [lite_video(v) for v in vids]})
            elif path.startswith('/api/video/'):
                vid = path[len('/api/video/'):]
                if vid not in VIDEO_IDS:
                    code = 404; self._send(404, {'error': 'unknown video', 'videoId': vid})
                elif not STATE['ready'].is_set():
                    STATE['ready'].wait(timeout=120)
                elif vid not in STATE['videos']:
                    code = 503; self._send(503, {'error': 'video not ready', 'detail': STATE['errors'].get(vid, '')})
                else:
                    v = dict(STATE['videos'][vid])
                    v['servedAt'] = datetime.now(TZ_CN).isoformat(timespec='seconds')
                    self._send(200, v)
            elif path.startswith('/api/stream/'):
                vid = path[len('/api/stream/'):]
                if vid not in VIDEO_IDS:
                    code = 404; self._send(404, {'error': 'unknown video', 'videoId': vid})
                else:
                    self._send(200, stream_info(vid))
            elif path.startswith('/api/audio/'):
                vid = path[len('/api/audio/'):]
                code = self._serve_audio(vid)
            else:
                code = 404; self._send(404, {'error': 'not found'})
        except Exception as e:  # noqa
            code = 500
            log('ERROR', path, repr(e))
            self._send(500, {'error': str(e)[:300]})
        finally:
            log('%-34s %d %4dms' % (path[:34], code, (time.time() - t0) * 1000))

    def _read_json(self, limit=65536):
        try:
            n = int(self.headers.get('Content-Length') or 0)
        except ValueError:
            n = 0
        if n <= 0 or n > limit:
            return None
        try:
            return json.loads(self.rfile.read(n).decode('utf-8', 'replace'))
        except Exception:
            return None

    def do_POST(self):
        t0 = time.time()
        u = urllib.parse.urlparse(self.path)
        path = u.path.rstrip('/') or '/'
        code = 200
        try:
            if path == '/api/ai':
                body = self._read_json()
                if not isinstance(body, dict):
                    code = 400; self._send(400, {'ok': False, 'error': 'bad_json', 'detail': '请求体需为 JSON 对象（≤ 64KB）'})
                else:
                    kind = str(body.get('kind') or 'sent').strip().lower()
                    prompt = str(body.get('prompt') or '').strip()
                    if kind not in ('word', 'sent'):
                        code = 400; self._send(400, {'ok': False, 'error': 'bad_kind', 'detail': 'kind 需为 word 或 sent'})
                    elif not prompt:
                        code = 400; self._send(400, {'ok': False, 'error': 'empty_prompt', 'detail': 'prompt 不能为空'})
                    elif len(prompt) > 6000:
                        code = 413; self._send(413, {'ok': False, 'error': 'prompt_too_long', 'detail': 'prompt 超过 6000 字'})
                    elif not (LLM.get('base') and LLM.get('key')):
                        code = 503
                        self._send(503, {'ok': False, 'error': 'llm_not_configured',
                                         'detail': '服务端未配置 LLM_BASE_URL / LLM_API_KEY，客户端使用本地模板',
                                         'llm': llm_status()})
                    else:
                        try:
                            text, ms, model, usage = llm_complete(prompt, kind)
                            if not text:
                                raise RuntimeError('upstream returned empty content')
                            code = 200
                            self._send(200, {'ok': True, 'source': 'llm', 'kind': kind, 'model': model,
                                             'text': text, 'ms': ms, 'usage': usage, 'llmChars': len(text)})
                            log('[llm] %s ok model=%s chars=%d %dms' % (kind, model, len(text), ms))
                        except urllib.error.HTTPError as e:
                            code = 502
                            detail = 'upstream HTTP %s' % e.code
                            try:
                                detail += ' ' + e.read(200).decode('utf-8', 'replace')
                            except Exception:
                                pass
                            self._send(502, {'ok': False, 'error': 'llm_upstream_error', 'detail': detail[:260]})
                            log('[llm] %s 上游 HTTP %s (%dms)' % (kind, e.code, int((time.time() - t0) * 1000)))
                        except Exception as e:  # noqa
                            code = 502
                            detail = ('%s: %s' % (type(e).__name__, e))[:240]
                            self._send(502, {'ok': False, 'error': 'llm_upstream_error', 'detail': detail})
                            log('[llm] %s 调用失败 (%dms): %s' % (kind, int((time.time() - t0) * 1000), detail))
            else:
                code = 404; self._send(404, {'ok': False, 'error': 'not found'})
        except Exception as e:  # noqa
            code = 500
            log('ERROR POST', path, repr(e))
            try:
                self._send(500, {'ok': False, 'error': str(e)[:200]})
            except Exception:
                pass
        finally:
            log('POST %-29s %d %4dms' % (path[:29], code, (time.time() - t0) * 1000))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--host', default='0.0.0.0')
    ap.add_argument('--port', type=int, default=8765)
    ap.add_argument('--cache', default='/tmp/shadowing_online_cache')
    ap.add_argument('--no-warm', action='store_true', help='不预热（仅供离线调试）')
    ap.add_argument('--llm-base', default=None, help='OpenAI 兼容 API 基址（默认取环境变量 LLM_BASE_URL）')
    ap.add_argument('--llm-key', default=None, help='LLM API Key（默认取环境变量 LLM_API_KEY；不写日志）')
    ap.add_argument('--llm-model', default=None, help='LLM 模型名（默认取环境变量 LLM_MODEL）')
    args = ap.parse_args()
    STATE['cache'] = args.cache
    if args.llm_base is not None: LLM['base'] = args.llm_base.strip().rstrip('/')
    if args.llm_key is not None: LLM['key'] = args.llm_key.strip()
    if args.llm_model is not None: LLM['model'] = args.llm_model.strip() or LLM['model']
    if args.no_warm:
        STATE['building'] = False; STATE['ready'].set()
    else:
        threading.Thread(target=warm_up, args=(args.cache,), daemon=True).start()
    srv = ThreadingHTTPServer((args.host, args.port), Handler)
    srv.daemon_threads = True
    log('shadowing-online v%s listening on http://%s:%d (cache=%s, llm=%s model=%s)' % (
        SERVER_VERSION, args.host, args.port, args.cache,
        'configured' if (LLM['base'] and LLM['key']) else 'not-configured', LLM['model']))
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == '__main__':
    main()
