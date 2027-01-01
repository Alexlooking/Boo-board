#!/usr/bin/env python3
"""Day-1 personal dictionary non-degradation, L2 4-char idiom, and 346dp shaper gates."""

from pathlib import Path

from v3_lexicon_utils import VALID_SYLLABLES, split_syllables

REPO = Path(__file__).resolve().parent.parent
STRIP_W_DP = 346.0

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


def shape_strip_py(local_cands: list[str], raw_py: str, cloud_cands: list[str] | None = None) -> list[str]:
    if not local_cands:
        return []
    primary = local_cands[0]
    is_long = len(primary) >= 7 or len(raw_py) >= 18
    if is_long:
        return [primary] + (cloud_cands[:1] if cloud_cands else [])
    seen, out = {primary}, [primary]
    second = local_cands[1] if len(local_cands) > 1 else None
    if second and seen.add(second) is None:
        out.append(second)
    if len(primary) == 4 and len(local_cands) >= 3:
        if local_cands[2] not in seen:
            seen.add(local_cands[2]); out.append(local_cands[2])
    elif len(primary) in (5, 6):
        out.append(primary[:2])
    if cloud_cands:
        for cc in cloud_cands[:1]:
            if cc not in seen:
                seen.add(cc); out.append(cc)
    for c in local_cands[2:]:
        if c not in seen:
            seen.add(c); out.append(c)
    return out


def visible_on_strip_dp(items: list[str], is_cloud_flags: list[bool] | None = None) -> list[str]:
    used, vis = 0.0, []
    for idx, text in enumerate(items):
        is_c = is_cloud_flags[idx] if is_cloud_flags else False
        eff_len = len(text) + (1 if is_c else 0)
        if eff_len <= 3:
            sp, pad = 20.5, 14.0
        elif eff_len == 4:
            sp, pad = 19.0, 11.5
        elif eff_len <= 6:
            sp, pad = 18.0, 10.0
        else:
            sp, pad = 17.0, 10.0
        wdp = max(56.0, eff_len * sp + 2.0 * pad) + 1.0
        if idx == 0 or used + wdp <= STRIP_W_DP:
            vis.append(text); used += wdp
        else:
            break
    return vis


