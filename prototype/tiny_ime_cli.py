#!/usr/bin/env python3
"""TinyIME Phase 0 CLI Prototype & Benchmark Runner (zero external dependencies).

Demonstrates:
1. Full Pinyin DAG/Viterbi segmentation & phrase matching (+ simple abbreviation prefix).
2. Lightweight L1 personal phrase learning (:learn pinyin phrase) with score boost.
3. Three-language switching: zh_hans (Simplified), zh_hant (Traditional via OpenCC stub),
   and en (English prefix completion & mixed-in candidates).
"""

from __future__ import annotations

import argparse
import json
import math
import time
from collections import defaultdict
from pathlib import Path

BASE_PINYIN_WORDS: dict[str, list[tuple[str, float]]] = {
    "ni": [("你", 10.0), ("呢", 6.0)],
    "zai": [("在", 10.0), ("再", 8.0)],
    "gan": [("干", 9.0), ("感", 7.0)],
    "ma": [("嘛", 9.0), ("吗", 9.5)],
    "ganma": [("干嘛", 12.0)],
    "nizaiganma": [("你在干嘛", 14.0)],
    "wanshang": [("晚上", 12.0)],
    "chi": [("吃", 10.0)],
    "shenme": [("什么", 12.0)],
    "haode": [("好的", 12.5)],
    "mashang": [("马上", 12.0)],
    "dao": [("到", 10.0), ("道", 8.0)],
    "daole": [("到了", 12.0)],
    "dengyixia": [("等一下", 13.0)],
    "wo": [("我", 11.0)],
    "fa": [("发", 10.0)],
    "fani": [("发你", 12.0)],
    "xiaban": [("下班", 12.0)],
    "dian": [("点", 9.5)],
    "huiliao": [("回聊", 12.0)],
    "jintian": [("今天", 12.5)],
    "tianqi": [("天气", 12.0)],
    "zhenhao": [("真好", 11.5)],
    "women": [("我们", 12.5)],
    "xiexie": [("谢谢", 12.5)],
    "meishi": [("没事", 11.5)],
    "meishier": [("没事儿", 12.5)],
    "mingtian": [("明天", 12.5)],
    "jian": [("见", 10.0)],
    "shangwu": [("上午", 12.0)],
    "yao": [("要", 10.0)],
    "kaihui": [("开会", 12.0)],
    "zhege": [("这个", 12.0)],
    "zhoumo": [("周末", 12.5)],
    "yiqi": [("一起", 12.0)],
    "qu": [("去", 10.0)],
    "kan": [("看", 10.0)],
    "dianying": [("电影", 12.5)],
    "qing": [("请", 10.0)],
    "queren": [("确认", 12.0)],
    "yixia": [("一下", 12.0)],
    "wenjian": [("文件", 12.5)],
    "shijian": [("时间", 12.5)],
    "buzaole": [("不早了", 12.5)],
    "kuaidian": [("快点", 12.0)],
    "xian": [("先", 10.0)],
    "ba": [("把", 10.0)],
    "daima": [("代码", 12.5)],
    "xiehao": [("写好", 12.0)],
    "liaotian": [("聊天", 12.0)],
    "nihao": [("你好", 13.0)],
    "fage": [("发个", 12.0)],
    "geiwo": [("给我", 12.5)],
    "weixin": [("微信", 13.0)],
    "xiuge": [("修个", 11.5)],
    "xianzai": [("现在", 12.5)],
    "diannao": [("电脑", 12.5)],
    "shurufa": [("输入法", 13.0)],
    "yuyan": [("语言", 12.0)],
    "moxing": [("模型", 12.5)],
}

# Placeholder S2T mapping for Phase 0 demo; Phase 3 replaces this with OpenCC (~1 MB).
DEMO_S2T_WORDS = {"电脑": "電腦", "输入法": "輸入法", "语言": "語言", "模型": "模型"}
DEMO_S2T_CHARS = str.maketrans("你么发点门见会这周电请确件时早写聊谢语输入脑", "你麼發點門見會這週電請確件時早寫聊謝語輸入腦")

