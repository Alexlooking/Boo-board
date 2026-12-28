#!/usr/bin/env python3
"""Unsupervised WeChat slang/meme miner exporting Boo-board compatible .tsv + report."""
from __future__ import annotations

import argparse, ctypes, gzip, math, re, time, unicodedata, zipfile
from collections import Counter, defaultdict
from functools import lru_cache
from pathlib import Path

ROOT = Path("/Users/alex/Desktop/dick board")
DEF_IN = ROOT / "local_private_wechat/wechat_personal_corpus.txt"
DEF_OUT = ROOT / "local_private_wechat/personal_slang_v2.tsv"
DEF_RPT = ROOT / "local_private_wechat/personal_slang_report.txt"
DEF_CUSTOM = ROOT / "local_private_wechat/my_custom_memes.txt"
HANZI_CHUNKS_RE = re.compile(r"[\u4e00-\u9fff]+")
PURE_HANZI_RE = re.compile(r"^[\u4e00-\u9fff]{2,12}$")

VALID_SYLLABLES = set((
    "a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo "
    "da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo "
    "ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo "
    "la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen neng ni nia nian niang niao nie nin ning niu nong nou nu nuan nun nuo nv nve "
    "o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo "
    "sa sai san sang sao se sei sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu "
    "xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo"
).split())

