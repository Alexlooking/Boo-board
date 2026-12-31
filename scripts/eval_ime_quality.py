#!/usr/bin/env python3
"""Offline 400+ case Golden Regression Suite comparing Boo-board v2.3.0 vs v2.5.0-beta.1 decoding."""

import math
import sys
from pathlib import Path

REPO = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(REPO / "scripts"))
from eval_ime_env import LexiconEnv, decode_v23  # noqa: E402
from ime_benchmark_cases import ALL_SUITES  # noqa: E402
from v3_lexicon_utils import VALID_SYLLABLES, normalize_fuzzy_key, split_syllables  # noqa: E402

PARTICLE_TAIL = {
    "b": [("吧", -5.78), ("不", -5.71)], "l": [("了", -4.32)],
    "m": [("吗", -5.65), ("嘛", -6.40)], "n": [("呢", -5.75)],
    "a": [("啊", -5.50)], "d": [("的", -2.87)],
}


def clean_clause_ctx(ctx: str, max_chars: int = 8) -> str:
    i = len(ctx)
    while i > 0 and len(ctx) - i < max_chars:
        ch = ctx[i - 1]
        if "\u4e00" <= ch <= "\u9fff" or ch.isdigit() or ch.isspace(): i -= 1
        else: break
    return ctx[i:].lstrip()[-max_chars:]


def extract_prev_word(ctx: str, known_heads: set[str]) -> str:
    if not ctx: return ""
    for k in range(min(4, len(ctx)), 0, -1):
        if ctx[-k:] in known_heads: return ctx[-k:]
    return ctx[-min(2, len(ctx)):]


def lattice_uni(w: str, raw: float) -> float:
    return raw if len(w) <= 2 else raw - max(0.0, -5.4 - raw) * (0.28 * min(3, len(w) - 2))


def eff_syl_len(w: str, sub: str) -> int:
    return len(w) - 1 if len(w) >= 2 and w.endswith("儿") and not sub.endswith("er") else len(w)


def zero_split_pen(w: str, sub: str, is_l2: bool = False) -> float:
    el = eff_syl_len(w, sub)
    if el <= 1: return 0.0
    ms = 1 if sub in VALID_SYLLABLES else len(split_syllables(sub))
    if ms <= 0 or el <= ms: return 0.0
    return (-4.20 if is_l2 else -3.60) if ms == 1 else -1.80 * (el - ms)


def parse_input(raw: str) -> tuple[str, list[int] | None, bool]:
    s_chars, apos_cum, has_apos, ac, prev_ap = [], [], False, 0, False
    for ch in raw:
        if ch.isalpha(): s_chars.append(ch.lower()); apos_cum.append(ac); prev_ap = False
        elif ch == "'" and s_chars:
            has_apos = True
            if not prev_ap: ac += 1; prev_ap = True
    return "".join(s_chars), (apos_cum if has_apos else None), has_apos