# Lightweight English lexicon demo; production uses AOSP LatinIME / SymSpell FST (~1.5 MB).
BASE_EN_WORDS: list[tuple[str, float]] = [
    ("hello", 12.0), ("tomorrow", 11.5), ("wechat", 12.0), ("meeting", 11.8),
    ("pdf", 11.0), ("ok", 12.5), ("bug", 11.2), ("thanks", 11.0), ("please", 10.8),
]


class TinyIMEPrototype:
    """Minimal cross-mode IME prototype for Phase 0 evaluation."""

    def __init__(self) -> None:
        self.dict_map: dict[str, list[tuple[str, float]]] = defaultdict(list)
        for py, items in BASE_PINYIN_WORDS.items():
            self.dict_map[py].extend(items)
        self.en_words = list(BASE_EN_WORDS)
        self.abbr_index: dict[str, list[tuple[str, float]]] = defaultdict(list)
        self.user_freq: dict[tuple[str, str], int] = defaultdict(int)
        self._rebuild_abbr_index()

    def _rebuild_abbr_index(self) -> None:
        self.abbr_index.clear()
        abbr_map = {"nh": ("你好", 11.0), "ws": ("晚上", 11.0), "ms": ("马上", 11.0),
                    "xx": ("谢谢", 11.0), "zm": ("周末", 11.0)}
        for k, v in abbr_map.items():
            self.abbr_index[k].append(v)

    def learn(self, pinyin: str, word: str) -> None:
        """Record user confirmation into L1 personal dictionary."""
        key = (pinyin.lower().strip(), word.strip())
        self.user_freq[key] += 1
        items = self.dict_map[key[0]]
        if not any(w == key[1] for w, _ in items):
            items.append((key[1], 11.0))

    def to_traditional(self, text: str) -> str:
        """Convert Simplified Chinese text to Traditional Chinese (OpenCC stub)."""
        out = text
        for simp, trad in DEMO_S2T_WORDS.items():
            out = out.replace(simp, trad)
        return out.translate(DEMO_S2T_CHARS)

    def _score_en_prefix(self, prefix: str, top_k: int = 5) -> list[str]:
        q = prefix.lower().strip()
        matches = [(w, s + (2.0 if w == q else 0.0)) for w, s in self.en_words if w.startswith(q)]
        matches.sort(key=lambda x: x[1], reverse=True)
        return [w for w, _ in matches[:top_k]]

    def _decode_pinyin(self, raw: str, top_k: int = 5) -> list[str]:
        s = raw.lower().strip()
        n = len(s)
        if n == 0:
            return []
        # Viterbi DP over character spans: dp[i] holds top candidate tuples (score, text)
        dp: list[list[tuple[float, str]]] = [[] for _ in range(n + 1)]
        dp[0] = [(0.0, "")]
        en_set = {w: sc for w, sc in self.en_words}

        def _prune(items: list[tuple[float, str]]) -> list[tuple[float, str]]:
            items.sort(key=lambda x: x[0], reverse=True)
            seen_txt: set[str] = set()
            return [x for x in items if not (x[1] in seen_txt or seen_txt.add(x[1]))][:top_k]

        for i in range(n):
            if not dp[i]:
                continue
            dp[i] = _prune(dp[i])
            for j in range(i + 1, min(n + 1, i + 16)):
                sub = s[i:j]
                entries: list[tuple[str, float]] = list(self.dict_map.get(sub, []))
                if sub in en_set:
                    entries.append((sub, en_set[sub] + 1.0))
                if not entries and len(sub) == 1:
                    entries.append((sub, -5.0))  # Fallback character penalty
                for word, base_sc in entries:
                    boost = 2.5 * math.log1p(self.user_freq.get((sub, word), 0))
                    step_sc = base_sc + boost - 0.5  # Slight segment count penalty
                    for prev_sc, prev_txt in dp[i]:
                        dp[j].append((prev_sc + step_sc, prev_txt + word))

        results = [txt for _, txt in _prune(dp[n])]
        for abbr_word, _ in sorted(self.abbr_index.get(s, []), key=lambda x: x[1], reverse=True):
            if abbr_word not in results:
                results.insert(0, abbr_word)
        return results[:top_k]

    def query(self, raw: str, mode: str = "zh_hans", top_k: int = 5) -> list[str]:
        if mode == "en":
            return self._score_en_prefix(raw, top_k=top_k)
        cands = self._decode_pinyin(raw, top_k=top_k)
        if mode == "zh_hant":
            return [self.to_traditional(c) for c in cands]
        return cands