def run_day1_and_midlen_gates(env25, decode_fn) -> None:
    # Gate A: Real-log & mid-length regression checks
    gate_a_t1 = [
        ("yaowenjiaozi", "咬文嚼字"), ("shouzhudaitu", "守株待兔"),
        ("nizaijiama", "你在家吗"), ("wozhijieshua", "我直接刷"),
        ("zenmeyanglaizhe", "怎么样来着"), ("dengyixiazaishuo", "等一下再说"),
    ]
    for py, want in gate_a_t1:
        got = decode_fn(env25, py, "")
        assert got[0] == want, f"Gate A Top-1 failed {py}: want={want}, got={got[:4]}"
    ss = decode_fn(env25, "yaobuyaoshishi", "")
    assert "要不要试试" in ss[:2], f"Gate A yaobuyaoshishi failed: {ss[:4]}"

    # Gate B: Heavy Day-1 personal dictionary simulation (30 single chars mh=2..5 + 15 homophones mh=1..4)
    day1_uc: dict[str, dict[str, tuple[int, int]]] = {}
    for py, ch, mh in [
        ("de", "的", 5), ("le", "了", 4), ("ma", "吗", 3), ("bu", "不", 4), ("shi", "是", 5),
        ("wo", "我", 4), ("ni", "你", 4), ("zai", "在", 3), ("qu", "去", 3), ("kan", "看", 3),
        ("shuo", "说", 3), ("hao", "好", 4), ("yi", "一", 3), ("ge", "个", 3), ("you", "有", 3),
        ("jiu", "就", 3), ("dou", "都", 3), ("yao", "要", 3), ("hui", "会", 3), ("neng", "能", 3),
        ("xiang", "想", 3), ("zhe", "这", 4), ("na", "那", 3), ("shang", "上", 3), ("xia", "下", 3),
        ("dian", "点", 2), ("ren", "人", 2), ("da", "大", 2), ("yao", "咬", 2), ("wen", "文", 2),
    ]:
        day1_uc.setdefault(py, {})[ch] = (mh, mh)
    for py, w, mh in [
        ("shihou", "事后", 1), ("zhidao", "指导", 2), ("yisi", "疑似", 2), ("gongshi", "公式", 3),
        ("yifu", "义父", 2), ("wanyi", "玩意", 2), ("huanyou", "还有", 3), ("muxing", "模型", 3),
        ("xieyao", "鞋妖", 3), ("bushi", "布什", 2), ("daojia", "道家", 2), ("yixia", "以下", 2),
        ("xiaban", "下半", 2), ("laoban", "老伴", 2), ("haode", "豪德", 2),
    ]:
        day1_uc.setdefault(py, {})[w] = (mh, mh)

    ps_path = REPO / "local_private_wechat/personal_slang_v2.tsv"
    if ps_path.exists():
        for ln in ps_path.read_text(encoding="utf-8").splitlines():
            ps = ln.split("\t")
            if len(ps) >= 3:
                py = "".join(c for c in ps[0].lower() if "a" <= c <= "z")
                w, f = ps[1].strip(), max(1, min(8, int(ps[2])))
                if 2 <= len(py) <= 32 and 2 <= len(w) <= 12:
                    cur = day1_uc.setdefault(py, {}).get(w, (0, 0))
                    day1_uc[py][w] = (max(cur[0], f), cur[1])

    everyday_phrases = [
        ("buhaoyisi", "不好意思"), ("bukesiyi", "不可思议"), ("wusuowei", "无所谓"),
        ("zenmehuishi", "怎么回事"), ("meiyoubanfa", "没有办法"), ("wobuzhidao", "我不知道"),
        ("zhegeshihou", "这个时候"), ("zenmeyanglaizhe", "怎么样来着"), ("dengyixiazaishuo", "等一下再说"),
        ("woxianquchifan", "我先去吃饭"), ("jintianxiaban", "今天下班"), ("yijinghuijiale", "已经回家了"),
        ("xianzaijiuqu", "现在就去"), ("shibushia", "是不是啊"), ("kanbudaoni", "看不到你"),
        ("haodezhidaole", "好的知道了"), ("yidianyebuhui", "一点也不会"), ("yaowenjiaozi", "咬文嚼字"),
        ("shouzhudaitu", "守株待兔"), ("nizaijiama", "你在家吗"), ("shide", "是的"),
        ("bushi", "不是"), ("wode", "我的"), ("nide", "你的"), ("yihou", "以后"),
        ("yijing", "已经"), ("xianzai", "现在"), ("keyi", "可以"), ("shangban", "上班"),
        ("xiaban", "下班"), ("huijia", "回家"), ("dajia", "大家"), ("haode", "好的"),
        ("zhidao", "知道"), ("yixia", "一下"),
    ]
    d0_t1 = sum(decode_fn(env25, p, "")[0] == w for p, w in everyday_phrases)
    d1_t1 = sum(decode_fn(env25, p, "", day1_uc)[0] == w for p, w in everyday_phrases)
    assert d1_t1 >= d0_t1 - 1, f"Gate B Day-1 regression: Day0={d0_t1} -> Day1={d1_t1}"
    for py, want in [
        ("zenmeyanglaizhe", "怎么样来着"), ("dengyixiazaishuo", "等一下再说"),
        ("zhegeshihou", "这个时候"), ("wobuzhidao", "我不知道"), ("buhaoyisi", "不好意思"),
    ]:
        got1 = decode_fn(env25, py, "", day1_uc)[0]
        assert got1 == want, f"Gate B core phrase degraded {py}: want={want}, got={got1}"

    # Gate C: Physical 346dp Xiaomi 17 Ultra CandidateBarShaper gate
    s4 = shape_strip_py(["要问饺子", "要问教子", "咬文嚼字"], "yaowenjiaozi", ["咬文嚼字"])
    v4 = visible_on_strip_dp(s4, [False, False, False])
    assert v4[:3] == ["要问饺子", "要问教子", "咬文嚼字"], f"Gate C 4-char visibility failed: {v4}"
    s5 = shape_strip_py(["要不要逝世", "要不要试试", "要不要实施"], "yaobuyaoshishi", ["要不要试试"])
    v5 = visible_on_strip_dp(s5, [False, False, False, True])
    assert "要不要试试" in v5[:2], f"Gate C 5-char Row-1 un-exile failed: {v5}"
    s7 = shape_strip_py(["今天晚上一起吃火锅", "今天晚上一起吃火锅啊"], "jintianwanshangyiqichihuoguo", [])
    assert len(s7) == 1, f"Gate C 7-char long-mode collapse failed: {s7}"

    print(f"   Mid-len & Day-1 stability gate: Day0={d0_t1}/{len(everyday_phrases)} -> Day1={d1_t1}/{len(everyday_phrases)} | 4-5char Row1 & L2 Idioms PASSED")
