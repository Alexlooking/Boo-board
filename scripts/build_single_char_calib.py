#!/usr/bin/env python3
"""Build android/app/src/main/assets/dict/single_char_calib.tsv from Wanxiang zi frequencies."""

import gzip
import math
import sys
import zipfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO_ROOT / "scripts"))
from v3_lexicon_utils import VALID_SYLLABLES, parse_wanxiang_zip  # noqa: E402


def is_simplified_gb2312(ch: str, trad_only: set[str]) -> bool:
    if ch in trad_only:
        return False
    try:
        ch.encode("gb2312")
        return True
    except UnicodeEncodeError:
        return False


def main() -> int:
    l1_path = REPO_ROOT / "local_assets_build/out/lexicon_zh_clean.tsv.gz"
    wx_path = REPO_ROOT / "local_assets_build/downloads/wanxiang_dicts.zip"
    v2_path = REPO_ROOT / "local_assets_build/downloads/tinyime_assets_v2.zip"
    out_path = REPO_ROOT / "android/app/src/main/assets/dict/single_char_calib.tsv"

    s2tw_keys: set[str] = set()
    s2tw_vals: set[str] = set()
    with zipfile.ZipFile(v2_path) as zf:
        for line in gzip.decompress(zf.read("opencc_s2tw.tsv.gz")).decode("utf-8").splitlines():
            parts = line.split("\t")
            if len(parts) >= 2 and len(parts[0]) == 1:
                s2tw_keys.add(parts[0])
                for tgt in parts[1].split():
                    if len(tgt) == 1:
                        s2tw_vals.add(tgt)
    trad_only = s2tw_vals - s2tw_keys

    cur_singles: dict[tuple[str, str], float] = {}
    with gzip.open(l1_path, "rt", encoding="utf-8") as f:
        for line in f:
            py, w, sc_s = line.rstrip("\n").split("\t")
            if len(w) == 1:
                cur_singles[(py, w)] = max(cur_singles.get((py, w), -99.0), float(sc_s))

    wx_zi: dict[tuple[str, str], int] = {}
    for tier, py, _, word, weight in parse_wanxiang_zip(wx_path, max_word_len=2):
        if tier == "zi" and len(word) == 1 and py in VALID_SYLLABLES and weight >= 400:
            key = (py, word)
            if weight > wx_zi.get(key, 0):
                wx_zi[key] = weight

    rows: list[tuple[str, str, float]] = []
    for (py, ch), wt in wx_zi.items():
        if not is_simplified_gb2312(ch, trad_only):
            continue
        cur = cur_singles.get((py, ch), -99.0)
        if cur > -13.3:
            continue
        sc_zi = -12.0 + (min(math.log10(1 + wt), 7.68) / 7.68) * 9.0
        new_sc = round(min(-6.50, 0.30 * max(cur, -13.8) + 0.70 * sc_zi), 3)
        if new_sc >= -10.2 and new_sc - cur >= 1.5:
            rows.append((py, ch, new_sc))

    rows.sort(key=lambda r: (r[0], -r[2], r[1]))
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text("".join(f"{py}\t{ch}\t{sc:.3f}\n" for py, ch, sc in rows), encoding="utf-8")

    by_char: dict[str, tuple[str, float]] = {}
    for py, ch, sc in rows:
        if ch not in by_char or sc > by_char[ch][1]:
            by_char[ch] = (py, sc)
    required = ("乖", "拐", "爸", "姐", "爹", "疼", "帅", "傻", "困", "爽", "瓜", "咱", "咋", "呗", "唉", "哎", "俺", "舅", "爷", "认", "备")
    for ch in required:
        assert ch in by_char, f"Missing expected calibrated char: {ch}"
        assert -9.8 <= by_char[ch][1] <= -6.5, f"Out-of-range calibrated score for {ch}: {by_char[ch]}"

    print(f"Built {out_path}: {len(rows)} rows, {out_path.stat().st_size / 1024:.1f} KB")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
