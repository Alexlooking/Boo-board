#!/usr/bin/env python3
"""Build android/app/src/main/assets/dict/polyphone_chars.tsv from Unicode Unihan_Readings.txt."""

import re
import sys
import unicodedata
import zipfile
from collections import defaultdict
from pathlib import Path

VALID_SYLLABLES = set(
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

UMLAUT_RE = re.compile(r"([ln])(?:[üǖǘǚǜ]|u:)")


def normalize_syllable(tok: str) -> str:
    """Convert tone-marked Unihan Mandarin reading into Boo-board ASCII syllable."""
    s = unicodedata.normalize("NFC", tok.strip().lower())
    s = UMLAUT_RE.sub(r"\1v", s)
    s = re.sub(r"[üǖǘǚǜ]|u:", "u", s)
    s = "".join(c for c in unicodedata.normalize("NFKD", s) if unicodedata.category(c) != "Mn")
    s = re.sub(r"[^a-z]", "", s)
    return s if s in VALID_SYLLABLES else ""


def read_unihan_lines(src: Path) -> list[str]:
    if src.suffix.lower() == ".zip":
        with zipfile.ZipFile(src) as zf:
            names = [n for n in zf.namelist() if n.endswith("Unihan_Readings.txt")]
            assert names, "Unihan_Readings.txt not found inside zip"
            return zf.read(names[0]).decode("utf-8").splitlines()
    return src.read_text(encoding="utf-8").splitlines()


def build_table(src: Path) -> tuple[list[tuple[str, str, int]], int, int]:
    xhc_readings: dict[str, list[str]] = defaultdict(list)
    mandarin_readings: dict[str, list[str]] = defaultdict(list)

    for raw in read_unihan_lines(src):
        if not raw or raw.startswith("#"):
            continue
        parts = raw.split("\t")
        if len(parts) < 3 or not parts[0].startswith("U+"):
            continue
        cp = int(parts[0][2:], 16)
        if not (0x4E00 <= cp <= 0x9FFF):
            continue
        ch = chr(cp)
        prop, val = parts[1], parts[2]
        if prop == "kXHC1983":
            for item in val.split():
                if ":" not in item:
                    continue
                for r in item.split(":", 1)[1].split(","):
                    syl = normalize_syllable(r)
                    if syl and syl not in xhc_readings[ch]:
                        xhc_readings[ch].append(syl)
        elif prop == "kMandarin":
            for tok in val.split():
                syl = normalize_syllable(tok)
                if syl and syl not in mandarin_readings[ch]:
                    mandarin_readings[ch].append(syl)

    char_readings: dict[str, list[str]] = {}
    for ch in set(xhc_readings) | set(mandarin_readings):
        merged = list(xhc_readings.get(ch, ()))
        for syl in mandarin_readings.get(ch, ()):
            if syl not in merged:
                merged.append(syl)
        # Keep all kXHC1983 chars and multi-reading kMandarin chars
        if ch in xhc_readings or len(merged) >= 2:
            if merged:
                char_readings[ch] = merged

    rows: list[tuple[str, str, int]] = []
    poly_chars = 0
    for ch, pys in sorted(char_readings.items(), key=lambda kv: ord(kv[0])):
        is_poly = 1 if len(pys) >= 2 else 0
        if is_poly:
            poly_chars += 1
        for py in pys:
            rows.append((py, ch, is_poly))
    rows.sort(key=lambda r: (r[0], -r[2], ord(r[1])))
    return rows, len(char_readings), poly_chars


def main() -> int:
    if len(sys.argv) != 3:
        print(f"Usage: {sys.argv[0]} <Unihan.zip|Unihan_Readings.txt> <output.tsv>", file=sys.stderr)
        return 2
    src, dst = Path(sys.argv[1]), Path(sys.argv[2])
    rows, uniq_chars, poly_chars = build_table(src)
    dst.parent.mkdir(parents=True, exist_ok=True)
    dst.write_text("".join(f"{py}\t{ch}\t{p}\n" for py, ch, p in rows), encoding="utf-8")
    size_kb = dst.stat().st_size / 1024.0
    print(f"Built {dst}: chars={uniq_chars}, poly_chars={poly_chars}, pairs={len(rows)}, size={size_kb:.1f} KB")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
