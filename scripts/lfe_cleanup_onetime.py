#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""D2 一次性清理脚本：个人版本地文件编辑免拷贝改造的存量数据清理（随版本发布执行一次）

背景：免拷贝改造后 LocalFileEdit_<key>/ 不再产生 rdata 实物，存量拷贝与 DB 条目成为孤儿数据。
本脚本清理（用户已裁定 D1/D2）：
  1. DB `doc` 表中个人版编辑服务仓库的 LocalFileEdit_% 条目（DocSys 版本库快照不保留）
  2. DB `doc_lock` 表同仓库残留锁
  3. <reposPath>/data/rdata/LocalFileEdit_* 目录（3244 份 / 约3.5GB）
  4. <reposPath>/data/vdata 对应虚拟副本
  5. <reposPath>/ReposHistory 版本快照（commit 历史；D1 裁定不保留）

保留（勿动）：
  - <reposPath>/data/LocalFileEdit/<key>/meta.json —— 唯一映射
  - <reposPath>/data/OfficeEdit/<docId>/ —— OnlyOffice 编辑缓存与增量修改历史（docId 为纯路径哈希，
    免拷贝改造前后不变，历史连续）
  - <reposPath>/tmp/ —— 临时目录（系统自清理）

用法（须先停止 DocSys 服务，避免 DB/缓存竞争）：
  python lfe_cleanup_onetime.py [--db <DocSystem.db路径>] [--repos-root <DocSysReposes父目录>] [--dry-run]
