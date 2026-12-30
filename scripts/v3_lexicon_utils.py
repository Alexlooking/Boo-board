#!/usr/bin/env python3
"""Shared Pinyin normalization, Kotlin-parity fuzzy hashing, and upstream lexicon parsers."""

import gzip
import math
import re
import unicodedata
import zipfile
from pathlib import Path
from typing import Iterator

VALID_SYLLABLES = frozenset(
    (
        "a ai an ang ao "
        "ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu "
        "ca cai can cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo "
        "da dai dan dang dao de dei den deng di dia dian diao die ding diu dong dou du duan dui dun duo "
        "e ei en eng er fa fan fang fei fen feng fo fou fu "
        "ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan guang gui gun guo "
        "ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo "
        "ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun "
        "ka kai kan kang kao ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo "
        "la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun luo lv lve "
        "ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu "
        "na nai nan nang nao ne nei nen neng ni nia nian niang niao nie nin ning niu nong nou nu nuan nun nuo nv nve "
        "o ou pa pai pan pang pao pei pen peng pi pian piao pie pin ping po pou pu "
        "qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun "
        "ran rang rao re ren reng ri rong rou ru rua ruan rui run ruo "
        "sa sai san sang sao se sei sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo "
        "ta tai tan tang tao te tei teng ti tian tiao tie ting tong tou tu tuan tui tun tuo "
        "wa wai wan wang wei wen weng wo wu "
        "xi xia xian xiang xiao xie xin xing xiong xiu xu xuan xue xun "
        "ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun "
        "za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun zuo"
    ).split()
)

FUZZY_EXTRA_SYLLABLES = VALID_SYLLABLES | frozenset({"din", "tin"})
FUZZY_FALLBACK_RE = re.compile(r"(ang|eng|ing)(?=$|[^aeiou])")
UMLAUT_RE = re.compile(r"([ln])(?:[üǖǘǚǜ]|u:)")
SKIP_WANXIANG_STEMS = frozenset({"abbrev", "t9_abbrev", "en", "mixed"})


def is_pure_han(text: str) -> bool:
    return bool(text) and all(0x4E00 <= ord(ch) <= 0x9FFF for ch in text)


def normalize_syllable(tok: str) -> str:
    """Convert tone-marked/auxiliary Pinyin token into Boo-board ASCII syllable."""
    base = tok.split(";", 1)[0].strip().lower()
    if not base:
        return ""
    s = unicodedata.normalize("NFC", base)
    s = UMLAUT_RE.sub(r"\1v", s)
    s = re.sub(r"[üǖǘǚǜ]|u:", "u", s)
    s = "".join(c for c in unicodedata.normalize("NFKD", s) if unicodedata.category(c) != "Mn")
    s = re.sub(r"[^a-z]", "", s)
    if s == "lue":
        s = "lve"
    elif s == "nue":
        s = "nve"
    return s if s in VALID_SYLLABLES else ""


def split_syllables(py: str, vocab: frozenset[str] = VALID_SYLLABLES) -> list[str]:
    """Match FuzzyPinyinMatcher.splitSyllables() shortest-segment DP bit-for-bit."""
    n = len(py)
    if n == 0:
        return []
    inf = 1 << 30
    best_len = [inf] * (n + 1)
    parent = [-1] * (n + 1)
    best_len[0] = 0
    for i in range(n):
        cur_len = best_len[i]
        if cur_len == inf:
            continue
        hi = min(n, i + 6)
        for j in range(hi, i, -1):
            if py[i:j] in vocab and cur_len + 1 < best_len[j]:
                best_len[j] = cur_len + 1
                parent[j] = i
    if parent[n] < 0:
        return []
    out: list[str] = []
    cur = n
    while cur > 0:
        p = parent[cur]
        out.append(py[p:cur])
        cur = p
    out.reverse()
    return out


def normalize_single_syllable(syl: str) -> str:
    if syl.startswith(("zh", "ch", "sh")):
        r = syl[0] + syl[2:]
    else:
        r = syl
    if r.endswith(("ang", "eng", "ing")):
        r = r[:-1]
    return r


def normalize_syllables_fuzzy(syls: list[str] | tuple[str, ...]) -> str:
    return "".join(normalize_single_syllable(s) for s in syls)


def normalize_fuzzy_key(py: str) -> str:
    """Match FuzzyPinyinMatcher.normalizeFuzzyKey() bit-for-bit for runtime lookup parity."""
    syls = split_syllables(py, VALID_SYLLABLES)
    if not syls:
        syls = split_syllables(py, FUZZY_EXTRA_SYLLABLES)
    if syls:
        return normalize_syllables_fuzzy(syls)
    r = py.replace("zh", "z").replace("ch", "c").replace("sh", "s")
    return FUZZY_FALLBACK_RE.sub(lambda m: m.group(1)[:-1], r)


def classify_wanxiang_tier(filename: str) -> str:
    stem = Path(filename).name.replace(".dict.yaml", "").lower()
    if stem in SKIP_WANXIANG_STEMS:
        return ""
    for known in ("zi", "jichu", "duoyin", "cuoyin", "diming", "mingren", "yiren"):
        if stem == known:
            return known
    return "ext"


