#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
CrushWord 词库处理：ECDICT ecdict.csv -> decks/<id>.jsonl.gz + manifest.json

关键规则（详见设计方案第 9 节）：
1. wordId = word.lowercase()，只做大小写归一化，不做词形归并。
2. 按词频排名升序赋 i（frq/bnc 数值越小越常用），决定新词出场顺序。
3. translation 里存的是字面量 \\n 两字符，先 .replace('\\n','\n') 再切行，取 1-3 行每行 <=40 字。
4. mini 必须是 full 的真子集：同一流水线按 frq 取前 500 生成，deckId 相同。
5. 输出 UTF-8 / LF 的 JSONL，gzip 压缩，逐行 sha256 写进 manifest。
"""
import csv
import gzip
import hashlib
import json
import os
import re
import sys
from datetime import datetime, timezone

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.abspath(os.path.join(HERE, "..", ".."))
DECKS_DIR = os.path.join(ROOT, "decks")
ASSETS_DIR = os.path.join(ROOT, "app", "src", "main", "assets", "decks")
MANIFEST = os.path.join(ROOT, "manifest.json")

# 预设词书：tag -> 词条数上限（None = 全取）
PRESETS = {
    "ecdict_gk_3677": {"tag": "gk", "limit": 3677, "name": "高考核心 3677"},
    "ecdict_cet4": {"tag": "cet4", "limit": None, "name": "四级核心"},
    "ecdict_cet6": {"tag": "cet6", "limit": None, "name": "六级核心"},
    "ecdict_ielts": {"tag": "ielts", "limit": None, "name": "雅思核心"},
    "ecdict_toefl": {"tag": "toefl", "limit": None, "name": "托福核心"},
    "ecdict_gre": {"tag": "gre", "limit": None, "name": "GRE 核心"},
}
MINI_LIMIT = 500  # 内置兜底：取主词书前 500 高频词

# 变形词代码：ECDICT exchange 字段
EXCHANGE_KEYS = {"p": "p", "d": "d", "i": "i", "3": "3", "s": "s", "r": "r", "t": "t"}
TAG_KEYS = {"zk", "gk", "cet4", "cet6", "ky", "ielts", "toefl", "gre", "oxford"}


def clean_def(raw: str, max_lines: int = 3, max_chars: int = 40) -> str:
    """清洗释义：字面量 \\n -> 真换行，取 1-3 行，每行 <=40 字。"""
    if not raw:
        return ""
    text = raw.replace("\\n", "\n")
    lines = []
    for ln in text.split("\n"):
        ln = ln.strip()
        if not ln:
            continue
        if len(ln) > max_chars:
            ln = ln[:max_chars].rstrip() + "…"
        lines.append(ln)
        if len(lines) >= max_lines:
            break
    return "\n".join(lines)


def freq_key(row: dict) -> int:
    """词频排名：frq / bnc 是排名值，数值越小越常用；缺失取另一个；都缺排末尾。"""
    for k in ("frq", "bnc"):
        v = row.get(k, "").strip()
        if v.isdigit() and int(v) > 0:
            return int(v)
    return 10**9


def parse_tags(raw: str) -> list:
    parts = re.split(r"[\s,;]+", (raw or "").strip())
    return [p for p in parts if p in TAG_KEYS]


def parse_exchange(raw: str) -> dict:
    """把 p/d/i/3/s/r/t 展开成紧凑对象。"""
    ex = {}
    for seg in (raw or "").split(","):
        if ":" not in seg:
            continue
        k, v = seg.split(":", 1)
        k = k.strip()
        if k in EXCHANGE_KEYS and v.strip():
            ex[EXCHANGE_KEYS[k]] = v.strip()
    return ex


def load_rows(csv_path: str, tag: str, limit):
    """按 tag 过滤 + 频率升序排序 + 大小写归一化去重（只合并纯大小写变体）。"""
    by_id = {}
    with open(csv_path, "r", encoding="utf-8", errors="ignore", newline="") as f:
        reader = csv.DictReader(f)
        for row in reader:
            tags = parse_tags(row.get("tag", ""))
            if tag not in tags:
                continue
            word = (row.get("word") or "").strip()
            if not word:
                continue
            wid = word.lower()
            d = clean_def(row.get("translation", "")) or clean_def(row.get("definition", ""))
            if not d:
                continue  # 有词无释义的空卡跳过
            cand = {
                "wordId": wid,
                "w": word,
                "ph": (row.get("phonetic") or "").strip(),
                "pos": (row.get("pos") or "").strip(),
                "d": d,
                "tags": tags,
                "f": freq_key(row),
                "frq": freq_key(row),
                "collins": int(row.get("collins") or 0),
                "ox": int(row.get("oxford") or 0),
                "ex": parse_exchange(row.get("exchange", "")),
            }
            prev = by_id.get(wid)
            # 多词性合并：按 frq 升序（小=常用）或 collins 降序选主词条
            if prev is None or (cand["frq"], -cand["collins"]) < (prev["frq"], -prev["collins"]):
                by_id[wid] = cand
    rows = sorted(by_id.values(), key=lambda r: (r["frq"], r["wordId"]))
    if limit:
        rows = rows[:limit]
    return rows


def to_jsonl(rows):
    out = []
    for i, r in enumerate(rows):
        obj = {
            "i": i,
            "w": r["w"],
            "ph": r["ph"],
            "pos": r["pos"],
            "d": r["d"],
            "tags": r["tags"],
            "f": r["frq"],
        }
        if r["ox"]:
            obj["ox"] = r["ox"]
        if r["ex"]:
            obj["ex"] = r["ex"]
        out.append(json.dumps(obj, ensure_ascii=False, separators=(",", ":")))
    return "\n".join(out) + "\n"


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def write_gz(path: str, text: str):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    # mtime=0 让产物可复现
    with open(path, "wb") as raw:
        with gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0) as gz:
            gz.write(text.encode("utf-8"))


def build(csv_path: str):
    os.makedirs(DECKS_DIR, exist_ok=True)
    os.makedirs(ASSETS_DIR, exist_ok=True)
    generated = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
    entries = []

    for deck_id, cfg in PRESETS.items():
        rows = load_rows(csv_path, cfg["tag"], cfg["limit"])
        if not rows:
            print(f"[跳过] {deck_id}: tag={cfg['tag']} 无词条")
            continue
        text = to_jsonl(rows)
        gz_path = os.path.join(DECKS_DIR, f"{deck_id}.jsonl.gz")
        write_gz(gz_path, text)
        size = os.path.getsize(gz_path)
        entries.append({
            "id": deck_id,
            "name": cfg["name"],
            "source": "ECDICT",
            "sourceUrl": "https://github.com/skywind3000/ECDICT",
            "license": "MIT",
            "licenseUrl": "https://github.com/skywind3000/ECDICT/blob/master/LICENSE",
            "words": len(rows),
            "sha256": sha256_file(gz_path),
            "size": size,
            "variant": "full",
            "generatedAt": generated,
            "files": {
                "github": f"https://github.com/addycloud/CrushWord-Decks/releases/download/decks-{generated[:10].replace('-','')}/{deck_id}.jsonl.gz",
                "gitee": f"https://gitee.com/addycloud/CrushWord-Decks/releases/download/decks-{generated[:10].replace('-','')}/{deck_id}.jsonl.gz",
            },
        })
        print(f"[生成] {deck_id}: {len(rows)} 词, {size} bytes")

        # 主词书（高考 3677）额外生成 mini 真子集，作为内置兜底
        if deck_id == "ecdict_gk_3677":
            mini_rows = rows[:MINI_LIMIT]
            mini_text = to_jsonl(mini_rows)
            # 用 .deck 而非 .jsonl.gz：aapt2 会解压 assets 下的 .gz 并去掉后缀，
            # 导致运行时 assets.open() 找不到 .gz 文件（曾导致启动即闪退）。
            mini_path = os.path.join(ASSETS_DIR, "mini.deck")
            write_gz(mini_path, mini_text)
            print(f"[内置] mini: {len(mini_rows)} 词 -> {mini_path}")

    manifest = {
        "schema": 1,
        "generatedAt": generated,
        "decks": entries,
    }
    with open(MANIFEST, "w", encoding="utf-8", newline="\n") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    print(f"[完成] manifest.json: {len(entries)} 本词书")


if __name__ == "__main__":
    if len(sys.argv) < 2:
        print("用法: python make_deck.py <ecdict.csv 路径>")
        print("  ecdict.csv 从 https://github.com/skywind3000/ECDICT/releases 下载")
        sys.exit(1)
    build(sys.argv[1])