默认：db=C:/TomcatForDocSysDev/docsys/tomcat/DocSystem.db，repos-root 从 DB 中仓库配置解析。
"""
import argparse
import json
import os
import shutil
import sqlite3
import sys

LFE_REPOS_NAME = "个人版编辑服务仓库"


def human(nbytes):
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if abs(nbytes) < 1024 or unit == "TB":
            return "%.1f%s" % (nbytes, unit)
        nbytes /= 1024.0


def dir_stats(path):
    total = 0
    count = 0
    for root, _dirs, files in os.walk(path):
        for f in files:
            try:
                total += os.path.getsize(os.path.join(root, f))
                count += 1
            except OSError:
                pass
    return count, total


def main():
    ap = argparse.ArgumentParser(description="个人版本地文件编辑免拷贝存量清理（一次性）")
    ap.add_argument("--db", default=r"C:/TomcatForDocSysDev/docsys/tomcat/DocSystem.db")
    ap.add_argument("--repos-root", default=None, help="DocSysReposes 根目录（默认从DB仓库PATH解析）")
    ap.add_argument("--dry-run", action="store_true", help="只统计不删除")
    args = ap.parse_args()

    if not os.path.isfile(args.db):
        print("[FATAL] DB not found: %s" % args.db)
        sys.exit(1)
    conn = sqlite3.connect(args.db)
    conn.row_factory = sqlite3.Row

    repos = conn.execute("SELECT ID, NAME, PATH FROM repos WHERE NAME=?", (LFE_REPOS_NAME,)).fetchone()
    if repos is None:
        print("[INFO] 未找到个人版编辑服务仓库（可能从未使用过个人版），无需清理")
        sys.exit(0)
    vid = repos["ID"]
    # 与后端 Path.getReposPath 一致：仓库目录 = repos.path + reposId + "/"
    repos_path = None
    if repos["PATH"]:
        repos_path = repos["PATH"].replace("\\", "/").rstrip("/") + "/" + str(vid) + "/"
    if args.repos_root:
        repos_path = os.path.join(args.repos_root, str(vid)).replace("\\", "/").rstrip("/") + "/"
    if not repos_path or not os.path.isdir(repos_path):
        print("[FATAL] 仓库目录不存在: %r (reposId=%s)" % (repos_path, vid))
        sys.exit(1)
    print("[INFO] 仓库: %s (id=%s) -> %s" % (LFE_REPOS_NAME, vid, repos_path))

    plan = []  # (说明, 动作函数)

    # 1) DB doc / doc_lock 条目
    doc_rows = conn.execute(
        "SELECT COUNT(*) FROM doc WHERE VID=? AND PATH LIKE 'LocalFileEdit_%'", (vid,)
    ).fetchone()[0]
    lock_rows = conn.execute("SELECT COUNT(*) FROM doc_lock WHERE VID=?", (vid,)).fetchone()[0]
    print("[INFO] DB doc(LocalFileEdit_*) = %d 条, doc_lock = %d 条" % (doc_rows, lock_rows))

    def clean_db():
        cur = conn.execute("DELETE FROM doc WHERE VID=? AND PATH LIKE 'LocalFileEdit_%'", (vid,))
        n1 = cur.rowcount
        cur = conn.execute("DELETE FROM doc_lock WHERE VID=?", (vid,))
        n2 = cur.rowcount
        conn.commit()
        print("[DONE] DB 删除 doc %d 条, doc_lock %d 条" % (n1, n2))

    plan.append(("DB doc/doc_lock 条目", clean_db))

    # 2) rdata/LocalFileEdit_*
    rdata_dir = os.path.join(repos_path, "data", "rdata")
    lfe_dirs = []
    if os.path.isdir(rdata_dir):
        lfe_dirs = [os.path.join(rdata_dir, d) for d in os.listdir(rdata_dir) if d.startswith("LocalFileEdit_")]
    fc, fs = (0, 0)
    for d in lfe_dirs:
        c, s = dir_stats(d)
        fc += c
        fs += s
    print("[INFO] rdata/LocalFileEdit_* = %d 目录 / %d 文件 / %s" % (len(lfe_dirs), fc, human(fs)))

    def clean_rdata():
        n = 0
        for d in lfe_dirs:
            shutil.rmtree(d, ignore_errors=True)
            n += 1
        print("[DONE] rdata 删除 %d 目录" % n)

    plan.append(("rdata/LocalFileEdit_* 拷贝", clean_rdata))

    # 3) vdata 虚拟副本（LocalFileEdit_ 同名条目）
    vdata_dir = os.path.join(repos_path, "data", "vdata")
    vdata_targets = []
    if os.path.isdir(vdata_dir):
        vdata_targets = [os.path.join(vdata_dir, d) for d in os.listdir(vdata_dir) if d.startswith("LocalFileEdit_")]
    print("[INFO] vdata/LocalFileEdit_* = %d 目录" % len(vdata_targets))

    def clean_vdata():
        for d in vdata_targets:
            shutil.rmtree(d, ignore_errors=True)
        print("[DONE] vdata 删除 %d 目录" % len(vdata_targets))

    plan.append(("vdata 虚拟副本", clean_vdata))

    # 4) ReposHistory 版本快照（D1：DocSys 版本库快照不保留）
    hist_dir = os.path.join(repos_path, "ReposHistory")
    hc, hs = dir_stats(hist_dir) if os.path.isdir(hist_dir) else (0, 0)
    print("[INFO] ReposHistory = %s" % (human(hs) if os.path.isdir(hist_dir) else "不存在"))

    def clean_history():
        if os.path.isdir(hist_dir):
            shutil.rmtree(hist_dir, ignore_errors=True)
        print("[DONE] ReposHistory 已删除")

    plan.append(("ReposHistory 版本快照", clean_history))

    # 保留项核对（提示，不动作）
    keep_meta = os.path.join(repos_path, "data", "LocalFileEdit")
    keep_oe = os.path.join(repos_path, "data", "OfficeEdit")
    for k, label in ((keep_meta, "LocalFileEdit meta映射"), (keep_oe, "OfficeEdit 编辑缓存/增量历史")):
        if os.path.isdir(k):
            print("[KEEP] %s: %s" % (label, k))

    if args.dry_run:
        print("[DRY-RUN] 以上为清理计划，未执行任何删除")
        conn.close()
        return

    for label, action in plan:
        print("[RUN ] 清理 %s ..." % label)
        action()
    conn.close()
    print("[OK  ] 清理完成（保留 meta.json 与 OfficeEdit）")


if __name__ == "__main__":
    main()
