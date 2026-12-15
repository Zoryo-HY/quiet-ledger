#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
备份恢复的字段契约检查（不编译、不连手机）。

Backup.java 依赖 Android 的 org.json 和 Keystore，桌面上跑不起来整体流程。
但备份最容易出的事故不是加密，而是**字段对不上**：

  写出时加了 "cs"，读入时忘了 optInt("cs")  → 恢复后字段悄悄退回默认值
  optInt("ms") 没写默认值                    → 老备份缺这个键，恢复直接崩

这两类都能静态查出来，而且比真机跑一遍更快、更稳。真机要验的是另外几件事
（口令错时原库不动、恢复中途失败不留半成品），那些只能靠人。

检查四项：
  1. 写出的每个键，读入端都有对应分支
  2. 读入端每个取值都带默认值（老备份兼容）
  3. 关键业务字段双向都在：refund_of / merchant_src / category_src
  4. 恢复写库在事务里（中途失败要能整体退掉）
"""

import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
SRC = os.path.join(HERE, "..", "src", "com", "zoryo", "quietledger")

fail = 0


def check(label, expect, actual):
    global fail
    ok = expect == actual
    print(("  OK   " if ok else "  FAIL ") + label + " = " + str(actual))
    if not ok:
        print("         期望 " + str(expect))
        fail += 1
    return ok


def read(name):
    with open(os.path.join(SRC, name), encoding="utf-8") as f:
        return f.read()


def main():
    backup = read("Backup.java")

    # ---- 1. 写出的键 ----
    written = sorted(set(re.findall(r'o\.put\("([a-zA-Z_]+)"', backup)))
    print("=== 备份里写出的字段 ===")
    print("  " + ", ".join(written))

    # ---- 2. 读入的键，以及有没有默认值 ----
    # optXxx("key", default...) / optJSON 之类带默认值的才算安全
    reads = re.findall(r'o\.opt(\w+)\("([a-zA-Z_]+)"(\s*,\s*[^)]*)?\)', backup)
    read_keys = sorted(set(r[1] for r in reads))
    no_default = sorted(set(
        r[1] for r in reads
        if not r[2].strip() and r[0] not in ("JSONArray", "JSONObject")))
    print("\n=== 恢复时读入的字段 ===")
    print("  " + ", ".join(read_keys))

    print("\n=== 字段对应关系 ===")
    missing = [k for k in written if k not in read_keys]
    check("写出的字段全都能读回来", [], missing)

    # 金额和交易时间没有默认值是**故意的**：这两个缺了说明备份文件本身坏了，
    # 悄悄给个 0 比报错更坏（会恢复出一堆 0 元的账）。所以只要求它俩之外的都带默认值。
    REQUIRED = {"t", "c"}
    no_default = sorted(set(
        r[1] for r in reads
        if not r[2].strip() and r[0] not in ("JSONArray", "JSONObject")))
    optional_missing = [k for k in no_default if k not in REQUIRED]
    check("可选字段都带默认值（老备份要能恢复）", [], optional_missing)
    check("必填字段正好是不给默认值的那两个", sorted(REQUIRED), no_default)

    # ---- 3. 关键业务字段 ----
    print("\n=== 关键字段 ===")
    for k, why in (("r", "退款指向的原账 refund_of"),
                   ("ms", "商户名来源 merchant_src"),
                   ("cs", "分类来源 category_src"),
                   ("i", "记录 id（退款的 refund_of 靠它翻译）")):
        both = k in written and k in read_keys
        check("%-3s 双向都在（%s）" % (k, why), True, both)

    # ---- 4. 恢复写库在事务里 ----
    print("\n=== 恢复过程的安全性 ===")
    ledger = read("Ledger.java")
    body = ledger[ledger.index("public void replaceAll"):]
    body = body[:body.index("\n    }") + 6]

    # 关键顺序：先开事务，再删旧数据；成功标记放在最后；endTransaction 在 finally 里。
    # 这样中途抛异常时不会留下「删了一半、插了一半」的库。
    check("先开事务再删旧数据", True,
          body.index("beginTransaction") < body.index('delete("txn"'))
    check("成功标记在最后一句", True,
          body.rindex("setTransactionSuccessful") > body.rindex('insertWithOnConflict'))
    check("endTransaction 在 finally 里（异常也能退事务）", True,
          "finally" in body and body.index("finally") < body.index("endTransaction"))
    check("没有显式 rollback（有它会和 finally 里的 endTransaction 冲突）", False,
          "rollback" in body.lower())

    print("\n" + ("ALL PASS" if fail == 0 else "%d FAILED" % fail))
    return 1 if fail else 0


if __name__ == "__main__":
    sys.exit(main())