#!/usr/bin/env python3
"""Build android/app/src/main/assets/emoji/emoji_keywords_zh.tsv from Unicode CLDR zh.xml + curated WeChat triggers."""

import re
import sys
import xml.etree.ElementTree as ET
from collections import defaultdict
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent
EMOJI_TSV = REPO_ROOT / "android/app/src/main/assets/emoji/unicode_emoji.tsv"
CLDR_XML = REPO_ROOT / "local_assets_build/downloads/cldr_zh.xml"
OUT_TSV = REPO_ROOT / "android/app/src/main/assets/emoji/emoji_keywords_zh.tsv"

CJK_ONLY_RE = re.compile(r"^[\u4e00-\u9fff]{1,5}$")
STOP_WORDS = frozenset({
    "表情", "脸", "标志", "符号", "图形", "手势", "物体", "动物", "颜色", "按钮",
    "形状", "方向", "人", "头", "手", "眼", "口", "大", "小", "一", "二", "三",
    "四", "五", "六", "七", "八", "九", "十", "好", "不", "是", "的", "了", "在",
    "有", "和", "这", "那", "我", "你", "他", "她", "它", "红", "蓝", "绿", "黄",
    "黑", "白", "灰", "棕", "紫", "橙", "上", "下", "左", "右", "中", "正", "反",
    "新", "旧", "高", "低", "快", "慢", "多", "少", "男", "女", "老", "幼",
})

CURATED_ZH: list[tuple[str, tuple[str, ...]]] = [
    ("闹钟", ("⏰",)), ("时间", ("⏰", "🕒")), ("哈哈", ("😂", "🤣")),
    ("笑死", ("🤣", "😂")), ("笑哭", ("😂",)), ("开心", ("😊", "😄")),
    ("高兴", ("😊", "😄")), ("难过", ("😢", "😭")), ("伤心", ("😢", "😭")),
    ("哭", ("😭", "😢")), ("大哭", ("😭",)), ("加油", ("💪", "🔥")),
    ("点赞", ("👍",)), ("赞", ("👍",)), ("厉害", ("👍", "🔥")),
    ("牛", ("🐮", "👍")), ("牛逼", ("🐮", "🔥")), ("爱你", ("❤️", "🥰")),
    ("喜欢", ("🥰", "❤️")), ("爱心", ("❤️",)), ("比心", ("🫶", "❤️")),
    ("心动", ("💓", "❤️")), ("晚安", ("🌙", "😴")), ("早安", ("☀️", "🌅")),
    ("睡觉", ("😴", "💤")), ("困", ("😪", "😴")), ("吃饭", ("🍚", "🍽️")),
    ("干饭", ("🍚", "🥢")), ("火锅", ("🍲",)), ("奶茶", ("🧋",)),
    ("咖啡", ("☕",)), ("炸鸡", ("🍗",)), ("烧烤", ("🍢",)),
    ("披萨", ("🍕",)), ("汉堡", ("🍔",)), ("蛋糕", ("🎂",)),
    ("生日", ("🎂", "🎉")), ("快乐", ("🎉", "😄")), ("生日快乐", ("🎂", "🎉")),
    ("恭喜", ("🎉", "🎊")), ("庆祝", ("🎉", "🥳")), ("红包", ("🧧",)),
    ("发财", ("💰", "🧧")), ("钱", ("💰", "💸")), ("钱包", ("👛", "💰")),
    ("穷", ("💸", "😭")), ("打工", ("💼", "😮‍💨")), ("上班", ("💼",)),
    ("下班", ("🎉", "🏃")), ("加班", ("💻", "😭")), ("放假", ("🎉", "🏖️")),
    ("摸鱼", ("🐟",)), ("吃瓜", ("🍉",)), ("震惊", ("😱", "🤯")),
    ("无语", ("😑", "🙄")), ("汗", ("😅", "💦")), ("尴尬", ("😅",)),
    ("偷笑", ("🤭",)), ("害羞", ("😳", "😊")), ("委屈", ("🥺",)),
    ("生气", ("😠", "😡")), ("发火", ("😡", "🔥")), ("拜托", ("🙏", "🥺")),
    ("谢谢", ("🙏",)), ("感谢", ("🙏",)), ("好的", ("👌", "👍")),
    ("收到", ("👌",)), ("没问题", ("👌",)), ("抱抱", ("🤗",)),
    ("拥抱", ("🤗",)), ("亲亲", ("😘",)), ("再见", ("👋",)),
    ("拜拜", ("👋",)), ("思考", ("🤔",)), ("疑惑", ("🤔", "❓")),
    ("明白", ("💡",)), ("灵感", ("💡",)), ("下雨", ("🌧️", "☔")),
    ("下雪", ("❄️",)), ("太阳", ("☀️",)), ("月亮", ("🌙",)),
    ("星星", ("⭐", "✨")), ("彩虹", ("🌈",)), ("火", ("🔥",)),
    ("玫瑰", ("🌹",)), ("花", ("🌸", "🌹")), ("猫", ("🐱",)),
    ("猫咪", ("🐱",)), ("狗", ("🐶",)), ("狗狗", ("🐶",)),
    ("熊猫", ("🐼",)), ("猪", ("🐷",)), ("兔子", ("🐰",)),
    ("鱼", ("🐟",)), ("鸡", ("🐔",)), ("手机", ("📱",)),
    ("电脑", ("💻",)), ("游戏", ("🎮",)), ("音乐", ("🎵",)),
    ("电影", ("🎬",)), ("拍照", ("📷",)), ("飞机", ("✈️",)),
    ("高铁", ("🚄",)), ("地铁", ("🚇",)), ("汽车", ("🚗",)),
    ("礼物", ("🎁",)), ("气球", ("🎈",)), ("药", ("💊",)),
    ("医院", ("🏥",)), ("健身", ("💪", "🏋️")), ("跑步", ("🏃",)),
    ("篮球", ("🏀",)), ("足球", ("⚽",)), ("满分", ("💯",)),
    ("第一", ("🥇",)), ("警告", ("⚠️",)), ("禁止", ("🚫",)),
    ("完成", ("✅",)), ("对", ("✅",)), ("错", ("❌",)),
    ("爆炸", ("💥", "🤯")), ("炸", ("💥",)),
]

