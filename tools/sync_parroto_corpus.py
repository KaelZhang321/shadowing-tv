#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把 data/parroto_catalog.json 中可播放的 YouTube 课程同步进可跟读语料 data/youtube_corpus.json。

前提：
  - 已运行 tools/sync_parroto_catalog.py --resolve-ids（目录内带 youtubeId）
  - 已用 yt-dlp 把字幕/元数据缓存到 --cache（{id}.en.json3 人工 CC、{id}.en-orig.json3 自动字幕、{id}.meta.json）
    推荐配合 tools/sync_parroto_cache.py 批量同步缓存。

规则：
  1. 原 32 个精选语料（data/youtube_corpus_curated32.json）原样保留在最前，客户端行为/标签不变
  2. 其余按课程目录顺序追加：有「人工 CC」→ 走原 build_video（人工字幕定句 + 自动字幕对齐词级时间）
  3. 只有自动字幕（ASR）的课程 → 用 ASR 事件按停顿/长度切成短句，标 captionsKind=自动字幕
  4. 课程主题按目录里的 topicZh 映射到中文主题桶（影视片段 / 英语听力考试等）
  5. 输出 data/youtube_corpus.json 与 data/corpus_ids.json（服务端与抓取脚本按此顺序加载）

用法：python3 tools/sync_parroto_corpus.py [--cache /tmp/shadowing_online_cache_fresh]
"""
import argparse, json, os, re, sys, time
from collections import Counter
from datetime import datetime, timezone, timedelta

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
sys.path.insert(0, HERE)
import fetch_youtube_corpus as F  # noqa: E402

CATALOG = os.path.join(ROOT, "data", "parroto_catalog.json")
CURATED = os.path.join(ROOT, "data", "youtube_corpus_curated32.json")
OUT = os.path.join(ROOT, "data", "youtube_corpus.json")
IDS_OUT = os.path.join(ROOT, "data", "corpus_ids.json")
TZ = timezone(timedelta(hours=8))
ABBREV = F.ABBREV


def load_json(p):
    with open(p, encoding="utf-8") as f:
        return json.load(f)


def auto_events(path):
    """自动字幕 json3 → [{start,dur,text}]（无标点、事件碎片化，后续按停顿/长度重新切句）。"""
    d = load_json(path)
    out = []
    for e in d.get("events", []):
        segs = e.get("segs")
        if not segs:
            continue
        t = "".join(s.get("utf8", "") for s in segs).replace("\n", " ")
        t = re.sub(r"\s+", " ", t).strip()
        if not t:
            continue
        start = int(e.get("tStartMs", 0))
        dur = int(e.get("dDurationMs", 0) or 0)
        out.append({"start": start, "dur": dur, "text": t})
    return out


def build_auto_sentences(events, max_words=12, max_ms=9000):
    """把自动字幕碎片合成适合跟读的短句：优先在句末标点/停顿 ≥650ms/长度上限处断开。"""
    sents, cur = [], []

    def flush():
        if not cur:
            return
        text = " ".join(x["text"] for x in cur)
        text = re.sub(r"\s+([.,!?;:])", r"\1", text)
        text = re.sub(r"\s+", " ", text).strip()
        start, end = cur[0]["start"], max(cur[-1]["start"] + max(cur[-1]["dur"], 600), cur[0]["start"] + 600)
        cur.clear()
        words = [w for w in text.split() if F.normalize_word(w)]
        if len(words) < 2 or len(F.normalize_word(text)) < 5:
            return
        if len(words) > 22:
            # 仍过长：按逗号/等分两段
            parts = re.split(r"(?<=[,;:])\s+", text)
            if len(parts) > 1:
                groups, g = [], ""
                for p in parts:
                    cand = (g + " " + p).strip()
                    if g and len(cand.split()) > 16:
                        groups.append(g); g = p
                    else:
                        g = cand
                if g: groups.append(g)
                if len(groups) > 1:
                    total = max(1, sum(len(x) for x in groups)); t = start
                    for gg in groups:
                        share = (end - start) * len(gg) / total
                        sents.append({"text": gg.strip(), "startMs": int(round(t)), "endMs": int(round(t + share)), "durMs": int(max(600, round(share)))})
                        t += share
                    return
        sents.append({"text": text, "startMs": int(start), "endMs": int(end), "durMs": int(max(600, end - start))})

    for ev in events:
        txt = F.clean_text(ev["text"])
        if not txt:
            continue
        # 自动字幕里偶尔带句末标点：如果当前句已有内容且上一句以句末标点结束，先断开
        if cur and cur[-1]["text"].rstrip("\"'”’")[-1:] in ".!?":
            flush()
        if cur:
            gap = ev["start"] - (cur[-1]["start"] + max(cur[-1]["dur"], 1))
            span = ev["start"] + max(ev["dur"], 600) - cur[0]["start"]
            cwords = sum(len(x["text"].split()) for x in cur) + len(txt.split())
            if gap >= 650 or span > max_ms or cwords > max_words:
                flush()
        cur.append({"start": ev["start"], "dur": max(ev["dur"], 1), "text": txt})
        if re.search(r"[.!?][\"'”’)]?$", txt):
            flush()
    flush()
    # 去重 / 修正重叠
    clean = []
    for s in sents:
        if s["endMs"] <= s["startMs"]:
            s["endMs"] = s["startMs"] + 700; s["durMs"] = 700
        if clean and s["startMs"] < clean[-1]["startMs"] + 150:
            s["startMs"] = clean[-1]["startMs"] + 150
            if s["endMs"] <= s["startMs"]:
                s["endMs"] = s["startMs"] + 700
            s["durMs"] = s["endMs"] - s["startMs"]
        clean.append(s)
    for i in range(len(clean) - 1):
        if clean[i]["endMs"] > clean[i + 1]["startMs"]:
            clean[i]["endMs"] = max(clean[i]["startMs"] + 400, clean[i + 1]["startMs"])
            clean[i]["durMs"] = clean[i]["endMs"] - clean[i]["startMs"]
    return clean


def build_video_auto(vid, meta, asr_words, auto_ev):
    """自动字幕课程：v1.4 整句切分流水线 + 词级对齐（回退旧版按停顿切句）。"""
    # v1.4：优先复用整句切分流水线（SBD + ASR 词级校准 + DP 最优分句），旧版按停顿/长度切句作回退
    sentences = F.segment_sentences(auto_ev, asr_words) or build_auto_sentences(auto_ev)
    if not sentences:
        return None
    total_ms = int(meta.get("duration") or 0) * 1000
    if total_ms > 0:
        sentences = [s for s in sentences if s["startMs"] < total_ms - 800]
    if not sentences:
        return None
    if sentences and "words" not in sentences[0]:
        cursor = 0
        for s in sentences:
            w, cursor = F.align_words(s, asr_words, cursor)
            s["words"] = w
    for s in sentences:
        s["changes"] = F.detect_changes(s.get("words") or [])
        s["chunks"] = F.extract_chunks(s["text"])
    # 小节：最多 6 句或 45 秒，上限 90 秒
    sections, cur = [], []
    for s in sentences:
        span = (s["endMs"] - cur[0]["startMs"]) if cur else 0
        if cur and (len(cur) >= 6 or span >= 45000 or (s["endMs"] - cur[0]["startMs"]) > 90000):
            sections.append(cur); cur = []
        cur.append(s)
    if cur: sections.append(cur)
    if len(sections) >= 2:
        last = sections[-1]
        if (last[-1]["endMs"] - last[0]["startMs"]) < 15000 or len(last) < 3:
            tail = sections.pop(); sections[-1] = sections[-1] + tail
    sec_out, prev_diff = [], None
    for idx, sec in enumerate(sections):
        ms = F.wpm_of(sec)
        lv, basis = F.est_level(ms["wpm"], ms["stats"]["longPct"], ms["stats"]["avgWords"])
        base_hard = (ms["wpm"] >= 160) or (ms["stats"]["longPct"] >= 0.22) or (ms["stats"]["avgWords"] >= 17)
        diff = ("难" if base_hard else "易") if idx == 0 else ("易" if prev_diff == "难" else "难")
        prev_diff = diff
        sec_out.append({
            "id": f"{vid}-{idx+1:02d}", "n": idx + 1,
            "startMs": sec[0]["startMs"], "endMs": sec[-1]["endMs"],
            "startLabel": F.fmt_mmss(sec[0]["startMs"]), "endLabel": F.fmt_mmss(sec[-1]["endMs"]),
            "durationSec": round((sec[-1]["endMs"] - sec[0]["startMs"]) / 1000.0, 1),
            "sentenceCount": len(sec), "wpm": ms["wpm"], "level": lv, "levelBasis": basis,
            "difficulty": diff, "hardBase": "难" if base_hard else "易",
            "changes": sorted({c["type"] for x in sec for c in x["changes"]}),
            "sentences": [{"text": x["text"], "startMs": x["startMs"], "endMs": x["endMs"], "durMs": x["durMs"],
                           "words": x["words"], "changes": x["changes"], "chunks": x["chunks"]} for x in sec],
        })
    all_wpm = F.wpm_of(sentences)
    level, basis = F.est_level(all_wpm["wpm"], all_wpm["stats"]["longPct"], all_wpm["stats"]["avgWords"])
    title_full = meta.get("title") or vid
    channel = meta.get("channel") or meta.get("uploader") or ""
    return {
        "id": vid, "videoId": vid, "title": title_full, "titleFull": title_full,
        "speaker": channel, "channel": channel,
        "durationSec": int(meta.get("duration") or sentences[-1]["endMs"] // 1000),
        "duration": F.fmt_mmss(int(meta.get("duration") or 0) * 1000),
        "views": int(meta.get("view_count") or 0), "viewsLabel": F.human_views(int(meta.get("view_count") or 0)),
        "uploadDate": str(meta.get("upload_date") or ""), "category": (meta.get("categories") or [""])[0],
        "level": level, "levelBasis": basis, "wpm": all_wpm["wpm"],
        "longWordPct": round(all_wpm["stats"]["longPct"], 2), "avgWords": round(all_wpm["stats"]["avgWords"], 1),
        "topic": "", "topics": [],
        "thumbnail": f"https://i.ytimg.com/vi/{vid}/mqdefault.jpg",
        "captionsKind": "自动字幕", "captionLang": "en", "captionSource": "youtube-asr",
        "totalSentences": len(sentences), "totalSections": len(sec_out),
        "chapters": [],
        "sections": sec_out, "restSections": [],
        "stage": "初级" if level in ("A1", "A2") else "中级" if level == "B1" else "中高级" if level == "B2" else "高级",
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--cache", default="/tmp/shadowing_online_cache_fresh")
    ap.add_argument("--max-sec", type=int, default=1800, help="超过该时长的课程只保留前 3 节预览（避免超长听力占用过多内存）")
    args = ap.parse_args()
    cache = args.cache
    curated = load_json(CURATED)
    cat = load_json(CATALOG)
    lessons = cat["lessons"]
    topics_order = {t["slug"]: i for i, t in enumerate(cat["topics"])}

    videos = list(curated["videos"])
    have = {v["id"] for v in videos}
    skipped = []
    new_lessons = [l for l in lessons if l.get("type") == "youtube" and l.get("youtubeId")]
    new_lessons.sort(key=lambda l: (topics_order.get(l.get("topicSlug"), 99), l.get("order") or 0, l["id"]))
    t0 = time.time()
    added_h, added_a = 0, 0
    for i, l in enumerate(new_lessons):
        vid = l["youtubeId"]
        if vid in have:
            continue
        meta_p = os.path.join(cache, vid + ".meta.json")
        info_p = os.path.join(cache, vid + ".info.json")
        meta = None
        if os.path.exists(meta_p):
            try: meta = load_json(meta_p)
            except Exception: meta = None
        if meta is None and os.path.exists(info_p):
            try:
                info = load_json(info_p)
                meta = {k: info.get(k) for k in ("id", "title", "channel", "uploader", "duration", "view_count",
                                                 "upload_date", "thumbnail", "description", "categories", "tags",
                                                 "chapters", "language")}
            except Exception:
                meta = None
        if not meta or not meta.get("duration"):
            skipped.append([vid, "缺少视频元数据（不可用 / 未抓取）"])
            continue
        hp = F.human_sub_path(cache, vid)
        auto_p = os.path.join(cache, vid + ".en-orig.json3")
        v = None
        kind = ""
        try:
            if hp:
                human = F.read_human_events(hp)
                asr = F.read_asr_words(auto_p)
                preview = 9999 if int(meta.get("duration") or 0) <= args.max_sec else 3
                v = F.build_video(vid, meta, human, asr, max_preview_sections=preview)
                kind = "human"
            elif os.path.exists(auto_p):
                asr_ev = auto_events(auto_p)
                asr_w = F.read_asr_words(auto_p)
                v = build_video_auto(vid, meta, asr_w, asr_ev)
                kind = "auto"
            else:
                skipped.append([vid, "无英文字幕（人工 CC / 自动字幕均无）"])
                continue
        except Exception as e:  # noqa
            skipped.append([vid, "装配失败：%s" % str(e)[:100]])
            continue
        if not v:
            skipped.append([vid, "字幕解析后无有效句子"])
            continue
        # parroto 主题（中文桶）+ 记录来源课程
        v["topic"] = l.get("topicZh") or l.get("topic") or "其他"
        v["topics"] = [v["topic"]]
        v["speaker"] = meta.get("channel") or meta.get("uploader") or v.get("speaker") or ""
        v["parrotoId"] = l["id"]; v["parrotoSlug"] = l.get("slug", "")
        v["parrotoTopic"] = l.get("topic", ""); v["parrotoLevel"] = l.get("level", "")
        v["source"] = "parroto"
        v["onlineAt"] = datetime.now(TZ).isoformat(timespec="seconds")
        videos.append(v); have.add(vid)
        if kind == "human": added_h += 1
        else: added_a += 1
        if (i + 1) % 50 == 0:
            print(f"[{i+1}/{len(new_lessons)}] 已入库 {len(videos)}（人工 {added_h} / 自动 {added_a}）skipped={len(skipped)}  {time.time()-t0:.1f}s", flush=True)

    # 统计
    total_sent = sum(v["totalSentences"] for v in videos)
    total_dur = sum(v["durationSec"] for v in videos)
    total_prev = sum(sum(s["sentenceCount"] for s in v["sections"]) for v in videos)
    meta = {
        "source": "YouTube 在线语料：原 32 个精选 + parroto.app 全站同步（%d 门 YouTube 课程中可获取英文字幕的 %d 个）" % (len(new_lessons), len(videos) - len(curated["videos"])),
        "fetchedAt": datetime.now(TZ).isoformat(timespec="seconds"),
        "tool": "yt-dlp + tools/fetch_youtube_corpus.py + tools/sync_parroto_corpus.py",
        "videoCount": len(videos),
        "curatedCount": len(curated["videos"]),
        "syncedCount": len(videos) - len(curated["videos"]),
        "totalSentences": total_sent,
        "totalDurationSec": total_dur,
        "totalPreviewSentences": total_prev,
        "captions": "人工 CC 英文字幕（文本/标点/句窗）+ 自动字幕（词级时间戳）对齐；无人工 CC 的课程用自动字幕切句（标注 captionsKind=自动字幕）",
        "levelMethod": "启发式估算：语速 wpm + 长词占比 + 平均句长；非官方 CEFR 分级（parrotoLevel 保留站点分级）",
        "usage": "家庭内部语言学习使用；不二次发布视频或字幕，不随 APK 分发。",
        "skipped": skipped,
    }
    out = {"meta": meta, "videos": videos}
    with open(OUT, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    with open(IDS_OUT, "w", encoding="utf-8") as f:
        json.dump([v["id"] for v in videos], f)
    print(f"[out] {OUT} {os.path.getsize(OUT)/1024/1024:.1f} MB | 视频 {len(videos)}（人工 {added_h} 自动 {added_a} 跳过 {len(skipped)}） | 总句 {total_sent} | {time.time()-t0:.1f}s")
    print("[levels]", dict(Counter(v["level"] for v in videos)))
    print("[topics]", dict(Counter(v["topic"] for v in videos).most_common()))
    print("[channels] distinct", len(set(v["channel"] for v in videos)))
    print("[skipped reasons]", dict(Counter(s[1] for s in skipped).most_common(6)))


if __name__ == "__main__":
    main()
