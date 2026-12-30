#!/usr/bin/env python3
"""Offline 320+ case Golden Regression Suite comparing Boo-board v2.3.0 vs v2.4.0 decoding."""

import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO / "scripts"))
from eval_ime_env import LexiconEnv, decode_v23  # noqa: E402
from ime_benchmark_cases import ALL_SUITES  # noqa: E402
from v3_lexicon_utils import VALID_SYLLABLES, normalize_fuzzy_key, split_syllables  # noqa: E402

PARTICLE_TAIL = {
    "b": [("吧", -5.78), ("不", -5.71)],
    "l": [("了", -4.32)],
    "m": [("吗", -5.65), ("嘛", -6.40)],
    "n": [("呢", -5.75)],
    "a": [("啊", -5.50)],
    "d": [("的", -2.87)],
}


def extract_prev_word(ctx: str, known_heads: set[str]) -> str:
    if not ctx:
        return ""
    for k in range(min(4, len(ctx)), 0, -1):
        sub = ctx[-k:]
        if sub in known_heads:
            return sub
    return ctx[-min(2, len(ctx)):]


def lattice_uni(w: str, raw: float) -> float:
    L = len(w)
    if L <= 2:
        return raw
    excess = max(0.0, -5.4 - raw)
    return raw - excess * (0.28 * min(3, L - 2))