def parse_wanxiang_zip(
    zip_path: Path, max_word_len: int = 8
) -> Iterator[tuple[str, str, tuple[str, ...], str, int]]:
    """Yield (tier, py_concat, syls, word, weight) from Wanxiang *.dict.yaml tables."""
    with zipfile.ZipFile(zip_path) as zf:
        for name in sorted(zf.namelist()):
            if not name.endswith(".dict.yaml"):
                continue
            tier = classify_wanxiang_tier(name)
            if not tier:
                continue
            past_header = False
            with zf.open(name) as raw_fp:
                for raw_bytes in raw_fp:
                    line = raw_bytes.decode("utf-8", "ignore").rstrip("\r\n")
                    if not past_header:
                        if line.strip() == "...":
                            past_header = True
                        continue
                    if not line or line.startswith("#"):
                        continue
                    parts = line.split("\t")
                    if len(parts) < 2:
                        continue
                    word = parts[0].strip()
                    wlen = len(word)
                    if wlen < 1 or wlen > max_word_len or not is_pure_han(word):
                        continue
                    tokens = parts[1].strip().split()
                    if len(tokens) != wlen:
                        continue
                    syls: list[str] = []
                    ok = True
                    for tok in tokens:
                        s = normalize_syllable(tok)
                        if not s:
                            ok = False
                            break
                        syls.append(s)
                    if not ok:
                        continue
                    w_str = parts[2].strip() if len(parts) >= 3 else ""
                    weight = int(w_str) if w_str.isdigit() else 1
                    yield tier, "".join(syls), tuple(syls), word, max(weight, 0)


def parse_phrase_pinyin_file(
    path: Path, max_word_len: int = 8
) -> Iterator[tuple[str, tuple[str, ...], str]]:
    """Yield (py_concat, syls, word) from mozillazg/phrase-pinyin-data text files."""
    if not path.exists():
        return
    with path.open("r", encoding="utf-8", errors="ignore") as fp:
        for raw in fp:
            line = raw.strip()
            if not line or line.startswith("#") or ":" not in line:
                continue
            word_part, py_part = line.split(":", 1)
            word = word_part.strip()
            wlen = len(word)
            if not (2 <= wlen <= max_word_len) or not is_pure_han(word):
                continue
            py_clean = py_part.split("#", 1)[0].strip()
            tokens = py_clean.split()
            if len(tokens) != wlen:
                continue
            syls: list[str] = []
            ok = True
            for tok in tokens:
                s = normalize_syllable(tok)
                if not s:
                    ok = False
                    break
                syls.append(s)
            if ok:
                yield "".join(syls), tuple(syls), word


def parse_v2_zh_lexicon(gz_bytes: bytes) -> Iterator[tuple[str, str, float]]:
    """Yield (py, word, score) from V2 lexicon_zh_clean.tsv.gz payload."""
    text = gzip.decompress(gz_bytes).decode("utf-8", "ignore")
    for line in text.splitlines():
        if not line:
            continue
        parts = line.split("\t")
        if len(parts) < 3:
            continue
        py, word = parts[0].strip(), parts[1].strip()
        try:
            sc = float(parts[2])
        except ValueError:
            sc = -10.0
        if py and word and is_pure_han(word):
            yield py, word, sc


def scale_v2_l1(raw_sc: float) -> float:
    clamped = max(min(raw_sc, -4.5), -16.5)
    t = (clamped + 16.5) / 12.0
    return round(-9.2 + (t ** 0.72) * 5.0, 4)


def scale_v2_l2(raw_sc: float) -> float:
    clamped = max(min(raw_sc, -8.0), -17.5)
    return round(-10.6 + ((clamped + 17.5) / 9.5) * 2.0, 4)


def scale_wx_l1(weight: int) -> float:
    return round(-9.4 + (min(math.log10(1 + max(weight, 0)), 6.32) / 6.32) * 5.4, 4)


def scale_wx_l2(tier: str, weight: int) -> float:
    lw = math.log10(1 + max(weight, 0))
    if tier in ("jichu", "duoyin"):
        return round(-10.2 + (min(lw, 6.2) / 6.2) * 2.0, 4)
    if tier == "cuoyin":
        return round(-10.8 + (min(lw, 4.5) / 4.5) * 0.9, 4)
    return round(-10.5 + (min(lw, 5.2) / 5.2) * 2.1, 4)


def load_v2_splits(v2_zip: zipfile.ZipFile) -> tuple[dict[tuple[str, str], float], list[tuple[str, str, float]]]:
    singles: dict[tuple[str, str], float] = {}
    multis: list[tuple[str, str, float]] = []
    for py, word, sc in parse_v2_zh_lexicon(v2_zip.read("lexicon_zh_clean.tsv.gz")):
        if len(word) == 1:
            prev = singles.get((py, word))
            if prev is None or sc > prev:
                singles[(py, word)] = sc
        elif len(word) <= 8:
            multis.append((py, word, sc))
    multis.sort(key=lambda item: -item[2])
    return singles, multis


def parse_proper_nouns_tsv(path: Path) -> Iterator[tuple[str, str, float]]:
    """Yield (py, word, score) from curated proper_nouns_polyphones.tsv."""
    if not path.exists():
        return
    for raw in path.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        parts = line.split("\t")
        if len(parts) < 3:
            continue
        py, word = parts[0].strip(), parts[1].strip()
        try:
            sc = float(parts[2])
        except ValueError:
            sc = -6.0
        if py and word and is_pure_han(word):
            yield py, word, sc
