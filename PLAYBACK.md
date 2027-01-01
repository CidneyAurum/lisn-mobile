# 聆 LISN · Android 播放维护说明

适用于 v0.2.10 音源与播放修复版，versionCode 12。

## 操作与行为

- 首页优先显示最近一首。音乐库包含最近播放、收藏、歌单、本地音乐和下载管理。设置与音源中心放在“我的”。
- 点播放条打开全屏页。手势或标签都能切换封面、歌词、队列。播放进度在拖动结束时提交，切音质沿用原位置和播放意图。
- 本地音乐支持 MP3 和 FLAC。Android 10 起从系统媒体库的 Music/LISN 目录读取已经写完的条目。Android 8 和 9 从应用外部音乐目录读取。媒体库未完成扫描时可稍后刷新。旧歌单文本可以直接导入。
- 首次冷启动的点歌在控制器连接后发送，连续点播采用最新选择。手动锁定与自动选择在设置、音源中心和后台服务保持一致。连续失败保留当前曲和队列。关闭“播放故障恢复”后可单路尝试。
- 新版缩小日志范围，历史日志和配置可能含私人信息，请勿直接对外发送。
- 从歌单列表或详情页都能打开导入框。导入成功会新建歌单并回到列表，不覆盖原歌单。格式错误时可在原输入框修正。播放器跳过本地曲目的在线封面补全。

## 在线来源

“我的 → 音源中心”可启用五平台插件和 LX 扩展。其他平台在“插件管理”中单独启用。只选择可信的第三方脚本，服务器可能受账号、曲目授权和地区限制。接口注册、接口检测和实际播放分开记录。

