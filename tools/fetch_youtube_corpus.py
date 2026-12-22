#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
抓取真实 YouTube 语料（TED / TED-Ed 官方频道），产出句子级语料与词级时间轴。

流程：
  1. yt-dlp 下载 info.json（只取精简元数据，用完即删）、人工英文字幕 en.json3、自动字幕 en-orig.json3
  2. 人工字幕负责「准确的文本 + 标点 + 句子时间窗」；自动字幕（ASR）负责「词级时间戳」
  3. 用规范化词序列把两者对齐，得到每句每个词的相对时间（毫秒）
  4. 按真实时间切 30–90 秒 / 约 4–6 句的「小节」，逐节计算 wpm、长词占比并给易/难交替
  5. 按语速 + 长词占比 + 平均句长给 CEFR 启发式分级（非官方分级，明确写 basis）

用法：
  python3 tools/fetch_youtube_corpus.py --cache /tmp/ytcorpus --out data/youtube_corpus.json
  python3 tools/fetch_youtube_corpus.py --refresh          # 重新下载字幕
"""
import argparse, json, os, re, subprocess, sys, time, unicodedata
from datetime import datetime, timezone, timedelta

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)

# 真实 YouTube 在线语料（32 个视频，12+ 个来源，多主题 / 多难度；均带人工英文 CC）
DEFAULT_VIDEOS = [
    # --- TED / TED-Ed / TEDx（长演讲 + 动画短片）
    "iG9CE55wbtY",  # Do schools kill creativity? — Sir Ken Robinson (TED)
    "8KkKuTCFvzI",  # What Makes a Good Life? — Robert Waldinger (TED)
    "5MgBikgcWnY",  # The first 20 hours — how to learn anything (TEDx Talks)
    "H14bBuluwB8",  # Grit — Angela Lee Duckworth (TED)
    "c0KYU2j0TM4",  # The power of introverts — Susan Cain (TED)
    "iCvmsMzlF7o",  # The power of vulnerability — Brené Brown (TED)
    "MMmOLN5zBLY",  # The benefits of a bilingual brain (TED-Ed)
    "WuyPuH9ojCE",  # How stress affects your brain (TED-Ed)
    "5NubJ2ThK_U",  # What percentage of your brain do you use? (TED-Ed)
    "ZMSbDwpIyF4",  # The left brain vs. right brain myth (TED-Ed)
    # --- BBC Learning English（6 Minute English / Real Easy English / Office English）
    "Xeo5bOP7PFc",  # How to love winter (6 Minute English)
    "FjU9qyTZ_OU",  # Scared to speak English? (6 Minute English)
    "Y681hXWwhQY",  # The benefits of doing nothing (6 Minute English)
    "DsQMLrPdLf8",  # Why sitting is bad for health (6 Minute English)
    "YAsDeXcYyTg",  # Addicted to sugar (6 Minute English)
    "HHLfkHkUc14",  # Neil's difficult summer job in Canada (Real Easy English)
    "m2UD0-IC7iY",  # Meetings: Office English episode 2
    "bq6GBbh3uhU",  # How to talk about your daily routine (Easy English Conversations)
    # --- 日常对话 / 街头采访
    "OlyYE6USuO0",  # Easy English 29 - Talking about the future (Easy Languages)
    "KXwxTXzjyyk",  # English SPEAKING Practice: 8 Conversations for Daily Life (Vanessa)
    # --- 语法 / 词汇
    "vXp0ETWXbWo",  # THE CONDITIONALS 0,1,2 & 3 (English with Lucy)
    "ZWhtHcKaNNg",  # What is a GERUND? (mmmEnglish)
    "apBUEsF7mrw",  # Stop Making Mistakes with Relative Clauses (mmmEnglish)
    # --- 科学 / 自然
    "R-ES5NN5aMQ",  # 5 Unexplainable Mysteries Explained by Science (SciShow)
    "Hug0rfFC_L8",  # The Ultimate Conspiracy Debunker (Kurzgesagt)
    "TYPFenJQciw",  # The Most Complex Language in the World (Kurzgesagt)
    "4HGNqFdaD34",  # Sharks 101 (National Geographic)
    "k2kiyWu_XNc",  # Arctic Fox Love Story (National Geographic)
    # --- 语音 / 发音
    "qPTL5x0QW-Y",  # Phonetics - Vowels: Crash Course Linguistics #9
    # --- 影视 / 美食
    "PypDSyIRRSs",  # Hoppers | Official Trailer (Pixar)
    "fq7Q-dtIZeM",  # Gatto | Official Trailer (Pixar)
    "MysqcwTB4So",  # LA Food Truck Serves The Juiciest Tacos (Insider Food)
]

# 语料按 data/corpus_ids.json 的顺序加载（tools/sync_parroto_corpus.py 生成：原 32 精选在前 + parroto 同步课程在后）；
# 文件不存在时退回上面的 32 个内置列表。
_CURATED_VIDEOS = list(DEFAULT_VIDEOS)
_IDS_FILE = os.path.join(ROOT, "data", "corpus_ids.json")
if os.path.exists(_IDS_FILE):
    try:
        with open(_IDS_FILE, "r", encoding="utf-8") as _f:
            _ids = json.load(_f)
        if isinstance(_ids, list) and _ids:
            DEFAULT_VIDEOS = [str(x) for x in _ids]
    except Exception:
        DEFAULT_VIDEOS = list(_CURATED_VIDEOS)

# 每个视频的主题（中文，用于语料册筛选；未列出的走 TOPIC_RULES / 频道兜底）
VIDEO_TOPIC = {
    "iG9CE55wbtY": "教育学习", "8KkKuTCFvzI": "幸福与关系", "5MgBikgcWnY": "教育学习",
    "H14bBuluwB8": "教育学习", "c0KYU2j0TM4": "性格与情绪", "iCvmsMzlF7o": "性格与情绪",
    "MMmOLN5zBLY": "大脑与语言", "WuyPuH9ojCE": "大脑与语言", "5NubJ2ThK_U": "大脑与语言",
    "ZMSbDwpIyF4": "大脑与语言",
    "Xeo5bOP7PFc": "社会与生活", "FjU9qyTZ_OU": "社会与生活", "Y681hXWwhQY": "社会与生活",
    "DsQMLrPdLf8": "健康与生活", "YAsDeXcYyTg": "健康与生活", "HHLfkHkUc14": "日常对话",
    "m2UD0-IC7iY": "职场英语", "bq6GBbh3uhU": "日常对话",
    "OlyYE6USuO0": "日常对话", "KXwxTXzjyyk": "日常对话",
    "vXp0ETWXbWo": "语法与词汇", "ZWhtHcKaNNg": "语法与词汇", "apBUEsF7mrw": "语法与词汇",
    "R-ES5NN5aMQ": "科学与自然", "Hug0rfFC_L8": "科学与自然", "TYPFenJQciw": "科学与自然",
    "4HGNqFdaD34": "动物与自然", "k2kiyWu_XNc": "动物与自然",
    "qPTL5x0QW-Y": "发音与语音",
    "PypDSyIRRSs": "影视片段", "fq7Q-dtIZeM": "影视片段", "MysqcwTB4So": "美食文化",
}

# 频道兜底主题
CHANNEL_TOPIC = {
    "BBC Learning English": "社会与生活", "Easy Languages": "日常对话",
    "Speak English With Vanessa": "日常对话", "English with Lucy": "语法与词汇",
    "mmmEnglish": "语法与词汇", "SciShow": "科学与自然", "Kurzgesagt – In a Nutshell": "科学与自然",
    "CrashCourse": "发音与语音", "National Geographic": "动物与自然",
    "Pixar": "影视片段", "Insider Food": "美食文化",
}


def human_sub_path(cache, vid):
    """人工英文字幕路径：统一成 {vid}.en.json3（兼容 en-US / en-GB 等区域码）。"""
    target = os.path.join(cache, f"{vid}.en.json3")
    if os.path.exists(target):
        return target
    for code in ("en-US", "en-GB", "en-AU", "en-CA", "en-IN"):
        q = os.path.join(cache, f"{vid}.{code}.json3")
        if os.path.exists(q):
            try:
                os.replace(q, target)
                return target
            except OSError:
                return q
    return None


TOPIC_RULES = [
    (r"introvert|vulnerab|shame|emotion|personality|feel", "性格与情绪"),
    (r"brain|bilingual|language|stress|memory|sleep|neuro", "大脑与语言"),
    (r"good life|happiness|happy|relationship|longest study|love", "幸福与关系"),
    (r"school|educat|creativ|grit|learn anything|first 20 hours|perseveran", "教育学习"),
    (r"speak|listen|communicat|voice|conversation", "沟通表达"),
    (r"work|success|habit|motivat|productiv", "工作与成长"),
]

STOP_SHORT = {"a", "an", "the", "to", "of", "in", "on", "at", "for", "and", "or", "but", "is", "are", "was", "were", "be", "been", "it", "its", "this", "that", "with", "as", "by", "from", "we", "you", "i", "he", "she", "they", "so", "if", "not", "no", "do", "does", "did"}

ABBREV = {"mr", "mrs", "ms", "dr", "st", "vs", "etc", "jr", "sr", "u.s", "u.k", "a.m", "p.m", "e.g", "i.e", "no"}


# ---------------------------------------------------------------- 抓取
def download(cache, ids, refresh=False):
    os.makedirs(cache, exist_ok=True)
    missing = []
    for v in ids:
        has_meta = os.path.exists(os.path.join(cache, f"{v}.meta.json")) or os.path.exists(os.path.join(cache, f"{v}.info.json"))
        has_cc = human_sub_path(cache, v) is not None
        if refresh or not (has_meta and has_cc):
            missing.append(v)
    if not missing:
        print(f"[cache] 全部 {len(ids)} 个视频字幕与元数据已存在：{cache}")
        return
    print(f"[fetch] 需要下载 {len(missing)} 个视频：{', '.join(missing)}")
    # 分批抓取（每批 6 个，避免一次性 429 / 超时）；覆盖 en / en-US / en-GB 区域字幕
    for bi in range(0, len(missing), 6):
        batch = missing[bi:bi + 6]
        cmd = ["yt-dlp", "--no-warnings", "--skip-download",
               "--write-subs", "--write-auto-subs",
               "--sub-langs", "en,en-US,en-GB,en-orig", "--sub-format", "json3",
               "--write-info-json", "-o", "%(id)s"]
        if refresh:
            cmd.append("--force-overwrites")
        cmd += ["https://www.youtube.com/watch?v=" + v for v in batch]
        r = subprocess.run(cmd, cwd=cache)
        if r.returncode != 0:
            print("[fetch] yt-dlp 返回非零，继续尝试使用已有文件", file=sys.stderr)
        for v in batch:
            human_sub_path(cache, v)
        time.sleep(0.5)


# ---------------------------------------------------------------- 解析字幕
def load_json(path):
    with open(path, "r", encoding="utf-8") as f:
        return json.load(f)


def normalize_word(w):
    w = unicodedata.normalize("NFKC", w).lower()
    w = w.replace("’", "'").replace("‘", "'")
    return re.sub(r"[^a-z0-9']", "", w)


def edit_le1(a, b):
    """a,b 编辑距离 <= 1（含相邻换位）"""
    if a == b:
        return True
    la, lb = len(a), len(b)
    if abs(la - lb) > 1:
        return False
    if la == lb:
        diff = [i for i in range(la) if a[i] != b[i]]
        if len(diff) == 0:
            return True
        if len(diff) == 1:
            return True
        if len(diff) == 2 and diff[1] == diff[0] + 1 and a[diff[0]] == b[diff[1]] and a[diff[1]] == b[diff[0]]:
            return True
        return False
    if la > lb:
        a, b = b, a
        la, lb = lb, la
    i = j = 0
    skipped = False
    while i < la and j < lb:
        if a[i] == b[j]:
            i += 1
            j += 1
        elif skipped:
            return False
        else:
            skipped = True
            j += 1
    return True


def read_human_events(path):
    d = load_json(path)
    out = []
    for e in d.get("events", []):
        segs = e.get("segs")
        if not segs:
            continue
        t = "".join(s.get("utf8", "") for s in segs).replace("\n", " ")
        t = re.sub(r"\s+", " ", t).strip()
        if t:
            out.append({"start": int(e.get("tStartMs", 0)), "dur": int(e.get("dDurationMs", 0) or 0), "text": t})
    return out


def read_asr_words(path):
    if not os.path.exists(path):
        return []
    d = load_json(path)
    out = []
    for e in d.get("events", []):
        segs = e.get("segs")
        if not segs:
            continue
        base = int(e.get("tStartMs", 0))
        for s in segs:
            raw = (s.get("utf8") or "").strip()
            if not raw:
                continue
            if raw.startswith("[") or raw.startswith("(") or raw == "\n":
                continue
            nw = normalize_word(raw)
            if not nw:
                continue
            out.append({"w": nw, "t": base + int(s.get("tOffsetMs") or 0)})
    out.sort(key=lambda x: x["t"])
    return out


def clean_text(t):
    # 去掉音效标注与说话人标签
    t = re.sub(r"\[[^\]]*\]", " ", t)
    t = re.sub(r"\([^)]*\)", " ", t)
    t = t.replace("♪", " ")
    t = re.sub(r"\s+", " ", t).strip()
    # 剔除含 CJK 的事件（多语言问候等）
    if re.search(r"[\u3000-\u9fff\uac00-\ud7af\u3040-\u30ff]", t):
        return ""
    # 剔除 TED 字幕组的开场 credits（Transcriber: ... / Reviewer: ...）
    if re.search(r"(?i)\b(transcriber|reviewer|proofreader|subtitles?\s+by)\s*:", t):
        return ""
    # 只保留 ASCII 可读字符
    t = "".join(ch if (32 <= ord(ch) < 127) else " " for ch in t)
    t = re.sub(r"\s+", " ", t).strip()
    return t


def is_sentence_end(text):
    core = text.rstrip("\"'”’)]} ")
    if not core:
        return False
    if not core.endswith((".", "?", "!")):
        return False
    # 缩写结尾（Mr. / Dr.）不算
    m = re.search(r"([A-Za-z.]+)\.$", core)
    if m and m.group(1).lower().rstrip(".") in ABBREV:
        return False
    return True


def split_event_to_pieces(ev):
    """把一条字幕事件按句末标点拆成片段，按字符数比例分配时间。"""
    text = clean_text(ev["text"])
    if not text:
        return []
    dur = max(ev["dur"], 600)
    # 按句末标点后空白拆分
    raw_parts = re.split(r'(?<=[.!?])["”’]?\s+', text)
    parts = [p.strip() for p in raw_parts if p.strip()]
    if not parts:
        return []
    total_chars = sum(len(p) for p in parts)
    t0 = ev["start"]
    out = []
    for p in parts:
        share = dur * (len(p) / total_chars)
        out.append({"text": p, "start": int(round(t0)), "end": int(round(t0 + share))})
        t0 += share
    return out


def build_sentences(events):
    pieces = []
    for ev in events:
        pieces.extend(split_event_to_pieces(ev))
    sentences = []
    buf = []

    def split_long(text, start, end, max_words=22):
        """真实 TED 字幕常有 25–35 词长句；超过 22 词时按逗号/分号拆成两个跟读单元，时间按字符比例分。"""
        if len(text.split()) <= max_words:
            return [(text, start, end)]
        parts = re.split(r"(?<=[,;:])\s+", text)
        if len(parts) <= 1:
            return [(text, start, end)]
        groups, cur = [], ""
        for p in parts:
            cand = (cur + " " + p).strip()
            if cur and len(cand.split()) > max_words:
                groups.append(cur)
                cur = p
            else:
                cur = cand
        if cur:
            groups.append(cur)
        if len(groups) <= 1:
            return [(text, start, end)]
        total = max(1, sum(len(g) for g in groups))
        t = start
        out = []
        for g in groups:
            share = (end - start) * len(g) / total
            out.append((g.strip(), int(round(t)), int(round(t + share))))
            t += share
        out[-1] = (out[-1][0], out[-1][1], end)
        return out

    def flush():
        if not buf:
            return
        text = " ".join(p["text"] for p in buf).strip()
        text = re.sub(r"\s+([.,!?;:])", r"\1", text)
        text = re.sub(r"\s+", " ", text)
        start = buf[0]["start"]
        end = max(buf[-1]["end"], start + 600)
        buf.clear()
        words = [w for w in text.split() if normalize_word(w)]
        if len(words) < 3:
            return
        if len(normalize_word(text)) < 8:
            return
        for (t2, s2, e2) in split_long(text, int(start), int(end)):
            ws = [w for w in t2.split() if normalize_word(w)]
            if len(ws) < 3:
                continue
            sentences.append({"text": t2, "startMs": int(s2), "endMs": int(e2), "durMs": int(max(600, e2 - s2))})

    for p in pieces:
        if not buf:
            buf_start = p["start"]
        # 时间跨度过大（>16s）或文本过长且已有标点，先断句
        if buf and (p["start"] - buf[0]["start"] > 16000 or len(" ".join(x["text"] for x in buf)) > 220):
            flush()
        buf.append(p)
        if is_sentence_end(p["text"]):
            # 引号内带说话人标记的补一句：仅当结尾确实是句末
            flush()
    flush()

    # 去重与重叠修正：保证 start 递增、无包含
    cleaned = []
    for s in sentences:
        if s["endMs"] <= s["startMs"]:
            s["endMs"] = s["startMs"] + 900
            s["durMs"] = 900
        if cleaned and s["startMs"] < cleaned[-1]["startMs"] + 200:
            # 与上一句时间过近：把起点推进
            s["startMs"] = cleaned[-1]["startMs"] + 200
            if s["endMs"] <= s["startMs"]:
                s["endMs"] = s["startMs"] + 900
                s["durMs"] = 900
        cleaned.append(s)
    # 句子之间的重叠：截断到下一句开始
    for i in range(len(cleaned) - 1):
        if cleaned[i]["endMs"] > cleaned[i + 1]["startMs"]:
            cleaned[i]["endMs"] = max(cleaned[i]["startMs"] + 400, cleaned[i + 1]["startMs"])
            cleaned[i]["durMs"] = cleaned[i]["endMs"] - cleaned[i]["startMs"]
    return cleaned


# ---------------------------------------------------------------- 整句切分（v1.4 算法层）
# 算法调研结论（针对 YouTube json3「人工 CC + ASR 词级时间戳」这一输入形态）：
#   1) 规则式 SBD（pySBD / Pragmatic Segmenter，英文 Golden Rules 97.92%）最适合人工 CC：
#      人工字幕有标点与大小写，断行只是显示约束，用规则把碎片合回整句即可，无需模型。
#   2) cue 合并是必经预处理：去 aAppend / 空事件 / 音效标注，按 cue 时间得到词流。
#   3) ASR 轨的 segs[].tOffsetMs 给出词起点（相当于低保真 forced alignment，
#      无需 MFA/WhisperX 的词典与 GPU），用它校准句子首尾时间，替代「按字符数比例分时间」。
#   4) DP 最优分句（cjkcue / Milde et al. 的标点+停顿+长度评分、beam/最短路思想）：
#      句末标点作为强奖励、词间停顿作为声学奖励、长度/时长作为硬约束，
#      「不在普通词界切」作为正代价 —— 从目标函数上保证整句优先，只有超长才在次优切点断开。
#   5) VAD / silencedetect 只认能量不认语音，且需要音频落地，本在线形态不采用；
#      改为用 ASR 词间间隔（>=380ms / >=650ms）近似停顿。

SEG_ABBREV = ABBREV | {
    "prof", "gen", "sen", "rep", "gov", "lt", "col", "capt", "sgt", "corp", "inc", "ltd",
    "co", "fig", "vol", "approx", "dept", "univ", "est", "cf", "al", "ed", "eds", "pp",
    "nos", "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "sept", "oct", "nov", "dec",
    "mon", "tue", "tues", "wed", "thu", "thur", "thurs", "fri", "sat", "sun",
    "ph.d", "m.d", "b.a", "m.a", "d.c", "u.s.a", "u.n", "e.u", "a.k.a", "nasa", "n.y",
}
_RE_INITIALS = re.compile(r"(?:[A-Za-z]\.){2,}$")
SEG_MIN_WORDS, SEG_MAX_WORDS = 3, 34
SEG_MIN_MS, SEG_MAX_MS = 700, 22000
SEG_TARGET_WORDS = 16
SEG_LEAD_MS, SEG_TAIL_MS = 140, 220


def sentence_end_kind(text):
    """SBD：判断词尾标点是否为真句末，返回 'sentence' / 'ellipsis' / 'none'。
    保护缩写、首字母缩写串、小数点、URL/邮箱、省略号（保守不断）。"""
    core = text.rstrip()
    if not core:
        return "none"
    q = core.rstrip("\"'”’)]}")
    if not q:
        return "none"
    if q.endswith(("...", "…")) or q.endswith(".."):
        return "ellipsis"
    if not q.endswith((".", "?", "!")):
        return "none"
    if q.endswith("."):
        if re.search(r"\d\.\d+$", q):
            return "none"
        bare = q.rstrip(".")
        last = re.split(r"[\s\-/]", bare)[-1].lower()
        if last in SEG_ABBREV or _RE_INITIALS.search(bare):
            return "none"
        if "://" in q or "@" in q or q.lower().endswith("www"):
            return "none"
    return "sentence"


def cue_tokens(events):
    """字幕 cue → 词流：每词带 cue 边界与「按字符位置的回退时间」（随后由 ASR 锚点校准）。"""
    toks = []
    for ci, ev in enumerate(events):
        t = clean_text(ev["text"])
        if not t:
            continue
        t0, t1 = int(ev["start"]), int(ev["start"] + max(ev.get("dur", 0) or 0, 600))
        words = t.split()
        total = sum(max(1, len(w)) for w in words) or 1
        acc = 0
        for w in words:
            toks.append({
                "w": w, "norm": normalize_word(w), "cue": ci,
                "cue0": t0, "cue1": t1,
                "t_est": int(t0 + (t1 - t0) * (acc / total)),
            })
            acc += max(1, len(w))
    return toks


def global_align(toks, asr_words):
    """用 ASR 词级时间戳为整段词流打绝对时间（单调带状贪心 + 插值回退）。
    相比逐句 align_words 的 5 词窗口，这里是全局单调对齐，避免跨句错配与游标漂移。"""
    if not asr_words:
        return [t["t_est"] for t in toks]
    anchors = [None] * len(toks)
    j = 0
    for i, tk in enumerate(toks):
        if not tk["norm"]:
            continue
        best, best_score = None, 1e9
        for k in range(j, min(len(asr_words), j + 14)):
            aw = asr_words[k]["w"]
            if aw == tk["norm"]:
                sc = 0.0
            elif len(tk["norm"]) >= 4 and edit_le1(aw, tk["norm"]):
                sc = 0.6
            elif len(tk["norm"]) >= 5 and aw.startswith(tk["norm"][:4]):
                sc = 0.9
            else:
                continue
            sc += abs(asr_words[k]["t"] - tk["t_est"]) / 6000.0 + (k - j) * 0.06
            if sc < best_score:
                best_score, best = sc, k
        if best is not None and best_score < 2.2:
            anchors[i] = asr_words[best]["t"]
            j = best + 1
    out = [None] * len(toks)
    idxs = [i for i, a in enumerate(anchors) if a is not None]
    if idxs:
        for i in range(idxs[0]):
            out[i] = anchors[idxs[0]] - (idxs[0] - i) * 110
        for i in range(idxs[-1] + 1, len(toks)):
            out[i] = anchors[idxs[-1]] + (i - idxs[-1]) * 110
        for a, b in zip(idxs, idxs[1:]):
            out[a] = anchors[a]
            for i in range(a + 1, b):
                out[i] = anchors[a] + (anchors[b] - anchors[a]) * ((i - a) / (b - a))
        out[idxs[-1]] = anchors[idxs[-1]]
    for i, tk in enumerate(toks):
        if out[i] is None:
            out[i] = tk["t_est"]
        out[i] = int(max(tk["cue0"] - 1500, min(tk["cue1"] + 1500, out[i])))
    for i in range(1, len(out)):
        if out[i] <= out[i - 1]:
            out[i] = out[i - 1] + 60
    return out


# 无标点字幕（部分人工 CC 也是 ASR 风格）只能靠「停顿 + 句首线索」恢复句界
SEG_STARTERS = {
    "i", "we", "you", "they", "he", "she", "it", "but", "so", "and", "the", "this", "that",
    "these", "those", "there", "when", "what", "how", "why", "where", "who", "if", "in", "on",
    "for", "now", "then", "because", "however", "well", "actually", "first", "second", "one",
    "some", "many", "people", "scientists", "researchers", "today", "every", "most", "instead",
    "after", "before", "although", "while", "yet", "still", "also", "as", "at", "by", "of", "to",
}


def boundary_cost(toks, times, i, weak_ok=False):
    """在第 i 个词之后断开的代价（越小越该断）。
    句末标点（SBD）强奖励；只有「几乎无标点的 ASR 风格字幕」才启用停顿+句首线索兜底，
    普通人工 CC 一律不在普通词界断 —— 避免句中换气、ASR 对齐跳变把整句切碎。"""
    w = toks[i]["w"]
    kind = sentence_end_kind(w)
    nxt = toks[i + 1] if i + 1 < len(toks) else None
    if kind == "sentence":
        s = -18.0
        if nxt:
            ch = re.sub(r"^[^\w]*", "", nxt["w"])[:1]
            if ch.isupper() or ch.isdigit() or ch in "\"'“":
                s -= 2.0
        return s
    gap = (times[i + 1] - times[i]) if nxt else 0
    if kind == "ellipsis":
        return -4.0 - (2.0 if gap >= 650 else 0.0)
    if w.rstrip().endswith((",", ";", ":")):
        return 2.5 - (4.0 if gap >= 900 else 0.0)
    # 无标点字幕的弱句界（仅兜底）：长停顿 + 下一词是句首线索，且不是功能词
    if weak_ok and nxt and gap >= 900:
        clean = re.sub(r"^[^\w]*", "", nxt["w"])
        norm = normalize_word(clean)
        if norm not in {"the", "and", "to", "of", "in", "at", "by", "as", "a", "an", "for", "with", "on", "is", "was", "that"}:
            if clean[:1].isupper() or norm in SEG_STARTERS or clean[:1] in "\"'“":
                return -3.0 - (2.0 if gap >= 1400 else 0.0)
            if gap >= 1500:
                return -1.0
    # 普通词界：强正代价，只有硬约束（超长/超时）迫不得已才在这里断
    return 14.0


def dp_segment(toks, times):
    """最短路径最优分句：硬约束 3–30 词 / 0.7–20s，软约束整句边界与长度偏离。O(n·30)。"""
    n = len(toks)
    # 兜底停顿分句实测会把无标点 ASR 风格字幕切碎、拉低整句率（A/B：76.9% → 70.5%），
    # 因此默认关闭：整句优先一律交给 SBD 标点，超长才由 DP 在逗号/词界软切。
    weak_ok = False
    INF = 1e18
    dp = [INF] * (n + 1)
    nxt = [-1] * (n + 1)
    dp[n] = 0.0
    for i in range(n - 1, -1, -1):
        best, bj = INF, -1
        for j in range(i + SEG_MIN_WORDS, min(n, i + SEG_MAX_WORDS) + 1):
            dur = (times[j - 1] + 240) - (times[i] - SEG_LEAD_MS)
            if dur > SEG_MAX_MS:
                break
            if dur < SEG_MIN_MS:
                continue
            c = boundary_cost(toks, times, j - 1, weak_ok)
            if j == n:
                c = min(c, 0.0)
            c += abs((j - i) - SEG_TARGET_WORDS) * 0.12
            v = c + dp[j]
            if v < best:
                best, bj = v, j
        if bj < 0:
            bj, best = min(n, i + SEG_MIN_WORDS), 0.0
        dp[i], nxt[i] = best, bj
    segs, i = [], 0
    while i < n:
        j = nxt[i]
        segs.append((i, j))
        i = j
    return segs


def segment_sentences(events, asr_words=None):
    """v1.4 主入口：cue 合并 → SBD 句界 → ASR 词级校准 → DP 整句分句 → 边界留白校准。
    返回 [{text,startMs,endMs,durMs,words,_boundary}]，words 已是相对句首的词级时间。"""
    toks = cue_tokens(events)
    if not toks:
        return []
    times = global_align(toks, asr_words or [])
    segs = dp_segment(toks, times)
    out = []
    for a, b in segs:
        text = re.sub(r"\s+([.,!?;:])", r"\1", " ".join(t["w"] for t in toks[a:b])).strip()
        if len([t for t in toks[a:b] if t["norm"]]) < 3 or len(normalize_word(text)) < 8:
            continue
        start = times[a] - SEG_LEAD_MS
        wdur = min(500, max(90, times[b] - times[b - 1])) if b < len(toks) else 240
        end = times[b - 1] + wdur + SEG_TAIL_MS
        start = max(0, toks[a]["cue0"] - 200, start)
        end = min(toks[b - 1]["cue1"] + 700, max(end, start + SEG_MIN_MS))
        if out:
            # 前一句末词至少留 180ms 尾音，避免「消除重叠」把上一句尾音吞掉
            if out[-1]["words"]:
                need = out[-1]["startMs"] + out[-1]["words"][-1]["t"] + 180
                if out[-1]["endMs"] < need:
                    out[-1]["endMs"] = need
                    out[-1]["durMs"] = need - out[-1]["startMs"]
            start = max(start, out[-1]["endMs"])
            if end <= start:
                end = start + SEG_MIN_MS
            out[-1]["endMs"] = min(out[-1]["endMs"], start)
            out[-1]["durMs"] = max(SEG_MIN_MS, out[-1]["endMs"] - out[-1]["startMs"])
        words = [{"w": toks[k]["w"], "t": max(0, int(times[k] - start))} for k in range(a, b)]
        prev = 0
        for w in words:
            w["t"] = max(prev, min(int(end - start) - 40, w["t"]))
            prev = w["t"]
        out.append({
            "text": text, "startMs": int(start), "endMs": int(end),
            "durMs": int(end - start), "words": words,
            "_boundary": sentence_end_kind(toks[b - 1]["w"]),
        })
    return out


# ---------------------------------------------------------------- 词级对齐
def align_words(sentence, asr_words, asr_cursor):
    text = sentence["text"]
    start, end = sentence["startMs"], sentence["endMs"]
    dur = max(200, end - start)
    raw_words = text.split()
    words = []
    for rw in raw_words:
        words.append({"w": rw, "norm": normalize_word(rw), "t": None})

    # 取窗口内的自动词
    lo, hi = start - 500, end + 600
    cand = []
    i = asr_cursor
    while i < len(asr_words) and asr_words[i]["t"] < lo:
        i += 1
    j = i
    while j < len(asr_words) and asr_words[j]["t"] <= hi:
        cand.append(asr_words[j])
        j += 1

    ai = 0
    matched = []
    for k, w in enumerate(words):
        target = w["norm"]
        if not target:
            continue
        best = None
        # 在候选窗口中向后找最多 4 个自动词
        for c in range(ai, min(ai + 5, len(cand))):
            aw = cand[c]["w"]
            ok = aw == target
            if not ok and len(target) >= 4 and len(aw) >= 4:
                ok = edit_le1(aw, target)
            if not ok and len(target) >= 5 and aw.startswith(target[:4]):
                ok = True
            if ok:
                best = c
                break
        if best is not None:
            w["t"] = cand[best]["t"] - start
            matched.append(k)
            ai = best + 1

    # 未匹配词用前后锚点线性插值
    if matched:
        first_t = words[matched[0]]["t"]
        for k in range(0, matched[0]):
            words[k]["t"] = max(0, first_t - (matched[0] - k) * 120)
        last_t = words[matched[-1]]["t"]
        for k in range(matched[-1] + 1, len(words)):
            words[k]["t"] = min(max(0, dur - 120), last_t + (k - matched[-1]) * 120)
        for a, b in zip(matched, matched[1:]):
            if b - a <= 1:
                continue
            t0, t1 = words[a]["t"], words[b]["t"]
            span = max(1, b - a)
            for k in range(a + 1, b):
                words[k]["t"] = int(round(t0 + (t1 - t0) * ((k - a) / span)))
    else:
        # 无任何匹配：按字符比例
        total = sum(max(1, len(w["w"])) for w in words) or 1
        acc = 0
        for w in words:
            w["t"] = int(round(dur * (acc / total)))
            acc += max(1, len(w["w"]))

    # 单调化 & 夹紧
    prev = 0
    for k, w in enumerate(words):
        if w["t"] is None:
            w["t"] = prev
        w["t"] = int(max(prev, min(dur - 60, w["t"])))
        prev = w["t"]

    out_words = [{"w": w["w"], "t": int(w["t"])} for w in words]
    # 下一个句子的自动词游标
    next_cursor = asr_cursor
    while next_cursor < len(asr_words) and asr_words[next_cursor]["t"] < end - 100:
        next_cursor += 1
    return out_words, next_cursor


# ---------------------------------------------------------------- 音变 / 语块
REDUCED = {
    "gonna": ("缩略", "going to → gonna"),
    "wanna": ("缩略", "want to → wanna"),
    "gotta": ("缩略", "got to → gotta"),
    "lemme": ("缩略", "let me → lemme"),
    "dunno": ("省音", "don't know → dunno"),
    "kinda": ("缩略", "kind of → kinda"),
    "sorta": ("缩略", "sort of → sorta"),
}
FLAP_WORDS = {"water", "better", "little", "letter", "city", "matter", "pretty", "party", "later", "getting", "got it"}
FUNC_WORDS = {"to", "and", "of", "for", "can", "an", "the", "was", "were", "are", "you", "your", "at", "as", "from", "that", "than"}


def detect_changes(words):
    changed = []
    low = [normalize_word(w["w"]) for w in words]
    i = 0
    while i < len(low):
        w = low[i]
        if w in REDUCED:
            changed.append({"type": REDUCED[w][0], "from": words[i]["w"], "hint": REDUCED[w][1]})
            i += 1
            continue
        # 同化 did you / would you / got you / don't you
        if i + 1 < len(low):
            pair = w + " " + low[i + 1]
            if pair in ("did you", "would you", "got you", "don't you", "met you", "could you", "should you"):
                changed.append({"type": "同化", "from": pair, "hint": pair + " → 连成一团（didja / wouldja / gotcha）"})
                i += 2
                continue
            if pair in ("good day", "hot dog", "next day", "last night", "sit down", "ask me", "right now"):
                changed.append({"type": "失去爆破", "from": pair, "hint": "前词词尾只做口型、不爆破"})
                i += 2
                continue
            if pair in ("tell him", "give her", "told her", "with him", "ask him", "call her"):
                changed.append({"type": "h 脱落", "from": pair, "hint": "h 不发音，两词粘连"})
                i += 2
                continue
            if w in ("want", "going") and low[i + 1] == "to":
                changed.append({"type": "缩略", "from": pair, "hint": pair + " → wanna / gonna"})
                i += 2
                continue
            # 连读：前词尾辅音 + 后词首元音
            prev_raw = words[i]["w"]
            next_raw = words[i + 1]["w"]
            prev_letter = re.sub(r"[^a-zA-Z]", "", prev_raw)[-1:].lower() if re.sub(r"[^a-zA-Z]", "", prev_raw) else ""
            next_letter = re.sub(r"[^a-zA-Z]", "", next_raw)[:1].lower()
            if prev_letter and prev_letter not in "aeiouwy" and next_letter in "aeiou":
                if len(changed) < 4 and w not in ("i",):
                    changed.append({"type": "连读", "from": prev_raw + " " + next_raw, "hint": "辅音 + 元音连读，中间不要断开"})
                    i += 2
                    continue
        if w in FLAP_WORDS:
            changed.append({"type": "闪音", "from": words[i]["w"], "hint": "t → 轻快的 d（water → wader）"})
            i += 1
            continue
        if w in FUNC_WORDS and i > 0 and len(changed) < 4 and w in ("to", "and", "of", "for", "can", "the"):
            changed.append({"type": "弱读", "from": words[i]["w"], "hint": w + " 弱读成 /ə/ 一带而过，轻而快"})
            i += 1
            continue
        i += 1
    # 去重 + 限量
    seen, out = set(), []
    for c in changed:
        key = c["type"] + c["from"]
        if key in seen:
            continue
        seen.add(key)
        out.append(c)
        if len(out) >= 5:
            break
    return out


def extract_chunks(text, max_chunks=2):
    raw = [w for w in text.split() if normalize_word(w)]
    chunks = []
    low = [normalize_word(w) for w in raw]
    # 常见真实搭配优先
    for phrase in ["turns out", "a lot of", "you know", "i think", "the way", "want to", "going to",
                   "in fact", "at least", "kind of", "i mean", "so that", "of course", "as well",
                   "a way", "the thing is", "you have to", "i want to", "i don't know"]:
        parts = phrase.split()
        for i in range(len(raw) - len(parts) + 1):
            if low[i:i + len(parts)] == parts:
                seg = " ".join(w.strip(".,!?;:") for w in raw[i:i + len(parts)])
                if len(seg) >= 6:
                    chunks.append(seg)
                break
        if len(chunks) >= max_chunks:
            break
    if not chunks:
        # 取开头 3–5 词的真实片段
        n = min(max(3, min(5, len(raw))), len(raw))
        chunks.append(" ".join(w.strip(".,!?;:") for w in raw[:n]))
    seen, out = set(), []
    for c in chunks:
        if c.lower() in seen:
            continue
        seen.add(c.lower())
        out.append(c)
    return out[:max_chunks]


# ---------------------------------------------------------------- 统计 / 分级
def text_stats(texts):
    words = []
    for t in texts:
        words += [normalize_word(w) for w in t.split() if normalize_word(w)]
    n = len(words)
    if not n:
        return {"words": 0, "avgWords": 0, "longPct": 0.0}
    long_n = sum(1 for w in words if len(w) >= 8)
    return {"words": n, "avgWords": n / max(1, len(texts)), "longPct": long_n / n}


def wpm_of(sec):
    if not sec:
        return {"wpm": 0, "stats": {"words": 0, "avgWords": 0, "longPct": 0.0}}
    st = text_stats([s["text"] for s in sec])
    span_ms = max(1000, sec[-1]["endMs"] - sec[0]["startMs"])
    dur_min = span_ms / 60000.0
    # 无标点 / 歌词 / ASR 锚点稀疏的课程会让词数÷句窗时间跨度失真（实测 11–618 wpm）；
    # 裁剪到人类语速合理区间再参与 CEFR 启发式分级，避免极端值污染难度分布。
    wpm = int(round(st["words"] / dur_min))
    return {"wpm": max(40, min(300, wpm)), "stats": st}


def est_level(wpm, long_pct, avg_words):
    a = 0 if wpm < 125 else 1 if wpm < 145 else 2 if wpm < 165 else 3
    b = 0 if long_pct < 0.10 else 1 if long_pct < 0.16 else 2 if long_pct < 0.22 else 3
    c = 0 if avg_words < 11 else 1 if avg_words < 15 else 2 if avg_words < 19 else 3
    score = (a + b + c) / 3.0
    lv = "A2" if score < 0.5 else "B1" if score < 1.5 else "B2" if score < 2.5 else "C1"
    return lv, f"{wpm} wpm · 长词 {round(long_pct*100)}% · {avg_words:.1f} 词/句"


def fmt_mmss(ms):
    s = int(round(ms / 1000.0))
    return f"{s // 60}:{s % 60:02d}"


def build_video(vid, meta, human_events, asr_words, max_preview_sections=3):
    # v1.4：整句切分（SBD + ASR 词级校准 + DP 最优分句），旧版按字符比例切句仅作回退
    sentences = segment_sentences(human_events, asr_words)
    if not sentences:
        sentences = build_sentences(human_events)
    if not sentences:
        return None
    # 句子时间不超过视频总时长
    total_ms = int(meta["duration"]) * 1000
    sentences = [s for s in sentences if s["startMs"] < total_ms - 1000]
    # 词级对齐（新版已由 segment_sentences 全局对齐产出，旧版回退时逐句对齐）
    if sentences and "words" not in sentences[0]:
        cursor = 0
        for s in sentences:
            w, cursor = align_words(s, asr_words, cursor)
            s["words"] = w
    for s in sentences:
        s["changes"] = detect_changes(s.get("words") or [])
        s["chunks"] = extract_chunks(s["text"])

    # 切小节：约 45 秒或 6 句，最多 90 秒
    sections, cur = [], []
    for s in sentences:
        span = (s["endMs"] - cur[0]["startMs"]) if cur else 0
        if cur and (len(cur) >= 6 or span >= 45000 or (s["endMs"] - cur[0]["startMs"]) > 90000):
            sections.append(cur)
            cur = []
        cur.append(s)
    if cur:
        sections.append(cur)
    # 合并过短结尾（< 15 秒且少于 3 句）
    if len(sections) >= 2:
        last = sections[-1]
        if (last[-1]["endMs"] - last[0]["startMs"]) < 15000 or len(last) < 3:
            tail = sections.pop()
            sections[-1] = sections[-1] + tail

    sec_out = []
    prev_diff = None
    for idx, sec in enumerate(sections):
        ms = wpm_of(sec)
        lv, basis = est_level(ms["wpm"], ms["stats"]["longPct"], ms["stats"]["avgWords"])
        base_hard = (ms["wpm"] >= 160) or (ms["stats"]["longPct"] >= 0.22) or (ms["stats"]["avgWords"] >= 17)
        if idx == 0:
            diff = "难" if base_hard else "易"
        else:
            diff = "易" if prev_diff == "难" else "难"
        prev_diff = diff
        sec_out.append({
            "id": f"{vid}-{idx+1:02d}", "n": idx + 1,
            "startMs": sec[0]["startMs"], "endMs": sec[-1]["endMs"],
            "startLabel": fmt_mmss(sec[0]["startMs"]), "endLabel": fmt_mmss(sec[-1]["endMs"]),
            "durationSec": round((sec[-1]["endMs"] - sec[0]["startMs"]) / 1000.0, 1),
            "sentenceCount": len(sec), "wpm": ms["wpm"], "level": lv, "levelBasis": basis,
            "difficulty": diff, "hardBase": "难" if base_hard else "易",
            "changes": sorted({c["type"] for x in sec for c in x["changes"]}),
            "sentences": [
                {"text": x["text"], "startMs": x["startMs"], "endMs": x["endMs"], "durMs": x["durMs"],
                 "words": x["words"], "changes": x["changes"], "chunks": x["chunks"]}
                for x in sec
            ],
        })

    # 全片统计
    all_wpm = wpm_of(sentences)
    level, level_basis = est_level(all_wpm["wpm"], all_wpm["stats"]["longPct"], all_wpm["stats"]["avgWords"])
    chapters = []
    for ch in (meta.get("chapters") or []):
        chapters.append({"title": ch.get("title") or "", "startSec": int(ch.get("start_time") or 0), "endSec": int(ch.get("end_time") or 0)})

    title_full = meta.get("title") or vid
    parts = [p.strip() for p in title_full.split("|")]
    short_title = parts[0] if parts else title_full
    speaker = parts[1] if len(parts) > 1 else (meta.get("uploader") or "")
    channel = meta.get("channel") or meta.get("uploader") or ""
    topics = []
    hay = " ".join(parts).lower()
    for pat, label in TOPIC_RULES:
        if re.search(pat, hay):
            topics.append(label)
    if len(topics) < 2:
        hay2 = hay + " " + " ".join(meta.get("tags") or []).lower()
        for pat, label in TOPIC_RULES:
            if label not in topics and re.search(pat, hay2):
                topics.append(label)
    topic = VIDEO_TOPIC.get(vid) or CHANNEL_TOPIC.get(channel)
    if topic:
        topics = [topic]
    else:
        topic = topics[0] if topics else (meta.get("categories") or ["语言学习"])[0]

    return {
        "id": vid, "videoId": vid, "title": short_title, "titleFull": title_full,
        "speaker": speaker, "channel": channel,
        "durationSec": int(meta["duration"]), "duration": fmt_mmss(int(meta["duration"]) * 1000),
        "views": int(meta.get("view_count") or 0), "viewsLabel": human_views(int(meta.get("view_count") or 0)),
        "uploadDate": str(meta.get("upload_date") or ""), "category": (meta.get("categories") or [""])[0],
        "level": level, "levelBasis": level_basis, "wpm": all_wpm["wpm"],
        "longWordPct": round(all_wpm["stats"]["longPct"], 2), "avgWords": round(all_wpm["stats"]["avgWords"], 1),
        "topic": topic, "topics": topics or [topic],
        "thumbnail": f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg",
        "captionsKind": "人工 CC", "captionLang": "en", "captionSource": "youtube-timedtext + asr-align",
        "totalSentences": len(sentences), "totalSections": len(sec_out),
        "chapters": chapters,
        "sections": sec_out[:max_preview_sections],
        "restSections": [
            {k: s[k] for k in ("id", "n", "startMs", "endMs", "startLabel", "endLabel", "durationSec", "sentenceCount", "wpm", "level", "difficulty")}
            for s in sec_out[max_preview_sections:]
        ],
        "stage": "初级" if level in ("A1", "A2") else "中级" if level == "B1" else "中高级" if level == "B2" else "高级",
    }


def human_views(n):
    if n >= 100000000:
        return f"{n/100000000:.1f} 亿"
    if n >= 10000:
        return f"{n/10000:.0f} 万"
    return f"{n:,}"


# ---------------------------------------------------------------- 主流程
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cache", default="/tmp/ytcorpus")
    ap.add_argument("--out", default=os.path.join(ROOT, "data", "youtube_corpus.json"))
    ap.add_argument("--refresh", action="store_true")
    ap.add_argument("--max-preview-sections", type=int, default=3)
    args = ap.parse_args()

    ids = DEFAULT_VIDEOS
    download(args.cache, ids, refresh=args.refresh)

    videos = []
    skipped = []
    for vid in ids:
        info_p = os.path.join(args.cache, f"{vid}.info.json")
        meta_p = os.path.join(args.cache, f"{vid}.meta.json")
        en_p = os.path.join(args.cache, f"{vid}.en.json3")
        asr_p = os.path.join(args.cache, f"{vid}.en-orig.json3")
        hp = human_sub_path(args.cache, vid)
        if not ((os.path.exists(info_p) or os.path.exists(meta_p)) and hp):
            skipped.append((vid, "缺少字幕或元数据缓存"))
            continue
        en_p = hp
        if os.path.exists(meta_p):
            slim = load_json(meta_p)
        else:
            meta = load_json(info_p)
            # 只保留需要的字段，写精简 meta 后删除 30MB 的 info.json
            slim = {k: meta.get(k) for k in ("id", "title", "channel", "uploader", "duration", "view_count",
                                             "upload_date", "thumbnail", "description", "categories", "tags",
                                             "chapters", "language")}
            with open(meta_p, "w", encoding="utf-8") as f:
                json.dump(slim, f, ensure_ascii=False)
            try:
                os.remove(info_p)
            except OSError:
                pass
        human = read_human_events(en_p)
        asr = read_asr_words(asr_p)
        v = build_video(vid, slim, human, asr, max_preview_sections=args.max_preview_sections)
        if not v:
            skipped.append((vid, "字幕解析后无有效句子"))
            continue
        videos.append(v)
        print(f"[ok] {vid} {v['level']} {v['wpm']}wpm {v['duration']} | {v['title'][:46]} | 句 {v['totalSentences']} 节 {v['totalSections']} | 预览节 {len(v['sections'])}")

    out = {
        "meta": {
            "source": "YouTube（TED / TED-Ed / BBC Learning English / Easy Languages / National Geographic 等 12+ 频道）",
            "fetchedAt": datetime.now(timezone(timedelta(hours=8))).isoformat(timespec="seconds"),
            "tool": "yt-dlp + tools/fetch_youtube_corpus.py",
            "videoCount": len(videos),
            "totalSentences": sum(v["totalSentences"] for v in videos),
            "totalDurationSec": sum(v["durationSec"] for v in videos),
            "totalPreviewSentences": sum(sum(s["sentenceCount"] for s in v["sections"]) for v in videos),
            "captions": "人工 CC 英文字幕（文本/标点/句窗）+ 自动字幕（词级时间戳）对齐",
            "levelMethod": "启发式估算：语速 wpm + 长词占比 + 平均句长；非官方 CEFR 分级",
            "usage": "家庭内部语言学习使用；不二次发布视频或字幕，不随 APK 分发。",
            "skipped": skipped,
        },
        "videos": videos,
    }
    os.makedirs(os.path.dirname(os.path.abspath(args.out)), exist_ok=True)
    with open(args.out, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    size = os.path.getsize(args.out)
    print(f"\n[out] {args.out}  {size/1024:.1f} KB | 视频 {len(videos)} | 总句 {out['meta']['totalSentences']} | 预览句 {out['meta']['totalPreviewSentences']} | 跳过 {skipped}")
    from collections import Counter
    print("[levels]", dict(Counter(v["level"] for v in videos)))
    print("[topics]", dict(Counter(v["topic"] for v in videos)))


if __name__ == "__main__":
    main()
