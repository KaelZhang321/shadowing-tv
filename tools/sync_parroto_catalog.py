#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""同步 parroto.app 全站课程目录到本地 data/parroto_catalog.json。

网站：https://parroto.app/topics（25 个主题，全部课程清单由公开前端接口
`GET https://api.parroto.app/api/lessons?topic_slug=...&limit=500` 下发，
需要页面端生成的短期 Bearer 令牌——由无头 Chrome 打开主题页从请求头捕获）。

流程：
  1. 抓取 https://parroto.app/topics，解析 __NEXT_DATA__ 拿到全部主题（slug / 名称 / 课程总数）
  2. 无头 Chrome 捕获公开接口的短期令牌，并发拉取每个主题的全部课程（limit=500）
  3. 合并去重（按课程 _id），输出 data/parroto_catalog.json
  4. 可选 --resolve-ids：用无头 Chrome 逐节打开课程详情页，读取 YouTube iframe 的 videoId
     （仅 type=youtube 的课程），结果缓存到 data/parroto_video_ids.json 并回填到目录

用法：
  python3 tools/sync_parroto_catalog.py                 # 只同步目录
  python3 tools/sync_parroto_catalog.py --resolve-ids   # 同时解析 YouTube videoId
  python3 tools/sync_parroto_catalog.py --html /tmp/parroto_topics.html  # 离线复用已保存的主题页