def decode_v24(env: LexiconEnv, s: str, prev_ctx: str) -> list[str]:
    n = len(s)
    syls = split_syllables(s)
    prev_word = extract_prev_word(prev_ctx, env.known_heads)
    ext = env.query_ext(s)
    dp: list[list[tuple[float, str, str, int, int]]] = [[] for _ in range(n + 1)]
    dp[0].append((0.0, prev_word, "", 0, 0))
    beam = 16 if n <= 12 else 12

    def bg_bon(pw: str, w: str) -> float:
        if not pw:
            return 0.0
        v = env.bigrams.get((pw, w))
        return 0.0 if (v is None or v <= -8.5) else min(3.2, max(0.0, 0.38 * (v + 8.5)))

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
            dict_hits = env.zh_lex.get(sub)
            for ents, pen in ((dict_hits, 0.0), (ext.get(sub), -0.80)):
                if not ents: continue
                for w, ru in ents[:24]:
                    u = lattice_uni(w, ru + pen)
                    sp = 0.55 if len(w) == 1 else 0.26
                    for psc, pw, pt, pfz, pseg in act:
                        dp[j].append((psc + u + bg_bon(pw, w) - sp, w, pt + w, pfz, pseg + 1))
            if len(sub) <= 12:
                norm = normalize_fuzzy_key(sub)
                has_exact_single = (i == 0 and j == n and dict_hits and any(len(w) == 1 for w, _ in dict_hits))
                for ents in (env.fuzzy_zh.get(norm), env.zh_lex.get(norm) if norm != sub else None):
                    if not ents: continue
                    for w, ru in ents[:16]:
                        if len(w) == 1 and has_exact_single:
                            continue
                        u = lattice_uni(w, ru) + (-2.60 if len(w) == 1 else -2.35)
                        sp = 0.55 if len(w) == 1 else 0.26
                        for psc, pw, pt, pfz, pseg in act:
                            dp[j].append((psc + u + bg_bon(pw, w) - sp, w, pt + w, pfz + 1, pseg + 1))

    dp[n].sort(key=lambda x: -x[0])
    full_cands, seen = [], set()
    clean_seen = set()
    for sc, _, t, fzc, segc in dp[n]:
        if t not in seen:
            seen.add(t)
            if fzc == 0 and len(full_cands) < 2:
                clean_seen.add(t)
            full_cands.append((t, sc, fzc > 0, segc))
            if len(full_cands) >= 12: break

    # Progressive prefix & mixed-abbr candidates (never gated behind fullDp.isEmpty!)
    prog: list[tuple[str, float]] = []
    if s not in VALID_SYLLABLES and 2 <= n <= 16:
        approx_syls = len(syls) if syls else (max((k for k in range(1, n) if dp[k]), default=0) // 3 + 1)
        for full_py, w, ru, scnt in env.prefix_index.get(s[:min(7, n)], []):
            if full_py.startswith(s) and full_py != s and len(full_py) - n <= 4 and w not in clean_seen:
                same_bon = 0.75 if scnt == approx_syls else 0.0
                psc = lattice_uni(w, ru) + bg_bon(prev_word, w) - 0.45 * (len(full_py) - n) - 0.35 + same_bon
                prog.append((w, psc))
        for sp_i in range(n - 1, max(-1, n - 7), -1):
            if sp_i > 0 and not dp[sp_i]:
                continue
            tail = s[sp_i:]
            pnodes = sorted(dp[sp_i], key=lambda x: -x[0])[:3] if sp_i > 0 else [(0.0, prev_word, "", 0, 0)]
            if 2 <= len(tail) <= 5 and tail in env.abbr_lex:
                for w, ru in env.abbr_lex[tail][:24]:
                    for psc, pw, pt, _, _ in pnodes:
                        prog.append((pt + w, psc + lattice_uni(w, ru) + bg_bon(pw, w) - (0.55 if sp_i == 0 else 0.95)))
            if sp_i > 0 and 3 <= len(tail) <= 6:
                for full_py, w, ru, _ in env.prefix_index.get(tail[:min(7, len(tail))], [])[:10]:
                    if full_py.startswith(tail) and full_py != tail and len(full_py) - len(tail) <= 4:
                        for psc, pw, pt, _, _ in pnodes[:2]:
                            sc = psc + lattice_uni(w, ru) + bg_bon(pw, w) - 0.45 * (len(full_py) - len(tail)) - 0.55
                            prog.append((pt + w, sc))
            if sp_i >= 4 and len(tail) == 1 and tail in PARTICLE_TAIL:
                for w, ru in PARTICLE_TAIL[tail]:
                    for psc, pw, pt, _, _ in pnodes[:2]:
                        bon = bg_bon(pw, w)
                        if bon > 0.5:
                            prog.append((pt + w, psc + ru + bon - 0.85))

    prog_dedup, pseen = [], set(clean_seen)
    for w, sc in sorted(prog, key=lambda x: -x[1]):
        if w not in pseen:
            pseen.add(w); prog_dedup.append((w, sc))
            if len(prog_dedup) >= 6: break

    should_nn = len(full_cands) >= 2 and (len(syls) >= 3 or len(prev_ctx) > 0) and not (len(syls) <= 2 and n <= 6 and not prev_ctx)
    if should_nn:
        sl = full_cands[:6]
        has_clean = any(not x[2] and x[3] < len(x[0]) for x in sl[:3])
        nns = env.score_onnx([x[0] for x in sl], prev_ctx)
        w_nn = 0.48 if (len(syls) >= 4 or len(prev_ctx) >= 2) else 0.32
        def nn_fused(item, nn_val):
            t, st, is_fz, segc = item
            whole_bon = 5.5 if (segc == 1 and not is_fz and len(t) >= 3 and st >= -6.8) else 0.0
            fz_guard = -3.5 if (is_fz and has_clean) else (-1.5 if is_fz else 0.0)
            return (1 - w_nn) * st + w_nn * (0.52 * nn_val) + whole_bon + fz_guard
        resc = sorted(zip(sl, nns), key=lambda p: -nn_fused(p[0], p[1]))
        full_cands = [x[0] for x in resc] + full_cands[6:]

    prog_words = {w for w, _ in prog_dedup[:2]}
    out = [x[0] for x in full_cands if x[0] not in prog_words]
    if not out:
        out = [w for w, _ in prog_dedup]
    elif prog_dedup:
        ins = 0 if (full_cands[0][3] >= len(full_cands[0][0]) >= 2 and prog_dedup[0][1] > full_cands[0][1] + 0.8) else min(1, len(out))
        for k, (pw, _) in enumerate(prog_dedup[:2]):
            out.insert(min(ins + k, len(out)), pw)
        for pw, _ in prog_dedup[2:]:
            if pw not in out:
                out.append(pw)
    return out[:15]


def run_eval() -> int:
    env23 = LexiconEnv(v24_overrides=False)
    env24 = LexiconEnv(v24_overrides=True)
    tot = t1_23 = r1_23 = t1_24 = r1_24 = 0
    stats24 = {}
    print(f"{'Suite':28s} | {'v2.3 Top1':10s} | {'v2.3 Row1':10s} | {'v2.4 Top1':10s} | {'v2.4 Row1':10s}")
    print("-" * 82)
    for name, items, has_ctx in ALL_SUITES:
        a1 = ar = b1 = br = 0
        fails = []
        for it in items:
            py, want, ctx = it[0], it[1], (it[2] if has_ctx else "")
            c23 = decode_v23(env23, py, ctx)
            c24 = decode_v24(env24, py, ctx)
            p23 = c23.index(want) if want in c23 else 99
            p24 = c24.index(want) if want in c24 else 99
            a1 += (p23 == 0); ar += (p23 < 5); b1 += (p24 == 0); br += (p24 < 5)
            if p24 >= 5:
                fails.append((py, want, p24, c24[:4]))
        n = len(items)
        tot += n; t1_23 += a1; r1_23 += ar; t1_24 += b1; r1_24 += br
        stats24[name.split(".")[0]] = (b1 / n, br / n, fails)
        print(f"{name:28s} | {a1:2d}/{n:2d}({100*a1//n:3d}%) | {ar:2d}/{n:2d}({100*ar//n:3d}%) | {b1:2d}/{n:2d}({100*b1//n:3d}%) | {br:2d}/{n:2d}({100*br//n:3d}%)")
        if fails:
            print(f"   Row1 misses: {fails[:4]}")
    print("-" * 82)
    print(f"{'TOTAL ('+str(tot)+' cases)':28s} | {t1_23:3d}/{tot}({100*t1_23//tot:2d}%) | {r1_23:3d}/{tot}({100*r1_23//tot:2d}%) | {t1_24:3d}/{tot}({100*t1_24//tot:2d}%) | {r1_24:3d}/{tot}({100*r1_24//tot:2d}%)")
    print("\nNext-word association probes:")
    for w in ("明天", "不好", "等", "已经", "晚上", "谢谢"):
        nw = env24.next_words.get(w, [])[:6]
        print(f"  {w} -> {nw}")
        assert len(nw) >= 2, f"Missing next-words for {w}"
    # Note: last 7 items in Suite 2 are ambiguous-fuzzy recall cases where an exact homophone legitimately holds Slot 0
    s2_exact_prot = [it for it in ALL_SUITES[1][1][:-7]]
    s2_prot_t1 = sum(1 for py, want, ctx in s2_exact_prot if decode_v24(env24, py, ctx)[0] == want)
    assert r1_24 / tot >= 0.95, f"Overall Row-1 {r1_24/tot:.3f} < 0.95"
    assert stats24["1"][0] >= 0.96 and stats24["1"][1] == 1.0, f"Suite 1 failed: {stats24['1']}"
    assert s2_prot_t1 / len(s2_exact_prot) >= 0.95 and stats24["2"][1] >= 0.97, f"Suite 2 failed: prot={s2_prot_t1}/{len(s2_exact_prot)}, row1={stats24['2']}"
    assert stats24["3"][0] >= 0.92 and stats24["3"][1] >= 0.98, f"Suite 3 failed: {stats24['3']}"
    assert stats24["4"][0] >= 0.95 and stats24["4"][1] >= 0.97, f"Suite 4 failed: {stats24['4']}"
    assert stats24["5"][1] >= 0.93, f"Suite 5 failed: {stats24['5']}"
    assert stats24["6"][1] >= 0.91, f"Suite 6 failed: {stats24['6']}"
    assert stats24["7"][0] >= 0.93 and stats24["7"][1] >= 0.97, f"Suite 7 failed: {stats24['7']}"
    print(f"   (Fuzzy-protection exact Top-1 = {s2_prot_t1}/{len(s2_exact_prot)} = {100*s2_prot_t1//len(s2_exact_prot)}%)")
    print("\n✅ ALL GOLDEN REGRESSION GATES PASSED!")
    return 0


if __name__ == "__main__":
    raise SystemExit(run_eval())
