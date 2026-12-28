#!/usr/bin/env python3
"""
Extracts and PII-scrubs WeChat Markdown archive exports into local_private_wechat/ (gitignored)
for private Google Colab fine-tuning of Boo-board 12.6M.
"""

import argparse
import hashlib
import pathlib
import re
import zipfile

HDR_RE = re.compile(r"^\*\*(.+?)\*\*\s*·\s*\d{4}-\d{2}-\d{2}\s+\d{2}:\d{2}:\d{2}$")
ACCT_RE = re.compile(r"^-\s*导出账号：(.+)$")
ESCAPES_RE = re.compile(r"\\([\[\]\*_`~#\\])")
BRACKET_TAG_RE = re.compile(r"\[[^\]]{1,16}\]")
URL_RE = re.compile(r"https?://\S+|www\.\S+")
EMAIL_RE = re.compile(r"[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}")
WXID_RE = re.compile(r"wxid_[A-Za-z0-9_-]+")
PHONE_RE = re.compile(r"(?<!\d)1[3-9]\d{9}(?!\d)")
LONG_NUM_RE = re.compile(r"(?<!\d)\d{7,20}[Xx]?(?!\d)|\b\d{3,4}-\d{7,8}\b")
ZH_RE = re.compile(r"[\u4e00-\u9fff]")

DEFAULT_ZIP = (
    "/Users/alex/.gemini/antigravity/brain/31000b40-5031-4f74-84b8-4794be0633a3/"
    ".user_uploaded/media_1798479133743_e801c0f2.zip"
)
DEFAULT_OUT = "/Users/alex/Desktop/dick board/local_private_wechat"


def unescape_md(text: str) -> str:
    return ESCAPES_RE.sub(r"\1", text).strip()


def scrub_message(raw_lines: list[str]) -> str:
    body = [ln for ln in raw_lines if not ln.strip().startswith(">")]
    txt = "\n".join(body).strip()
    if not txt:
        return ""
    txt = unescape_md(txt)
    txt = URL_RE.sub(" ", txt)
    txt = EMAIL_RE.sub(" ", txt)
    txt = WXID_RE.sub(" ", txt)
    txt = PHONE_RE.sub(" ", txt)
    txt = LONG_NUM_RE.sub(" ", txt)
    txt = BRACKET_TAG_RE.sub(" ", txt)
    txt = re.sub(r"[\x00-\x1f\x7f]+", " ", txt)
    txt = re.sub(r"\s+", " ", txt).strip()
    if len(txt) < 2 or len(txt) > 220 or len(ZH_RE.findall(txt)) < 2:
        return ""
    return txt


def parse_archive(zip_path: pathlib.Path) -> tuple[list[str], list[str], int]:
    own_lines: list[str] = []
    ctx_lines: list[str] = []
    seen_hashes: set[int] = set()
    raw_msgs = 0

    with zipfile.ZipFile(zip_path) as zf:
        md_infos = sorted(
            [i for i in zf.infolist() if i.filename.endswith(".md") and not i.filename.startswith("__MACOSX")],
            key=lambda i: i.filename,
        )
        for info in md_infos:
            raw_text = zf.read(info.filename).decode("utf-8", errors="replace")
            lines = raw_text.splitlines()
            acct = ""
            for ln in lines[:12]:
                m = ACCT_RE.match(ln.strip())
                if m:
                    acct = unescape_md(m.group(1))
                    break

            cur_sender: str | None = None
            buf: list[str] = []
            for ln in lines + ["**__END__** · 1970-01-01 00:00:00"]:
                m = HDR_RE.match(ln.strip())
                if m:
                    if cur_sender is not None:
                        raw_msgs += 1
                        clean = scrub_message(buf)
                        if clean:
                            h = int.from_bytes(hashlib.blake2b(clean.encode("utf-8"), digest_size=8).digest(), "little")
                            if h not in seen_hashes:
                                seen_hashes.add(h)
                                if acct and cur_sender == acct:
                                    own_lines.append(clean)
                                else:
                                    ctx_lines.append(clean)
                    cur_sender = None if m.group(1) == "__END__" else unescape_md(m.group(1))
                    buf = []
                elif cur_sender is not None:
                    buf.append(ln)
    return own_lines, ctx_lines, raw_msgs


def main() -> None:
    parser = argparse.ArgumentParser(description="Extract and PII-scrub WeChat Markdown archive locally")
    parser.add_argument("--input", default=DEFAULT_ZIP)
    parser.add_argument("--outdir", default=DEFAULT_OUT)
    parser.add_argument("--holdout", type=int, default=500)
    args = parser.parse_args()

    zip_path = pathlib.Path(args.input)
    out_dir = pathlib.Path(args.outdir)
    assert zip_path.exists(), f"Missing zip: {zip_path}"
    out_dir.mkdir(parents=True, exist_ok=True)

    own_lines, ctx_lines, raw_msgs = parse_archive(zip_path)
    holdout_candidates = [i for i, s in enumerate(own_lines) if len(ZH_RE.findall(s)) >= 4]
    step = max(1, len(holdout_candidates) // max(1, args.holdout))
    holdout_indices = set(holdout_candidates[::step][: args.holdout])

    holdout_path = out_dir / "wechat_eval_holdout.txt"
    corpus_path = out_dir / "wechat_personal_corpus.txt"

    holdout_written = 0
    own_written = 0
    with holdout_path.open("w", encoding="utf-8") as fh, corpus_path.open("w", encoding="utf-8") as fc:
        for idx, s in enumerate(own_lines):
            if idx in holdout_indices:
                fh.write(s + "\n")
                holdout_written += 1
            else:
                fc.write(f"OWN\t{s}\n")
                own_written += 1
        for s in ctx_lines:
            fc.write(f"CTX\t{s}\n")

    zh_own = sum(len(ZH_RE.findall(own_lines[i])) for i in range(len(own_lines)) if i not in holdout_indices)
    zh_ctx = sum(len(ZH_RE.findall(s)) for s in ctx_lines)
    print(f"Raw messages scanned : {raw_msgs:,}")
    print(f"Deduped OWN kept     : {own_written:,} sentences ({zh_own:,} ZH chars)")
    print(f"Deduped CTX kept     : {len(ctx_lines):,} sentences ({zh_ctx:,} ZH chars)")
    print(f"Eval holdout reserved: {holdout_written:,} sentences -> {holdout_path.name}")
    print(f"Personal corpus file : {corpus_path} ({corpus_path.stat().st_size / 1024**2:.2f} MB)")


if __name__ == "__main__":
    main()
