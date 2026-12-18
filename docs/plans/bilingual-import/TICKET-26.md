# Ticket 26 · MuMu 验收与问题复查

修复前基线 0529b5e，应用与 81a36b4 相同。MuMu V2241A，Android 15 / API 35，127.0.0.1:16384，900×1600，320 dpi，深色，字体 1.0。按用户指定范围，无法实测的项目留档，用户已确认验收通过。S2-09 和 S2-10 的修复提交为 e0da3c5，两个场景均已在 MuMu 复测并更新截图。

本机打开 `C:\code\LA_screenshot\ticket-26\index.html`，按编号查看原图与尺寸变体。图片不入库。36 个编号沿用历史证据（包含 320 dp、浅深色、1.3 倍字体），另有 2 张历史弹窗、15 张本轮 Android 测试图和 1 张系统选择器。54 个编号有图，不代表每个尺寸、转场或完整连续流程均实测。

## 分镜与复查位置

| 分镜 | 已观察或断言 | 出现问题时复查 |
| --- | --- | --- |
| S1.01–10 | 入口、路由、临时授权、取消、格式错误、回退、返回和核对。S1.04 使用测试回调保留草稿 | 从曲库打开选择器，取消后检查已选歌词与偏好，重启再核对 |
| S2.01–13 | 七种规则、错误、语言确认和保存。09/10 用 existing-2 切换 exactLyrics 真/假展示选择。按用户反馈将四个操作改为等宽单列，取消置底。修复后在 MuMu 重跑两个场景，按钮边界与启用条件均通过，图库已换成最新弹窗截图 | 用同一 LRC 对照首次导入、添加和重解析的行数、重复时间戳、偏移和行内标记。未逐项重走全部组合 |
| S3.01–06 | 原文、隐藏、揭示、语境与练习历史截图 | 切换译文显隐，检查词条与练习只取原文 |
| S4.01–10 | 菜单、版本、改名、重解析、缺源、重复提示、删除、切换、添加。08 为局部图 | 切换 A→B→A，检查播放和练习停止、同键不同语法不串版。键盘展开后检查确认按钮和返回层级 |
| S5.01–07 | 02 由 adb 独立拉起系统选择器；03 拒绝关联；04 为局部图；05/06 用 remember 7.945–8.625 秒和 4 秒音源检查越界与恢复；07 为失效后重新关联 | 用两条可播放录音另测正常更换，检查旧播放停止、波形更新、片段时间不变。Ticket 25 的 700 ms 重播由用户确认听到 |
| S6.01–08 | 01 为现有片段列表，未证明跨版历史；02 编辑笔记；03/04 回忆与空语境；05/06 写入失败与取消；07/08 用 track-a 和模拟控制器展示冲突与完成 | 恢复页测试容器深色下文字对比度低，先在应用主题内核对文字和状态栏。用 v1/v2 分别在空库和已有库重复合并与替换，检查 UUID、断链、孤立片段、晚期失败后重开原库 |

## 环境限制与定位

- 两种 audio/* 意图均只解析到 DocumentsUI。带第三方文档提供方时，用 OPEN_DOCUMENT 和 GET_CONTENT 各选一次，撤销授权后重启。确认不可用时仍能阅读、编辑和复习，重新关联后可播放。记录提供方、授权标志和异常，避免记录私人 URI。
- 当前无读屏服务。具备 TalkBack 时检查焦点顺序、当前版本、错误播报和固定按钮。窄屏、大字体下展开键盘并返回，检查系统栏遮挡。现有图不覆盖每帧全部组合。
- 本轮为分段测试。若跨流程出现问题，从首次导入开始连续操作到重启复习，记录首次偏离的分镜、版本和片段 ID。截图仅保存在本机。

## 重跑

首轮截图时临时插入 UiAutomation.takeScreenshot，已撤回。首次 10 项中重复版本对话框系统返回发生一次 RootViewWithoutFocusException，复跑该用例及两个变体 3/3 通过。恢复原始源码重建后原有 10 项全部通过。以下命令另含新增的不同歌词场景。复现时先检查当前焦点窗口及弹窗是否已可交互。

```powershell
$env:ANDROID_SERIAL='127.0.0.1:16384'
.\docs\plans\bilingual-import\verify-migration.ps1
.\gradlew.bat :app:lintDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest :app:assembleDebug
adb install -r -t app/build/outputs/apk/debug/app-debug.apk
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -e class "com.lyricautopsy.app.audioimport.ImportRouteFlowTest#cancelledFailedAndOutOfOrderResultsKeepDraftPreviewAndPreference,com.lyricautopsy.app.audioimport.AudioImportUiTest#rejectedRelinkShowsFailureReasonInsteadOfSuccessMessage,com.lyricautopsy.app.audioimport.AudioImportUiTest#duplicateReviewShowsChoicesAndOpensSelectedSong,com.lyricautopsy.app.audioimport.AudioImportUiTest#differentLyricsOfferAlignedActionsAndAllowAddingVersion,com.lyricautopsy.app.library.LyricVersionAddFlowUiDeviceTest#exactMatchOffersStoredVersionAndActivatesOnlyAfterChoice,com.lyricautopsy.app.library.LyricVersionManagementUiDeviceTest#listsVersionsWithCheckOutlineCurrentMetadataAndSwitchesByRowTap,com.lyricautopsy.app.library.PracticeClipUiDeviceTest#shorterReplacementExplainsOutOfBoundsClipAndRestoreMakesItPlayableAgain,com.lyricautopsy.app.library.UserContentCardUiTest#savingANoteThroughTheCardReachesTheRepository,com.lyricautopsy.app.library.Ticket24DetailRelinkDeviceTest#unavailableSongDetailsRelinksDirectlyToReadableTemporaryAudio,com.lyricautopsy.app.review.ReviewContinuityUiTest#clueFreeRecallEmptyRevealAndReturningExampleUseOnlyActiveContext,com.lyricautopsy.app.migration.MigrationImportUiDeviceTest#previewShowsConflictsAndRelinkStateBeforeMergeOrReplace" com.lyricautopsy.app.test/com.lyricautopsy.app.LyricAutopsyTestRunner
```

SQLite 12 项通过，JVM XML 1,177 项通过。全量设备历史记录见 RUNBOOK（815 通过，3 个跳过项另走重启流程），本轮未重跑全部设备测试。