CHAR_FIX = {"嗯": "en", "唔": "wu", "咯": "lo", "喔": "wo", "呒": "wu", "的": "de", "地": "de", "了": "le", "着": "zhe", "啊": "a", "呀": "ya", "呢": "ne", "吧": "ba", "嘛": "ma", "呗": "bei", "哦": "o"}
POLYPHONES = {"柏": ("bo", "bai"), "长": ("chang", "zhang"), "乐": ("le", "yue"), "行": ("xing", "hang"), "重": ("chong", "zhong"), "调": ("tiao", "diao"), "还": ("hai", "huan"), "都": ("dou", "du"), "觉": ("jue", "jiao"), "血": ("xue", "xie"), "模": ("mo", "mu"), "弹": ("dan", "tan"), "卡": ("ka", "qia"), "露": ("lu", "lou"), "咯": ("lo", "ge"), "差": ("cha", "chai")}
START_BAD = set("的了着过把被在和跟给向从吗呢吧啊呀哇哦嘛咧呗就也都还很太真最不没别才又再这那我你他她它")
END_BAD = set("的了着过在和跟把被给向从就也都还很太真最不没别才又再这那我你他她它")
GENERIC_STOPWORDS = set((
    "没有 可以 什么 怎么 觉得 时候 应该 已经 知道 感觉 因为 所以 但是 然后 现在 今天 明天 昨天 晚上 早上 下午 中午 刚才 以前 以后 一下 一个 两个 三个 几个 这个 那个 哪个 这些 那些 我们 你们 他们 她们 它们 自己 别人 人家 大家 东西 问题 地方 事情 情况 方面 意思 确实 好像 可能 比较 非常 特别 真的 其实 还是 就是 不是 也是 都是 这样 那样 这么 那么 多少 为什么 干什么 干嘛 没事 没关系 "
    "谢谢 感谢 好的 收到 马上 不好意思 差不多 一直 一起 一点 一点点 有点 有些 有的 有空 有事 有时间 没有事 时间 工作 上班 下班 加班 请假 休息 周末 放假 工资 公司 老板 同事 客户 项目 开会 电脑 手机 微信 消息 电话 视频 图片 照片 文件 群里 朋友 老师 同学 家里 回家 出门 睡觉 起床 吃饭 喝水 喝酒 咖啡 奶茶 点菜 外卖 逛街 买菜 做饭 打车 地铁 公交 开车 开心 高兴 快乐 难过 伤心 喜欢 "
    "讨厌 害怕 担心 奇怪 正常 简单 复杂 麻烦 厉害 不错 可以的 没问题 不知道 为什么啊 差不多了 是不是 对不对 好不好 行不行 能不能 要不要 会不会 有没有 怎么样 怎么了 怎么办 怎么说 为什么呢 原来如此 确实是 应该是 可能是 肯定是 差不多吧 真的吗 假的吧 太好了 太难了 好吧 好啊 好的呢 行吧 算了 随便 都可以 都行 看情况 再说吧 等一下 等会 稍等 一会 马上就 快了 到了 在哪 在干嘛 吃什么 吃了吗 睡了吗 "
    "晚安 早安 你好 拜拜 再见 哈喽 哈哈 哈哈哈 哈哈哈哈 呵呵 嘻嘻 嘿嘿 哦哦 嗯嗯 啊啊 好嘞 明白 了解 清楚 知道啦 看见了 看到了 听到了 发给你 发你 发我 发一下 看一下 看看 试试 想一想 想想 考虑一下 准备 打算 开始 结束 完成 成功 失败 放弃 坚持 努力 加油 辛苦 麻烦你 拜托 请问 抱歉 对不起 没啥 没毛病 可以啊 没问题啊 当然 可以吧 应该吧 大概 也许 估计 肯定 绝对 完全 简直 居然 竟然 果然 果然是 幸亏 还好 "
    "还好吧 差不多就行 一样的 差不多一样 很多 很少 很大 很小 很好 不太好 一般般 还行 还好啦 挺好的 蛮好的 超级 特别好 非常感谢 辛苦啦 辛苦了 早点睡 早点休息 注意安全 多喝水 慢慢吃 路上小心 到家了 出门了 上车了 下车了 进去了 出来了 买东西 付钱 转账 红包 快递 拿快递 取快递 洗澡 刷牙 洗脸 化妆 出差 旅游 电影 看电影 音乐 听歌 游戏 玩游戏 运动 健身 跑步 减肥 天气 下雨 出太阳 好冷 好热 舒服 难受 头疼 感冒 "
    "发烧 生病 医院 吃药 打针 考试 毕业 学习 复习 作业 论文 学校 宿舍 室友 家长 爸爸 妈妈 爷爷 奶奶 哥哥 姐姐 弟弟 妹妹 老公 老婆 孩子 宝宝 结婚 恋爱 分手 生日 礼物 快乐啊 恭喜恭喜 祝贺 欢迎 聚会 聚餐 火锅 烧烤 炸鸡 汉堡 蛋糕 水果 苹果 西瓜 草莓 葡萄 香蕉 牛奶 面包 鸡蛋 早餐 午餐 晚餐 夜宵 宵夜 饮料 可乐 雪碧 茶水 开水 空调 暖气 冰箱 洗衣机 电视 网络 信号 流量 充电 电池 耳机 键盘 鼠标 屏幕"
).split())


def _init_cf():
    """Load macOS CoreFoundation directly (works inside dyld shared cache where Path.exists is False)."""
    try:
        cf = ctypes.CDLL("/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation")
        v, c, l, b = ctypes.c_void_p, ctypes.c_char_p, ctypes.c_long, ctypes.c_bool
        cf.CFStringCreateWithCString.argtypes, cf.CFStringCreateWithCString.restype = [v, c, ctypes.c_uint32], v
        cf.CFStringCreateMutableCopy.argtypes, cf.CFStringCreateMutableCopy.restype = [v, l, v], v
        cf.CFStringTransform.argtypes, cf.CFStringTransform.restype = [v, v, v, b], b
        cf.CFStringGetCString.argtypes, cf.CFStringGetCString.restype = [v, c, l, ctypes.c_uint32], b
        cf.CFRelease.argtypes = [v]
        return cf, v.in_dll(cf, "kCFStringTransformMandarinLatin")
    except (OSError, AttributeError):
        return None


_CF_OBJ = _init_cf()


