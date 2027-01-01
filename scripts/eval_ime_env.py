#!/usr/bin/env python3
"""Shared lexicon/ONNX environment and v2.3.0 baseline decoder for regression evaluation."""

import gzip
import json
import math
import sqlite3
import sys
import zipfile
from collections import defaultdict
from pathlib import Path

import numpy as np
import onnxruntime as ort

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO / "scripts"))
from v3_lexicon_utils import normalize_fuzzy_key, parse_proper_nouns_tsv, split_syllables  # noqa: E402


class LexiconEnv:
    def __init__(self, v24_overrides: bool):
        self.zh_lex: dict[str, list[tuple[str, float]]] = defaultdict(list)
        self.single_chars: dict[str, list[tuple[str, float]]] = defaultdict(list)
        self.fuzzy_zh: dict[str, list[tuple[str, float]]] = defaultdict(list)
        self.abbr_lex: dict[str, list[tuple[str, float]]] = defaultdict(list)
        self.prefix_index: dict[str, list[tuple[str, str, float, int]]] = defaultdict(list)
        self.bigrams: dict[tuple[str, str], float] = {}
        self.next_words: dict[str, list[str]] = defaultdict(list)
        self.known_multi: set[str] = set()

        l1_path = REPO / "local_assets_build/out/lexicon_zh_clean.tsv.gz"
        v2_zip = REPO / "local_assets_build/downloads/tinyime_assets_v2.zip"
        ext_path = REPO / "local_assets_build/out/ext_lexicon.db"
        calib_path = REPO / "android/app/src/main/assets/dict/single_char_calib.tsv"
        pn_path = REPO / "android/app/src/main/assets/dict/proper_nouns_polyphones.tsv"
        col_bg_path = REPO / "android/app/src/main/assets/dict/colloquial_bigrams.tsv"

        multi = 0
        abbr_cap = 85_000 if v24_overrides else 60_000
        with gzip.open(l1_path, "rt", encoding="utf-8") as f:
            for line in f:
                py, w, sc_s = line.rstrip("\n").split("\t")
                sc = float(sc_s)
                if len(w) == 1:
                    if len(self.single_chars[py]) < 400:
                        self.single_chars[py].append((w, sc))
                    if len(self.zh_lex[py]) < 24:
                        self.zh_lex[py].append((w, sc))
                    self._add_fuzzy(py, w, sc)
                elif multi < 165_000:
                    if len(self.zh_lex[py]) < 24:
                        self.zh_lex[py].append((w, sc))
                        multi += 1
                    if sc >= -7.2:
                        self.known_multi.add(w)
                    if multi <= 80_000:
                        self._add_fuzzy(py, w, sc)
                    if multi <= abbr_cap and 2 <= len(w) <= 6:
                        syls = split_syllables(py)
                        if len(syls) == len(w):
                            self._add_abbr("".join(s[0] for s in syls), w, sc, cap=24 if v24_overrides else 16)
                    if v24_overrides and multi <= 75_000 and len(py) >= 3:
                        syls = split_syllables(py)
                        self._add_prefix(py, w, sc, max(len(syls), len(w)))

        if v24_overrides and calib_path.exists():
            for ln in calib_path.read_text(encoding="utf-8").splitlines():
                if not ln.strip(): continue
                py, ch, sc_s = ln.split("\t")
                sc = float(sc_s)
                self._upsert_single(py, ch, sc)
                self._upsert_zh(py, ch, sc, cap=28)
                self._add_fuzzy(py, ch, sc, resort=True)

        if v24_overrides:
            for py, w, sc in parse_proper_nouns_tsv(pn_path):
                self._upsert_zh(py, w, sc)
                self._add_fuzzy(py, w, sc, resort=True)
                syls = split_syllables(py)
                if 2 <= len(w) <= 6 and len(syls) == len(w):
                    self._add_abbr("".join(s[0] for s in syls), w, sc, cap=24, resort=True)
                if len(py) >= 3:
                    self._add_prefix(py, w, sc, max(len(syls), len(w)), resort=True)

        with zipfile.ZipFile(v2_zip) as zf:
            bg_lines = gzip.decompress(zf.read("bigram_zh.tsv.gz")).decode("utf-8").splitlines()
            cap_bg = 150_000 if v24_overrides else 80_000
            for ln in bg_lines[:cap_bg]:
                a, b, sc_s = ln.split("\t")
                sc = float(sc_s)
                if not v24_overrides or (sc > -8.2 and len(self.bigrams) < 105_000):
                    self.bigrams[(a, b)] = sc
                    if len(b) >= 2 and b != a and len(self.next_words[a]) < 8 and b not in self.next_words[a]:
                        self.next_words[a].append(b)
            vocab = json.loads(zf.read("vocab_8192.json").decode("utf-8"))
            tmp_onnx = REPO / "local_assets_build/out/.tmp_eval_12m.onnx"
            tmp_onnx.write_bytes(zf.read("tinyime_fast12m_int8.onnx"))

        if v24_overrides and col_bg_path.exists():
            col_next: dict[str, list[str]] = defaultdict(list)
            for ln in col_bg_path.read_text(encoding="utf-8").splitlines():
                if not ln.strip():
                    continue
                a, b, sc_s = ln.split("\t")
                sc = float(sc_s)
                self.bigrams[(a, b)] = max(self.bigrams.get((a, b), -99.0), sc)
                if b not in col_next[a]:
                    col_next[a].append(b)
            for a, words in col_next.items():
                merged = words + [w for w in self.next_words.get(a, []) if w not in words]
                self.next_words[a] = merged[:8]

        self.con = sqlite3.connect(f"file:{ext_path}?mode=ro", uri=True)
        self.tok2id = {t: i for i, t in enumerate(vocab["tokens"])}
        self.bos_id, self.eos_id = self.tok2id.get("<bos>", 1), self.tok2id.get("<eos>", 2)
        opts = ort.SessionOptions()
        opts.intra_op_num_threads, opts.inter_op_num_threads = 2, 1
        self.sess = ort.InferenceSession(str(tmp_onnx), opts, providers=["CPUExecutionProvider"])
        tmp_onnx.unlink(missing_ok=True)
        self.known_heads = {a for a, _ in self.bigrams}

    def _upsert_zh(self, py: str, w: str, sc: float, cap: int = 32) -> None:
        lst = self.zh_lex[py]
        idx = next((i for i, x in enumerate(lst) if x[0] == w), -1)
        if idx >= 0:
            if sc > lst[idx][1]:
                lst[idx] = (w, sc)
        elif len(lst) < cap:
            lst.append((w, sc))
        elif sc > lst[-1][1]:
            lst[-1] = (w, sc)
        lst.sort(key=lambda x: -x[1])

    def _upsert_single(self, py: str, ch: str, sc: float) -> None:
        lst = self.single_chars[py]
        idx = next((i for i, x in enumerate(lst) if x[0] == ch), -1)
        if idx >= 0:
            if sc > lst[idx][1]:
                lst[idx] = (ch, sc)
        elif len(lst) < 420:
            lst.append((ch, sc))
        elif sc > lst[-1][1]:
            lst[-1] = (ch, sc)
        lst.sort(key=lambda x: -x[1])

    def _add_fuzzy(self, py: str, w: str, sc: float, resort: bool = False) -> None:
        norm = normalize_fuzzy_key(py)
        if norm == py:
            return
        lst = self.fuzzy_zh[norm]
        idx = next((i for i, x in enumerate(lst) if x[0] == w), -1)
        if idx >= 0:
            if sc > lst[idx][1]:
                lst[idx] = (w, sc)
        elif len(lst) < 18:
            lst.append((w, sc))
        elif resort and sc > lst[-1][1]:
            lst[-1] = (w, sc)
        if resort:
            lst.sort(key=lambda x: -x[1])

    def _add_abbr(self, ab: str, w: str, sc: float, cap: int = 24, resort: bool = False) -> None:
        lst = self.abbr_lex[ab]
        idx = next((i for i, x in enumerate(lst) if x[0] == w), -1)
        if idx >= 0:
            if sc > lst[idx][1]:
                lst[idx] = (w, sc)
        elif len(lst) < cap:
            lst.append((w, sc))
        elif resort and sc > lst[-1][1]:
            lst[-1] = (w, sc)
        if resort:
            lst.sort(key=lambda x: -x[1])

    def _add_prefix(self, py: str, w: str, sc: float, syl_cnt: int, resort: bool = False) -> None:
        for plen in range(2, min(8, len(py))):
            if len(py) - plen > 4:
                continue
            lst = self.prefix_index[py[:plen]]
            idx = next((i for i, x in enumerate(lst) if x[1] == w and x[0] == py), -1)
            if idx >= 0:
                if sc > lst[idx][2]:
                    lst[idx] = (py, w, sc, syl_cnt)
            elif len(lst) < 16:
                lst.append((py, w, sc, syl_cnt))
            elif resort and sc > lst[-1][2]:
                lst[-1] = (py, w, sc, syl_cnt)
            if resort:
                lst.sort(key=lambda x: -x[2])

    def score_onnx(self, cands: list[str], prefix_ctx: str) -> list[float]:
        enc, ctx = [], prefix_ctx[-8:]
        for c in cands:
            ids = [self.bos_id] + [self.tok2id.get(ch, 3) for ch in ctx]
            ct = len(ids) - 1
            ids += [self.tok2id.get(ch, 3) for ch in c] + [self.eos_id]
            enc.append((ids, ct))
        mlen = max(len(x[0]) for x in enc)
        arr = np.zeros((len(cands), mlen), dtype=np.int64)
        for b, (seq, _) in enumerate(enc):
            arr[b, :len(seq)] = seq
        logits = self.sess.run(None, {"input_ids": arr})[0]
        out = []
        for b, (seq, st) in enumerate(enc):
            s = 0.0
            for t in range(st, len(seq) - 1):
                row = logits[b, t]
                m = float(np.max(row))
                s += float(row[seq[t + 1]]) - (m + math.log(float(np.sum(np.exp(row - m)))))
            out.append(s)
        return out

    def query_ext(self, s: str) -> dict[str, list[tuple[str, float]]]:
        if len(s) < 3:
            return {}
        syls = split_syllables(s)
        spans = []
        if 3 <= len(s) <= 24:
            spans.append(s)
        if len(syls) >= 2:
            for i in range(len(syls)):
                cur = syls[i]
                for l in range(2, min(3, len(syls) - i) + 1):
                    cur += syls[i + l - 1]
                    if len(cur) <= 24 and cur not in spans:
                        spans.append(cur)
                    if len(spans) >= 20:
                        break
                if len(spans) >= 20:
                    break
            if len(spans) < 20 and len(syls) >= 4:
                for i in range(len(syls) - 3):
                    span4 = "".join(syls[i:i + 4])
                    if len(span4) <= 24 and span4 not in spans:
                        spans.append(span4)
                    if len(spans) >= 20:
                        break
        if not spans:
            return {}
        ph = ",".join("?" * len(spans))
        eg: dict[str, dict[str, float]] = defaultdict(dict)
        for py, w, sc in self.con.execute(f"SELECT py,word,sc FROM ext_words WHERE py IN ({ph})", spans):
            eg[py][w] = max(eg[py].get(w, -999.0), sc / 100.0)
        return {sp: sorted(d.items(), key=lambda x: -x[1])[:12] for sp, d in eg.items()}


