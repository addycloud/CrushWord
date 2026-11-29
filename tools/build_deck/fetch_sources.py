#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""拉取/更新上游 ECDICT 快照。

注意：raw.githubusercontent.com 在本机经常超时，GitHub release 的 ecdict.csv
链接也已失效。最可靠的方式是 git 浅克隆 + sparse-checkout 只取 ecdict.csv（约 63MB）。
"""
import os
import shutil
import subprocess

HERE = os.path.dirname(os.path.abspath(__file__))
CSV_PATH = os.path.join(HERE, "ecdict.csv")
REPO_URL = "git@github.com:skywind3000/ECDICT.git"
TMP_DIR = os.path.join(HERE, "_ecdict_src")


def main():
    if os.path.exists(CSV_PATH):
        print(f"已存在: {CSV_PATH} ({os.path.getsize(CSV_PATH)} bytes)，跳过。如需强制更新请先删除。")
        return
    print(f"浅克隆 {REPO_URL}（只取 ecdict.csv）...")
    if os.path.exists(TMP_DIR):
        shutil.rmtree(TMP_DIR)
    subprocess.run(
        ["git", "clone", "--depth", "1", "--filter=blob:none", "--sparse", REPO_URL, TMP_DIR],
        check=True, cwd=HERE,
    )
    subprocess.run(
        ["git", "sparse-checkout", "set", "--skip-checks", "ecdict.csv"],
        check=True, cwd=TMP_DIR,
    )
    src = os.path.join(TMP_DIR, "ecdict.csv")
    shutil.copy2(src, CSV_PATH)
    shutil.rmtree(TMP_DIR, ignore_errors=True)
    print(f"完成: {CSV_PATH} ({os.path.getsize(CSV_PATH)} bytes)")


if __name__ == "__main__":
    main()
