#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
CrushWord 扩展词库构建：英语领域词 + 多语种(×中文) + 日语(×中文)

产出沿用现有 JSONL.GZ 格式，新增两个可选字段：
  - id: 显式 wordId。非英语词条带语言前缀(es:xxx)，避免与英语词共用主键串台。
        App 端优先读 id，缺失时回退 w.lowercase()，因此老词库完全兼容。
  - l:  语言代码(en/es/ja...)，供 TTS 切 Locale / 词库页分组。

数据源：
  - ECDICT (MIT)                    英语领域词，复用现有 ecdict.csv
  - wikidict-zh (CC0)               40+ 语种 -> 中文释义
  - FrequencyWords (CC BY-SA 3.0)   词频排序（仅用排序，词条来自 CC0 词典）
  - jamdict-cn (JMdict CC BY-SA 4.0 + MIT 中文译文)  日语 -> 中文

用法: python make_extended.py [--tag decks-YYYYMMDD]
"""
import argparse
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
SOURCES = os.path.join(HERE, "sources")
MANIFEST = os.path.join(ROOT, "manifest.json")
ECDICT_CSV = os.path.join(HERE, "ecdict.csv")

# 语言代码 -> (中文名, 词库内展示用 BCP47)
LANG_META = {
    "es": ("西班牙语", "es-ES"), "fr": ("法语", "fr-FR"), "de": ("德语", "de-DE"),
    "it": ("意大利语", "it-IT"), "pt": ("葡萄牙语", "pt-PT"), "ru": ("俄语", "ru-RU"),
    "ja": ("日语", "ja-JP"), "ko": ("韩语", "ko-KR"), "nl": ("荷兰语", "nl-NL"),
    "sv": ("瑞典语", "sv-SE"), "pl": ("波兰语", "pl-PL"), "tr": ("土耳其语", "tr-TR"),
    "ar": ("阿拉伯语", "ar-SA"), "vi": ("越南语", "vi-VN"), "th": ("泰语", "th-TH"),
    "el": ("希腊语", "el-GR"), "hu": ("匈牙利语", "hu-HU"), "cs": ("捷克语", "cs-CZ"),
    "da": ("丹麦语", "da-DK"), "fi": ("芬兰语", "fi-FI"), "no": ("挪威语", "nb-NO"),
    "ro": ("罗马尼亚语", "ro-RO"), "uk": ("乌克兰语", "uk-UA"), "he": ("希伯来语", "he-IL"),
    "id": ("印尼语", "id-ID"),
}

# 英语领域词：按中文释义关键词从 ECDICT 挖掘。按优先级匹配（先匹配到的领域胜出）。
DOMAINS = [
    ("it", "IT 与计算机", 2500, [
        "计算机", "电脑", "软件", "硬件", "网络", "程序", "数据", "算法", "编码", "存储",
        "处理器", "显示器", "键盘", "鼠标", "互联网", "服务器", "数据库", "编程", "像素",
        "字节", "缓存", "芯片", "晶体", "终端", "接口", "协议", "浏览器", "文件夹", "密码",
    ]),
    ("business", "商务与金融", 2500, [
        "商业", "贸易", "经济", "金融", "市场", "投资", "股票", "债券", "银行", "保险",
        "会计", "营销", "管理", "企业", "公司", "合同", "客户", "利润", "成本", "供应链",
        "财政", "税收", "货币", "汇率", "预算", "营销", "商标", "股份", "债务", "审计",
    ]),
    ("academic", "学术与科研", 2500, [
        "研究", "理论", "实验", "学术", "论文", "分析", "科学", "方法", "假设", "统计",
        "证明", "发现", "观察", "模型", "学科", "文献", "调查", "推论", "变量", "样本",
        "概念", "框架", "批判", "综合", "演绎", "归纳", "实证", "量化",
    ]),
    ("medical", "医学与健康", 2500, [
        "医学", "疾病", "治疗", "药物", "人体", "细胞", "症状", "诊断", "手术", "健康",
        "生理", "解剖", "细菌", "病毒", "免疫", "心脏", "血液", "肿瘤", "炎症", "处方",
        "护士", "医生", "医院", "药剂", "神经", "骨骼", "肌肉", "内分泌",
    ]),
    ("legal", "法律与政治", 2000, [
        "法律", "法院", "合同", "权利", "犯罪", "审判", "律师", "法案", "法规", "司法",
        "诉讼", "宪法", "行政", "立法", "被告", "原告", "证据", "判决", "刑罚", "法官",
        "议会", "选举", "政府", "政策", "条约", "仲裁", "侵权", "义务",
    ]),
]

MINI_LIMIT = 500


def clean_def(raw: str, max_lines: int = 3, max_chars: int = 40) -> str:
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
    for k in ("frq", "bnc"):
        v = (row.get(k) or "").strip()
        if v.isdigit() and int(v) > 0:
            return int(v)
    return 10**9


def parse_tags(raw: str) -> list:
    parts = re.split(r"[\s,;]+", (raw or "").strip())
    return [p for p in parts if p in {"zk", "gk", "cet4", "cet6", "ky", "ielts", "toefl", "gre", "oxford"}]


def parse_exchange(raw: str) -> dict:
    ex = {}
    keys = {"p": "p", "d": "d", "i": "i", "3": "3", "s": "s", "r": "r", "t": "t"}
    for seg in (raw or "").split(","):
        if ":" not in seg:
            continue
        k, v = seg.split(":", 1)
        if k.strip() in keys and v.strip():
            ex[keys[k.strip()]] = v.strip()
    return ex


def sha256_file(path: str) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def write_gz(path: str, text: str):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as raw:
        with gzip.GzipFile(filename="", mode="wb", fileobj=raw, mtime=0) as gz:
            gz.write(text.encode("utf-8"))


def good_zh_gloss(w: str, t: str) -> bool:
    """过滤 wikidict-zh 维基跨语言链接里的专名/歧义噪音。
    保留有中文释义、非人名地名、非消歧条目的常用词；无法 100% 剔除音译专名，
    故只取前 3000 高频词并把数据来源标注在 manifest 供用户知情。"""
    if not re.search(r"[\u4e00-\u9fff]", t):
        return False
    if len(t) < 2 or len(t) > 16:
        return False
    if w.lower() == t.lower():
        return False
    bad = ["消歧", "人名", "姓氏", "(", "（", "[", "州", "省", "神话", "电影",
           "小说", "专辑", "乐队", "县", "镇", "村", "山脉", "足球", "球队", "年代",
           "王朝", "王国", "帝国", "共和国", "方言", "缩写", "简称"]
    if any(k in t for k in bad):
        return False
    han = len(re.findall(r"[\u4e00-\u9fff]", t))
    return han / len(t) >= 0.6


def looks_like_transliterated_place(w: str, t: str) -> bool:
    """维基链接里 'pero→佩罗' 'ella→三千年豔屍記' 这类音译专名/作品名。
    启发式：中文释义含 3 字以上且以典型音译字开头，同时词本身是常见短词。"""
    if len(w) > 8:
        return False
    translit_start = ("佩", "科", "埃", "洛", "斯", "德", "图", "亞", "亚", "烏", "乌", "伊", "巴", "卡", "马", "馬")
    if t.startswith(translit_start) and len(t) <= 8:
        return True
    # 明显的作品/组织名后缀
    if any(k in t for k in ("豔屍", "艳尸", "记录", "事件", "协议", "公约")):
        return True
    return False


def to_jsonl(rows) -> str:
    out = []
    for i, r in enumerate(rows):
        obj = {"i": i, "w": r["w"], "ph": r.get("ph", ""), "pos": r.get("pos", ""), "d": r["d"]}
        if r.get("tags"):
            obj["tags"] = r["tags"]
        obj["f"] = r.get("f", 10**9)
        if r.get("id"):
            obj["id"] = r["id"]          # 显式 wordId（语言前缀）
        if r.get("l"):
            obj["l"] = r["l"]            # 语言代码
        if r.get("ox"):
            obj["ox"] = r["ox"]
        if r.get("ex"):
            obj["ex"] = r["ex"]
        out.append(json.dumps(obj, ensure_ascii=False, separators=(",", ":")))
    return "\n".join(out) + "\n"


# ---------- 英语领域词 ----------

def build_english_domains():
    result = {}
    if not os.path.exists(ECDICT_CSV):
        print(f"[跳过] 英语领域词：找不到 {ECDICT_CSV}")
        return result
    # 一次读全表，按领域归类（只保留有中文释义 + 单词，不含空格词组）
    buckets = {d[0]: [] for d in DOMAINS}
    seen = set()
    with open(ECDICT_CSV, "r", encoding="utf-8", errors="ignore", newline="") as f:
        for row in csv.DictReader(f):
            word = (row.get("word") or "").strip()
            if not word or " " in word or len(word) > 24 or not word.isascii():
                continue
            wid = word.lower()
            if wid in seen:
                continue
            d = clean_def(row.get("translation", ""))
            if not d:
                continue
            fk = freq_key(row)
            if fk >= 10**9:
                continue  # 无词频的词不进领域词库（质量不可控）
            # 领域判定只看中文释义里的学科标记 [计]/[经]/[医] 与领域关键词，
            # 避免英文释义里泛泛的 "data/market" 把普通词误收进来。
            translation = row.get("translation", "")
            hay = translation.lower()
            for did, _, _, kws in DOMAINS:
                hit = [k for k in kws if k in hay]
                if not hit:
                    continue
                # 领域词判定收紧：主释义（第一段，去掉学科标记）必须含领域关键词。
                # 否则 it/as/help 这类通用词仅因附带 [计] 义项被误收进 IT 词库。
                lines = [ln.strip() for ln in translation.replace("\\n", "\n").split("\n") if ln.strip()]
                main_line = lines[0] if lines else ""
                main_clean = re.sub(r"\[[^\]]+\]", "", main_line)
                if not any(k in main_clean for k in kws):
                    continue
                # 展示释义：主行在前，最多再附一行同领域释义
                domain_lines = [ln.strip() for ln in lines
                                if re.search(r"\[(计|经|医|法|化|生|物|机|电|网|软|硬|建|金|贸|统|数)\]", ln)
                                or any(k in ln for k in kws)][:2]
                best = clean_def("\n".join(domain_lines)) if domain_lines else clean_def(main_line)
                if not best:
                    continue
                seen.add(wid)
                buckets[did].append({
                    "w": word, "ph": (row.get("phonetic") or "").strip(),
                    "pos": (row.get("pos") or "").strip(), "d": best,
                    "tags": parse_tags(row.get("tag", "")), "f": fk,
                    "ox": int(row.get("oxford") or 0), "ex": parse_exchange(row.get("exchange", "")),
                    "l": "en",
                })
                break
    for did, name, limit, _ in DOMAINS:
        rows = sorted(buckets[did], key=lambda r: (r["f"], r["w"]))[:limit]
        if rows:
            result[f"en_{did}"] = {
                "name": name, "lang": "en", "rows": rows,
                "source": "ECDICT", "sourceUrl": "https://github.com/skywind3000/ECDICT",
                "license": "MIT", "licenseUrl": "https://github.com/skywind3000/ECDICT/blob/master/LICENSE",
            }
            print(f"[领域] en_{did}: {len(rows)} 词")
    return result


# ---------- 多语种：wikidict-zh × FrequencyWords ----------

def build_multilang():
    result = {}
    for lang, (zh_name, _) in LANG_META.items():
        if lang == "ja":
            continue  # 日语用 jamdict-cn 单独构建
        dict_path = os.path.join(SOURCES, "wikidict", f"{lang}-zh_wiki.txt")
        freq_path = os.path.join(SOURCES, "freq", f"{lang}_50k.txt")
        if not os.path.exists(dict_path) or not os.path.exists(freq_path):
            print(f"[跳过] {lang}: 数据文件缺失")
            continue
        # 中文释义表：词\t中文（可能一对多，取首个）
        zh = {}
        with open(dict_path, "r", encoding="utf-8", errors="ignore") as f:
            for line in f:
                if "\t" not in line:
                    continue
                w, t = line.rstrip("\n").split("\t", 1)
                w = w.strip()
                t = t.strip()
                if not w or not t:
                    continue
                # 过滤明显不是词的条目：过长、含大量空白、纯数字
                if len(w) > 32 or len(t) > 40 or w.isdigit():
                    continue
                if not good_zh_gloss(w, t) or looks_like_transliterated_place(w, t):
                    continue
                wl = w.lower()
                if wl not in zh:
                    zh[wl] = (w, t)
        # 词频表：词 频次（降序），取前 12000 保证覆盖
        rows = []
        seen = set()
        with open(freq_path, "r", encoding="utf-8", errors="ignore") as f:
            for i, line in enumerate(f):
                if i >= 12000:
                    break
                parts = line.rstrip("\n").rsplit(" ", 1)
                if len(parts) != 2:
                    continue
                w = parts[0].strip()
                if not w:
                    continue
                wl = w.lower()
                if wl in seen:
                    continue
                hit = zh.get(wl)
                if not hit:
                    continue
                seen.add(wl)
                rows.append({
                    "w": hit[0], "ph": "", "pos": "", "d": clean_def(hit[1]),
                    "tags": [], "f": i + 1, "id": f"{lang}:{wl}", "l": lang,
                })
                if len(rows) >= 3000:
                    break
        if rows:
            result[f"lang_{lang}"] = {
                "name": f"{zh_name}高频 {len(rows)}", "lang": lang, "rows": rows,
                "source": "wikidict-zh + FrequencyWords",
                "sourceUrl": "https://github.com/open-dict-data/wikidict-zh",
                "license": "CC0-1.0 / CC-BY-SA-3.0",
                "licenseUrl": "https://github.com/open-dict-data/wikidict-zh/blob/master/LICENSE",
            }
            print(f"[多语] lang_{lang}: {len(rows)} 词")
    return result


# ---------- 日语：jamdict-cn ----------

def build_japanese():
    result = {}
    db_path = os.path.join(SOURCES, "jamdict_cn_deduplicated.db")
    if not os.path.exists(db_path):
        print(f"[跳过] 日语：找不到 {db_path}")
        return result
    try:
        import sqlite3
        con = sqlite3.connect(db_path)
        cur = con.cursor()
        # jamdict-cn 真实 schema（全大写）：
        #   Entry(idseq) / Kanji(ID,idseq,text) / Kana(ID,idseq,text,nokanji)
        #   Sense(ID,idseq) / SenseGloss(sid,lang,gend,text)  lang='chn' 为中文译文
        tables = {r[0] for r in cur.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()}
        need = {"Entry", "Kanji", "Kana", "Sense", "SenseGloss"}
        if not need.issubset(tables):
            print(f"[跳过] 日语：表结构不匹配 {sorted(tables)}")
            con.close()
            return result
        rows = []
        # 以汉字写法为主展示词，假名读音放 ph；同一词条多个中文义项合并
        sql = """
            SELECT kj.text AS kanji,
                   (SELECT kn.text FROM Kana kn WHERE kn.idseq = e.idseq ORDER BY kn.nokanji, kn.ID LIMIT 1) AS kana,
                   GROUP_CONCAT(g.text, ' / ') AS gloss
            FROM Entry e
            JOIN Kanji kj ON kj.idseq = e.idseq
            JOIN Sense s ON s.idseq = e.idseq
            JOIN SenseGloss g ON g.sid = s.ID AND g.lang = 'chn'
            WHERE kj.text IS NOT NULL AND kj.text != ''
            GROUP BY e.idseq, kj.text
            ORDER BY e.idseq
            LIMIT 20000
        """
        for kanji, kana, gloss in cur.execute(sql).fetchall():
            if not gloss or len(gloss) > 120:
                continue
            w = (kanji or "").strip()
            # 排除符号/标记类条目（〃 仝 々 ○ 等），只保留含日文汉字或假名的真实词
            if not re.search(r"[\u3040-\u30ff\u4e00-\u9faf]", w):
                continue
            if len(w) < 2 or len(w) > 20:
                continue
            # 排除释义为"XX标记/XX符号/同上"等元语言条目
            if any(k in gloss for k in ("标记", "符号", "同上", "重复", "文字", "字母")):
                continue
            rows.append({
                "w": w, "ph": (kana or "").strip(), "pos": "", "d": clean_def(gloss),
                "tags": [], "f": len(rows) + 1, "id": f"ja:{w.lower()}", "l": "ja",
            })
            if len(rows) >= 8000:
                break
        con.close()
        if rows:
            result["lang_ja"] = {
                "name": "日语常用 8000", "lang": "ja", "rows": rows,
                "source": "JMdict / jamdict-cn",
                "sourceUrl": "https://github.com/5945ggh/jamdict-cn",
                "license": "CC-BY-SA-4.0 (JMdict) + MIT (中文译文)",
                "licenseUrl": "https://github.com/5945ggh/jamdict-cn/blob/master/LICENSE",
            }
            print(f"[日语] lang_ja: {len(rows)} 词")
    except Exception as e:
        print(f"[跳过] 日语构建失败: {e}")
    return result


# ---------- 主流程 ----------

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--tag", help="release tag，如 decks-20261202；默认今天")
    args = ap.parse_args()
    tag = args.tag or "decks-" + datetime.now(timezone.utc).strftime("%Y%m%d")
    generated = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")

    os.makedirs(DECKS_DIR, exist_ok=True)
    all_decks = {d[0]: d for d in DOMAINS}  # 占位，实际用下面的构建结果

    built = {}
    built.update(build_english_domains())
    built.update(build_multilang())
    built.update(build_japanese())

    # 只保留原始 11 本 ECDICT 词书（用固定 ID 白名单，避免重复运行时把新生成的词库
    # 当成老词库二次保留）。注意：manifest.json 每次都会被完整重写。
    LEGACY_IDS = {
        "ecdict_zk_1603", "ecdict_gk_3677", "ecdict_cet4", "ecdict_cet6", "ecdict_ky",
        "ecdict_ielts", "ecdict_toefl", "ecdict_gre", "ecdict_oxford3000",
        "ecdict_collins_high", "ecdict_phrases_3000",
    }
    entries = []
    if os.path.exists(MANIFEST):
        with open(MANIFEST, "r", encoding="utf-8") as f:
            old = json.load(f)
        for d in old.get("decks", []):
            if d.get("id") not in LEGACY_IDS:
                continue
            e = dict(d)
            e["files"] = {
                "github": f"https://github.com/addycloud/CrushWord-Decks/releases/download/{tag}/{d['id']}.jsonl.gz",
                "gitee": f"https://gitee.com/addycloud/CrushWord-Decks/releases/download/{tag}/{d['id']}.jsonl.gz",
            }
            e["generatedAt"] = generated
            e.setdefault("lang", "en")
            entries.append(e)
            print(f"[保留] {d['id']}: {d.get('words')} 词")

    for deck_id, info in built.items():
        text = to_jsonl(info["rows"])
        gz_path = os.path.join(DECKS_DIR, f"{deck_id}.jsonl.gz")
        write_gz(gz_path, text)
        size = os.path.getsize(gz_path)
        entries.append({
            "id": deck_id, "name": info["name"], "lang": info["lang"],
            "source": info["source"], "sourceUrl": info["sourceUrl"],
            "license": info["license"], "licenseUrl": info["licenseUrl"],
            "words": len(info["rows"]), "sha256": sha256_file(gz_path), "size": size,
            "variant": "full", "generatedAt": generated,
            "files": {
                "github": f"https://github.com/addycloud/CrushWord-Decks/releases/download/{tag}/{deck_id}.jsonl.gz",
                "gitee": f"https://gitee.com/addycloud/CrushWord-Decks/releases/download/{tag}/{deck_id}.jsonl.gz",
            },
        })
        print(f"[生成] {deck_id}: {len(info['rows'])} 词, {size} bytes")

    manifest = {"schema": 1, "generatedAt": generated, "decks": entries}
    with open(MANIFEST, "w", encoding="utf-8", newline="\n") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
    print(f"[完成] {tag}: 共 {len(entries)} 本词书 -> {MANIFEST}")


if __name__ == "__main__":
    main()