def decode_v25(env: LexiconEnv, raw: str, raw_ctx: str, user_cache: dict[str, dict[str, tuple[int, int]]] | None = None) -> list[str]:
    s, apos_cum, has_apos = parse_input(raw)
    n = len(s)
    prev_ctx = clean_clause_ctx(raw_ctx)
    syls = split_syllables(s)
    is_complete_syls = bool(syls)
    is_single_syl = (not has_apos) and (s in VALID_SYLLABLES)
    prev_word = extract_prev_word(prev_ctx, env.known_heads)
    ext = {} if is_single_syl else env.query_ext(s)
    dp: list[list[tuple[float, str, str, int, int]]] = [[] for _ in range(n + 1)]
    dp[0].append((0.0, prev_word, "", 0, 0))
    beam = 16 if n <= 12 else 12

    def bg_bon(pw: str, w: str) -> float:
        if not pw or pw not in env.known_heads: return 0.0
        v = env.bigrams.get((pw, w))
        return 0.0 if (v is None or v <= -8.5) else min(3.2, max(0.0, 0.38 * (v + 8.5)))

    def user_dp(sub: str, dict_hits):
        if not user_cache or sub not in user_cache: return []
        dh_map, l1_top, out = dict(dict_hits) if dict_hits else {}, (dict_hits[0] if dict_hits else None), []
        for w, (f, mh) in user_cache[sub].items():
            dsc = dh_map.get(w)
            if len(w) >= 2:
                if mh == 0 and dsc is None and w in env.known_multi: continue
                base = dsc if dsc is not None else (-7.2 - 0.3 * len(w))
                sc = min(-3.2, base + min(3.2, 1.20 * math.log(1.0 + mh))) if mh > 0 else min(base + min(0.65, 0.28 * math.log(1.0 + f)), (l1_top[1] - 0.18) if (l1_top and l1_top[0] != w and l1_top[1] >= -6.2) else -3.6)
                out.append((w, sc))
        return sorted(out, key=lambda x: (-x[1], x[0]))

    for i in range(n):
        if not dp[i]: continue
        dp[i].sort(key=lambda x: -x[0])
        act, seen = [], set()
        for nd in dp[i]:
            if nd[2] not in seen:
                seen.add(nd[2]); act.append(nd)
                if len(act) >= beam: break
        for j in range(i + 1, min(n, i + 24) + 1):
            sub = s[i:j]
            cross = (apos_cum[j - 1] - apos_cum[i]) if apos_cum else 0
            is_full = (i == 0 and j == n)
            dict_hits = env.zh_lex.get(sub)
            u_hits = user_dp(sub, dict_hits)
            for ents, pen, is_l2 in ((u_hits, 0.0, False), (dict_hits, 0.0, False), (ext.get(sub), -0.80, True)):
                if not ents: continue
                s_used = 0
                for w, ru in ents[:24]:
                    if not is_full and len(w) == 1:
                        s_used += 1
                        if s_used > 6: continue
                    if cross > 0 and eff_syl_len(w, sub) < cross + 1:
                        continue
                    zp = 0.0 if cross > 0 else zero_split_pen(w, sub, is_l2)
                    u = lattice_uni(w, ru + pen) + zp
                    sp = 0.55 if len(w) == 1 else 0.26
                    for psc, pw, pt, pfz, pseg in act:
                        dp[j].append((psc + u + bg_bon(pw, w) - sp, w, pt + w, pfz, pseg + 1))
            if len(sub) <= 12:
                norm = normalize_fuzzy_key(sub)
                has_ex_s = bool(dict_hits and any(len(w) == 1 for w, _ in dict_hits))
                for ents in (env.fuzzy_zh.get(norm), env.zh_lex.get(norm) if norm != sub else None):
                    if not ents: continue
                    s_used = 0
                    for w, ru in ents[:16]:
                        if len(w) == 1 and (has_ex_s or (not is_full and s_used >= 6)):
                            continue
                        if len(w) == 1: s_used += 1
                        if cross > 0 and eff_syl_len(w, sub) < cross + 1:
                            continue
                        zp = 0.0 if cross > 0 else zero_split_pen(w, sub, False)
                        u = lattice_uni(w, ru) + zp + (-2.60 if len(w) == 1 else -2.35)
                        sp = 0.55 if len(w) == 1 else 0.26
                        for psc, pw, pt, pfz, pseg in act:
                            dp[j].append((psc + u + bg_bon(pw, w) - sp, w, pt + w, pfz + 1, pseg + 1))

    pin_word = None
    if user_cache and s in user_cache:
        dh = env.zh_lex.get(s, [])
        l1_top = dh[0] if dh else None
        has_strong = bool(l1_top and l1_top[1] >= -6.8)
        dh_map = dict(dh)
        best = None
        for w, (f, mh) in user_cache[s].items():
            if len(w) < 2: continue
            in_this = w in dh_map
            known_other = (not in_this) and (w in env.known_multi)
            if mh == 0 and known_other: continue
            elig = (mh >= 3) or (mh >= 2 and not has_strong) or (mh == 0 and not has_strong and not in_this and not known_other and f >= 3)
            if not elig: continue
            sc = min(3.5, 1.2 * math.log(1.0 + (mh + 2 if mh > 0 else f)) * math.exp(-0.02 * 2.0))
            tsc = dh_map.get(w, -9.0)
            if best is None or sc > best[1] + 1e-3 or (abs(sc - best[1]) <= 1e-3 and (tsc > best[2] + 1e-3 or (abs(tsc - best[2]) <= 1e-3 and w < best[0]))):
                best = (w, sc, tsc)
        if best: pin_word = best[0]

    dp[n].sort(key=lambda x: -x[0])
    full_cands, seen, clean_seen = [], ({pin_word} if pin_word else set()), set()
    for sc, _, t, fzc, segc in dp[n]:
        if t not in seen:
            seen.add(t)
            if fzc == 0 and len(full_cands) < 2: clean_seen.add(t)
            full_cands.append((t, sc, fzc > 0, segc))
            if len(full_cands) >= 12: break

    prog = []
    if not has_apos and s not in VALID_SYLLABLES and 2 <= n <= 16:
        approx_syls = len(syls) if is_complete_syls else (max((k for k in range(1, n) if dp[k]), default=0) // 3 + 1)
        for full_py, w, ru, scnt in env.prefix_index.get(s[:min(7, n)], []):
            if not full_py.startswith(s) or full_py == s or len(full_py) - n > 4 or w in clean_seen: continue
            if is_complete_syls and not (scnt <= len(syls) or (len(s) <= 8 and scnt == len(syls) + 1 and ru >= -5.8)): continue
            prog.append((w, lattice_uni(w, ru) + bg_bon(prev_word, w) - 0.45 * (len(full_py) - n) - 0.35 + (0.75 if scnt == approx_syls else 0.0)))
        for sp_i in range(n - 1, max(-1, n - 7), -1):
            if sp_i > 0 and not dp[sp_i]: continue
            tail = s[sp_i:]
            pnodes = sorted(dp[sp_i], key=lambda x: -x[0])[:3] if sp_i > 0 else [(0.0, prev_word, "", 0, 0)]
            if 2 <= len(tail) <= 5 and (sp_i == 0 or tail not in VALID_SYLLABLES) and tail in env.abbr_lex:
                for w, ru in env.abbr_lex[tail][:24]:
                    for psc, pw, pt, _, _ in pnodes:
                        prog.append((pt + w, psc + lattice_uni(w, ru) + bg_bon(pw, w) - (0.55 if sp_i == 0 else 0.95)))
            if not is_complete_syls and sp_i > 0 and 3 <= len(tail) <= 6:
                for full_py, w, ru, _ in env.prefix_index.get(tail[:min(7, len(tail))], [])[:10]:
                    if full_py.startswith(tail) and full_py != tail and len(full_py) - len(tail) <= 4:
                        for psc, pw, pt, _, _ in pnodes[:2]:
                            prog.append((pt + w, psc + lattice_uni(w, ru) + bg_bon(pw, w) - 0.45 * (len(full_py) - len(tail)) - 0.55))
            if not is_complete_syls and sp_i >= 4 and len(tail) == 1 and tail in PARTICLE_TAIL:
                for w, ru in PARTICLE_TAIL[tail]:
                    for psc, pw, pt, _, _ in pnodes[:2]:
                        if bg_bon(pw, w) > 0.5: prog.append((pt + w, psc + ru + bg_bon(pw, w) - 0.85))
    prog_dedup, pseen = [], set(clean_seen)
    for w, sc in sorted(prog, key=lambda x: -x[1]):
        if w not in pseen:
            pseen.add(w); prog_dedup.append((w, sc))
            if len(prog_dedup) >= 6: break

    should_nn = len(full_cands) >= 2 and not is_single_syl and len(syls) != 1 and not (len(syls) == 2 and n <= 7 and not prev_ctx)
    if should_nn:
        sl = full_cands[:6]
        has_clean = any(not x[2] and x[3] < len(x[0]) for x in sl[:3])
        nns = env.score_onnx([x[0] for x in sl], prev_ctx)
        w_nn = 0.48 if (len(syls) >= 4 or len(prev_ctx) >= 2) else 0.32
        scored = [((1 - w_nn) * st + w_nn * (0.52 * nn) + (5.5 if (sg == 1 and not fz and len(t) >= 3 and st >= -6.8) else 0.0) + (-3.5 if (fz and has_clean) else (-1.5 if fz else 0.0)), item)
                  for item, nn in zip(sl, nns) for t, st, fz, sg in [item]]
        orig0 = scored[0][0]; spairs = sorted(scored, key=lambda p: -p[0])
        top = ([sl[0]] + [x[1] for x in spairs if x[1][0] != sl[0][0]]) if (spairs[0][1][0] != sl[0][0] and spairs[0][0] - orig0 < 0.35) else [x[1] for x in spairs]
        full_cands = top + full_cands[6:]

    head = full_cands[0] if full_cands else None
    rep_head = bool(head and head[3] >= len(head[0]) >= 2 and prog_dedup and prog_dedup[0][1] > head[1] + 0.5)
    chosen = prog_dedup[:2] if rep_head else ([p for p in prog_dedup if head and p[1] >= head[1] - 1.5][:2] if not is_complete_syls else ([p for p in prog_dedup if head and p[1] >= head[1] + 0.5][:2] if (head and head[2]) else ([prog_dedup[0]] if (prog_dedup and head and prog_dedup[0][1] >= head[1] - 1.4) else [])))
    cset = {w for w, _ in chosen}
    out = [(w, sc, False) for w, sc in chosen] if rep_head else [(t, st, fz) for t, st, fz, _ in full_cands if t not in cset]
    if rep_head: out += [(t, st, fz) for t, st, fz, _ in full_cands if t not in cset]
    elif full_cands:
        ins_b = 1
        for pw, psc in chosen:
            ins = min(ins_b, len(out)) if not is_complete_syls else min(3, max(1, next((k for k, x in enumerate(out) if x[1] < psc + 0.35), len(out))))
            ins_b += 1; out.insert(ins, (pw, psc, False))
    for pw, psc in prog_dedup:
        if all(x[0] != pw for x in out): out.append((pw, psc, False))
    res = ([pin_word] if pin_word else []) + [x[0] for x in out]
    if is_single_syl:
        singles = [x[0] for x in out if not x[2] and len(x[0]) == 1][:2]
        head_nw = res[1] if (pin_word and len(res) > 1) else (res[0] if not pin_word and res else "")
        if singles and len(head_nw) > 1:
            base = ([pin_word] if pin_word else []) + singles + [w for w in res if w != pin_word and w not in singles]
            res = base
    return res[:15]


def run_eval() -> int:
    env23, env25 = LexiconEnv(v24_overrides=False), LexiconEnv(v24_overrides=True)
    tot = t1_23 = r1_23 = t1_25 = r1_25 = 0
    stats25 = {}
    print(f"{'Suite':28s} | {'v2.3 Top1':10s} | {'v2.3 Row1':10s} | {'v2.5 Top1':10s} | {'v2.5 Row1':10s}")
    print("-" * 82)
    for name, items, has_ctx in ALL_SUITES:
        a1 = ar = b1 = br = 0; fails = []
        for it in items:
            py, want, ctx = it[0], it[1], (it[2] if has_ctx else "")
            c23, c25 = decode_v23(env23, py, ctx), decode_v25(env25, py, ctx)
            p23, p25 = (c23.index(want) if want in c23 else 99), (c25.index(want) if want in c25 else 99)
            a1 += (p23 == 0); ar += (p23 < 5); b1 += (p25 == 0); br += (p25 < 5)
            if p25 >= 5: fails.append((py, want, p25, c25[:4]))
        n = len(items); tot += n; t1_23 += a1; r1_23 += ar; t1_25 += b1; r1_25 += br
        stats25[name.split(".")[0]] = (b1 / n, br / n, fails)
        print(f"{name:28s} | {a1:2d}/{n:2d}({100*a1//n:3d}%) | {ar:2d}/{n:2d}({100*ar//n:3d}%) | {b1:2d}/{n:2d}({100*b1//n:3d}%) | {br:2d}/{n:2d}({100*br//n:3d}%)")
        if fails: print(f"   Row1 misses: {fails[:4]}")
    print("-" * 82)
    print(f"{'TOTAL ('+str(tot)+' cases)':28s} | {t1_23:3d}/{tot}({100*t1_23//tot:2d}%) | {r1_23:3d}/{tot}({100*r1_23//tot:2d}%) | {t1_25:3d}/{tot}({100*t1_25//tot:2d}%) | {r1_25:3d}/{tot}({100*r1_25//tot:2d}%)")
    assert all(len(env25.next_words.get(w, [])) >= 2 for w in ("明天", "不好", "等", "已经", "晚上", "谢谢"))
    assert "不会想" in decode_v25(env25, "buhuixiang", "")[:3] and "不会项目" not in decode_v25(env25, "buhuixiang", "")[:3]
    assert "抬起辫子" in decode_v25(env25, "taiqibianzi", "")[:3] and "抬起比按自己" not in decode_v25(env25, "taiqibianzi", "")[:3]
    assert "会去" in decode_v25(env25, "huiqu", "")[:3] and "回圈" not in decode_v25(env25, "huiqu", "")[:3]
    assert "坏你" in decode_v25(env25, "huaini", "")[:4] and "胡爱你们" not in decode_v25(env25, "huaini", "")[:3]
    assert "你狠" in decode_v25(env25, "nihen", "")[:3] and "你很多" not in decode_v25(env25, "nihen", "")[:3]
    s2_prot = ALL_SUITES[1][1][:-7]
    s2_t1 = sum(1 for py, want, ctx in s2_prot if decode_v25(env25, py, ctx)[0] == want)
    s8_t1_items = ALL_SUITES[7][1][:-14]
    s8_t1_ok = sum(1 for py, want in s8_t1_items if decode_v25(env25, py, "")[0] == want)
    assert r1_25 / tot >= 0.97 and stats25["1"][0] >= 0.96 and stats25["1"][1] == 1.0
    assert s2_t1 / len(s2_prot) >= 0.94 and stats25["2"][1] >= 0.97
    assert stats25["3"][0] >= 0.92 and stats25["3"][1] >= 0.98 and stats25["4"][0] >= 0.95 and stats25["4"][1] >= 0.97
    assert stats25["5"][1] >= 0.95 and stats25["6"][1] >= 0.91 and stats25["7"][0] >= 0.93 and stats25["7"][1] >= 0.97
    assert s8_t1_ok / len(s8_t1_items) >= 0.90 and stats25["8"][1] == 1.0 and stats25["9"][1] == 1.0
    for py, want in ALL_SUITES[7][1][:14]:
        assert decode_v25(env25, py, "")[0] == want, f"Single-syl hijack regression {py}"
    apos_ok = sum(1 for py, want in ALL_SUITES[7][1][-14:-8] if decode_v25(env25, py, "")[0] == want)
    assert apos_ok >= 5, f"Apostrophe Top-1 too low: {apos_ok}/6"
    ps_path = REPO / "local_private_wechat/personal_slang_v2.tsv"
    if ps_path.exists():
        ucache: dict[str, dict[str, tuple[int, int]]] = {}
        for ln in ps_path.read_text(encoding="utf-8").splitlines():
            ps = ln.split("\t")
            if len(ps) >= 3:
                py, w, f = "".join(c for c in ps[0].lower() if "a" <= c <= "z"), ps[1].strip(), max(1, min(8, int(ps[2])))
                if 2 <= len(py) <= 32 and 2 <= len(w) <= 12: ucache.setdefault(py, {})[w] = (f, 0)
        probes = [("haode", "好的"), ("xiaban", "下班"), ("yixia", "一下"), ("zhidao", "知道"), ("yisi", "意思"), ("yifu", "衣服"),
                  ("wanyi", "万一"), ("shanghai", "上海"), ("tongshi", "同事"), ("laoban", "老板"), ("dayue", "大约"),
                  ("xieyao", "谢邀"), ("huanyou", "患有"), ("muxing", "木星")]
        for py, want in probes:
            got = decode_v25(env25, py, "", ucache)[0]
            assert got == want, f"Personal-dict collision failed {py}: want={want}, got={got}"
        oov_checked = sum(1 for py, b in ucache.items() if py not in env25.zh_lex and any(f >= 3 and w not in env25.known_multi for w, (f, _) in b.items()) and decode_v25(env25, py, "", ucache)[0] in b)
        assert oov_checked > 50, f"OOV personal recall too low: {oov_checked}"
        print(f"   Personal-dict v3 guard: 14/14 common Top-1 preserved | OOV promoted={oov_checked}")
    print(f"   (Fuzzy-prot={s2_t1}/{len(s2_prot)} | Single-syl Top-1={s8_t1_ok}/{len(s8_t1_items)})")
    print("\n✅ ALL GOLDEN REGRESSION GATES PASSED!")
    return 0


if __name__ == "__main__":
    raise SystemExit(run_eval())
