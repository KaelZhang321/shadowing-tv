#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""整句切分算法 A/B 评测：旧版（按字符比例 + 硬切）vs v1.4（SBD + ASR 校准 + DP）。

用法：python3 tools/eval_sentence_split.py [--cache /tmp/shadowing_online_cache_fresh] [--n 120]
指标口径：句末标点结尾率（整句率）、逗号/半句结尾率、小写开头率、超长/碎片比例、
          句间时间重叠、首词距句首 / 末词距句尾（吞词风险）。
"""
import argparse, glob, json, os, random, re, statistics, sys
from collections import Counter

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import fetch_youtube_corpus as F  # noqa: E402


def sentences_of(events, asr, algo):
    if algo == 'legacy':
        ss = F.build_sentences(events)
        cur = 0
        for s in ss:
            w, cur = F.align_words(s, asr, cur)
            s['words'] = w
        return ss
    return F.segment_sentences(events, asr)


def metrics(ss):
    if not ss:
        return {}
    endp = lambda t: t.rstrip('"\'”’)]} ').endswith(('.', '?', '!'))
    wc = [len(s['text'].split()) for s in ss]
    d = [s['durMs'] for s in ss]
    lead, tail, ov, gaps = [], [], 0, []
    for i, s in enumerate(ss):
        w = s.get('words') or []
        if w:
            lead.append(w[0]['t'])
            tail.append(s['durMs'] - w[-1]['t'])
        if i:
            g = s['startMs'] - ss[i - 1]['endMs']
            gaps.append(g)
            if g < 0:
                ov += 1
    return {
        '句数': len(ss),
        '整句率%': round(100 * sum(endp(s['text']) for s in ss) / len(ss), 1),
        '逗号结尾%': round(100 * sum(s['text'].rstrip().endswith((',', ';', ':', '-')) for s in ss) / len(ss), 1),
        '小写开头%': round(100 * sum(s['text'][:1].islower() for s in ss) / len(ss), 1),
        '平均词数': round(statistics.mean(wc), 1),
        '>22词%': round(100 * sum(x > 22 for x in wc) / len(wc), 1),
        '平均时长ms': round(statistics.mean(d)),
        '<700ms碎片': sum(x < 700 for x in d),
        '>15s长句%': round(100 * sum(x > 15000 for x in d) / len(d), 1),
        '首词距句首ms': round(statistics.mean(lead)) if lead else 0,
        '末词距句尾ms': round(statistics.mean(tail)) if tail else 0,
        '末词<120ms%': round(100 * sum(x < 120 for x in tail) / len(tail), 1) if tail else 0,
        '相邻重叠': ov,
        '中位间隙ms': round(statistics.median(gaps)) if gaps else 0,
    }


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--cache', default='/tmp/shadowing_online_cache_fresh')
    ap.add_argument('--n', type=int, default=120)
    ap.add_argument('--seed', type=int, default=42)
    ap.add_argument('--json', default='')
    a = ap.parse_args()
    vids = []
    for p in glob.glob(os.path.join(a.cache, '*.en.json3')):
        v = os.path.basename(p)[:-len('.en.json3')]
        if os.path.exists(os.path.join(a.cache, v + '.en-orig.json3')):
            vids.append(v)
    random.seed(a.seed)
    random.shuffle(vids)
    vids = vids[:a.n]
    agg = {'legacy': [], 'new': []}
    used = 0
    for v in vids:
        try:
            ev = F.read_human_events(os.path.join(a.cache, v + '.en.json3'))
            asr = F.read_asr_words(os.path.join(a.cache, v + '.en-orig.json3'))
            if len(ev) < 8:
                continue
            for algo in ('legacy', 'new'):
                ss = sentences_of(ev, asr, algo)
                if ss:
                    agg[algo].append(metrics(ss))
            used += 1
        except Exception as e:
            print('[warn]', v, e, file=sys.stderr)
    print(f'评测视频 {used} 个（缓存 {a.cache}）')
    keys = ['句数', '整句率%', '逗号结尾%', '小写开头%', '平均词数', '>22词%',
            '平均时长ms', '<700ms碎片', '>15s长句%', '首词距句首ms', '末词距句尾ms',
            '末词<120ms%', '相邻重叠', '中位间隙ms']
    # 加权汇总：计数类求和、比例类按句数加权
    count_keys = {'句数', '<700ms碎片', '相邻重叠'}
    def fused(rows):
        tot = sum(r['句数'] for r in rows)
        o = {}
        for k in keys:
            if k in count_keys:
                o[k] = sum(r[k] for r in rows)
            elif k.endswith('%'):
                o[k] = round(sum(r[k] * r['句数'] for r in rows) / tot, 1)
            else:
                o[k] = round(sum(r[k] * r['句数'] for r in rows) / tot, 1)
        return o
    L, N = fused(agg['legacy']), fused(agg['new'])
    print(f"{'指标':<16}{'旧版':>12}{'v1.4':>12}{'变化':>12}")
    for k in keys:
        d = N[k] - L[k]
        print(f'{k:<16}{L[k]:>12}{N[k]:>12}{d:>+12}')
    if a.json:
        json.dump({'videos': used, 'legacy': L, 'new': N}, open(a.json, 'w'), ensure_ascii=False, indent=2)
        print('[out]', a.json)


if __name__ == '__main__':
    main()