CURATED_PY: list[tuple[str, tuple[str, ...]]] = [
    ("naozhong", ("⏰",)), ("haha", ("😂", "🤣")), ("hahaha", ("🤣", "😂")),
    ("xixi", ("😁", "😊")), ("ok", ("👌",)), ("dianzan", ("👍",)),
    ("jiayou", ("💪", "🔥")), ("aixin", ("❤️",)), ("shengri", ("🎂", "🎉")),
    ("wanan", ("🌙", "😴")), ("zaoan", ("☀️", "🌅")), ("huoguo", ("🍲",)),
    ("naicha", ("🧋",)), ("kafei", ("☕",)), ("hongbao", ("🧧",)),
    ("baozha", ("💥",)),
]

GROUP_PRIORITY = {
    "smileys": 0, "objects": 1, "food": 2, "animals": 3,
    "people": 4, "activities": 5, "travel": 6, "symbols": 7, "flags": 8,
}


def skeleton(s: str) -> str:
    return "".join(ch for ch in s if ord(ch) != 0xFE0F and not (0x1F3FB <= ord(ch) <= 0x1F3FF))


def load_emoji_catalog_map(tsv_path: Path) -> tuple[dict[str, str], dict[str, int]]:
    skel_map: dict[str, str] = {}
    order_map: dict[str, int] = {}
    for idx, raw in enumerate(tsv_path.read_text(encoding="utf-8").splitlines()):
        if not raw.strip():
            continue
        parts = raw.split("\t")
        if len(parts) < 2:
            continue
        gid, emoji = parts[0], parts[1]
        sk = skeleton(emoji)
        skel_map.setdefault(sk, emoji)
        order_map.setdefault(emoji, GROUP_PRIORITY.get(gid, 9) * 10_000 + idx)
    return skel_map, order_map


def build_keywords(emoji_tsv: Path = EMOJI_TSV, cldr_xml: Path = CLDR_XML, out_tsv: Path = OUT_TSV) -> None:
    skel_map, order_map = load_emoji_catalog_map(emoji_tsv)
    scored: dict[str, dict[str, float]] = defaultdict(dict)

    if cldr_xml.exists():
        tree = ET.parse(cldr_xml)
        for elem in tree.getroot().findall(".//annotation"):
            cp = elem.get("cp", "")
            canon = skel_map.get(skeleton(cp))
            if not canon or not elem.text:
                continue
            is_tts = elem.get("type") == "tts"
            base_score = (200.0 if is_tts else 100.0) - order_map.get(canon, 50_000) / 100_000.0
            raw_tags = [elem.text.strip()] if is_tts else [t.strip() for t in elem.text.split("|")]
            for tag in raw_tags:
                if not CJK_ONLY_RE.match(tag) or tag in STOP_WORDS:
                    continue
                prev = scored[tag].get(canon, -999.0)
                if base_score > prev:
                    scored[tag][canon] = base_score

    for key, emojis in CURATED_ZH + CURATED_PY:
        for rank, raw_em in enumerate(emojis):
            canon = skel_map.get(skeleton(raw_em), raw_em)
            scored[key][canon] = 1000.0 - rank

    rows: list[str] = []
    for key in sorted(scored.keys()):
        top = [em for em, _ in sorted(scored[key].items(), key=lambda kv: -kv[1])[:3]]
        if top:
            rows.append(f"{key}\t{' '.join(top)}")

    out_tsv.parent.mkdir(parents=True, exist_ok=True)
    out_tsv.write_text("\n".join(rows) + "\n", encoding="utf-8")
    print(f"Generated {len(rows)} emoji keyword mappings -> {out_tsv} ({out_tsv.stat().st_size / 1024:.1f} KB)")


def main() -> int:
    build_keywords()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