def decode_v23(env: LexiconEnv, s: str, prev_ctx: str) -> list[str]:
    n = len(s)
    ext = env.query_ext(s)
    dp: list[list[tuple[float, str, str]]] = [[] for _ in range(n + 1)]
    dp[0].append((0.0, "", ""))
    beam = 16 if n <= 12 else 12
    for i in range(n):
        if not dp[i]:
            continue
        dp[i].sort(key=lambda x: -x[0])
        act, seen = [], set()
        for nd in dp[i]:
            if nd[2] not in seen:
                seen.add(nd[2]); act.append(nd)
                if len(act) >= beam: break
        for j in range(i + 1, min(n, i + 24) + 1):
            sub = s[i:j]
            for ents, pen in ((env.zh_lex.get(sub), 0.0), (ext.get(sub), -0.75)):
                if not ents: continue
                for w, u in ents[:24]:
                    sp = (0.42 if len(w) == 1 else 0.25) - pen
                    for psc, pw, pt in act:
                        bg = 0.0 if not pw else env.bigrams.get((pw, w), -2.6)
                        dp[j].append((psc + u + 0.5 * bg - sp, w, pt + w))
            if len(sub) <= 12:
                norm = normalize_fuzzy_key(sub)
                for ents in (env.fuzzy_zh.get(norm), env.zh_lex.get(norm) if norm != sub else None):
                    if not ents: continue
                    for w, u in ents[:24]:
                        sp = (0.42 if len(w) == 1 else 0.25) - (-1.15)
                        for psc, pw, pt in act:
                            bg = 0.0 if not pw else env.bigrams.get((pw, w), -2.6)
                            dp[j].append((psc + u + 0.5 * bg - sp, w, pt + w))
    dp[n].sort(key=lambda x: -x[0])
    out, seen = [], set()
    for sc, _, t in dp[n]:
        if t not in seen:
            seen.add(t); out.append((t, sc))
            if len(out) >= 12: break
    if not out and 2 <= n <= 6:
        out = [(w, sc) for w, sc in env.abbr_lex.get(s, [])[:10]]
    if n >= 4 and len(out) > 1:
        sl = out[:4]
        nns = env.score_onnx([x[0] for x in sl], (prev_ctx + s)[-8:])
        resc = sorted(zip(sl, nns), key=lambda p: -(0.18 * p[0][1] + 0.82 * p[1]))
        out = [p[0] for p in resc] + out[4:]
    return [x[0] for x in out]