def _normalize_latin_syllable(raw: str) -> str:
    nfc = re.sub(r"([ln])[üǖǘǚǜ]", r"\1v", unicodedata.normalize("NFC", raw).lower())
    syl = re.sub(r"[^a-z]", "", "".join(c for c in unicodedata.normalize("NFKD", nfc) if not unicodedata.combining(c)))
    return syl if syl in VALID_SYLLABLES else ""


@lru_cache(maxsize=16384)
def char_pinyin(ch: str) -> str:
    if ch in CHAR_FIX: return CHAR_FIX[ch]
    if _CF_OBJ is not None:
        cf, tr_m = _CF_OBJ
        s = cf.CFStringCreateWithCString(None, ch.encode("utf-8"), 0x08000100)
        if s:
            ms, buf = cf.CFStringCreateMutableCopy(None, 0, s), ctypes.create_string_buffer(64)
            ok = cf.CFStringTransform(ms, None, tr_m, False) and cf.CFStringGetCString(ms, buf, 64, 0x08000100)
            cf.CFRelease(ms); cf.CFRelease(s)
            if ok:
                syl = _normalize_latin_syllable(buf.value.decode("utf-8", errors="ignore"))
                if syl: return syl
    try:
        from pypinyin import Style, lazy_pinyin
        res = lazy_pinyin(ch, style=Style.NORMAL, v_to_u=False, errors="ignore")
        syl = re.sub(r"[^a-z]", "", res[0].replace("ü", "v")) if res else ""
        return syl if syl in VALID_SYLLABLES else ""
    except ImportError:
        return ""


def word_pinyins(word: str) -> list[str]:
    base = [char_pinyin(ch) for ch in word]
    if not all(base): return []
    out = ["".join(base)]
    for idx, ch in enumerate(word):
        for alt in POLYPHONES.get(ch, ()):
            if alt != base[idx] and alt in VALID_SYLLABLES:
                var = list(base); var[idx] = alt; py = "".join(var)
                if py not in out: out.append(py); break
        if len(out) >= 2: break
    return [py for py in out if 2 <= len(py) <= 32]


def load_base_stopwords(path: Path | None) -> set[str]:
    extra: set[str] = set()
    if not path or not path.exists(): return extra
    def _scan(lines):
        for ln in lines:
            p = ln.rstrip("\r\n").split("\t")
            if len(p) >= 3 and len(p[1]) >= 2:
                try:
                    if float(p[2]) > -8.8: extra.add(p[1])
                except ValueError: pass
    if path.suffix == ".zip":
        with zipfile.ZipFile(path) as zf:
            for name in zf.namelist():
                if name.endswith("lexicon_zh_clean.tsv.gz"):
                    with gzip.open(zf.open(name), "rt", encoding="utf-8") as gf: _scan(gf)
                elif name.endswith("lexicon_zh_clean.tsv"): _scan(l.decode("utf-8") for l in zf.open(name))
    elif path.name.endswith((".gz", ".gzbin")):
        with gzip.open(path, "rt", encoding="utf-8") as gf: _scan(gf)
    else:
        with path.open("rt", encoding="utf-8") as f: _scan(f)
    return extra


def load_custom_words(path: Path | None) -> list[tuple[str, str, int]]:
    rows: list[tuple[str, str, int]] = []
    if not path or not path.exists(): return rows
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"): continue
        p = [x.strip() for x in line.split("\t") if x.strip()]
        if not PURE_HANZI_RE.match(p[0]): continue
        if len(p) >= 2:
            py = re.sub(r"[^a-z]", "", p[1].lower())
            if 2 <= len(py) <= 32: rows.append((py, p[0], 8))
        else:
            rows.extend((py, p[0], 8) for py in word_pinyins(p[0]))
    return rows


def shannon(cnt: Counter) -> float:
    tot = sum(cnt.values())
    return -sum((c / tot) * math.log2(c / tot) for c in cnt.values()) if tot > 0 else 0.0


