#!/usr/bin/env python3
"""Compile V3 two-tier assets: L1 ~150k hot TSV + L2 million-word fuzzy SQLite DB + tinyime_assets_v3.zip."""

import argparse
import gzip
import math
import random
import sqlite3
import time
import zipfile
from collections import defaultdict
from datetime import datetime, timezone
from pathlib import Path

from v3_lexicon_utils import (
    load_v2_splits,
    normalize_fuzzy_key,
    normalize_syllables_fuzzy,
    parse_phrase_pinyin_file,
    parse_proper_nouns_tsv,
    parse_wanxiang_zip,
    scale_v2_l1,
    scale_v2_l2,
    scale_wx_l1,
    scale_wx_l2,
)

L1_MULTI_CAP = 150_000
L1_BUCKET_CAP = 24
L2_BUCKET_CAP = 24
L2_FUZZY_BUCKET_CAP = 16
REPO_ROOT = Path(__file__).resolve().parent.parent
PROPER_NOUNS_PATH = REPO_ROOT / "android/app/src/main/assets/dict/proper_nouns_polyphones.tsv"
PASS_THROUGH_V2 = ("tinyime_fast12m_int8.onnx", "vocab_8192.json", "bigram_zh.tsv.gz", "lexicon_en.tsv.gz", "opencc_s2tw.tsv.gz")


