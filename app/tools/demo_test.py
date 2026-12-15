"""示例识别判据的回归测试。

踩过的两个坑都写在这里：
1. 旧版示例改过金额（中国移动一度 50.00，后来 58.00），拿金额当条件是漏删除的根源
2. 恢复备份不恢复 sig，用户从旧手机带过来的真实账全是空 sig。
   早先「sig 为空 + 商户金额命中清单」的判据会把它们当示例删掉。
所以判据最终改成：sig 为空 且 只被通知见过（不多不少一条 notification 来源），
再用商户名清单兜一层。
"""
import os
import re
import sqlite3
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "src", "com", "zoryo", "quietledger", "Ledger.java")
fail = 0


def check(name, want, got):
    global fail
    ok = want == got
    print(("  OK   " if ok else "  FAIL ") + name + " = " + repr(got))
    if not ok:
        print("         期望 " + repr(want))
        fail += 1


def build():
    db = sqlite3.connect(":memory:")
    db.execute("CREATE TABLE txn (_id INTEGER PRIMARY KEY AUTOINCREMENT, ts INTEGER,"
               " cents INTEGER, channel TEXT, merchant TEXT, category TEXT,"
               " kind INTEGER, sig TEXT)")
    db.execute("CREATE TABLE transaction_sources (_id INTEGER PRIMARY KEY AUTOINCREMENT,"
               " txn_id INTEGER, source TEXT, batch_id INTEGER, order_no TEXT, seen_at INTEGER)")

    def add(ts, cents, merchant, sig, sources):
        cur = db.execute("INSERT INTO txn(ts,cents,channel,merchant,category,kind,sig)"
                         " VALUES(?,?,'微信',?,'吃饭',0,?)", (ts, cents, merchant, sig))
        for s in sources:
            db.execute("INSERT INTO transaction_sources(txn_id,source,seen_at) VALUES(?,?,?)",
                       (cur.lastrowid, s, ts))
        return cur.lastrowid

    ids = {}
    # 真通知：带指纹
    ids["通知真账"] = add(1000, 5000, "中国移动", "a1b2c3", ["notification"])
    ids["通知+账单"] = add(2000, 12900, "淘宝", "d4e5f6", ["notification", "bill"])
    # 恢复备份：不带指纹，来源 restored
    ids["恢复的真账"] = add(3000, 5000, "中国移动", None, ["restored"])
    # 手记：不带指纹，来源 manual
    ids["手记"] = add(4000, 12900, "淘宝", None, ["manual"])
    # 旧版示例：不带指纹，来源只有 notification（走 add() 插进来）
    ids["旧示例50元"] = add(5000, 5000, "中国移动", None, ["notification"])
    ids["旧示例58元"] = add(6000, 5800, "中国移动", None, ["notification"])
    # 新版示例：带 demo- 前缀
    ids["新示例"] = add(7000, 2500, "爱奇艺会员", "demo-20", ["notification"])
    return db, ids


QUERY = """SELECT t._id, t.merchant FROM txn t
WHERE t.sig LIKE 'demo-%'
   OR (t.sig IS NULL
       AND EXISTS (SELECT 1 FROM transaction_sources s
                   WHERE s.txn_id=t._id AND s.source='notification')
       AND NOT EXISTS (SELECT 1 FROM transaction_sources s
                       WHERE s.txn_id=t._id AND s.source<>'notification'))"""

NAMES = {"瑞幸咖啡", "美团外卖", "蜜雪冰城", "郑州地铁", "滴滴出行", "校园超市",
         "淘宝", "京东", "奥斯卡影城", "张仲景大药房", "当当图书", "海底捞",
         "房租", "中国移动", "爱奇艺会员"}


def hits(db):
    out = set()
    for _id, name in db.execute(QUERY):
        if name in NAMES:
            out.add(_id)
    return out


def main():
    db, ids = build()
    got = hits(db)

    print("=== 该删的 ===")
    check("旧示例 50 元（旧版 seed 的金额）", True, ids["旧示例50元"] in got)
    check("旧示例 58 元（新版 seed 的金额）", True, ids["旧示例58元"] in got)
    check("新示例（demo- 前缀）", True, ids["新示例"] in got)

    print("\n=== 不该删的 ===")
    check("带指纹的真实通知", False, ids["通知真账"] in got)
    check("通知 + 账单两条来源", False, ids["通知+账单"] in got)
    check("恢复备份的真账（空 sig，restored 来源）", False, ids["恢复的真账"] in got)
    check("手记（空 sig，manual 来源）", False, ids["手记"] in got)

    print("\n=== 清单约束 ===")
    db.execute("INSERT INTO txn(ts,cents,channel,merchant,category,kind,sig)"
               " VALUES(8000,100,'微信','楼下打印店','其他',0,NULL)")
    db.execute("INSERT INTO transaction_sources(txn_id,source,seen_at)"
               " VALUES((SELECT MAX(_id) FROM txn),'notification',8000)")
    extra = [i for i, n in db.execute(QUERY) if n == "楼下打印店"]
    check("清单外的空指纹账：SQL 会捞到", [8], extra)
    check("清单外的空指纹账：最终不当作示例", False, 8 in hits(db))

    print("\n" + ("ALL PASS" if fail == 0 else "%d FAILED" % fail))
    return 1 if fail else 0


if __name__ == "__main__":
    sys.exit(main())