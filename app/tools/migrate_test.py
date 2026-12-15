#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
数据库迁移自测。

为什么单独一套：通知和账单那 177 项断言证明的是「文本读得对不对」，
一行 SQL 都没验过。而这个 App 已经把 txn 表从第 1 版改到第 10 版，
真正会让用户丢数据的不是正则，是 onUpgrade 里那几条 ALTER。

这个脚本不去手抄 SQL——手抄的副本迟早和源码不一致，那时候测试反而骗人。
它直接从 Ledger.java 里把 onCreate 的建表语句、onUpgrade 的 ALTER 语句读出来，
然后在内存 SQLite 里真的执行一遍。

验证四件事：
  1. 迁移链能把第 7 版的库一路升到当前版本，且结果与「全新建库」完全一致
     （这一条能抓住「onCreate 加了列、onUpgrade 忘了加」这类最阴的 bug）
  2. 每个版本之间老数据都在，一笔不少
  3. 新列的默认值符合语义（来源列默认 0 = 自动解析）
  4. 唯一索引在迁移之后仍然生效（否则重复导入会从这里漏进来）
"""

import os
import re
import sqlite3
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
LEDGER = os.path.join(HERE, "..", "src", "com", "zoryo", "quietledger", "Ledger.java")

fail = 0


def check(label, expect, actual):
    global fail
    ok = expect == actual
    print(("  OK   " if ok else "  FAIL ") + label + " = " + str(actual))
    if not ok:
        print("         期望 " + str(expect))
        fail += 1
    return ok


def read_source():
    with open(LEDGER, encoding="utf-8") as f:
        return f.read()


def db_ver(src):
    m = re.search(r"DB_VER\s*=\s*(\d+)", src)
    if not m:
        raise SystemExit("Ledger.java 里找不到 DB_VER")
    return int(m.group(1))


def txn_create_sql(src):
    """抓 onCreate 里那条建表语句，把 Java 的字符串拼接拼回一条 SQL。"""
    # 从 db.execSQL( 的括号后开始，这样第一个字符串的起始引号也在片段里，
    # 否则引号会从「结束引号」开始配对，整段错位
    start = src.index('db.execSQL("CREATE TABLE txn (') + len("db.execSQL(")
    end = src.index("CREATE INDEX idx_ts", start)
    seg = src[start:end]
    parts = re.findall(r'"((?:[^"\\]|\\.)*)"', seg)
    sql = "".join(parts)
    if not sql.rstrip().endswith(")"):
        raise SystemExit("建表语句没抓全：" + sql[-80:])
    return sql


def alter_columns(src):
    """抓 onUpgrade 里每个 oldVersion 段落给 txn 加了哪些列，按版本排序。"""
    out = []
    for m in re.finditer(r"if\s*\(oldVersion\s*<\s*(\d+)\)\s*\{(.*?)\n        \}", src, re.S):
        ver = int(m.group(1))
        body = m.group(2)
        for c in re.finditer(
                r"ALTER TABLE txn ADD COLUMN (\w+)\s+([A-Z][A-Z ]*)(.*?)\"", body):
            out.append((ver, c.group(1), (c.group(2) + c.group(3)).strip()))
    out.sort(key=lambda x: x[0])
    return out


def columns(conn, table="txn"):
    rows = conn.execute("PRAGMA table_info(%s)" % table).fetchall()
    return [(r[1], r[2]) for r in rows]


def scan_select_star():
    """找出所有 SELECT * FROM txn。

    一旦出现这种写法，列顺序就从「无所谓」变成「有所谓」了：
    升级上来的库 sig 在最后，新建的库 sig 在倒数第三，按位置取值就会串。
    """
    hits = []
    root = os.path.join(HERE, "..", "src", "com", "zoryo", "quietledger")
    for name in sorted(os.listdir(root)):
        if not name.endswith(".java"):
            continue
        path = os.path.join(root, name)
        with open(path, encoding="utf-8") as f:
            for i, line in enumerate(f, 1):
                if re.search(r"SELECT\s+\*\s+FROM\s+txn", line, re.I):
                    hits.append("%s:%d" % (name, i))
    return hits


def main():
    src = read_source()
    ver = db_ver(src)
    create = txn_create_sql(src)
    alters = alter_columns(src)

    print("源码里 DB_VER = %d，抓到 %d 条 ALTER" % (ver, len(alters)))
    for a in alters:
        print("   v%-2d + %-22s %s" % (a[0], a[1], a[2]))

    # ---- 1. 全新建库（onCreate）的终态 ----
    fresh = sqlite3.connect(":memory:")
    fresh.execute(create)
    want = [c[0] for c in columns(fresh)]
    print("\n=== 全新建库的列 ===")
    print("  " + ", ".join(want))

    # ---- 2. 从 v7 起逐版本升级 ----
    # v7 的列 = 终态列 减去 v8 及以后新增的列
    later = [a for a in alters if a[0] >= 8]
    later_names = [a[1] for a in later]
    v7_cols = [c for c in columns(fresh) if c[0] not in later_names]
    v7_sql = "CREATE TABLE txn (" + ", ".join(
        "%s %s" % (n, t) for n, t in v7_cols) + ")"

    print("\n=== 第 7 版的库（少 %d 列）===" % len(later_names))
    print("  " + ", ".join(n for n, _ in v7_cols))

    old = sqlite3.connect(":memory:")
    old.execute(v7_sql)
    old.execute("CREATE UNIQUE INDEX idx_sig ON txn(sig)")
    # 一笔正常消费 + 一笔已挂原账的退款，用来看迁移会不会碰坏它们
    old.execute("INSERT INTO txn(ts,cents,channel,merchant,category,kind,in_expense,refund_of,sig)"
                " VALUES(1000,1990,'微信','瑞幸咖啡','吃饭',0,1,0,'SIG-A')")
    old.execute("INSERT INTO txn(ts,cents,channel,merchant,category,kind,in_expense,refund_of,sig)"
                " VALUES(2000,500,'微信','瑞幸咖啡','吃饭',2,1,1,'SIG-B')")
    before = old.execute("SELECT COUNT(*) FROM txn").fetchone()[0]

    # 逐条执行和源码里一模一样的 ALTER。SQLite 的 ALTER 不能回滚，
    # 所以每加一列就检查一次——哪一版出问题能立刻指出来。
    for target, name, decl in alters:
        if target <= 7:
            continue
        try:
            old.execute("ALTER TABLE txn ADD COLUMN %s %s" % (name, decl))
        except sqlite3.OperationalError as e:
            print("  FAIL  v%d 加列 %s 时出错：%s" % (target, name, e))
            global fail
            fail += 1
            continue
        print("  OK    v%d 加列 %s" % (target, name))

    print("\n=== 升级后与全新建库对比 ===")
    got = [c[0] for c in columns(old)]
    # 比的是列集合，不是顺序：ALTER 只能往后追加，所以升级出来的表里 sig 排在
    # 新加的两列前面。这不影响正确性——代码里所有读取都用 COLS 显式列出列名，
    # 没有任何一处 SELECT *。下面单独验这一条。
    check("列集合完全一致", sorted(want), sorted(got))
    if want != got:
        print("  note  顺序不同（ALTER 只能追加），已知无害：")
        print("        全新建库 " + ", ".join(want))
        print("        升级得到 " + ", ".join(got))

    star = scan_select_star()
    check("没有任何一处 SELECT *（否则列顺序会变成 bug）", [], star)

    check("老数据一笔没少", before,
          old.execute("SELECT COUNT(*) FROM txn").fetchone()[0])
    check("退款仍指向原账",
          1, old.execute("SELECT refund_of FROM txn WHERE sig='SIG-B'").fetchone()[0])
    check("商户名没被迁移改动",
          "瑞幸咖啡", old.execute("SELECT merchant FROM txn WHERE sig='SIG-A'").fetchone()[0])

    # ---- 3. 新列默认值 ----
    print("\n=== 新列的默认值 ===")
    for name in later_names:
        v = old.execute("SELECT %s FROM txn WHERE sig='SIG-A'" % name).fetchone()[0]
        check("%s 老数据默认 0（自动解析）" % name, 0, v)

    # ---- 4. 唯一索引还在不在 ----
    print("\n=== 迁移后的唯一索引 ===")
    try:
        old.execute("INSERT INTO txn(ts,cents,sig) VALUES(3,1,'SIG-A')")
        print("  FAIL  重复 sig 竟然插进去了，去重会失效")
        fail += 1
    except sqlite3.IntegrityError:
        print("  OK    重复 sig 被挡住")

    # ---- 5. 升级后再插一笔，新列有正确默认值 ----
    old.execute("INSERT INTO txn(ts,cents,channel,merchant,category,sig) VALUES(3000,800,'支付宝','沙县小吃','吃饭','SIG-C')")
    row = old.execute("SELECT merchant_src, category_src FROM txn WHERE sig='SIG-C'").fetchone()
    check("新写入的行来源默认 (0,0)", (0, 0), row)

    # ---- 6. 固定支出的分组键（v12 起有 mkey，v13 起改为 HMAC）----
    # 踩过两次坑，一次是拿密文当键（同一商户每条密文都不同，永远凑不够三个月），
    # 一次是拿明文商户名当键（等于把 merchant 那列的 AES 加密绕开）。
    # 现在钉死在这套约定上：键是 HMAC 输出，不是明文也不是裸哈希。
    CRYPTO = os.path.join(HERE, "..", "src", "com", "zoryo", "quietledger", "Crypto.java")
    with open(CRYPTO, encoding="utf-8") as f:
        crypto_src = f.read()

    print("\n=== 固定支出的分组键（v13：HMAC）===")
    check("fixed 表仍有 mkey 列且非空", True, "mkey TEXT NOT NULL" in src)
    check("唯一索引建在 (mkey, cents) 上", True,
          re.search(r"idx_fixed_key\s+ON\s+fixed\(mkey,\s*cents\)", src) is not None)
    check("扫描前先解密商户名（拿明文去算 HMAC）", True,
          re.search(r"String m = Crypto\.decrypt\(c\.getString\(0\)\)", src) is not None)
    check("展示前也解密（fixed 只落密文）", True,
          re.search(r"new Fixed\(c\.getLong\(0\), Crypto\.decrypt\(c\.getString\(1\)\)", src) is not None)

    # 反例：这两个写法任何一个回来，都说明隐私又漏了
    check("不再把明文商户名写进 mkey", False, 'v.put("mkey", a.merchant)' in src)
    check("mkey 由 Crypto.mkey() 生成", True,
          re.search(r'v\.put\("mkey",\s*mk\)', src) is not None)
    check("幽灵判定也走 HMAC（和写入的键同源）", True,
          re.search(r'for \(Acc a : map\.values\(\)\) \{\s*String mk = Crypto\.mkey\(a\.merchant\);\s*if \(mk != null\) alive\.add', src) is not None)

    print("\n=== 分组键的算法约定 ===")
    check("用的是 HmacSHA256", True, 'Mac.getInstance("HmacSHA256")' in crypto_src)
    check("密钥走 Keystore，用途只有签名", True,
          "KEY_ALGORITHM_HMAC_SHA256" in crypto_src
          and "KeyProperties.PURPOSE_SIGN" in crypto_src)
    check("mkey 路径里没有裸哈希（MessageDigest 不该出现）", False,
          "MessageDigest" in crypto_src)
    check("密钥别名和加密密钥分开", True,
          'MKEY_ALIAS = "quiet_ledger_mkey_v1"' in crypto_src)
    check("输出是十六进制而不是原文", True,
          re.search(r"static String hex\(byte\[\] b\)", crypto_src) is not None)
    check("商户名先归一化再算", True,
          re.search(r'replaceAll\("\\\\s\+", " "\)', crypto_src) is not None)

    print("\n=== 不支持时的降级 ===")
    check("算不出键就直接放弃扫描，不回退存明文", True,
          re.search(r'if \(Crypto\.mkey\("probe"\) == null\) return 0;', src) is not None)

    print("\n=== 表的生命周期 ===")
    check("v13 升级时丢弃旧 fixed 重建", True,
          re.search(r"if \(oldVersion < 13\) \{.*?DROP TABLE IF EXISTS fixed", src, re.S) is not None)
    check("清空所有记录时一并清 fixed", True,
          re.search(r'public void clearAll\(\).*?db\.delete\("fixed"', src, re.S) is not None)
    check("恢复备份时一并清 fixed", True,
          re.search(r'public void replaceAll.*?db\.delete\("fixed"', src, re.S) is not None)

    print("\n" + ("ALL PASS" if fail == 0 else "%d FAILED" % fail))
    return 1 if fail else 0


if __name__ == "__main__":
    sys.exit(main())