def assemble_v3(downloads: Path, out_dir: Path) -> None:
    t0 = time.perf_counter()
    v2_path = downloads / "tinyime_assets_v2.zip"
    wx_path = downloads / "wanxiang_dicts.zip"
    out_dir.mkdir(parents=True, exist_ok=True)

    with zipfile.ZipFile(v2_path) as v2_zf:
        singles, v2_multis = load_v2_splits(v2_zf)
    print(f"[1/6] V2 loaded: singles={len(singles)}, multis={len(v2_multis)}")

    wx_l1: dict[tuple[str, str], float] = {}
    wx_wt: dict[tuple[str, str], int] = {}
    wx_zi_wt: dict[tuple[str, str], int] = {}
    l2_best: dict[tuple[str, str], float] = {}
    syl_map: dict[tuple[str, str], tuple[str, ...]] = {}
    wx_counts: dict[str, int] = defaultdict(int)

    for tier, py, syls, word, weight in parse_wanxiang_zip(wx_path, max_word_len=8):
        wx_counts[tier] += 1
        key = (py, word)
        if len(word) == 1:
            if tier == "zi":
                if weight > wx_zi_wt.get(key, 0):
                    wx_zi_wt[key] = weight
                if key not in singles:
                    singles[key] = round(-15.8 + (min(math.log10(1 + weight), 7.68) / 7.68) * 2.3, 4)
            continue
        syl_map.setdefault(key, syls)
        if tier in ("jichu", "duoyin") and len(word) <= 6:
            sc1 = scale_wx_l1(weight)
            if sc1 > wx_l1.get(key, -99.0):
                wx_l1[key] = sc1
            if weight > wx_wt.get(key, 0):
                wx_wt[key] = weight
        sc2 = scale_wx_l2(tier, weight)
        if sc2 > l2_best.get(key, -99.0):
            l2_best[key] = sc2

    for key, wt in wx_zi_wt.items():
        sc_zi = -12.0 + (min(math.log10(1 + wt), 7.68) / 7.68) * 9.0
        cur = singles.get(key, -99.0)
        if cur > -13.4:
            singles[key] = round(0.30 * cur + 0.70 * sc_zi, 4)
        elif wt >= 400:
            try:
                key[1].encode("gb2312")
                singles[key] = round(min(-6.50, 0.30 * max(cur, -13.8) + 0.70 * sc_zi), 4)
            except UnicodeEncodeError:
                pass

    print(f"[2/6] Wanxiang parsed in {time.perf_counter()-t0:.1f}s: {dict(wx_counts)}")

    v2_rank_map = {
        (py, word): (rank, raw_sc)
        for rank, (py, word, raw_sc) in enumerate(v2_multis)
        if len(word) <= 6 and rank < 90_000
    }
    l1_scores: dict[tuple[str, str], float] = {}
    for key, sc_wx in wx_l1.items():
        if key in v2_rank_map:
            rank, raw_sc = v2_rank_map[key]
            sc_v2 = scale_v2_l1(raw_sc)
            l1_scores[key] = round(min(-3.8, max(sc_wx, sc_v2) + 0.30 * (1.0 - rank / 90_000.0)), 4)
        else:
            l1_scores[key] = round(sc_wx + (-0.35 if wx_wt.get(key, 0) < 3000 else 0.0), 4)
    for key, (_, raw_sc) in v2_rank_map.items():
        if key not in l1_scores:
            l1_scores[key] = scale_v2_l1(raw_sc)
    for py, word, raw_sc in v2_multis:
        key = (py, word)
        if key not in l1_scores:
            sc2 = scale_v2_l2(raw_sc)
            if sc2 > l2_best.get(key, -99.0):
                l2_best[key] = sc2

    for py, word, sc in parse_proper_nouns_tsv(PROPER_NOUNS_PATH):
        key = (py, word)
        if len(word) <= 6 and sc > l1_scores.get(key, -99.0):
            l1_scores[key] = sc
        if len(word) >= 2 and sc > l2_best.get(key, -99.0):
            l2_best[key] = max(-10.8, min(-7.2, sc))

    l1_buckets: dict[str, int] = defaultdict(int)
    l1_multis: list[tuple[str, str, float]] = []
    for (py, word), sc in sorted(l1_scores.items(), key=lambda kv: -kv[1]):
        if l1_buckets[py] >= L1_BUCKET_CAP:
            if (py, word) not in l2_best:
                l2_best[(py, word)] = round(max(-10.8, min(-7.25, sc - 1.25)), 4)
            continue
        l1_buckets[py] += 1
        l1_multis.append((py, word, sc))
        if len(l1_multis) >= L1_MULTI_CAP:
            break

    l1_pairs = {(py, word) for py, word, _ in l1_multis}
    for key, sc in l1_scores.items():
        if key not in l1_pairs and key not in l2_best:
            l2_best[key] = round(max(-10.8, min(-7.25, sc - 1.25)), 4)

    l1_rows = [(py, w, sc) for (py, w), sc in singles.items()] + l1_multis
    l1_rows.sort(key=lambda r: (-r[2], r[0], r[1]))
    l1_gz_path = out_dir / "lexicon_zh_clean.tsv.gz"
    with gzip.open(l1_gz_path, "wb", compresslevel=9) as gz:
        gz.write("".join(f"{py}\t{w}\t{sc:.4f}\n" for py, w, sc in l1_rows).encode("utf-8"))
    print(f"[3/6] L1 built: singles={len(singles)}, multis={len(l1_multis)}, size={l1_gz_path.stat().st_size/1048576:.2f}MB")

    pp_added = 0
    for pp_name in ("phrase_pinyin.txt", "phrase_large_pinyin.txt"):
        for py, syls, word in parse_phrase_pinyin_file(downloads / pp_name, max_word_len=8):
            key = (py, word)
            if key in l1_pairs:
                continue
            syl_map.setdefault(key, syls)
            if -10.20 > l2_best.get(key, -99.0):
                l2_best[key] = -10.20
                pp_added += 1

    ext_grouped: dict[str, list[tuple[str, int, tuple[str, ...] | None]]] = defaultdict(list)
    for key, sc_f in l2_best.items():
        if key in l1_pairs:
            continue
        py, word = key
        sc_int = max(-1080, min(-800, int(round(sc_f * 100))))
        ext_grouped[py].append((word, sc_int, syl_map.get(key)))

    ext_rows: list[tuple[str, str, int]] = []
    fuzzy_best: dict[tuple[str, str], int] = {}
    for py, word, sc_f in l1_multis:
        sc_fuz = max(-940, min(-720, int(round((sc_f - 1.20) * 100))))
        fpys = {normalize_fuzzy_key(py)}
        if (py, word) in syl_map:
            fpys.add(normalize_syllables_fuzzy(syl_map[(py, word)]))
        for fpy in fpys:
            if fpy and fpy != py and sc_fuz > fuzzy_best.get((fpy, word), -99999):
                fuzzy_best[(fpy, word)] = sc_fuz

    for py, items in ext_grouped.items():
        items.sort(key=lambda x: (-x[1], x[0]))
        fpy1 = normalize_fuzzy_key(py)
        for word, sc_int, syls in items[:L2_BUCKET_CAP]:
            ext_rows.append((py, word, sc_int))
            fpys = {fpy1}
            if syls:
                fpys.add(normalize_syllables_fuzzy(syls))
            for fpy in fpys:
                if fpy and fpy != py:
                    fkey = (fpy, word)
                    if sc_int > fuzzy_best.get(fkey, -99999):
                        fuzzy_best[fkey] = sc_int

    fuzzy_grouped: dict[str, list[tuple[str, int]]] = defaultdict(list)
    for (fpy, word), sc_int in fuzzy_best.items():
        fuzzy_grouped[fpy].append((word, sc_int))
    fuzzy_rows: list[tuple[str, str, int]] = []
    for fpy, items in fuzzy_grouped.items():
        items.sort(key=lambda x: (-x[1], x[0]))
        for word, sc_int in items[:L2_FUZZY_BUCKET_CAP]:
            fuzzy_rows.append((fpy, word, sc_int))

    db_path = out_dir / "ext_lexicon.db"
    db_path.unlink(missing_ok=True)
    con = sqlite3.connect(str(db_path))
    con.executescript(
        "PRAGMA page_size=4096; PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA temp_store=MEMORY;"
        "CREATE TABLE meta(k TEXT PRIMARY KEY,v TEXT NOT NULL) WITHOUT ROWID;"
        "CREATE TABLE ext_words(py TEXT NOT NULL,word TEXT NOT NULL,sc INTEGER NOT NULL,PRIMARY KEY(py,sc DESC,word)) WITHOUT ROWID;"
        "CREATE TABLE ext_fuzzy(fpy TEXT NOT NULL,word TEXT NOT NULL,sc INTEGER NOT NULL,PRIMARY KEY(fpy,sc DESC,word)) WITHOUT ROWID;"
    )
    con.executemany("INSERT INTO ext_words(py,word,sc) VALUES(?,?,?)", ext_rows)
    con.executemany("INSERT INTO ext_fuzzy(fpy,word,sc) VALUES(?,?,?)", fuzzy_rows)
    ver = f"v3-wanxiang-{datetime.now(timezone.utc).strftime('%Y%m%d')}"
    con.executemany(
        "INSERT INTO meta(k,v) VALUES(?,?)",
        [("version", ver), ("word_count", str(len(ext_rows))), ("fuzzy_count", str(len(fuzzy_rows))), ("source", "wanxiang+phrase-pinyin-data")],
    )
    con.commit()
    con.executescript("ANALYZE; VACUUM;")
    integrity = con.execute("PRAGMA integrity_check").fetchone()[0]
    con.close()
    assert integrity == "ok", f"SQLite integrity failed: {integrity}"

    db_gz_path = out_dir / "ext_lexicon.db.gz"
    with db_path.open("rb") as src, gzip.open(db_gz_path, "wb", compresslevel=9) as dst:
        while chunk := src.read(1 << 20):
            dst.write(chunk)
    print(f"[4/6] L2 SQLite built: ext_words={len(ext_rows):,}, ext_fuzzy={len(fuzzy_rows):,}, pp_added={pp_added:,}, db={db_path.stat().st_size/1048576:.2f}MB, gz={db_gz_path.stat().st_size/1048576:.2f}MB")

    zip_out = out_dir / "tinyime_assets_v3.zip"
    with zipfile.ZipFile(v2_path) as v2_zf, zipfile.ZipFile(zip_out, "w") as out_zf:
        for fname in PASS_THROUGH_V2:
            ctype = zipfile.ZIP_STORED if fname.endswith(".gz") else zipfile.ZIP_DEFLATED
            out_zf.writestr(fname, v2_zf.read(fname), compress_type=ctype)
        out_zf.writestr("lexicon_zh_clean.tsv.gz", l1_gz_path.read_bytes(), compress_type=zipfile.ZIP_STORED)
        out_zf.writestr("ext_lexicon.db.gz", db_gz_path.read_bytes(), compress_type=zipfile.ZIP_STORED)
    print(f"[5/6] Bundled {zip_out.name}: {zip_out.stat().st_size/1048576:.2f}MB")
    verify_v3(l1_rows, l1_multis, db_path, len(ext_rows), len(fuzzy_rows))