依赖：python3 标准库；node ≥ 22（内置 WebSocket）与本机 Chrome（仅令牌/视频 ID 解析需要）
"""
import argparse, html, json, os, re, subprocess, sys, time, urllib.request, urllib.error
from concurrent.futures import ThreadPoolExecutor
from collections import Counter
from datetime import datetime
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
URL = "https://parroto.app/topics"
API = "https://api.parroto.app/api"
CATALOG = ROOT / "data" / "parroto_catalog.json"
VIDEO_IDS = ROOT / "data" / "parroto_video_ids.json"
UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126 Safari/537.36"

# parroto 主题 → 客户端语料册中文主题桶（沿用 v1.x 的 14 个桶，另加 6 个扩展桶）
TOPIC_ZH = {
    "movie-short-clip": "影视片段", "entertainment": "影视片段",
    "daily-english-conversation": "日常对话", "listening-time": "日常对话", "travel-vlog": "日常对话",
    "learning-resources": "教育学习", "ted": "教育学习", "tutorial": "教育学习",
    "ielts-listening": "考试听力", "toeic-listening": "考试听力", "toefl-listening": "考试听力",
    "kids": "故事童话", "fairy-tale": "故事童话", "short-story": "故事童话",
    "us-uk-song": "歌曲音乐",
    "news": "新闻英语", "voa-learning-english": "新闻英语", "vietnam-today": "新闻英语",
    "bbc-learning-english": "社会与生活",
    "science-and-facts": "科学与自然",
    "podcast": "播客访谈",
    "ipa": "发音与语音",
    "food-drink": "美食文化",
    "animals-and-wildlife": "动物与自然",
    "business-english": "职场英语",
}


def get_html(path=None):
    if path:
        return Path(path).read_text(encoding="utf-8")
    req = urllib.request.Request(URL, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=40) as r:
        return r.read().decode("utf-8", "replace")


def parse_topics(s):
    m = re.search(r'<script id="__NEXT_DATA__"[^>]*>(.*?)</script>', s, re.S)
    if not m:
        raise SystemExit("topics 页缺少 __NEXT_DATA__")
    pp = json.loads(m.group(1))["props"]["pageProps"]
    out = []
    for c in pp.get("categories", []):
        out.append({
            "id": c.get("_id"), "name": c.get("name"), "slug": c.get("slug"),
            "order": c.get("order"), "totalLessons": c.get("total_lessons"),
            "url": f"https://parroto.app/topics/{c.get('slug')}",
            "topicZh": TOPIC_ZH.get(c.get("slug"), c.get("name")),
        })
    return out, pp


def token_via_chrome():
    r = subprocess.run(["node", str(HERE / "parroto_public_token.mjs")], capture_output=True, text=True, timeout=60)
    tok = (r.stdout or "").strip()
    if not tok.startswith("Bearer "):
        raise SystemExit("无法从无头 Chrome 捕获公开接口令牌：%s %s" % (r.stdout[:200], r.stderr[:200]))
    return tok


def fetch_topic_lessons(topic, token):
    slug = topic["slug"]
    url = f"{API}/lessons?limit=500&sort_by=order&topic_slug={slug}&page=1"
    last = None
    for attempt in range(4):
        try:
            req = urllib.request.Request(url, headers={
                "Authorization": token, "X-User-Timezone": "Asia/Bangkok",
                "Origin": "https://parroto.app", "Referer": "https://parroto.app/", "User-Agent": UA,
            })
            with urllib.request.urlopen(req, timeout=40) as r:
                j = json.load(r)
            return topic, j["data"]["data"]["lessons"]
        except Exception as e:  # noqa
            last = e
            time.sleep(0.5 * (attempt + 1))
    raise RuntimeError("拉取主题 %s 失败：%s" % (slug, last))


def duration_to_sec(d):
    try:
        parts = [int(x) for x in str(d).split(":")]
    except Exception:
        return 0
    if len(parts) == 2:
        return parts[0] * 60 + parts[1]
    if len(parts) == 3:
        return parts[0] * 3600 + parts[1] * 60 + parts[2]
    return 0


def resolve_ids(lessons):
    """课程详情页 SSR payload 是加密的，但渲染后会插入 YouTube iframe；用无头 Chrome 批量读取。"""
    cache = {}
    if VIDEO_IDS.exists():
        try:
            cache = json.loads(VIDEO_IDS.read_text(encoding="utf-8"))
        except Exception:
            cache = {}
    todo = [{"slug": l["slug"], "id": l["id"]} for l in lessons if l.get("type") == "youtube" and l.get("slug")]
    todo = [x for x in todo if not (cache.get(x["slug"], {}).get("videoId"))]
    if todo:
        tmp_in = ROOT / "data" / ".parroto_resolve_in.json"
        tmp_in.write_text(json.dumps(todo, ensure_ascii=False), encoding="utf-8")
        print(f"[resolve] 解析 {len(todo)} 节 YouTube 课程的 videoId（无头 Chrome 5 并发）...")
        r = subprocess.run(["node", str(HERE / "parroto_resolve_ids.mjs"), str(tmp_in), str(VIDEO_IDS), "5"],
                           text=True, timeout=3600)
        if r.returncode != 0:
            print("[resolve] 解析进程返回非零，沿用已缓存结果", file=sys.stderr)
        try:
            tmp_in.unlink()
        except OSError:
            pass
        try:
            cache = json.loads(VIDEO_IDS.read_text(encoding="utf-8"))
        except Exception:
            cache = {}
    return {k: v.get("videoId") for k, v in cache.items() if v.get("videoId")}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--html", help="已保存的 topics 页 HTML（离线复用）")
    ap.add_argument("--resolve-ids", action="store_true", help="解析 YouTube 课程的视频 ID（需要无头 Chrome）")
    ap.add_argument("--out", default=str(CATALOG))
    args = ap.parse_args()

    s = get_html(args.html)
    topics, pp = parse_topics(s)
    print(f"[topics] {len(topics)} 个主题；页面推荐 {sum(len(c.get('lessons') or []) for c in pp.get('categories', []))} 张卡片，站点声明课程总数 {sum(t['totalLessons'] or 0 for t in topics)}")

    token = token_via_chrome()
    print("[token] 已捕获公开接口令牌（短期）")
    t0 = time.time()
    all_lessons, seen = [], set()
    by_topic = {}
    with ThreadPoolExecutor(max_workers=10) as ex:
        futs = [ex.submit(fetch_topic_lessons, t, token) for t in topics]
        for fut in futs:
            topic, ls = fut.result()
            by_topic[topic["slug"]] = len(ls)
            for l in ls:
                if l["_id"] in seen:
                    continue
                seen.add(l["_id"])
                all_lessons.append({
                    "id": l["_id"], "title": l.get("title", ""), "slug": l.get("slug", ""),
                    "topic": topic["name"], "topicSlug": topic["slug"], "topicZh": topic["topicZh"],
                    "level": l.get("difficulty"), "duration": l.get("duration"),
                    "durationSec": duration_to_sec(l.get("duration")),
                    "views": l.get("total_view_count", 0), "order": l.get("order"),
                    "type": l.get("type"), "isPro": bool(l.get("is_pro")),
                    "source": l.get("type"), "thumbnail": l.get("thumbnail"),
                    "modes": ["Dictation", "Shadowing"], "youtubeId": None,
                })
            print(f"  {topic['slug']:<30} api={len(ls):>4} total={topic['totalLessons']}")
    print(f"[fetch] 全站课程 {len(all_lessons)} 条（去重后），耗时 {time.time() - t0:.1f}s")

    if args.resolve_ids:
        mapping = resolve_ids(all_lessons)
        for l in all_lessons:
            l["youtubeId"] = mapping.get(l["slug"])
        print("[resolve] YouTube videoId 命中 %d / %d" % (sum(1 for l in all_lessons if l.get("youtubeId")),
                                                          sum(1 for l in all_lessons if l.get("type") == "youtube")))

    def dist(key):
        return dict(sorted(Counter(l.get(key) for l in all_lessons).items(), key=lambda kv: str(kv[0])))

    now = datetime.now().astimezone().isoformat(timespec="seconds")
    data = {
        "meta": {
            "source": "parroto.app/topics（全站 25 个主题 · 全量课程清单）",
            "sourceUrl": URL,
            "fetchedAt": now,
            "usage": "家庭内部学习使用，不二次发布课程内容；课程视频与字幕流均在播放时向 YouTube 在线请求，不随 APK 分发。",
            "topicCount": len(topics),
            "lessonCount": len(all_lessons),
            "typeDistribution": dist("type"),
            "levelDistribution": dist("level"),
            "topicLessonCounts": by_topic,
            "youtubeIdResolved": sum(1 for l in all_lessons if l.get("youtubeId")),
        },
        "topics": topics,
        "lessons": all_lessons,
    }
    out = Path(args.out)
    out.write_text(json.dumps(data, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print(f"[out] {out} {out.stat().st_size / 1024:.1f} KB | 主题 {len(topics)} | 课程 {len(all_lessons)} | {data['meta']['typeDistribution']}")


if __name__ == "__main__":
    main()
