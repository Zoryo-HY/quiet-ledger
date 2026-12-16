# 开发者备忘

这份文件是给「下次打开这个项目的人（或者下次打开这个项目的我自己）」看的：环境在哪、命令是什么、哪些坑已经踩过了。产品层面的东西看 `README.md`，问题清单看 `ISSUES.md`。

---

## 一、环境

| 东西 | 路径 |
|---|---|
| 仓库根 | `C:\Users\24644\Doubao\chats\2026-12-14\new-chat` |
| 安卓工程 | `<根>\app` |
| JDK | `C:\Users\24644\AndroidDev\jdk\jdk-17.0.21.1+2` |
| build-tools | `C:\Users\24644\AndroidDev\sdk\build-tools\34.0.0` |
| 平台 | `C:\Users\24644\AndroidDev\sdk\platforms\android-34` |
| adb | `C:\Users\24644\AndroidDev\sdk\platform-tools\adb.exe`（**记全路径，别指望 PATH**） |
| 模拟器 | `C:\Users\24644\AndroidDev\sdk\emulator\emulator.exe` |
| 签名 | `app\keystore\quietledger.jks`，alias / storepass / keypass 全是 `quietledger` |
| 证书指纹 | `SHA-256 = e17e0c1b2ecbc8652be62fd6a456857a8661c2f8bd3defae21b592385923cc26` |

包名 `com.zoryo.quietledger`，minSdk 26 / targetSdk 34 / compileSdk 34。纯 Java + SQLite，零第三方依赖，不引 androidx，不用 Gradle。

---

## 二、日常命令

PowerShell 下跑，第一句先 `[Console]::OutputEncoding=[System.Text.Encoding]::UTF8`，否则中文全乱码。

**编译**

```powershell
Set-Location "C:\Users\24644\Doubao\chats\2026-12-14\new-chat\app"
pwsh -NoProfile -ExecutionPolicy Bypass -File ".\build.ps1" -Ver 1.9.5 -Code 19061
```

`-Code` 必须严格大于 `dist\version-code.txt` 里记的数（当前 19051）。`build.ps1` 会自动兜一层单调保护：推算出来的号不够大就自动上顶，但显式传入的号以传入为准。

**发版**（build → commit → push → tag → 建 Release，一步到底）

```powershell
Set-Location "C:\Users\24644\Doubao\chats\2026-12-14\new-chat"
pwsh -NoProfile -ExecutionPolicy Bypass -File ".\release.ps1" -Ver 1.9.5 -Code 19061 -Notes "..."
```

发版前必须先在 `更新日志.md` 里写好 `### v1.9.5` 段，脚本会检查，没有就拒绝发。

**测试**

```powershell
pwsh -NoProfile -ExecutionPolicy Bypass -File ".\app\tools\ql.ps1" test
```

四套断言：通知 91 / 账单 100 / 迁移 28 / 备份 12，另有 `demo_test.py` 9 条。全过才算完。

---

## 三、模拟器

AVD 名叫 `ql34`（pixel_6 / Android 14 / google_apis / x86_64 / 1080×2400 / density 420），家在 `C:\Users\24644\.android\avd\ql34.avd`。

**启动**——`-gpu host` 是必须的，换成 swiftshader 之后截图恒为 0 字节：

```powershell
Start-Process -FilePath "C:\Users\24644\AndroidDev\sdk\emulator\emulator.exe" `
  -ArgumentList "-avd","ql34","-no-boot-anim","-no-snapshot","-gpu","host","-no-audio","-port","5554"
```

**截图**——必须套一层 `cmd /c`，PowerShell 直接重定向会把二进制写坏：

```powershell
cmd /c "`"C:\Users\24644\AndroidDev\sdk\platform-tools\adb.exe`" -s emulator-5554 exec-out screencap -p > out.png"
```

**点哪里**——**永远用 `uiautomator dump` 的真实 bounds 算，不要盯着截图估坐标。** 截图在对话里是缩放的（1080×2400 的图显示成 900×2000），照着眼睛估的点必然点空，白折腾好几轮。

```powershell
& $adb -s emulator-5554 shell uiautomator dump /sdcard/t.xml
$xml = & $adb -s emulator-5554 shell cat /sdcard/t.xml
$m = [regex]::Match($xml, 'text="保存"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
$cx = ([int]$m.Groups[1].Value + [int]$m.Groups[3].Value) / 2
$cy = ([int]$m.Groups[2].Value + [int]$m.Groups[4].Value) / 2
& $adb -s emulator-5554 shell input tap $cx $cy
```

**长按**：`input swipe x y x y 900`（同一个点按下拖 900ms）。

**拉应用私有库**——`adb pull /sdcard/q.db` 那条路会得到 0 字节，必须走 exec-out；而且 `run-as` 只对 `android:debuggable="true"` 的包有效，临时打一个可调试包，用完记得把 manifest 改回去重打正式包：

```powershell
cmd /c "`"C:\Users\24644\AndroidDev\sdk\platform-tools\adb.exe`" -s emulator-5554 exec-out run-as com.zoryo.quietledger cat databases/q.db > q.db"
```

**键盘挡住底部按钮**：先 `input keyevent 4` 收起，再点。

---

## 四、踩过的坑

**`adb shell input text` 不支持中文。** 只吃 ASCII。想测中文输入（比如搜索关键词「咖啡」）只有三条路：改数据、给 Activity 加 Intent 初值、或者先把那条数据改成英文再搜。

**`AlertDialog` 别同时用 `setMessage` 和 `setItems`。** 两个控件在内部抢同一份高度，下面的列表会被压成零高度——节点在视图树里直接不存在，点也点不到，日志不报任何异常。v1.9.4 之前的长按编辑面板就是这么废掉的，一直没人发现。要「上面一段说明 + 下面几行按钮」，自己 `LinearLayout` 画一列挂 `setView`。

**versionCode 会回落。** `build.ps1` 的公式是 `major*10000 + minor*1000 + patch`，1.9.2 推成 19002，比线上 1.9.1 的 19011 还小，装不上。现在靠 `dist\version-code.txt` 记已发出的最大号来挡。

**HMAC 分组键必须重启验证。** `fixed.mkey` 若是每次启动算出不同的值，幽灵清理会把识别结果一轮清一遍，表现为「固定支出时有时无」，极难排查。改这块之后一定要杀进程重启，比对前后 mkey 是否逐字节相同。

**模拟器没有外网。** Chrome 报 No internet，但 `api.github.com` 通。所以应用内更新的「下载成功」这条路径在模拟器上验不了。

**模拟器验不了通知解析。** `cmd notification post` 发出来的包名是 `com.android.shell`，被 `Notify.channelOf()` 过滤掉了。真机样本只能靠用户发。

---

## 五、界面坐标（模拟器 1080×2400）

都会随布局改，仅供参考，实际一律以 bounds 为准：

- 首页底部 tab：账目 (180,2264)、分析 (540,2264)、设置 (900,2264)
- 首页右上：搜索 (873,233)、设置 (985,233)
- 设置页滚到底：插示例 (540,1234)、删示例 (540,1353)、清空 (540,1472)

---

## 六、收尾规矩（别忘）

**仓库根目录的 `工作汇报.md` 是活文档。** 每次发版、或出现值得记的转折（架构改动、重大问题与修复、能力边界变化），都要：

1. 更新 `工作汇报.md` 对应章节，在顶部的修订表里加一行
2. `更新日志.md` 同步写 `### v<版本>` 段（发版脚本会检查这个）
3. commit + `git push origin main`，别只留在本地

理由：用户会在电脑上直接翻仓库，找不到就等于没写。