def verify_v3(l1_rows: list[tuple[str, str, float]], l1_multis: list[tuple[str, str, float]], db_path: Path, n_ext: int, n_fuz: int) -> None:
    l1_by_py: dict[str, list[tuple[str, float]]] = defaultdict(list)
    l1_fuzzy: dict[str, list[tuple[str, float]]] = defaultdict(list)
    for py, w, sc in l1_rows:
        l1_by_py[py].append((w, sc))
    for rank, (py, w, sc) in enumerate(l1_multis):
        if rank < 80_000:
            fp = normalize_fuzzy_key(py)
            if fp != py:
                l1_fuzzy[fp].append((w, sc - 1.15))
    assert n_ext >= 600_000, f"Too few ext_words: {n_ext}"
    assert n_fuz >= 350_000, f"Too few ext_fuzzy: {n_fuz}"
    assert l1_by_py["bushi"][0][0] == "不是", f"Expected bushi Top-1='不是', got {l1_by_py['bushi'][:3]}"
    assert any(w == "乱" for w, _ in l1_by_py["luan"][:3]), f"Expected '乱' in top luan singles: {l1_by_py['luan'][:5]}"

    for py, want in [("qianbao", "钱包"), ("huoguo", "火锅"), ("heshui", "喝水"), ("maicai", "买菜"),
                     ("xiaban", "下班"), ("fangjia", "放假"), ("dagong", "打工"), ("nanguo", "难过"),
                     ("zhaji", "炸鸡")]:
        assert l1_by_py[py] and l1_by_py[py][0][0] == want, f"L1 Top-1 mismatch for {py}: {l1_by_py.get(py, [])[:3]}"
    assert "烧饼" in [w for w, _ in l1_by_py["shaobing"][:2]], f"shaobing Top-2 missing 烧饼: {l1_by_py['shaobing'][:3]}"
    assert {"没事", "美食"}.issubset({w for w, _ in l1_by_py["meishi"][:2]}), f"meishi Top-2 mismatch: {l1_by_py['meishi'][:3]}"

    con = sqlite3.connect(f"file:{db_path}?mode=ro", uri=True)
    def lookup(py: str) -> list[str]:
        rows = [(w, sc) for w, sc in l1_by_py.get(py, [])]
        fp = normalize_fuzzy_key(py)
        rows += l1_fuzzy.get(fp, [])
        rows += [(w, sc / 100.0) for w, sc in con.execute("SELECT word,sc FROM ext_words WHERE py=? ORDER BY sc DESC LIMIT 12", (py,))]
        rows += [(w, sc / 100.0 - 1.15) for w, sc in con.execute("SELECT word,sc FROM ext_fuzzy WHERE fpy=? ORDER BY sc DESC LIMIT 10", (fp,))]
        rows.sort(key=lambda x: -x[1])
        return [w for w, _ in rows]

    assert lookup("duide")[0] == "对的", f"duide Top-1 expected 对的, got {lookup('duide')[:4]}"
    assert "杓秉" not in lookup("shaobing")[:3], f"shaobing Top-3 polluted: {lookup('shaobing')[:4]}"

    for py, want in [("bushi", "布什"), ("busi", "布什"), ("bilu", "秘鲁"), ("luan", "六安"), ("bengbu", "蚌埠"),
                     ("shichahai", "什刹海"), ("sicahai", "什刹海"), ("sugeladi", "苏格拉底"), ("aiyinsitan", "爱因斯坦"),
                     ("masike", "马斯克"), ("yingweida", "英伟达"), ("zhongnanshan", "钟南山"), ("zongnansan", "钟南山"),
                     ("women", "我们"), ("bukeyi", "不可以"), ("nizaiganma", "你在干嘛")]:
        hits = lookup(py)
        assert want in hits, f"Probe failed: {py} missing {want} in {hits[:8]}"
    assert any("乔治" in w for w in lookup("qiaozhi")) and "布什" in lookup("bushi"), "qiaozhibushi components missing"

    sample_keys = [r[0] for r in random.Random(42).sample(l1_multis, min(1000, len(l1_multis)))]
    t1 = time.perf_counter()
    for k in sample_keys:
        con.execute("SELECT word,sc FROM ext_words WHERE py=? LIMIT 12", (k,)).fetchall()
    con.close()
    avg_ms = (time.perf_counter() - t1) * 1000.0 / len(sample_keys)
    assert avg_ms < 0.5, f"SQLite benchmark too slow: {avg_ms:.3f}ms"
    print(f"[6/6] Verified ALL probes PASS | 1000-query avg={avg_ms:.3f}ms")


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--downloads", type=Path, required=True)
    ap.add_argument("--out-dir", type=Path, required=True)
    args = ap.parse_args()
    assemble_v3(args.downloads, args.out_dir)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
