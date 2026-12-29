#!/usr/bin/env python3
"""Build android/app/src/main/assets/emoji/unicode_emoji.tsv from Unicode emoji-test.txt."""

import re
import sys
from pathlib import Path

GROUP_MAP = {
    "Smileys & Emotion": "smileys",
    "People & Body": "people",
    "Animals & Nature": "animals",
    "Food & Drink": "food",
    "Travel & Places": "travel",
    "Activities": "activities",
    "Objects": "objects",
    "Symbols": "symbols",
    "Flags": "flags",
}
SKIN_TONES = (0x1F3FB, 0x1F3FC, 0x1F3FD, 0x1F3FE, 0x1F3FF)
SKIN_TONE_SET = set(SKIN_TONES)
TONE_RE = re.compile(
    r"(?::\s*|,\s*)?(?:medium-light|medium-dark|light|medium|dark)\s+skin\s+tone\s*,?\s*"
)


def norm_name(raw_name: str) -> str:
    """Normalize CLDR emoji name by stripping uniform skin-tone modifiers."""
    s = TONE_RE.sub(" ", raw_name)
    s = re.sub(r"\s*:\s*$", "", s)
    s = re.sub(r"\s+", " ", s).strip()
    return s.lower()


def cp_skeleton(cps: tuple[int, ...]) -> tuple[int, ...]:
    """Strip skin tones and FE0F so base and toned sequences align reliably."""
    return tuple(cp for cp in cps if cp not in SKIN_TONE_SET and cp != 0xFE0F)


def parse_emoji_test(src: Path) -> tuple[dict[str, list[tuple[str, list[str]]]], int]:
    """Parse fully-qualified base emojis and uniform single-tone variants by group."""
    cur_group: str | None = None
    groups: dict[str, list[dict]] = {gid: [] for gid in GROUP_MAP.values()}
    by_name: dict[tuple[str, str], dict] = {}
    by_skel: dict[tuple[str, tuple[int, ...]], dict] = {}

    for raw in src.read_text(encoding="utf-8").splitlines():
        line = raw.strip()
        if not line:
            continue
        if line.startswith("# group:"):
            gname = line.split(":", 1)[1].strip()
            cur_group = GROUP_MAP.get(gname)
            continue
        if line.startswith("#") or cur_group is None:
            continue
        if "; fully-qualified" not in line or "#" not in line:
            continue

        left, comment = line.split("#", 1)
        hex_part, status_part = left.split(";", 1)
        if status_part.strip() != "fully-qualified":
            continue
        cps = tuple(int(tok, 16) for tok in hex_part.split())
        emoji = "".join(chr(cp) for cp in cps)

        m = re.match(r"^\s*\S+\s+E\d+\.\d+\s+(.+)$", comment)
        cldr_name = m.group(1).strip() if m else ""
        tones_present = [cp for cp in cps if cp in SKIN_TONE_SET]

        if not tones_present:
            rec = {"emoji": emoji, "tones": {}}
            groups[cur_group].append(rec)
            if cldr_name:
                by_name.setdefault((cur_group, cldr_name.lower()), rec)
            by_skel.setdefault((cur_group, cp_skeleton(cps)), rec)
        elif len(set(tones_present)) == 1:
            tone_cp = tones_present[0]
            target = by_skel.get((cur_group, cp_skeleton(cps)))
            if target is None and cldr_name:
                target = by_name.get((cur_group, norm_name(cldr_name)))
            if target is not None and tone_cp not in target["tones"]:
                target["tones"][tone_cp] = emoji

    out: dict[str, list[tuple[str, list[str]]]] = {}
    variant_holders = 0
    for gid, recs in groups.items():
        items: list[tuple[str, list[str]]] = []
        for rec in recs:
            variants = [rec["tones"][t] for t in SKIN_TONES if t in rec["tones"]]
            if variants:
                variant_holders += 1
            items.append((rec["emoji"], variants))
        out[gid] = items
    return out, variant_holders


def main() -> int:
    if len(sys.argv) != 3:
        print(f"Usage: {sys.argv[0]} <emoji-test.txt> <output.tsv>", file=sys.stderr)
        return 2
    src, dst = Path(sys.argv[1]), Path(sys.argv[2])
    parsed, variant_holders = parse_emoji_test(src)
    dst.parent.mkdir(parents=True, exist_ok=True)

    lines: list[str] = []
    total = 0
    for gid in GROUP_MAP.values():
        entries = parsed.get(gid, [])
        total += len(entries)
        print(f"  group={gid:<10} count={len(entries)}")
        for emoji, variants in entries:
            lines.append(f"{gid}\t{emoji}\t{' '.join(variants)}")

    dst.write_text("\n".join(lines) + "\n", encoding="utf-8")
    size_kb = dst.stat().st_size / 1024.0
    print(f"Total base emojis: {total} | With skin tones: {variant_holders} | Size: {size_kb:.1f} KB")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