- 清单在 `app/src/main/assets/musicfree-subscription.json` 和 `lx-catalog.json`，不包含插件脚本或任何账号信息。下载与缓存都需匹配已核对摘要。摘要只能验证内容一致，不能证明服务安全或有权播放。
- [已停服归档](https://github.com/pdone/lx-music-source/blob/main/archive/README.md)及[安全下架](https://github.com/pdone/lx-music-source/commit/07dca9589e)的预设不在产品列表中。历史设置若锁定了这些预设，自动恢复选源。其他手动锁定不受影响。
- 全豆要 9.3 的已知原文件在启用并允许自动检查时可升级到已验证的 9.7，支持回退。不重新启用已禁用的项。
- 旧歌单缺少原插件的私有条目时，仅在本平台回查。核对标题、歌手、曲目编号和时长。不能确认同曲时跳过。首包过慢会准备备用地址，暂停或切歌即取消。只有确认媒体后才放行播放器音量。
- 设备验证可以另传 `-PluginFolder`。测试脚本只在指定隔离调试设备上把摘要一致的公开脚本放入测试缓存。Fish 和豆包定制在本轮安卓检查中不能稳定完成初始化，保留在 Windows 版。

## 账号过期响应

线上候选以实际响应为准。`CheckedAudioSource` 在同一连接上检查文件名、响应类型和总长度。已识别的 101,273 字节提示文件会直接拒绝。其余候选在真实时长到达时再判断，目录标注至少 30 秒、实际不超过 15 秒且不足标注的四分之一才算显著错配。真实短曲、缺少时长的普通短音和本地文件均不能仅因时长而被拦截。

确认提示后，当前点歌排除该来源的全部音质及同一地址。自动模式按同曲信息换候选，锁定时等待用户切回自动。五分钟内，自动模式会把近期发过提示音的来源排在其他可用候选后面。提示音不算成功播放。新类型提示若缺乏已知响应特征，仍可能需要增加识别依据。

## 实现

`player/PlaybackService.kt` 是唯一的播放器所有者，使用 Media3 的 DefaultDataSource 分发 Content、File 和 HTTP 请求。实际点歌通过 PlayerClient 发给 MediaSession。Play、Pause 与队列修改回到播放器所在主线程。

同一轮主线程消息内只发送最后一次点歌。切换网络曲目期间，`ResolvingMediaSource` 先提供新曲信息并保持缓冲状态，地址返回后替换成可读媒体。等待期间不生成音频。该实现依赖 [Media3 1.5.1 的延迟准备逻辑](https://github.com/androidx/media/blob/1.5.1/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/source/MaskingMediaSource.java#L103-L121)。升级 Media3 时应重跑快速切歌、暂停、停止、切源和后台播放。

在 API 35 测试中，快速切歌或错误重试后曾出现 SystemUI 迟到的 STOP，播放器会在准备新曲时返回空闲。现在保持同一个会话，正在播放时合并缓冲期的重复通知。队列还在且刚进入空闲时，允许下一次点歌在 2.5 秒内沿用原通知。这段延迟只影响通知移除，停止命令立刻执行。实际发布仍使用 [Media3 通知管理](https://github.com/androidx/media/blob/1.5.1/libraries/session/src/main/java/androidx/media3/session/MediaNotificationManager.java#L211-L239)。

本地数字 URI 可能没有后缀。开启故障恢复时，先探测 FLAC 与 MP3，无法识别时回到通用格式探测一次。HTTP 响应的类型明确为网页或错误数据时，直接进入格式错误处理。缺少类型时仍由解封装器判断。日志按请求编号记录 read、decoder-ready、audio-advancing 等事件，`at` 为媒体位置，`elapsedMs` 为当前请求开始后的毫秒数。

`player/PlaybackQueueTransfer.kt` 利用主界面和服务同进程的现状。跨 MediaSession 传版本号，队列文件继续使用可兼容旧版的 JSON。若以后将播放服务分离到其他进程，需要替换这一层。持久化队列保存索引，主动暂停保存位置。最近播放独立保存最近 30 首，清空时不留历史副本。

`engine/PlaybackResolver.kt` 对首选来源保留短暂独占时间，慢响应时最多两个来源同时解析。只有全部失败后才重试一次超时候选。解析和首包准备共享约 12 秒预算。`player/PlaybackPolicy.kt` 在当前歌曲内排除已失败的来源、平台与音质组合和相同地址。断流恢复需越过原故障点并持续推进 30 秒才计为成功。超时与用户切歌会取消协程和可取消的网络请求。

音频焦点由 ExoPlayer 管理。遇到系统拒绝焦点，应优先从前台页面点播，核对 [Android 音频焦点文档](https://developer.android.com/media/optimize/audio-focus) 与 LisnPlayback 日志。不要让后台自动恢复覆盖手动暂停。

服务的输出监控只把前进的播放位置视为进展。主动定位、循环切换和暂停分别重置基准。进度回退会留下 clock-correction 记录，持续不推进时进入有限恢复。AudioTrack 缓冲不足记录为 underrun，设备测量同时读取控制器和播放器时间。诊断信息不能代替真机听感。

启用故障恢复后，服务创建时使用 500–1000 毫秒的 PCM 输出缓冲范围，目标是减少系统调度抖动造成的短时缺帧。关闭后重建服务即可退回 Media3 默认缓冲。对应接口见 [Media3 1.5.1 的输出缓冲实现](https://github.com/androidx/media/blob/1.5.1/libraries/exoplayer/src/main/java/androidx/media3/exoplayer/audio/DefaultAudioTrackBufferSizeProvider.java)。

## 本地测试

JDK 17、SDK 36 和本项目 Gradle Wrapper。下列命令采用本地缓存。首次准备环境需要先允许构建工具下载项目声明的依赖。

```powershell
.\gradlew.bat --offline :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest
.\tools\verify-device.ps1 -Serial emulator-5584 -Seconds 15
.\tools\verify-device.ps1 -Serial emulator-5584 -Seconds 30 -Signal
.\tools\verify-device.ps1 -Serial emulator-5584 -Seconds 7200 -Detach
# 保存上一条命令返回的运行编号，测试结束时用这个编号收取结果。
.\tools\verify-device.ps1 -Serial emulator-5584 -Collect '<运行编号>'
# 不启动模拟器，复核带信号检查的日志文件。
.\tools\verify-playback-log.ps1 -Log '<日志文件路径>' -Seconds 30 -Signal
```

同一台电脑同时编译、压缩安装包和运行多个模拟器时，内存与调度压力会影响结果。建议先完成构建，再运行独立长测。双仓工作区提供 `check-all.ps1 -UI -Release -LowMemory`。该选项将 Gradle 限制为两个工作线程，Kotlin 在同一个 JVM 里编译，并限制进程可用的处理器数量。不会修改系统环境变量或全局 Gradle 参数。

要复测插件，请先在开发机准备脚本。以下命令从 Android 仓库根目录执行。下载仅限随仓库固定的 GitHub 脚本版本，逐个校验 SHA-256。已有测试文件可给第一条命令增加 `-Offline` 进行纯离线复核。

```powershell
.\tools\prepare-plugins.ps1 -Output ..\qa-local\plugins
.\tools\verify-device.ps1 -Serial emulator-5582 -PluginFolder ..\qa-local\plugins -Seconds 30 -Signal
```

`-PluginFolder` 会将清单中的脚本传到专用测试模拟器，在离线 QuickJS 中检查注册。LX 用另一个实例模拟请求回调，校验返回的地址只指向本次测试的回环服务器。测试将解析出的地址交给播放服务，检查每个扩展的播放进度。配合 `-Signal` 时还会核对 440 Hz 测试音。结果可用 `tools/verify-playback-log.ps1 -Log <记录路径> -Seconds 30 -Signal -Plugins` 复核。此流程不接触外部歌曲。

设备脚本只用于专门的 API 35 模拟器 LisnQAUI 或 LisnQA35。脚本关闭模拟器的无线网络，安装测试包，将目录中名为 `LISN - Tone 186.mp3`、`LISN - Tone 40.flac` 和 `LISN - Tone 6.mp3` 的测试音写入模拟器，调用系统扫描，再运行 Instrumentation。测试目录可用 `-ToneFolder` 指定。双仓并列时可在 pc 仓运行 `scripts/prepare-tones.ps1`。请勿使用存有个人资料的模拟器。

设备测试从前台启动，验证真实 MediaSession 和 ExoPlayer、本地内容 URI、扩展名错误的空白 WAV、错误网页切换、手动锁定和重试、600 首队列、暂停换音质、解析期间暂停、连续点歌、系统媒体键以及临时焦点丢失与恢复。受控 HTTP 启动分两组。第一组 20 次按控制器报告的开播时间连续切换，第二组 20 次逐首等到播放器报告音频位置开始前进。各组第 19 快的一次须小于 5 秒，切歌间不允许意外停止。测试服务只监听模拟器回环地址。

加 `-Signal` 时，测试包在自制测试音播放时测量 200 毫秒的 PCM 过零频率与均方根幅度，不保存音频。此测试还让服务器在跳转到 145.3 秒后返回 HTTP 410，检查只刷新一次地址，并越过故障点持续推进 30 秒。正式构建不安装采样处理器。

长测加 `-Seconds 7200`，熄屏后先用系统媒体键暂停和继续，再开始计时。每 5 秒核对屏幕状态、控制器位置、播放器实际位置、样本新鲜度和曲目标识。设备端脚本在独立目录中保存运行结果，电脑端停止等待后可以用 `-Collect` 重新收取。必须保留该模拟器和测试目录。没有完整退出记录、测试跳过和断言失败均不能判定通过。播放位置和解码记录不能代替实际耳机、扬声器或具体网络服务的听测。

## 升级与回退

- `data/SafeStorage.kt` 在同目录刷盘后替换文件。旧设置及歌单受 .original 与 .previous 保护。加载失败会尝试使用可解析副本。跨端格式转换限于导入副本。
- `engine/ScriptSlots.kt` 先在新 QuickJS 宿主校验接口，成功后更新磁盘和运行实例。已有可用版本时支持回退。旧实例的活动请求退出后才释放。仅添加可信脚本，接口校验无法保证第三方内容、本地兼容性或服务长期可用。
- `engine/ScriptTimers.kt` 按 QuickJS 实例管理异步计时器。[quickjs-kt 的执行机制](https://github.com/dokar3/quickjs-kt)会等待宿主异步任务，即使脚本已经返回地址。取消回调时应同步释放宿主侧等待。一次插件调用结束时也要处理尚未到期的竞速超时，避免后续调用被拖住。
- 若出现兼容问题，先关闭播放故障恢复或回退相关脚本。应用级回退保留旧版 v0.2.6 对应提交 2840662。需要恢复代码时使用同一签名并提高版本号重新构建，保留应用数据。不要卸载现用版本或清空应用存储。正式安装前建议导出重要歌单。
- 本地 Release 通过 `:app:assembleRelease` 构建，核对包名、版本号和签名证书。签名文件不得随测试包、日志或源代码分享。
- 使用 `tools/verify-apk.ps1 -Previous <上一版 APK 路径>` 核对 SHA-256、版本号和签名。不会安装或发布。
- Kotlin 2.4.10 搭配原 AGP 8.7.3 时，内置压缩器出现元数据解析警告。`settings.gradle.kts` 按 [官方兼容表](https://developer.android.com/build/kotlin-support) 和 [R8 官方替换方式](https://r8.googlesource.com/r8/+/refs/heads/main/README.md#replacing-r8-in-android-gradle-plugin) 固定 R8 9.1.57。未升级 Gradle Wrapper、AGP 或 Kotlin。回退该调整时移除 pluginManagement 中的 buildscript 块并重跑 Release 与设备检查。保留的 Gradle 版本提示和类文件提供器异步解析提示属于构建工具后续维护项。
