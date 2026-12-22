#!/usr/bin/env python3
"""抓取 parroto.app/topics 的推荐课程卡片与 CEFR 分级，生成系统默认语料册数据。

用法：python3 fetch_parroto_defaults.py [--html /tmp/parroto_topics.html]
默认直接请求 https://parroto.app/topics；也可传入已保存的 HTML 以便离线重跑。
输出：../data/parroto_defaults.json
"""
import argparse
import html
import json
import re
import ssl
import urllib.request
from collections import Counter
from datetime import datetime
from pathlib import Path

URL = "https://parroto.app/topics"
OUT = Path(__file__).resolve().parent.parent / "data" / "parroto_defaults.json"
LEVELS = ("A1", "A2", "B1", "B2", "C1", "C2")


def get_html(path):
    if path:
        return Path(path).read_text(encoding="utf-8")
    req = urllib.request.Request(URL, headers={"User-Agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7)"})
    ctx = ssl.create_default_context()
    with urllib.request.urlopen(req, timeout=40, context=ctx) as r:
        return r.read().decode("utf-8", "replace")


def duration_to_sec(text):
    parts = [int(x) for x in text.split(":")]
    if len(parts) == 2:
        return parts[0] * 60 + parts[1]
    if len(parts) == 3:
        return parts[0] * 3600 + parts[1] * 60 + parts[2]
    return 0


def parse(s):
    # 主题清单来自页面 JSON-LD 的 ItemList
    topics = []
    m = re.search(r'<script type="application/ld\+json">(.*?)</script>', s, re.S)
    if m:
        try:
            d = json.loads(m.group(1))
            if d.get("@type") == "ItemList":
                for it in d.get("itemListElement", []):
                    topics.append({
                        "name": it["name"],
                        "slug": it["url"].rstrip("/").split("/")[-1],
                        "url": it["url"],
                    })
        except Exception:
            pass

    # 主题标题在 HTML 中的位置（用于给卡片归主题）
    h2s = [(mm.start(), html.unescape(mm.group(1)).strip())
           for mm in re.finditer(r"<h2[^>]*>([^<]+)</h2>", s)]

    marks = [mm.start() for mm in re.finditer(r'class="group relative rounded-duo-lg', s)]
    lessons, seen = [], set()
    for n, st in enumerate(marks):
        en = marks[n + 1] if n + 1 < len(marks) else min(st + 9000, len(s))
        c = s[st:en]
        im = re.search(r'<img[^>]*src="([^"]+)"[^>]*alt="([^"]*)"', c)
        lv = re.search(r">\s*(A1|A2|B1|B2|C1|C2)\s*<", c)
        du = re.search(r">(\d{2}:\d{2}(?::\d{2})?)<", c)
        vw = re.search(r">([\d,]{3,})<", c)
        lid = re.search(r"/assets/lessons/([0-9a-f]{24})/", c)
        if not (im and lv and du and lid):
            continue
        lid_s = lid.group(1)
        if lid_s in seen:
            continue
        seen.add(lid_s)
        prev = [t for i, t in h2s if i < st and t in [x["name"] for x in topics]]
        dur = du.group(1)
        lessons.append({
            "id": lid_s,
            "title": html.unescape(im.group(2)).strip(),
            "topic": prev[-1] if prev else "",
            "level": lv.group(1),
            "duration": dur,
            "durationSec": duration_to_sec(dur),
            "views": int(vw.group(1).replace(",", "")) if vw else 0,
            "source": "youtube" if "youtube" in c.lower() else "unknown",
            "thumbnail": im.group(1),
            "modes": ["Dictation", "Shadowing"] if "Shadowing" in c else ["Shadowing"],
            # YouTube videoId 需由 YouTube Data API 按标题/频道检索，见原型「API Key 配置」
            "youtubeId": None,
        })
    return topics, lessons


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--html", help="已保存的 topics 页 HTML")
    a = ap.parse_args()
    s = get_html(a.html)
    topics, lessons = parse(s)
    by_level = Counter(x["level"] for x in lessons)
    by_topic = Counter(x["topic"] for x in lessons)
    dur_buckets = Counter(
        "0-3 分钟" if x["durationSec"] <= 180 else
        "3-5 分钟" if x["durationSec"] <= 300 else
        "5-10 分钟" if x["durationSec"] <= 600 else
        "10-20 分钟" if x["durationSec"] <= 1200 else "20 分钟以上"
        for x in lessons)

    data = {
        "meta": {
            "source": "parroto.app/topics",
            "sourceUrl": URL,
            "fetchedAt": datetime.now().astimezone().isoformat(timespec="seconds"),
            "usage": "系统默认语料册：推荐课程 + CEFR 分级。仅家庭内部学习使用，不二次发布。",
            "note": "课程只有标题/分级/时长/缩略图，YouTube videoId 需通过 YouTube Data API v3 检索后补齐。",
            "topicCount": len(topics),
            "lessonCount": len(lessons),
            "levelDistribution": dict(sorted(by_level.items())),
            "durationDistribution": dict(dur_buckets),
        },
        "levels": [
            {"code": c, "label": {"A1": "入门", "A2": "初级", "B1": "中级", "B2": "中高级", "C1": "高级", "C2": "精通"}[c],
             "shadowingReady": c in ("A1", "A2", "B1"),
             "hint": {"A1": "慢速、日常对话，每 100 词生词 ≤2–3",
                      "A2": "短故事与日常场景，最适合起步跟读",
                      "B1": "TED / 纪录片 / 学习类播客，跟读主战场",
                      "B2": "原生语速，跟读对听力帮助变小，转向语调模仿",
                      "C1": "抽象话题与多口音，跟读作为风格模仿",
                      "C2": "不建议作为跟读主线"}[c]}
            for c in LEVELS
        ],
        "topics": topics,
        "lessons": sorted(lessons, key=lambda x: (-x["views"], x["title"])),
        "topicCounts": dict(by_topic),
        "segmentPolicy": {
            "sectionTargetSec": 60,
            "sectionRangeSec": [30, 90],
            "splitBy": "字幕标点 / 静音间隙",
            "sentencesPerSection": 6,
            "sessionMinutes": 10,
            "sectionsPerSession": "2–3",
            "repeatCapPerSentence": "4–5 遍自动推进",
            "difficultyAlternate": True,
            "speedSteps": [0.8, 1.0],
            "captionModes": ["英文", "关闭"],
        },
    }
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")
    print("wrote", OUT, OUT.stat().st_size, "bytes")
    print("topics", len(topics), "lessons", len(lessons))
    print("levels", dict(sorted(by_level.items())))
    print("durations", dict(dur_buckets))
    for x in sorted(lessons, key=lambda y: -y["durationSec"])[:8]:
        print("  ", x["duration"], x["level"], x["topic"], "|", x["title"][:70])


if __name__ == "__main__":
    main()