def run_eval(eval_path: Path) -> int:
    ime = TinyIMEPrototype()
    rows = [json.loads(line) for line in eval_path.read_text(encoding="utf-8").splitlines() if line.strip()]
    latencies_ms: list[float] = []
    by_cat: dict[str, list[tuple[bool, bool]]] = defaultdict(list)

    for row in rows:
        t0 = time.perf_counter()
        cands = ime.query(row["pinyin"], mode=row.get("mode", "zh_hans"), top_k=5)
        latencies_ms.append((time.perf_counter() - t0) * 1000.0)
        exp = row["expected"]
        hit1 = bool(cands and cands[0] == exp)
        hit5 = exp in cands
        by_cat[row["category"]].append((hit1, hit5))

    total = len(rows)
    all_h1 = sum(1 for v in by_cat.values() for h1, _ in v if h1)
    all_h5 = sum(1 for v in by_cat.values() for _, h5 in v if h5)
    lat_sorted = sorted(latencies_ms)
    p95 = lat_sorted[min(len(lat_sorted) - 1, int(0.95 * len(lat_sorted)))]

    print(f"TinyIME Phase 0 Benchmark ({total} samples)")
    print(f"Overall Top-1: {all_h1}/{total} ({all_h1/total:.1%}) | Top-5: {all_h5}/{total} ({all_h5/total:.1%})")
    print(f"Latency Avg: {sum(latencies_ms)/total:.3f} ms | P95: {p95:.3f} ms\n")
    for cat, pairs in by_cat.items():
        h1 = sum(1 for a, _ in pairs if a)
        h5 = sum(1 for _, b in pairs if b)
        print(f"  - {cat:14s}: Top-1 {h1}/{len(pairs)} ({h1/len(pairs):.0%}) | Top-5 {h5}/{len(pairs)} ({h5/len(pairs):.0%})")
    return 0


def run_repl() -> None:
    ime = TinyIMEPrototype()
    mode = "zh_hans"
    print("TinyIME Phase 0 CLI 沙盘 (命令: :hans 简体 | :trad 繁体 | :en 英文 | :learn 拼音 词 | :quit 退出)")
    while True:
        try:
            raw = input(f"[{mode}] > ").strip()
        except (EOFError, KeyboardInterrupt):
            print()
            break
        if not raw:
            continue
        if raw == ":quit":
            break
        if raw in (":hans", ":trad", ":en"):
            mode = {"": "", ":hans": "zh_hans", ":trad": "zh_hant", ":en": "en"}[raw]
            print(f"已切换模式 -> {mode}")
            continue
        if raw.startswith(":learn "):
            parts = raw.split(maxsplit=2)
            if len(parts) == 3:
                ime.learn(parts[1], parts[2])
                print(f"已学习个人词条: {parts[1]} -> {parts[2]}")
            continue
        t0 = time.perf_counter()
        cands = ime.query(raw, mode=mode, top_k=5)
        dt = (time.perf_counter() - t0) * 1000.0
        print(f"候选 ({dt:.2f} ms): " + " | ".join(f"{idx}.{w}" for idx, w in enumerate(cands, 1)))


def main() -> int:
    parser = argparse.ArgumentParser(description="TinyIME Phase 0 Prototype")
    parser.add_argument("--eval", action="store_true", help="Run benchmark evaluation on eval/benchmark_seed.jsonl")
    args = parser.parse_args()
    if args.eval:
        seed_path = Path(__file__).resolve().parent.parent / "eval" / "benchmark_seed.jsonl"
        return run_eval(seed_path)
    run_repl()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
