"""把 d8 生成的 classes.dex 塞进 aapt2 产出的 apk 里。

aapt2 只会打包资源，dex 需要单独合并；Windows 上没有 zip 命令，
所以用 Python 标准库做，改完还要把压缩方式统一成 STORED 之外的 deflate。
"""
import shutil
import sys
import zipfile

src_apk, dex_path, out_apk = sys.argv[1], sys.argv[2], sys.argv[3]

with zipfile.ZipFile(src_apk) as zin:
    names = set(zin.namelist())
    if "classes.dex" in names:
        raise SystemExit("apk 里已经有 classes.dex")

shutil.copyfile(src_apk, out_apk)
with zipfile.ZipFile(out_apk, "a", zipfile.ZIP_DEFLATED) as z:
    z.write(dex_path, "classes.dex")

print("merged ->", out_apk)