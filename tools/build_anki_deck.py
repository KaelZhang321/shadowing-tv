#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
构建「鹦鹉跟读 TV」内置 Anki 词库（v0.7）
================================================
输入：
  data/youtube_corpus.json     真实语料（10 个 TED / TED-Ed 视频离线预览节全文）
  data/dict_src/*.json         开源词表（qwerty-learner 仓库，首次运行自动下载并缓存）
                               CET4_T / CET6_T / IELTS_3_T / TOEFL_3_T / top2000words /
                               4000_Essential_English_Words-meaning
输出：
  data/anki_deck.json          内置词库：词形索引 idx / 词形说明 note / 词条 words
  （--embed 产品原型_C在线.html）把词库内嵌进原型 `const DECK = {...};` 一行

用法：
  python3 tools/build_anki_deck.py
  python3 tools/build_anki_deck.py --embed 产品原型_C在线.html
"""
import argparse
import json
import os
import re
import sys
import time
import urllib.request

BASE = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DATA = os.path.join(BASE, 'data')
SRC_DIR = os.path.join(DATA, 'dict_src')
RAW = 'https://raw.githubusercontent.com/RealKai42/qwerty-learner/master/public/dicts/'

# 词表来源：先出现的优先贡献中文释义；多部收录则叠加牌组标签
# 说明：qwerty-learner 的 top2000words 只有英文词性（如 "noun, verb"），仅用作词性来源；
#       CET4_T 等词表并非全量，因此把朗文 3000 / 牛津 5000 / 高频 5000 放在释义优先级前面。
SOURCES = [
    ('Longman_Communication_3000.json', '朗文 3000'),
    ('Oxford5000.json', '牛津 5000'),
    ('common5000.json', '高频 5000'),
    ('CET4_T.json', 'CET-4'),
    ('CET6_T.json', 'CET-6'),
    ('IELTS_3_T.json', 'IELTS'),
    ('TOEFL_3_T.json', 'TOEFL'),
]
POS_SRC = 'top2000words.json'
TAG_ORDER = ['CET-4', 'CET-6', 'IELTS', 'TOEFL', '朗文 3000', '牛津 5000', '高频 5000']
POS_MAP = {'noun': 'n.', 'verb': 'v.', 'adjective': 'adj.', 'adverb': 'adv.', 'pronoun': 'pron.',
           'preposition': 'prep.', 'conjunction': 'conj.', 'determiner': 'det.', 'interjection': 'interj.',
           'number': 'num.', 'numeral': 'num.', 'article': 'art.', 'modal': 'modal v.', 'exclamation': 'interj.'}

# ============================================================
# 1. 功能词 / 缩略 / 不规则词形 / 弱读
# ============================================================
STOP = set('''a an the and or but nor so yet for of to in on at by with from into onto upon about above below
under over between among through during before after since until till as than that this these those it its
he him his she her hers they them their theirs we us our ours you your yours i me my mine who whom whose
which what when where why how if whether though although because while unless whereas
is am are was were be been being have has had having do does did done doing will would shall should can
could may might must not no never there here some any all both each every either neither much many more most
few less least other others another such own same too very just only also even still already ever once again
then now up down out off away back well'''.split())

WEAK = {
    'the': '/ðə/（辅音前）· /ði/（元音前）', 'a': '/ə/', 'an': '/ən/', 'to': '/tə/（辅音前）· /tu/（元音前）',
    'of': '/əv/，常进一步弱读为 /ə/', 'and': '/ən/ 或 /n/', 'or': '/ə/', 'for': '/fə/', 'from': '/frəm/',
    'at': '/ət/', 'as': '/əz/', 'than': '/ðən/', 'that': '/ðət/（连词）', 'can': '/kən/', 'could': '/kəd/',
    'have': '/həv/ 或 /əv/', 'has': '/həz/ 或 /əz/', 'had': '/həd/ 或 /əd/', 'was': '/wəz/', 'were': '/wə/',
    'are': '/ə/', 'am': '/əm/', 'is': '/ɪz/ · /z/ · /s/', 'be': '/bi/ 常弱读为 /bɪ/', 'do': '/də/（助动词）',
    'does': '/dəz/', 'did': '/dɪd/ 轻读', 'you': '/jə/', 'your': '/jə/', 'he': '/hi/ 常弱读为 /i/',
    'she': '/ʃi/ 常弱读为 /ʃɪ/', 'him': '/ɪm/', 'her': '/hə/（宾格）· /ɜː/（物主）', 'his': '/ɪz/',
    'them': '/ðəm/ 或 /əm/', 'they': '/ðeɪ/ 轻读', 'we': '/wi/ 轻读', 'us': '/əs/', 'me': '/mi/ 轻读',
    'my': '/mi/ 轻读', 'will': '/wəl/ 或 /əl/', 'would': '/wəd/ 或 /d/', 'shall': '/ʃəl/', 'should': '/ʃəd/',
    'must': '/məst/', 'may': '/mə/', 'might': '/mət/', 'not': '/n̩t/ 与助动词缩成 n\'t', 'there': '/ðə/',
    'some': '/səm/', 'such': '/sətʃ/', 'but': '/bət/', 'so': '/sə/', 'no': '/nə/', 'when': '/wən/',
    'what': '/wət/', 'which': '/wɪtʃ/ 轻读', 'who': '/hu/ 轻读', 'how': '/haʊ/ 轻读', 'this': '/ðɪs/ 轻读',
    'these': '/ðiːz/ 轻读', 'those': '/ðəʊz/ 轻读', 'then': '/ðən/', 'now': '/nəʊ/ 轻读', 'just': '/dʒəs/',
    'in': '/ɪn/ 轻读', 'on': '/ɒn/ 轻读', 'if': '/ɪf/ 轻读', 'it': '/ɪt/ 轻读', 'its': '/ɪts/ 轻读',
    'our': '/ɑː/ 或 /ə/', 'up': '/əp/ 轻读', 'out': '/aʊt/ 轻读', 'into': '/ˈɪntə/', 'about': '/əˈbaʊt/ 轻读',
    'any': '/ˈeni/', 'every': '/ˈevri/',
}

CONTRACTIONS = {
    "i'm": 'i am', "i've": 'i have', "i'll": 'i will', "i'd": 'i would',
    "you're": 'you are', "you've": 'you have', "you'll": 'you will', "you'd": 'you would',
    "he's": 'he is', "he'll": 'he will', "he'd": 'he would',
    "she's": 'she is', "she'll": 'she will', "she'd": 'she would',
    "it's": 'it is', "it'll": 'it will', "it'd": 'it would',
    "we're": 'we are', "we've": 'we have', "we'll": 'we will', "we'd": 'we would',
    "they're": 'they are', "they've": 'they have', "they'll": 'they will', "they'd": 'they would',
    "that's": 'that is', "that'll": 'that will', "that'd": 'that would',
    "there's": 'there is', "there'll": 'there will', "there'd": 'there would', "here's": 'here is',
    "what's": 'what is', "what're": 'what are', "what'll": 'what will', "what'd": 'what did',
    "who's": 'who is', "who're": 'who are', "who'll": 'who will', "who'd": 'who would',
    "where's": 'where is', "where'd": 'where did', "when's": 'when is', "why's": 'why is', "how's": 'how is',
    "let's": 'let us', "aren't": 'are not', "isn't": 'is not', "wasn't": 'was not', "weren't": 'were not',
    "don't": 'do not', "doesn't": 'does not', "didn't": 'did not', "haven't": 'have not',
    "hasn't": 'has not', "hadn't": 'had not', "won't": 'will not', "wouldn't": 'would not',
    "can't": 'cannot', "couldn't": 'could not', "shouldn't": 'should not', "mustn't": 'must not',
    "mightn't": 'might not', "needn't": 'need not', "shan't": 'shall not', "ain't": 'am not',
    "oughtn't": 'ought not', "daren't": 'dare not',
}

IRREGULAR = {
    'am': 'be', 'is': 'be', 'are': 'be', 'was': 'be', 'were': 'be', 'been': 'be', 'being': 'be',
    'has': 'have', 'had': 'have', 'having': 'have', 'does': 'do', 'did': 'do', 'done': 'do', 'doing': 'do',
    'said': 'say', 'made': 'make', 'took': 'take', 'taken': 'take', 'came': 'come', 'went': 'go', 'gone': 'go',
    'got': 'get', 'gotten': 'get', 'knew': 'know', 'known': 'know', 'thought': 'think', 'saw': 'see', 'seen': 'see',
    'gave': 'give', 'given': 'give', 'found': 'find', 'told': 'tell', 'became': 'become', 'left': 'leave',
    'felt': 'feel', 'brought': 'bring', 'began': 'begin', 'begun': 'begin', 'kept': 'keep', 'held': 'hold',
    'wrote': 'write', 'written': 'write', 'stood': 'stand', 'heard': 'hear', 'meant': 'mean', 'met': 'meet',
    'paid': 'pay', 'ran': 'run', 'spoke': 'speak', 'spoken': 'speak', 'grew': 'grow', 'grown': 'grow',
    'lost': 'lose', 'fell': 'fall', 'fallen': 'fall', 'sent': 'send', 'built': 'build', 'understood': 'understand',
    'drew': 'draw', 'drawn': 'draw', 'broke': 'break', 'broken': 'break', 'spent': 'spend', 'chose': 'choose',
    'chosen': 'choose', 'drove': 'drive', 'driven': 'drive', 'bought': 'buy', 'wore': 'wear', 'worn': 'wear',
    'taught': 'teach', 'caught': 'catch', 'sang': 'sing', 'sung': 'sing', 'sat': 'sit', 'slept': 'sleep',
    'won': 'win', 'flew': 'fly', 'flown': 'fly', 'drank': 'drink', 'drunk': 'drink', 'ate': 'eat', 'eaten': 'eat',
    'rose': 'rise', 'risen': 'rise', 'shook': 'shake', 'shaken': 'shake', 'threw': 'throw', 'thrown': 'throw',
    'swam': 'swim', 'swum': 'swim', 'forgot': 'forget', 'forgotten': 'forget', 'hid': 'hide', 'hidden': 'hide',
    'rode': 'ride', 'ridden': 'ride', 'rang': 'ring', 'rung': 'ring', 'led': 'lead', 'fed': 'feed', 'hung': 'hang',
    'shot': 'shoot', 'lit': 'light', 'struck': 'strike', 'stuck': 'stick', 'swept': 'sweep', 'slid': 'slide',
    'laid': 'lay', 'lied': 'lie', 'bound': 'bind', 'wound': 'wind', 'tore': 'tear', 'torn': 'tear',
    'bore': 'bear', 'born': 'bear', 'beaten': 'beat', 'blew': 'blow', 'blown': 'blow', 'fled': 'flee',
    'froze': 'freeze', 'frozen': 'freeze', 'lent': 'lend', 'shone': 'shine', 'sank': 'sink', 'sunk': 'sink',
    'sought': 'seek', 'sold': 'sell', 'sped': 'speed', 'sprang': 'spring', 'stole': 'steal', 'stolen': 'steal',
    'swore': 'swear', 'sworn': 'swear', 'wept': 'weep', 'children': 'child', 'people': 'person', 'men': 'man',
    'women': 'woman', 'lives': 'life', 'wives': 'wife', 'knives': 'knife', 'leaves': 'leaf', 'halves': 'half',
    'feet': 'foot', 'teeth': 'tooth', 'geese': 'goose', 'mice': 'mouse', 'better': 'good', 'best': 'good',
    'worse': 'bad', 'worst': 'bad', 'more': 'much', 'most': 'much', 'less': 'little', 'least': 'little',
    'further': 'far', 'farther': 'far', 'data': 'datum', 'media': 'medium', 'criteria': 'criterion',
    'phenomena': 'phenomenon', 'analyses': 'analysis', 'crises': 'crisis', 'theses': 'thesis', 'bases': 'basis',
    'quizzes': 'quiz', 'reflexes': 'reflex', 'going': 'go',
}
# 口语拼写变体 → 标准词
ALIAS = {'rowdie': ('rowdy', '口语拼写变体 = rowdy'), 'r-o-w-d-i-e': ('rowdy', '歌里逐字母拼出的 = rowdy')}

# 开源词表仍未覆盖的词（专业术语 / 人名地名 / 口语拼写），手工补释义
MANUAL = {
    'go': ('去；走；进行', 'v.'), 'rowdy': ('喧闹的；吵闹的人', 'adj./n.'),
    'storyteller': ('讲故事的人；故事讲述者', 'n.'), 'cortisol': ('皮质醇（压力激素）', 'n.'),
    'iq': ('智商（intelligence quotient）', 'n.'), 'craziness': ('疯狂；荒唐', 'n.'),
    'hippocampus': ('海马体（大脑的记忆中枢）', 'n.'), 'hpa': ('HPA 轴（下丘脑-垂体-肾上腺）', 'n.'),
    'hypothalamus': ('下丘脑', 'n.'), 'idly': ('闲着；漫无目的地', 'adv.'), 'kg': ('千克（kilogram）', 'n.'),
    'adrenal': ('肾上腺的；肾上腺', 'adj./n.'), 'adventureland': ('冒险乐园', 'n.'),
    'amygdala': ('杏仁核（大脑情绪中枢）', 'n.'), 'analytical': ('分析的；善于分析的', 'adj.'),
    'antisocial': ('反社会的；不合群的', 'adj.'), 'behold': ('看；注视（书面）', 'v.'),
    'canine': ('犬的；犬齿', 'adj./n.'), 'deprivation': ('剥夺；匮乏', 'n.'),
    'downright': ('完全的；彻头彻尾的', 'adj./adv.'), 'endocrine': ('内分泌的', 'adj.'),
    'frontal': ('额部的；前面的（frontal lobe 额叶）', 'adj.'), 'glucose': ('葡萄糖', 'n.'),
    'grader': ('…年级学生（first-grader 等）', 'n.'), 'hindsight': ('后见之明（hindsight is 20/20）', 'n.'),
    'huckster': ('兜售者；骗子', 'n.'), 'integrative': ('综合的；整合的', 'adj.'),
    'keg': ('小桶（keg party 桶装啤酒派对）', 'n.'), 'lobe': ('叶（脑叶、肺叶）', 'n.'),
    'lumpy': ('凹凸不平的；块状的', 'adj.'), 'millennial': ('千禧一代的；千禧一代', 'n./adj.'),
    'monolingual': ('单语的；只会一种语言的', 'adj.'), 'moody': ('情绪化的；喜怒无常的', 'adj.'),
    'multilingual': ('多语的；会多种语言的', 'adj.'), 'neural': ('神经的', 'adj.'),
    'neurolinguist': ('神经语言学家', 'n.'), 'neuroscience': ('神经科学', 'n.'),
    'nightgown': ('睡袍', 'n.'), 'parallelogram': ('平行四边形', 'n.'),
    'parietal': ('顶叶的（parietal lobe 顶叶）', 'adj.'), 'pituitary': ('脑垂体', 'n.'),
    'pixie': ('小精灵', 'n.'), 'quiz': ('小测验', 'n.'), 'reflex': ('反射；本能反应', 'n.'),
    'scant': ('很少的；不足的', 'adj.'), 'stratospheric': ('平流层的；极高的', 'adj.'),
    'stressful': ('压力大的', 'adj.'), 'striatum': ('纹状体（大脑奖励回路）', 'n.'),
    'subtitle': ('字幕', 'n.'), 'thalamus': ('丘脑', 'n.'), 'two-year': ('两年的（复合词，作定语）', 'adj.'),
    'unlock': ('解锁；释放（潜力）', 'v.'),
    'unsupported': ('无支持的；未证实的', 'adj.'), 'versa': ('（vice versa）反之亦然', 'adv.'),
    'wreak': ('造成（破坏）；发泄（wreak havoc）', 'v.'), 'yoga': ('瑜伽', 'n.'),
    'kelsey': ('凯尔茜（人名）', 'n.'), 'gabriella': ('加布里埃拉（人名）', 'n.'), 'lela': ('莉拉（人名）', 'n.'),
    'william': ('威廉（人名）', 'n.'), 'harvard': ('哈佛（大学）', 'n.'), 'peru': ('秘鲁', 'n.'), 'york': ('约克（地名）', 'n.'),
    's': ('字母 s；缩略里的 -\'s = is / has / us', 'n.'),
}

# ============================================================
# 2. 词根 / 前缀 / 后缀表
# ============================================================
ROOTS = {
    # 人 / 身体 / 生命
    'anthrop': '人类', 'bio': '生命', 'psych': '心理 / 精神', 'neur': '神经', 'cardi': '心脏', 'cerebr': '大脑',
    'derm': '皮肤', 'dent': '牙', 'gastr': '胃', 'osteo': '骨', 'pod': '足', 'ped': '脚 / 儿童', 'man': '手',
    'manu': '手', 'capit': '头', 'corpor': '身体', 'corp': '身体', 'carn': '肉', 'sangu': '血', 'somat': '身体',
    'rhin': '鼻', 'stomat': '口', 'ophthalm': '眼', 'hepat': '肝',
    # 自然
    'geo': '地球 / 土地', 'hydro': '水', 'hydr': '水', 'aqua': '水', 'therm': '热', 'thermo': '热', 'phot': '光',
    'photo': '光', 'luc': '光', 'lumin': '光', 'sol': '太阳 / 单独', 'luna': '月亮', 'astr': '星', 'astro': '星',
    'cosm': '宇宙', 'chron': '时间', 'tempor': '时间', 'ann': '年', 'mar': '海', 'terr': '土地', 'lith': '石',
    'petr': '石', 'aer': '空气', 'pyro': '火', 'ign': '火', 'phon': '声音', 'son': '声音', 'aud': '听',
    'acous': '声音', 'dynam': '力', 'dyn': '力', 'erg': '工作 / 力', 'mechan': '机械', 'electr': '电',
    'magnet': '磁', 'scop': '看 / 观察', 'metr': '测量', 'meter': '测量', 'grav': '重', 'lev': '轻 / 举',
    'morph': '形状', 'form': '形状', 'cycl': '圆 / 环', 'sphere': '球', 'gon': '角',
    # 社会 / 语言 / 法律
    'dem': '人民', 'popul': '人民', 'civ': '公民', 'urb': '城市', 'polit': '城邦 / 政治', 'econom': '家政 / 经济',
    'soci': '社会 / 同伴', 'commun': '共同', 'ethn': '民族', 'lingu': '语言', 'gloss': '舌头 / 语言',
    'nomin': '名字', 'onym': '名字', 'voc': '叫 / 声音', 'vok': '叫 / 声音', 'loqu': '说', 'locut': '说',
    'log': '说 / 学科', 'graph': '写 / 画', 'gram': '写 / 记录', 'scrib': '写', 'script': '写', 'liter': '文字',
    'leg': '读 / 选 / 法律', 'lect': '读 / 选 / 收集', 'lig': '选 / 读', 'jur': '法律', 'jud': '判断',
    'just': '公正', 'cred': '相信', 'fid': '信任', 'ver': '真实', 'test': '证明', 'prob': '证明 / 试验',
    'prov': '证明', 'sci': '知道', 'cogn': '知道', 'gnos': '知道', 'mem': '记忆', 'soph': '智慧', 'the': '神',
    'theo': '神', 'sacr': '神圣', 'sanct': '神圣', 'arch': '统治 / 首要 / 古老', 'domin': '主人 / 统治',
    'reg': '统治 / 规则', 'rect': '直 / 正', 'norm': '规范', 'ordin': '顺序', 'fin': '结束 / 界限',
    'termin': '界限',
    # 动作：做 / 拿 / 放 / 走
    'ag': '做 / 驱动', 'act': '做', 'agit': '搅动', 'fac': '做', 'fact': '做', 'fect': '做', 'fic': '做',
    'oper': '工作', 'labor': '劳动', 'creat': '创造', 'cresc': '生长', 'cruit': '生长 / 增加', 'aug': '增加',
    'cap': '拿 / 抓', 'capt': '拿 / 抓', 'cept': '拿 / 取', 'ceiv': '拿 / 取', 'cip': '拿 / 取', 'cup': '拿 / 抓',
    'prehend': '抓', 'prehens': '抓', 'ten': '握 / 持', 'tain': '握 / 持', 'tent': '握 / 持', 'hab': '拥有 / 居住',
    'hibit': '拥有 / 持有', 'her': '粘附', 'hes': '粘附', 'sequ': '跟随', 'secut': '跟随', 'sect': '切',
    'seg': '切', 'cid': '切 / 杀', 'cis': '切 / 杀', 'tom': '切', 'fract': '打碎', 'frag': '打碎', 'rupt': '破',
    'duc': '引导', 'duct': '引导', 'fer': '带来 / 拿', 'lat': '带来 / 拿', 'port': '搬运 / 港口', 'miss': '送 / 放',
    'mit': '送 / 放', 'pel': '推', 'puls': '推', 'ject': '投掷', 'tract': '拉', 'press': '压', 'prem': '压',
    'string': '拉紧', 'strict': '拉紧', 'tend': '伸展 / 趋向', 'tens': '伸展', 'tort': '扭曲', 'vers': '转',
    'vert': '转', 'volv': '滚 / 转', 'volut': '滚 / 转', 'flect': '弯', 'flex': '弯', 'clin': '倾斜',
    'plic': '折叠', 'plex': '折叠', 'ply': '折叠', 'vol': '意愿 / 飞', 'volunt': '意愿', 'pend': '悬挂 / 称量',
    'pens': '悬挂 / 衡量', 'pond': '重量', 'quer': '寻求 / 抱怨', 'quir': '寻求', 'quest': '寻求',
    # 站 / 坐 / 来 / 走
    'sta': '站立', 'stat': '站立 / 状态', 'stit': '站立 / 建立', 'sist': '站立', 'sid': '坐', 'sed': '坐',
    'sess': '坐', 'cumb': '躺', 'cub': '躺', 'ven': '来', 'vent': '来', 'vad': '走', 'vas': '走', 'ced': '走 / 让',
    'ceed': '走', 'cess': '走', 'gress': '走', 'grad': '步 / 级', 'ambul': '走', 'migr': '迁移', 'curr': '跑',
    'curs': '跑', 'cour': '跑', 'via': '路', 'err': '漫游 / 犯错', 'flu': '流', 'flux': '流', 'fluct': '流动',
    # 看 / 说 / 唱
    'spec': '看', 'spect': '看', 'spic': '看', 'vid': '看', 'vis': '看', 'dic': '说 / 宣告', 'dict': '说 / 宣告',
    'nunci': '宣布', 'vinc': '征服 / 宣告', 'claim': '喊', 'clam': '喊', 'cit': '喊 / 引用', 'cant': '唱',
    'chant': '唱',
    # 生命 / 感受 / 心
    'anim': '生命 / 精神', 'viv': '活', 'vit': '生命', 'mort': '死', 'mor': '死', 'nasc': '出生', 'nat': '出生',
    'gen': '产生 / 种族', 'sens': '感觉', 'sent': '感觉', 'path': '感情 / 病痛', 'pass': '忍受 / 通过',
    'pati': '忍受', 'am': '爱', 'amor': '爱', 'phil': '爱', 'tim': '害怕', 'horr': '恐惧', 'phob': '恐惧',
    'dubi': '怀疑', 'somn': '睡', 'hypn': '睡', 'spir': '呼吸 / 精神', 'hal': '呼吸', 'vig': '活力',
    # 数 / 量 / 大小
    'numer': '数', 'mens': '测量', 'mod': '尺度 / 方式', 'magn': '大', 'grand': '大', 'maxim': '最大',
    'major': '更大', 'multi': '多', 'mult': '多', 'poly': '多', 'plur': '多', 'omni': '全', 'tot': '全部',
    'integr': '完整', 'min': '小', 'minut': '小 / 细', 'micro': '微小', 'macro': '宏大', 'brev': '短',
    'long': '长', 'equ': '相等', 'par': '相等 / 旁边', 'simil': '相似', 'simul': '相似', 'quant': '多少',
    'mill': '千', 'cent': '百',
    # 空间 / 时间
    'medi': '中间', 'centr': '中心', 'circ': '圆 / 环', 'circum': '周围', 'loc': '地方', 'vicin': '邻近',
    'proxim': '接近', 'inter': '之间', 'intra': '内部', 'extra': '外部', 'extern': '外部', 'intern': '内部',
    'ultra': '超越', 'trans': '穿过', 'retro': '向后', 'post': '后', 'pre': '前', 'ante': '前', 'prim': '第一',
    'princ': '第一 / 原则', 'nov': '新', 'neo': '新', 'uni': '一', 'mono': '单一', 'mon': '单一 / 提醒',
    'bi': '二', 'tri': '三', 'quadr': '四', 'semi': '半', 'hemi': '半', 'alter': '其他', 'ali': '其他',
    'auto': '自己', 'ident': '相同', 'sim': '相同', 'temp': '时间', 'sen': '老', 'bas': '基础', 'fund': '基础',
    'found': '基础', 'cert': '确定', 'cris': '判断 / 危机', 'crit': '判断', 'crimin': '罪 / 区分', 'liber': '自由',
    'serv': '服务 / 保持', 'salv': '救', 'sal': '盐', 'salu': '健康', 'sanit': '健康', 'val': '强壮 / 价值',
    'vail': '强壮 / 价值', 'valu': '价值', 'vict': '征服', 'fam': '家庭', 'fil': '子女 / 线', 'frater': '兄弟',
    'matr': '母亲', 'mater': '母亲', 'patr': '父亲', 'pater': '父亲', 'dorm': '睡', 'strat': '层', 'tact': '接触',
    'tang': '接触', 'teg': '接触', 'pac': '和平', 'paci': '和平', 'bell': '战争', 'milit': '士兵',
    'arm': '武器 / 军队', 'mand': '命令', 'monstr': '展示', 'demo': '证明 / 人民', 'plaud': '拍手', 'rid': '笑',
    'ris': '笑', 'lud': '玩', 'lus': '玩', 'sign': '记号', 'fig': '形状 / 塑造', 'fict': '塑造', 'doc': '教 / 文档',
    'doct': '教', 'disc': '学', 'calcul': '计算', 'rot': '轮 / 转', 'trop': '转', 'alt': '高', 'acr': '尖 / 顶',
    'poss': '能', 'pot': '能', 'vulner': '伤', 'linguist': '语言', 'priv': '剥夺 / 私人',
    'lyt': '分解 / 分析', 'lys': '分解 / 分析', 'lyz': '分解 / 分析', 'lock': '锁', 'stress': '拉紧 / 压力', 'heal': '健康 / 治愈',
    'hind': '后面', 'sight': '看', 'stand': '站 / 立',
}
ROOTS = {k: v for k, v in ROOTS.items() if v and not k[-1].isdigit()}
# 同族归并：一个词根可归到多个可识别父组（只影响「相似 / 同根词」，不影响拆分）
ROOT_PARENT = {'thermo': 'therm', 'photo': 'phot', 'hydr': 'hydro', 'astro': 'astr', 'manu': 'man', 'corp': 'corpor',
               'dyn': 'dynam', 'meter': 'metr', 'vok': 'voc', 'locut': 'loqu', 'lect': 'leg', 'lig': 'leg',
               'vinc': 'vict', 'prehens': 'prehend', 'secut': 'sequ', 'duct': 'duc', 'cept': 'cap', 'ceiv': 'cap',
               'cip': 'cap', 'capt': 'cap', 'miss': 'mit', 'puls': 'pel', 'tens': 'tend', 'tort': 'vers',
               'vert': 'vers', 'volut': 'volv', 'flex': 'flect', 'plex': 'plic', 'ply': 'plic', 'stat': 'sta',
               'stit': 'sta', 'sist': 'sta', 'sess': 'sid', 'cub': 'cumb', 'ceed': 'ced', 'cess': 'ced',
               'curs': 'curr', 'flux': 'flu', 'spect': 'spec', 'spic': 'spec', 'dict': 'dic', 'clam': 'claim',
               'vit': 'viv', 'mor': 'mort', 'nat': 'nasc', 'simul': 'simil', 'numer': 'numer', 'princ': 'prim',
               'cresc': 'creat', 'pater': 'patr', 'mater': 'matr', 'dorm': 'somn', 'tang': 'tact', 'teg': 'tact',
               'paci': 'pac', 'doct': 'doc', 'fict': 'fig', 'monstr': 'mon', 'valu': 'val', 'vail': 'val',
               'sanit': 'salu', 'pot': 'poss'}

PREFIXES = {
    'a': '加强 / 处于…', 'ab': '离开', 'abs': '离开', 'ad': '向 / 去', 'ac': '向 / 去', 'af': '向 / 去',
    'ag': '向 / 去', 'al': '向 / 去', 'ap': '向 / 去', 'ar': '向 / 去', 'as': '向 / 去', 'at': '向 / 去',
    'ante': '在前', 'anti': '反对', 'ant': '反对', 'arch': '首要 / 原始', 'auto': '自己', 'be': '使…',
    'bene': '好', 'ben': '好', 'bi': '二', 'bin': '二', 'circum': '周围', 'circu': '周围', 'co': '共同',
    'col': '共同', 'com': '共同', 'con': '共同', 'cor': '共同', 'contra': '相反', 'contro': '相反',
    'counter': '相反', 'de': '向下 / 去除', 'di': '分开 / 二', 'dia': '穿过', 'dif': '分开', 'dis': '分开 / 否定',
    'dys': '坏 / 困难', 'e': '出 / 向外', 'ef': '出', 'ex': '出 / 向外', 'extra': '超出', 'extro': '向外',
    'em': '使…进入', 'en': '使…进入', 'endo': '内部', 'epi': '在…上', 'eu': '好', 'fore': '在前', 'for': '在前',
    'hemi': '半', 'hyper': '超过 / 过度', 'hypo': '在下 / 不足', 'il': '不 / 向内', 'im': '不 / 向内',
    'in': '不 / 向内', 'ir': '不 / 向内', 'inter': '在…之间', 'intra': '在…内部', 'intro': '向内', 'kilo': '千',
    'macro': '大', 'mal': '坏', 'male': '坏', 'micro': '微小', 'mid': '中间', 'mini': '小', 'mis': '错误',
    'mono': '单一', 'multi': '多', 'neo': '新', 'non': '非', 'ob': '反对 / 朝向', 'oc': '反对 / 朝向',
    'of': '反对 / 朝向', 'op': '反对 / 朝向', 'omni': '全部', 'out': '超过 / 向外', 'over': '过度 / 在上',
    'para': '旁边 / 辅助', 'per': '贯穿 / 完全', 'peri': '周围', 'poly': '多', 'post': '在后',
    'pre': '在前 / 预先', 'pro': '向前 / 支持', 'proto': '最初', 'pseudo': '假', 'quadr': '四', 're': '再 / 回',
    'retro': '向后', 'se': '分开', 'semi': '半', 'sub': '在下 / 次', 'suc': '在下', 'suf': '在下', 'sup': '在下',
    'sur': '超过 / 在上', 'super': '超过', 'sus': '在下 / 自下', 'sym': '共同', 'syn': '共同', 'syl': '共同',
    'sys': '共同', 'tele': '远', 'trans': '穿过 / 转移', 'tra': '穿过', 'tri': '三', 'ultra': '极端',
    'un': '不 / 相反', 'under': '在下 / 不足', 'uni': '单一', 'up': '向上', 'vice': '副', 'with': '向后 / 反对',
    'neuro': '神经', 'psycho': '心理', 'techno': '技术', 'agri': '农业', 'electro': '电', 'nano': '纳米', 'ana': '彻底 / 向上',
}
PRODUCTIVE_PRE = {'un', 're', 'dis', 'mis', 'non', 'pre', 'post', 'over', 'under', 'out', 'inter', 'super', 'sub',
                  'anti', 'auto', 'co', 'de', 'ex', 'in', 'im', 'il', 'ir', 'en', 'em', 'fore', 'mid', 'semi',
                  'counter', 'trans', 'bi', 'tri', 'multi', 'eco', 'bio', 'geo', 'tele', 'micro', 'macro', 'extra',
                  'neuro', 'psycho', 'techno', 'electro', 'ana', 'auto'}

SUFFIXES = {
    'ability': ('能…的性质 · 名词后缀', 'n.'), 'ibility': ('能…的性质 · 名词后缀', 'n.'),
    'ation': ('动作 / 结果 · 名词后缀', 'n.'), 'ition': ('动作 / 结果 · 名词后缀', 'n.'),
    'ssion': ('动作 / 结果 · 名词后缀', 'n.'), 'tion': ('动作 / 状态 · 名词后缀', 'n.'),
    'sion': ('动作 / 状态 · 名词后缀', 'n.'), 'ment': ('行为 / 结果 · 名词后缀', 'n.'),
    'ness': ('性质 / 状态 · 名词后缀', 'n.'), 'ance': ('性质 / 状态 · 名词后缀', 'n.'),
    'ence': ('性质 / 状态 · 名词后缀', 'n.'), 'ancy': ('性质 / 状态 · 名词后缀', 'n.'),
    'ency': ('性质 / 状态 · 名词后缀', 'n.'), 'ity': ('性质 / 状态 · 名词后缀', 'n.'),
    'ety': ('性质 / 状态 · 名词后缀', 'n.'), 'ty': ('性质 · 名词后缀', 'n.'), 'ship': ('身份 / 关系 · 名词后缀', 'n.'),
    'hood': ('身份 / 时期 · 名词后缀', 'n.'), 'dom': ('领域 / 状态 · 名词后缀', 'n.'), 'ism': ('主义 / 学说 · 名词后缀', 'n.'),
    'ist': ('…人 / …家 · 名词后缀', 'n.'), 'ology': ('…学 · 学科后缀', 'n.'), 'logy': ('…学 · 学科后缀', 'n.'),
    'ure': ('行为 / 结果 · 名词后缀', 'n.'), 'age': ('行为 / 状态 · 名词后缀', 'n.'), 'ee': ('被动者 · 名词后缀', 'n.'),
    'eer': ('…人 · 名词后缀', 'n.'), 'er': ('…的人 / 物 · 名词后缀', 'n.'), 'or': ('…的人 / 物 · 名词后缀', 'n.'),
    'ar': ('…的 / …人 · 后缀', 'adj./n.'), 'ary': ('…的 / …场所 · 后缀', 'adj./n.'), 'ory': ('…的 · 形容词后缀', 'adj.'),
    'ant': ('…的 / …人 · 形容词或名词后缀', 'adj./n.'), 'ent': ('…的 / …人 · 形容词或名词后缀', 'adj./n.'),
    'ative': ('有…性质的 · 形容词后缀', 'adj.'), 'ive': ('有…性质的 · 形容词后缀', 'adj.'),
    'able': ('能…的 · 形容词后缀', 'adj.'), 'ible': ('能…的 · 形容词后缀', 'adj.'), 'al': ('…的 · 形容词后缀', 'adj.'),
    'ial': ('…的 · 形容词后缀', 'adj.'), 'ical': ('…的 · 形容词后缀', 'adj.'), 'ic': ('…的 · 形容词后缀', 'adj.'),
    'ious': ('多…的 · 形容词后缀', 'adj.'), 'eous': ('多…的 · 形容词后缀', 'adj.'), 'ous': ('多…的 · 形容词后缀', 'adj.'),
    'ful': ('充满…的 · 形容词后缀', 'adj.'), 'less': ('无…的 · 形容词后缀', 'adj.'), 'ish': ('略…的 · 形容词后缀', 'adj.'),
    'ly': ('…地 · 副词后缀', 'adv.'), 'ward': ('朝…方向 · 后缀', 'adv.'), 'wise': ('在…方面 · 后缀', 'adv.'),
    'ify': ('使… · 动词后缀', 'v.'), 'ize': ('使…化 · 动词后缀', 'v.'), 'ise': ('使…化 · 动词后缀', 'v.'),
    'ate': ('使… / …的 · 后缀', 'v./adj.'), 'en': ('使… / 由…制成 · 后缀', 'v./adj.'),
    'ing': ('…的 / 动名词 · 后缀', 'adj./n.'), 'cy': ('状态 · 名词后缀', 'n.'), 'y': ('…的 / 状态 · 后缀', 'adj./n.'),
    'ed': ('过去式 / 过去分词 · 后缀', 'v.'), 's': ('复数 / 第三人称单数 · 后缀', 'n./v.'), 'es': ('复数 / 第三人称单数 · 后缀', 'n./v.'),
    'th': ('性质 / 状态 · 名词后缀', 'n.'),
}
# 以「不发音词尾 e」结尾时，只有词根 ≥4 字母（或前缀 ≥2 字母 + 词根 ≥3）才接受拆解
SILENT_E = ('e', '不发音的词尾 e')

# 少数词形拆解容易误导，列入黑名单：不显示词根词缀，改用语境记忆
NO_DECOMP = {'city', 'cities', 'very', 'every', 'many', 'only', 'early', 'easy', 'ready', 'busy', 'study',
             'body', 'copy', 'baby', 'lady', 'story', 'family', 'country', 'money', 'honey', 'enjoy',
             'important', 'interest', 'different', 'present', 'parent', 'student', 'teacher', 'people',
             'water', 'other', 'another', 'mother', 'father', 'brother', 'sister', 'number', 'member',
             'paper', 'power', 'tower', 'flower', 'letter', 'better', 'matter', 'later', 'after', 'never',
             'ever', 'over', 'under', 'again', 'against', 'because', 'before', 'between', 'behind', 'below',
             'real', 'really', 'reason', 'season', 'person',
             'lesson', 'listen', 'often', 'open', 'even', 'seven', 'eleven', 'given', 'taken', 'spoken',
             'broken', 'chosen', 'driven', 'eaten', 'written', 'gotten', 'forgotten', 'children', 'women',
             'interesting', 'interested', 'according', 'accordingly', 'amazing', 'amazed', 'exciting', 'excited',
             'surprising', 'surprised', 'worrying', 'worried', 'tired', 'bored', 'boring', 'challenging', 'moving',
             'growing', 'following', 'including', 'regarding', 'concerning', 'provided', 'supposed', 'used', 'based'}

# ============================================================
# 3. 基础工具
# ============================================================
VOWELS = set('aeiouy')


def norm_token(raw):
    t = re.sub(r"[^A-Za-z'-]", '', str(raw or '').replace('’', "'"))
    return t.lower().strip("'-")


def edit_dist(a, b, cap=4):
    """受限 Damerau-Levenshtein 距离（超过 cap 提前返回）。"""
    if a == b:
        return 0
    la, lb = len(a), len(b)
    if abs(la - lb) > cap:
        return cap + 1
    prev2 = None
    prev = list(range(lb + 1))
    for i in range(1, la + 1):
        cur = [i] + [0] * lb
        row_min = i
        for j in range(1, lb + 1):
            cost = 0 if a[i - 1] == b[j - 1] else 1
            v = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            if i > 1 and j > 1 and a[i - 1] == b[j - 2] and a[i - 2] == b[j - 1]:
                v = min(v, prev2[j - 2] + cost)
            cur[j] = v
            if v < row_min:
                row_min = v
        if row_min > cap:
            return cap + 1
        prev2, prev = prev, cur
    return prev[lb]


def syllabify(w):
    """粗略拼读分块（按元音群切开，自动结果仅供参考）。"""
    if len(w) < 5:
        return w
    parts = re.findall(r'[aeiouy]+|[^aeiouy]+', w)
    # 把辅音群尽量归到后面的元音前（onset），词尾辅音归前
    chunks, cur = [], ''
    for i, p in enumerate(parts):
        if p[0] in VOWELS:
            cur += p
        else:
            if i == len(parts) - 1:
                cur += p
            elif len(p) <= 2:
                if cur and len(cur) >= 2 and cur[-1] in VOWELS and len(p) == 1 and (len(parts) - i) > 1 and not cur.endswith('\x00'):
                    # C V C V → 把单辅音留给下一音节
                    chunks.append(cur)
                    cur = p
                else:
                    cur += p
            else:
                cur += p[:len(p) - 1]
                chunks.append(cur)
                cur = p[-1]
    if cur:
        chunks.append(cur)
    return '-'.join(x for x in chunks if x)


POS_ABBR = r'(?:n|vt|vi|v|adj|adv|prep|conj|pron|num|art|int|interj|aux|modal|det|quant|pl|abbr)'
POS_PREFIX_RE = re.compile(r'^(?:' + POS_ABBR + r'\.\s*)+')
POS_TAIL_RE = re.compile(r'\s*\(([a-z][a-z. ]{1,28})\)\s*$')
POS_NORM = {'noun': 'n.', 'verb': 'v.', 'vt': 'v.', 'vi': 'v.', 'adjective': 'adj.', 'adj': 'adj.',
            'adverb': 'adv.', 'adv': 'adv.', 'pronoun': 'pron.', 'pron': 'pron.', 'preposition': 'prep.',
            'prep': 'prep.', 'conjunction': 'conj.', 'conj': 'conj.', 'determiner': 'det.', 'det': 'det.',
            'interjection': 'interj.', 'interj': 'interj.', 'number': 'num.', 'num': 'num.', 'numeral': 'num.',
            'quantifier': 'num.', 'quant': 'num.', 'modal': 'modal v.', 'modal verb': 'modal v.',
            'auxiliary verb': 'aux. v.', 'aux': 'aux. v.', 'exclamation': 'interj.', 'definite article': 'art.',
            'indefinite article': 'art.', 'article': 'art.', 'art': 'art.'}
POS_EN2ZH = {'noun': 'n.', 'verb': 'v.', 'adjective': 'adj.', 'adverb': 'adv.', 'pronoun': 'pron.',
             'preposition': 'prep.', 'conjunction': 'conj.', 'determiner': 'det.', 'interjection': 'interj.',
             'number': 'num.', 'numeral': 'num.', 'modal': 'modal v.', 'exclamation': 'interj.',
             'auxiliary verb': 'aux. v.', 'definite article': 'art.', 'indefinite article': 'art.'}


def clean_zh(trans, tag=''):
    """把各词表的 trans 整理成简洁中文释义；同时尽量抽出词性。返回 (zh, pos_list)。"""
    if not trans:
        return '', []
    if isinstance(trans, str):
        trans = [trans]
    pos = []

    def add_pos(p):
        if p and p not in pos:
            pos.append(p)

    raw = [str(t).strip() for t in trans if str(t).strip()]
    out = []
    for line in raw[:2]:
        line = line.replace('\u3000', ' ')
        # 行尾 "(adj.)" / " (noun.)"（朗文、common5000 风格）
        m2 = POS_TAIL_RE.search(line)
        if m2:
            inside = m2.group(1)
            # 可能是 "noun, verb" 也可能是 "adj."
            for pp in re.split(r'[,/]', inside):
                k = pp.strip().lower().rstrip('.')
                if k in POS_NORM:
                    add_pos(POS_NORM[k])
            if any(pp.strip().lower().rstrip('.') in POS_NORM for pp in re.split(r'[,/]', inside)):
                line = line[:m2.start()]
        # 行首 "n. " / "vt. "（牛津 5000 等）
        m = POS_PREFIX_RE.match(line)
        if m:
            for pp in re.findall(r'(' + POS_ABBR + r')\.', m.group(0)):
                add_pos('v.' if pp in ('vt', 'vi') else POS_NORM.get(pp, pp + '.'))
            line = line[m.end():]
        # 去掉括号里的英文语域提示
        line = re.sub(r'[（(]\s*(?:informal|formal|old-fashioned|slang|figurative|AmE|BrE|especially AmE|not polite)[^）)]*[）)]', '', line)
        line = re.sub(r'\s+', ' ', line)
        line = line.replace(', ', '，').replace(',', '，').replace(';', '；')
        line = re.sub(r'，{2,}', '，', line)
        line = line.strip('，； ')
        if line:
            out.append(line)
    zh = '；'.join(out)
    # 精简到 ~40 字：在分号/逗号处截断
    if len(zh) > 40:
        cut = max(zh.rfind('；', 0, 40), zh.rfind('，', 0, 40))
        zh = zh[:cut] if cut >= 12 else zh[:40]
    zh = zh.strip('，； ')
    return zh, pos


def clean_ph(ph):
    if not ph:
        return ''
    ph = str(ph).strip()
    ph = ph.replace("'", 'ˈ')
    ph = re.sub(r'(?<=[a-zæɑɒɔəɜɪʊʌɛʃʒθðŋɡː])[,]', 'ˌ', ph)
    return ph


def _fetch_json(fn, refresh=False):
    os.makedirs(SRC_DIR, exist_ok=True)
    path = os.path.join(SRC_DIR, fn)
    if refresh or not os.path.exists(path):
        req = urllib.request.Request(RAW + fn, headers={'User-Agent': 'Mozilla/5.0'})
        with urllib.request.urlopen(req, timeout=90) as r:
            data = r.read()
        with open(path, 'wb') as f:
            f.write(data)
    with open(path, encoding='utf-8') as f:
        return json.load(f)


def load_sources(refresh=False):
    """合并多部开源词表。返回 {word: {'zh','ph','decks','pos'}}"""
    combined = {}
    for fn, tag in SOURCES:
        for row in _fetch_json(fn, refresh):
            name = str(row.get('name', '')).strip().lower()
            if not name or ' ' in name:
                continue
            ent = combined.setdefault(name, {'zh': '', 'ph': '', 'decks': [], 'pos': []})
            if tag not in ent['decks']:
                ent['decks'].append(tag)
            if not ent['zh']:
                zh, pos = clean_zh(row.get('trans'), tag)
                ent['zh'] = zh
                for pp in pos:
                    if pp not in ent['pos']:
                        ent['pos'].append(pp)
            if not ent['ph']:
                ent['ph'] = clean_ph(row.get('usphone') or row.get('ukphone') or '')
    # 词性补充（top2000words 的英文词性；仅当还没有词性时用）
    for row in _fetch_json(POS_SRC, refresh):
        name = str(row.get('name', '')).strip().lower()
        if name not in combined or combined[name]['pos']:
            continue
        txt = ' '.join(row.get('trans') or []).lower()
        ps = []
        for k, v in POS_EN2ZH.items():
            if k in txt and v not in ps:
                ps.append(v)
        combined[name]['pos'] = ps
    return combined


def lookup(dic, w):
    return dic.get(w)


def lemma_candidates(t):
    """返回 [(候选原形, 词形说明)]，按可信度从高到低。"""
    out = []
    if t in IRREGULAR:
        b = IRREGULAR[t]
        out.append((b, f'{t} 是 {b} 的不规则形式'))
    if t.endswith("'s"):
        out.append((t[:-2], f'{t} = {t[:-2]} 的所有格'))
        # it's / that's / he's 等已在 CONTRACTIONS 中单独处理
    if t.endswith('ies') and len(t) > 4:
        out.append((t[:-3] + 'y', f'{t} 是 {t[:-3] + "y"} 的复数 / 第三人称单数'))
    if t.endswith('ves') and len(t) > 4:
        out.append((t[:-3] + 'f', f'{t} 是 {t[:-3] + "f"} 的复数'))
        out.append((t[:-3] + 'fe', f'{t} 是 {t[:-3] + "fe"} 的复数'))
        out.append((t[:-1], f'{t} 是 {t[:-1]} 的第三人称单数'))
    if t.endswith('es') and len(t) > 3:
        out.append((t[:-2], f'{t} 是 {t[:-2]} 的复数 / 第三人称单数'))
        out.append((t[:-1], f'{t} 是 {t[:-1]} 的第三人称单数'))
    elif t.endswith('s') and not t.endswith('ss') and len(t) > 3:
        out.append((t[:-1], f'{t} 是 {t[:-1]} 的复数 / 第三人称单数'))
    if t.endswith('ied') and len(t) > 4:
        out.append((t[:-3] + 'y', f'{t} 是 {t[:-3] + "y"} 的过去式 / 过去分词'))
    if t.endswith('ed') and len(t) > 3:
        b = t[:-2]
        out.append((b, f'{t} 是 {b} 的过去式 / 过去分词'))
        out.append((t[:-1], f'{t} 是 {t[:-1]} 的过去式 / 过去分词'))
        if len(b) > 2 and b[-1] == b[-2] and b[-1] not in VOWELS:
            out.append((b[:-1], f'{t} 是 {b[:-1]} 的过去式 / 过去分词'))
            out.append((b[:-1] + 'e', f'{t} 是 {b[:-1] + "e"} 的过去式 / 过去分词'))
    if t.endswith('ing') and len(t) > 5:
        b = t[:-3]
        out.append((b, f'{t} 是 {b} 的现在分词 / 动名词'))
        out.append((b + 'e', f'{t} 是 {b + "e"} 的现在分词 / 动名词'))
        if len(b) > 2 and b[-1] == b[-2] and b[-1] not in VOWELS:
            out.append((b[:-1], f'{t} 是 {b[:-1]} 的现在分词 / 动名词'))
            out.append((b[:-1] + 'e', f'{t} 是 {b[:-1] + "e"} 的现在分词 / 动名词'))
    if t.endswith('ier') and len(t) > 4:
        out.append((t[:-3] + 'y', f'{t} 是 {t[:-3] + "y"} 的比较级'))
    if t.endswith('iest') and len(t) > 5:
        out.append((t[:-4] + 'y', f'{t} 是 {t[:-4] + "y"} 的最高级'))
    if t.endswith('er') and len(t) > 4:
        out.append((t[:-2], f'{t} 是 {t[:-2]} 的比较级'))
        out.append((t[:-1], f'{t} 是 {t[:-1]} 的比较级'))
    if t.endswith('est') and len(t) > 5:
        out.append((t[:-3], f'{t} 是 {t[:-3]} 的最高级'))
    if t.endswith('ily') and len(t) > 4:
        out.append((t[:-3] + 'y', f'{t} 是 {t[:-3] + "y"} 的副词'))
    if t.endswith('ly') and len(t) > 4:
        out.append((t[:-2], f'{t} 是 {t[:-2]} 的副词'))
        out.append((t[:-2] + 'e', f'{t} 是 {t[:-2] + "e"} 的副词'))
        if t.endswith('ably'):
            out.append((t[:-4] + 'able', f'{t} 是 {t[:-4] + "able"} 的副词'))
        if t.endswith('ibly'):
            out.append((t[:-4] + 'ible', f'{t} 是 {t[:-4] + "ible"} 的副词'))
    # 去重
    seen, res = set(), []
    for b, note in out:
        if b and b != t and b not in seen:
            seen.add(b)
            res.append((b, note))
    return res


# ============================================================
# 4. 词根词缀拆解
# ============================================================
ROOT_BY_FIRST = {}
for _r in sorted(ROOTS, key=len, reverse=True):
    ROOT_BY_FIRST.setdefault(_r[0], []).append(_r)
SUF_KEYS = sorted(SUFFIXES, key=len, reverse=True)
PRE_KEYS = sorted(PREFIXES, key=len, reverse=True)


def _root_options(stem):
    """stem 以某个词根开头，返回 [(root, tail_suffix_or_'')]。"""
    res = []
    for r in ROOT_BY_FIRST.get(stem[0], []):
        if stem.startswith(r):
            tail = stem[len(r):]
            if tail == '':
                res.append((r, ''))
            elif tail in SUFFIXES:
                res.append((r, tail))
    return res


def decompose(w):
    """返回 (parts, root_canon) 或 (None, None)。parts = [[text, gloss, kind], ...]"""
    if not w or not w.isalpha() or len(w) < 4 or w in NO_DECOMP:
        return None, None
    best = None  # (score, parts, canon)

    def consider(parts, score, root_key):
        nonlocal best
        if best is None or score > best[0]:
            canon = ROOT_PARENT.get(root_key, root_key) if root_key else None
            best = (score, parts, canon)

    # 前缀链：空 + 单前缀 + 双前缀（如 unsupported = un + sup + port + ed）
    chains = [(w, [])]
    for p in PRE_KEYS:
        if w.startswith(p) and len(w) - len(p) >= 3:
            chains.append((w[len(p):], [p]))
            for p2 in PRE_KEYS:
                if len(p2) >= 2 and w[len(p):].startswith(p2) and len(w) - len(p) - len(p2) >= 3:
                    chains.append((w[len(p) + len(p2):], [p, p2]))
    seen_chain = set()
    for w1, pres in chains:
        key = (w1, tuple(pres))
        if key in seen_chain:
            continue
        seen_chain.add(key)
        pre_len = sum(len(x) for x in pres)
        # 后缀链：s1（末尾）+ s2（次末尾）
        s1_opts = ['']
        for s in SUF_KEYS:
            if w1.endswith(s) and len(w1) - len(s) >= 3:
                s1_opts.append(s)
        if w1.endswith('e') and len(w1) >= 5:
            s1_opts.append('E')  # 不发音词尾 e
        for s1 in s1_opts:
            if s1 == 'E':
                w2 = w1[:-1]
                sfx_list = [('e', SILENT_E[1], 'suf')]
            elif s1:
                w2 = w1[:-len(s1)]
                sfx_list = [[s1, SUFFIXES[s1][0], 'suf']]
            else:
                w2 = w1
                sfx_list = []
            if len(w2) < 2:
                continue
            sfx_len = sum(len(x[0]) for x in sfx_list)

            def build_parts(r, tail, extra_suf=None):
                parts = [[p, PREFIXES[p], 'pre'] for p in pres]
                parts.append([r, ROOTS[r], 'root'])
                if tail:
                    parts.append([tail, SUFFIXES[tail][0], 'suf'])
                if extra_suf:
                    parts.append([extra_suf, SUFFIXES[extra_suf][0], 'suf'])
                parts.extend([[t, g, k] for t, g, k in sfx_list])
                return parts

            # (a) w2 = root + optional tail suffix
            for r, tail in _root_options(w2):
                if len(r) < 3:
                    continue
                if len(r) == 3 and pre_len < 2 and not (sfx_list and len(sfx_list[0][0]) >= 2):
                    continue
                score = 6 * len(r) + 2 * len(tail) + 2 * pre_len + 2 * sfx_len
                if pres and pres[0] in ('a', 'be'):
                    score -= 3
                consider(build_parts(r, tail), score, r)

            # (b) w2 = root + s2（再由外层 s1 收尾）；w2 末尾可能丢了不发音 e（creativ+ity ← creative）
            cand_bases = [w2] if (w2.endswith('e') or s1 == 'E') else [w2, w2 + 'e']
            for base2 in cand_bases:
                for s2 in SUF_KEYS:
                    if len(s2) < 2 or not base2.endswith(s2) or len(base2) - len(s2) < 3:
                        continue
                    w3 = base2[:-len(s2)]
                    for r, tail in _root_options(w3):
                        if len(r) < 3:
                            continue
                        if len(r) == 3 and pre_len < 2 and len(s2) < 3:
                            continue
                        score = (6 * len(r) + 2 * len(tail) + 2 * pre_len + 2 * len(s2) + 2 * sfx_len)
                        if pres and pres[0] in ('a', 'be'):
                            score -= 3
                        consider(build_parts(r, tail, s2), score, r)
    if best:
        return best[1], best[2]

    # (c) 无词根命中：高产出前缀 + 词干 + 后缀（仅当两边都成立时）
    for w1, pres in chains:
        if len(pres) != 1 or pres[0] not in PRODUCTIVE_PRE:
            continue
        pre = pres[0]
        for s1 in SUF_KEYS:
            if not (w1.endswith(s1) and len(w1) - len(s1) >= 3):
                continue
            stem = w1[:-len(s1)]
            if len(stem) < 4 or stem in STOP or len(stem) >= 9 or stem in SUFFIXES:
                continue
            parts = [[pre, PREFIXES[pre], 'pre'], [stem, '词干（核心）', 'stem'], [s1, SUFFIXES[s1][0], 'suf']]
            score = 3 * len(pre) + 2 * len(s1) + len(stem)
            if best is None or score > best[0]:
                best = (score, parts, None)
    if best:
        return best[1], None
    return None, None



# ============================================================
# 5. 词库构建
# ============================================================
def build(refresh=False, verbose=True):
    corpus = json.load(open(os.path.join(DATA, 'youtube_corpus.json'), encoding='utf-8'))
    dic = load_sources(refresh)
    for mw, (mzh, mps) in MANUAL.items():
        if mw not in dic:
            dic[mw] = {'zh': mzh, 'ph': '', 'decks': ['手动补充'], 'pos': [mps] if mps else []}

    # 5.1 语料词形频次 + 首次出现语境
    freq, first_ctx = {}, {}
    for v in corpus['videos']:
        for sec in v['sections']:
            for si, s in enumerate(sec['sentences']):
                for wd in s['words']:
                    t = norm_token(wd['w'])
                    if not t:
                        continue
                    freq[t] = freq.get(t, 0) + 1
                    if t not in first_ctx:
                        first_ctx[t] = {'v': v, 'sec': sec, 's': s, 'si': si}
    tokens = sorted(freq, key=lambda t: (-freq[t], t))

    # 5.2 词条解析：token → (entry_key, note)
    idx, note, entries = {}, {}, {}
    unresolved = []

    def register_entry(key, raw_token):
        """把词条 key 写进 entries（若已存在直接返回）。"""
        if key in entries:
            return entries[key]
        e = {}
        # --- 缩略 ---
        if key in CONTRACTIONS:
            exp = CONTRACTIONS[key]
            e['zh'] = '= ' + exp + ('（否定）' if exp.endswith('not') or exp == 'cannot' else '')
            e['p'] = ''
            e['m'] = f'口语缩略：{exp} → {key}，口语中连成一个词读，跟读时不要拆开。'
            e['d'] = '口语缩略'
            e['s'] = []
            entries[key] = e
            return e
        d = dic.get(key)
        if d and d.get('zh'):
            e['zh'] = d['zh']
            e['p'] = d['ph'] or ''
            decks = sorted([x for x in d['decks'] if x in TAG_ORDER], key=lambda x: TAG_ORDER.index(x))
            if '手动补充' in d['decks']:
                decks.append('内置补充')
            e['d'] = ' · '.join(decks[:3]) if decks else '内置词库'
            if d.get('pos'):
                e['ps'] = ' / '.join(d['pos'][:2])
        elif d:
            # 只有音标 / 词性、没有中文释义（少见）
            e['zh'] = ''
            e['p'] = d.get('ph') or ''
            e['ps'] = ' / '.join(d.get('pos') or []) if d.get('pos') else ''
            e['d'] = '内置词库'
            e['na'] = 1
        else:
            e['zh'] = ''
            e['d'] = ''
            e['na'] = 1
        entries[key] = e
        return e

    for t in tokens:
        if t in CONTRACTIONS:
            idx[t] = t
            register_entry(t, t)
            continue
        if t in dic:
            idx[t] = t
            register_entry(t, t)
            continue
        hit = None
        if t in ALIAS:
            hit = ALIAS[t]
        if not hit:
            for b, why in lemma_candidates(t):
                if b in CONTRACTIONS or b in dic:
                    hit = (b, why)
                    break
        if hit:
            b, why = hit
            idx[t] = b
            note[t] = why
            register_entry(b, t)
        else:
            unresolved.append(t)

    # 5.3 为语料中的未收录词形建立「轻词条」（保留在 idx 中，标注 na）
    for t in unresolved:
        k = t
        idx[t] = k
        e = register_entry(k, t)
        e['na'] = 1
        # 给个方向性猜测：后缀 / 缩略 / 所有格
        if t.endswith("'s"):
            e['zh'] = f'= {t[:-2]} 的所有格（或 is / has 的缩略）'
        elif t.endswith('s'):
            e['zh'] = '词形变化（复数 / 第三人称单数）· 原形未收录'
        elif t.endswith('ed'):
            e['zh'] = '词形变化（过去式 / 过去分词）· 原形未收录'
        elif t.endswith('ing'):
            e['zh'] = '词形变化（现在分词 / 动名词）· 原形未收录'
        else:
            e['zh'] = ''

    # 5.4 拆词、词根分组
    root_groups = {}
    root_of = {}
    for key, e in entries.items():
        if e.get('na') or key in CONTRACTIONS or key in STOP:
            continue
        w = key
        parts, canon = decompose(w)
        if parts:
            e['r'] = [[p[0], p[1]] for p in parts]
            if canon:
                root_of[key] = canon
                root_groups.setdefault(canon, []).append(key)

    # 5.5 功能词标记 + 弱读 + 记忆法
    content_words = [k for k, e in entries.items() if not e.get('na') and k not in CONTRACTIONS]
    for key, e in entries.items():
        if e.get('na') or key in CONTRACTIONS:
            continue
        is_stop = key in STOP
        if is_stop:
            e['fx'] = 1
        if key in WEAK:
            e['wk'] = WEAK[key]

    # 5.6 相似 / 同根词
    def similar_for(key, e):
        out = []
        canon = root_of.get(key)
        if canon:
            fam = [x for x in root_groups.get(canon, []) if x != key and x != key + 's']
            fam.sort(key=lambda x: (abs(len(x) - len(key)), -freq_for(x), x))
            out.extend(fam[:4])
        if len(out) < 4:
            cap = 1 if len(key) <= 5 else 2
            cands = []
            for x in content_words:
                if x == key or x in out or len(x) < 3:
                    continue
                if abs(len(x) - len(key)) > 2:
                    continue
                if x[0] != key[0] and edit_dist(x[:1], key[:1], 1) > 1:
                    # 允许首字母不同但距离 ≤1 的情况（如 live / give）
                    pass
                d = edit_dist(key, x, cap)
                if d <= cap:
                    cands.append((d, abs(len(x) - len(key)), -freq_for(x), x))
            cands.sort()
            for d, _, _, x in cands:
                if x not in out:
                    out.append(x)
                if len(out) >= 4:
                    break
        return out[:5]

    def freq_for(k):
        # 词条在语料中的聚合频次（含其词形变体）
        if k in freq:
            return freq[k]
        tot = 0
        for t, base in idx.items():
            if base == k:
                tot += freq.get(t, 0)
        return tot

    ctx_by_key = {}
    for t, base in idx.items():
        if base not in ctx_by_key and t in first_ctx:
            ctx_by_key[base] = first_ctx[t]

    for key, e in entries.items():
        if e.get('na'):
            e['s'] = []
            e['m'] = '内置词库暂未收录此词形。可点「AI 解析此词」，按词根词缀与所在原句即时讲解。'
            continue
        if key in CONTRACTIONS:
            continue
        sims = similar_for(key, e)
        e['s'] = sims
        zh_short = (e.get('zh') or '').split('；')[0].split('，')[0][:14]
        ctx = ctx_by_key.get(key)
        if e.get('fx'):
            wk = e.get('wk', '弱读为短促的轻音')
            e['m'] = f'功能词：通常在句中弱读 {wk if wk.startswith("/") else "/…/ " + wk}，跟读时读得轻、短、快，把重音让给实词。'
            continue
        if 'r' in e:
            parts = e['r']
            r_txt = ' + '.join((('-' if (p[0] in SUFFIXES or p[0] == 'e') else '') + p[0] + f'（{p[1]}）') for p in parts)
            fam_txt = ''
            if sims:
                fam_txt = ' 同族 / 形近：' + '、'.join(sims[:3]) + '。'
            e['m'] = f'拆词记忆：{key} = {r_txt}。{fam_txt}'
        else:
            # 语境记忆 + 拼读分块
            sy = syllabify(key)
            ctx_txt = ''
            if ctx:
                st = ctx['s']['text']
                if len(st) > 64:
                    st = st[:61].rstrip() + '…'
                ctx_txt = f'语境记忆：在《{ctx["v"]["title"][:34]}》原句「{st}」里，{key} 意为「{zh_short or "见释义"}」。'
            e['m'] = (ctx_txt or f'语境记忆：{key} 意为「{zh_short or "见释义"}」。') + (f' 拼读分块：{sy}。' if sy and sy != key else '')

    # 5.7 清理内部字段 & 统计
    words_out = {}
    for key, e in entries.items():
        if key in CONTRACTIONS and 's' not in e:
            e['fx'] = 1
        e.pop('_decks', None)
        words_out[key] = e

    deck_counts = {}
    for t, base in idx.items():
        e = words_out.get(base)
        if e and e.get('d'):
            for dname in re.split(r' · ', e['d']):
                deck_counts[dname] = deck_counts.get(dname, 0) + 1

    meta = {
        'name': '鹦鹉跟读 TV · 内置 Anki 词库',
        'version': 'v0.7',
        'builtAt': time.strftime('%Y-%m-%dT%H:%M:%S%z'),
        'sources': ['qwerty-learner 开源词表（Longman 3000 / Oxford 5000 / common5000 / CET4_T / CET6_T / IELTS_3_T / TOEFL_3_T / top2000words）',
                    '真实语料 youtube_corpus.json（10 个 TED / TED-Ed 视频预览节 178 句）'],
        'forms': len(idx),
        'entries': len(words_out),
        'withRoots': len(root_of),
        'rootGroups': len(root_groups),
        'naForms': len(unresolved),
        'srs': [1, 3, 7, 15],
        'usage': '家庭内部学习使用；释义来自开源词表，词根词缀为规则自动拆解，仅作记忆辅助。',
    }
    deck = {'meta': meta, 'idx': idx, 'note': note, 'words': words_out}

    out = os.path.join(DATA, 'anki_deck.json')
    with open(out, 'w', encoding='utf-8') as f:
        json.dump(deck, f, ensure_ascii=False, separators=(',', ':'))
    if verbose:
        sz = os.path.getsize(out)
        print(f'词形 {len(idx)} · 词条 {len(words_out)} · 含词根拆解 {len(root_of)} · 词根组 {len(root_groups)} · 未收录 {len(unresolved)} · {sz/1024:.1f} KB')
        print('牌组分布：', deck_counts)
        print('未收录示例：', unresolved[:40])
    return deck


# ============================================================
# 6. 嵌入原型 HTML
# ============================================================
def embed_html(html_path, deck):
    js = 'const DECK = ' + json.dumps(deck, ensure_ascii=False, separators=(',', ':')) + ';'
    with open(html_path, encoding='utf-8') as f:
        html = f.read()
    pat = re.compile(r'/\* @@DECK_BEGIN@@ \*/.*?/\* @@DECK_END@@ \*/', re.S)
    block = '/* @@DECK_BEGIN@@ */\n' + js + '\n/* @@DECK_END@@ */'
    if pat.search(html):
        html = pat.sub(lambda m: block, html, count=1)
    else:
        sys.exit('未找到 @@DECK_BEGIN@@ / @@DECK_END@@ 占位，请先在 HTML 中加入占位注释')
    with open(html_path, 'w', encoding='utf-8') as f:
        f.write(html)
    print(f'已嵌入 {os.path.basename(html_path)}（DECK {len(js)/1024:.1f} KB）')


if __name__ == '__main__':
    ap = argparse.ArgumentParser()
    ap.add_argument('--embed', help='把生成的词库写入指定 HTML 的 @@DECK_BEGIN@@ 占位处')
    ap.add_argument('--refresh', action='store_true', help='重新下载开源词表')
    ap.add_argument('--inspect', nargs='*', help='打印指定词的词条（调试用）')
    a = ap.parse_args()
    deck = build(refresh=a.refresh)
    if a.embed:
        embed_html(os.path.join(BASE, a.embed) if not os.path.isabs(a.embed) else a.embed, deck)
    if a.inspect is not None:
        ws = a.inspect or sorted([k for k, e in deck['words'].items() if 'r' in e])[:40]
        for w in ws:
            e = deck['words'].get(w)
            if not e:
                print(w, '→ 未收录')
                continue
            r = ' + '.join(f'{p[0]}({p[1]})' for p in e.get('r', []))
            print(f'{w:16} {e.get("p","")[:22]:24} {e.get("zh","")[:18]:20} | {r or "（无拆解）"} | sim={e.get("s")}')
