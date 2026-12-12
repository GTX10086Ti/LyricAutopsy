# UI 改进验收记录

2026-12-12 在 Windows 和 MuMu Android 15 上验收，规划基线为 `ed4f972`。MuMuManager 报告实例 0 的端口为 `127.0.0.1:16384`。通过启动 ID 确认 `emulator-5554` 指向同一实例。

## 自动化结果

| 检查 | 规划基线 | 本次 |
| --- | ---: | ---: |
| JVM 测试 | 748 | 763 通过，新增 15，跳过 0 |
| 设备测试 | 374 | 428 通过，新增 54，跳过 0 |
| Lint 错误 | 0 | 0 |
| Lint 警告 | 17 | 23 |

Debug Kotlin 编译和 Release 组装通过。使用 Build Tools 35.0.0 的 `aapt dump permissions` 检查未签名 Release APK，仅有应用自身的 `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`，无 `INTERNET`。

Lint 警告包括 11 项 Modifier 参数位置、9 项依赖版本提示，以及 DataExtractionRules、MissingApplicationIcon 和 RedundantLabel 各 1 项。Release 编译另提示系统状态栏和导航栏颜色 API 已弃用。

`MainActivityTest` 与 `TrackDetailReachabilityShellTest` 使用真实 Activity/Hilt 外壳，在 1.0× 和 1.3× 下检查导入、搜索结果与空态、复习评定与下一词、数据面板、逐句列表尾部与播放控件、词条列表和原句。通过 `wm size` 固定视窗，导入、搜索和复习用 360×640 像素，歌曲详情和数据面板用 720×1280 像素。全量设备套件同时覆盖整库迁移、互操作格式及双歌曲范围隔离。

## MuMu 走查

- 深色模式下，从系统文件选择器的内部存储 Download 目录选择 26 秒 WAV。先选无时间戳的 LRC，确认错误后重新选择有效的七句歌词。摘要显示「潮のあと UI検証」和「夜岸」。确认日语后保存，成功页可以打开歌曲或继续导入。
- 播放时按时间戳切换歌词。手动选到第一句后跟随关闭，拖到 15 秒仍保留第一句。恢复跟随后定位到对应原句并可暂停。切换词条模式，展开词条核对原句和高亮。背词时检查进度、释义来源、返回确认与放弃。搜索 UI 命中歌曲，数据面板能展开整库备份。
- 浅色模式下复测坏歌词重选至有效摘要，避免重复保存。检查库卡、搜索无结果建议、清空后命中并打开歌曲、播放、词条列表和三项歌曲菜单。将模糊改判为忘记后按下一词，进度从 1/6 变为 2/6。
- 不含音频的整库预览显示 1 首歌、6 个词条、0 个音频。手动检查到迁移包选择入口，实际写入、冲突、回滚及互操作由隔离的设备契约测试覆盖。
- 在 MuMu 关闭 Wi-Fi 和移动数据，ADB 暂时断开。使用 MuMu CLI 确认打开歌曲前后均为 `Active default network: none`，从本机库打开歌曲，播放到 00:03 时已经跟到第二句。验收后恢复 Wi-Fi、移动数据、飞行模式关闭、深色模式、原始 900×1600 像素和 1.0× 字体。
- 本机的“下载”快捷入口提供的 WAV 授权可能无法持久化。已验证从内部存储的 Download 文件夹选择同一文件可恢复。失败提示不再显示 URI、UID 或系统异常。歌词选择器保留文本主类型并补充 LRC 和通用二进制 MIME 候选，选中后仍须通过内容解析。

## 代码审查后的复验

最终统计包含审查后的回归用例，覆盖复习跳转原句再返回、窄屏多词条退出、导入途中重新关联其他歌曲、语言门槛单次提示和试听期间的整曲进度。MuMu 曾在中途因 system_server 崩溃而中断，恢复后从头运行全部 428 项通过。

## 重跑

```powershell
$env:JAVA_HOME='C:/LAENV/jdk-17'
$env:ANDROID_HOME='C:/LAENV/android-sdk'
$env:GRADLE_USER_HOME='C:/LAENV/gradle'
$env:ANDROID_SERIAL='127.0.0.1:16384'
& "$env:ANDROID_HOME/platform-tools/adb.exe" connect $env:ANDROID_SERIAL
.\gradlew.bat :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug :app:assembleRelease
.\gradlew.bat :app:connectedDebugAndroidTest
& "$env:ANDROID_HOME/build-tools/35.0.0/aapt.exe" dump permissions app/build/outputs/apk/release/app-release-unsigned.apk
```