def mine_slang(input_path: Path, stopwords: set[str]):
    """3-pass Apriori PMI + boundary entropy + standalone catchphrase unsupervised miner."""
    chunks, wcnt, own_cnt, exact_own, exact_tot, total_n = [], Counter(), Counter(), Counter(), Counter(), 0
    with input_path.open("r", encoding="utf-8", errors="ignore") as f:
        for line in f:
            tag, txt = line.split("\t", 1) if "\t" in line else ("", line)
            is_own = 1 if tag == "OWN" else 0
            wt = 3 if is_own else (1 if tag == "CTX" else 2)
            for ch in HANZI_CHUNKS_RE.findall(txt):
                clen = len(ch); total_n += clen * wt; chunks.append((is_own, wt, ch))
                for c in ch: wcnt[c] += wt
                if 2 <= clen <= 8:
                    exact_tot[ch] += 1; exact_own[ch] += is_own
                    if clen == 8: wcnt[ch] += wt; own_cnt[ch] += is_own
                for i in range(clen - 1):
                    bg = ch[i:i + 2]; wcnt[bg] += wt; own_cnt[bg] += is_own

    for is_own, wt, ch in chunks:
        for i in range(len(ch) - 2):
            if wcnt[ch[i:i + 2]] < 9: continue
            for j in range(i + 3, min(len(ch), i + 7) + 1):
                sub = ch[i:j]; wcnt[sub] += wt; own_cnt[sub] += is_own

    prefilter: dict[str, float] = {}
    pool = ({w for w, c in wcnt.items() if 2 <= len(w) <= 8 and ((c >= 12 and own_cnt[w] >= 2) or exact_own[w] >= 3 or exact_tot[w] >= 6)}
            | {w for w, c in exact_own.items() if 2 <= len(w) <= 8 and c >= 3}
            | {w for w, c in exact_tot.items() if 2 <= len(w) <= 8 and c >= 6})
    for w in pool:
        wl, wc, eo, et = len(w), max(1, wcnt[w]), exact_own[w], exact_tot[w]
        sol = min(math.log2((wc * total_n) / (max(1, wcnt[w[:k]]) * max(1, wcnt[w[k:]]))) for k in range(1, wl))
        if (wl == 2 and sol >= 3.2) or (wl == 3 and sol >= 2.6) or (wl >= 4 and sol >= 2.0) or eo >= 3 or et >= 6:
            prefilter[w] = sol

    cand_set = set(prefilter); lengths = sorted({len(w) for w in cand_set})
    left_nbr, right_nbr = defaultdict(Counter), defaultdict(Counter)
    for _, _, ch in chunks:
        clen, padded = len(ch), "^" + ch + "$"
        for wl in lengths:
            if clen < wl: continue
            for i in range(clen - wl + 1):
                sub = ch[i:i + wl]
                if sub in cand_set:
                    left_nbr[sub][padded[i]] += 1; right_nbr[sub][padded[i + 1 + wl]] += 1

    accepted = []
    for w, sol in prefilter.items():
        wl, eo, et = len(w), exact_own[w], exact_tot[w]
        hl, hr = shannon(left_nbr[w]), shannon(right_nbr[w])
        min_h, max_h = min(hl, hr), max(hl, hr)
        ok_free = (wl == 2 and min_h >= 1.15 and max_h >= 1.6) or (wl == 3 and min_h >= 0.90 and max_h >= 1.2) or (wl >= 4 and min_h >= 0.65 and max_h >= 1.0)
        ok_exact = (eo >= 3 and sol >= 2.0) or eo >= 5 or (et >= 8 and sol >= 2.2)
        if not (ok_free or ok_exact) or w in stopwords or (len(set(w)) == 1 and wl >= 5): continue
        if wl >= 6 and wl % 2 == 0 and w == w[:2] * (wl // 2) and eo < 6: continue
        if eo < 4 and (w[0] in START_BAD or w[-1] in END_BAD): continue
        accepted.append((w, wcnt[w], own_cnt[w], eo, sol))

    accepted.sort(key=lambda x: (-len(x[0]), -x[1]))
    kept_words, kept_idx = [], defaultdict(list)
    for item in accepted:
        w, wc = item[0], item[1]
        if any(w in lw and lwc >= 0.60 * wc for l in range(len(w) + 1, 9) for lw, lwc in kept_idx.get(l, ())):
            continue
        kept_words.append(item); kept_idx[len(w)].append((w, wc))

    ranked = [(math.log2(1 + wc) + 0.45 * min(sol, 12.0) + (0.9 if 3 <= len(w) <= 6 else 0.0) + 1.1 * math.log2(1 + eo),
               w, min(8, max(3, int(round(math.log2(max(2, oc * 2 + eo * 2 + 2)))))), oc, eo, sol)
              for w, wc, oc, eo, sol in kept_words]
    ranked.sort(key=lambda x: -x[0])
    return ranked


def main() -> None:
    ap = argparse.ArgumentParser(description="Mine exclusive WeChat slang/memes into Boo-board TSV")
    ap.add_argument("--input", type=Path, default=DEF_IN); ap.add_argument("--output", type=Path, default=DEF_OUT)
    ap.add_argument("--report", type=Path, default=DEF_RPT); ap.add_argument("--custom-words", type=Path, default=DEF_CUSTOM)
    ap.add_argument("--base-lexicon", type=Path, default=None); ap.add_argument("--max-words", type=int, default=4500)
    args = ap.parse_args()

    t0, max_words = time.time(), min(7500, max(100, args.max_words))
    stopwords = GENERIC_STOPWORDS | load_base_stopwords(args.base_lexicon)
    custom_rows = load_custom_words(args.custom_words)
    ranked = mine_slang(args.input, stopwords)

    seen_pairs, tsv_lines, meta = set(), [], []
    for py, w, freq in custom_rows:
        if len(tsv_lines) < max_words and (py, w) not in seen_pairs:
            seen_pairs.add((py, w)); tsv_lines.append(f"{py}\t{w}\t{freq}")
    for _, w, freq, oc, eo, sol in ranked:
        if len(tsv_lines) >= max_words: break
        emitted = []
        for py in word_pinyins(w):
            if len(tsv_lines) >= max_words: break
            if (py, w) not in seen_pairs:
                seen_pairs.add((py, w)); tsv_lines.append(f"{py}\t{w}\t{freq}"); emitted.append(py)
        if emitted: meta.append((w, emitted, freq, oc, eo, sol))

    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text("\n".join(tsv_lines) + "\n", encoding="utf-8")

    by_len = defaultdict(list)
    for item in meta: by_len[5 if len(item[0]) >= 5 else len(item[0])].append(item)
    rpt = [f"Boo-board 无监督微信专属梗挖掘报告 | 耗时={time.time()-t0:.2f}s | 输出={len(tsv_lines)} 条 (手动={len(custom_rows)}, 自动词汇={len(meta)})"]
    for k in (2, 3, 4, 5):
        rpt.append(f"\n=== {'5+字' if k == 5 else f'{k}字'}专属词/梗 (共 {len(by_len[k])} 词，展示 Top 40) ===")
        for w, pys, fq, oc, eo, sol in by_len[k][:40]:
            rpt.append(f"  {w}\t[{','.join(pys)}]\tfreq={fq} own={oc} exact={eo} pmi={sol:.2f}")
    args.report.write_text("\n".join(rpt) + "\n", encoding="utf-8")
    print(f"✅ 完成! 输出 {len(tsv_lines)} 条 ({args.output.stat().st_size/1024:.1f} KB) | 词数={len(meta)} (2字={len(by_len[2])}, 3字={len(by_len[3])}, 4字={len(by_len[4])}, 5+字={len(by_len[5])}) | 耗时={time.time()-t0:.2f}s")


if __name__ == "__main__":
    main()
