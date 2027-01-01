# 聆 LISN Mobile

「聆 LISN」的 Android 原生客户端，可播放本地音乐和已获授权的在线内容。

- 包名:`com.glass.lisn` · minSdk 26(Android 8.0)· targetSdk 35
- 技术栈:Kotlin 2.4 + Jetpack Compose + Media3/ExoPlayer + QuickJS(quickjs-kt)+ OkHttp + jsoup
- 项目与 Windows 端独立构建，歌单可通过 JSON 互导。

## v0.2.11

[下载签名 APK](https://github.com/CidneyAurum/lisn-mobile/releases/download/v0.2.11/LISN-v0.2.11.apk) · [核对 SHA-256](https://github.com/CidneyAurum/lisn-mobile/releases/download/v0.2.11/SHA256SUMS.txt)

打开“我的 → 音源中心”，按需启用星澜与检索插件。内置音频播放只保留星澜，网易云、QQ 用于检索、封面与歌词。两个登录入口会交给浏览器或官方应用。登录只对官网会话有效，具体曲目取决于平台授权、账号与地区。

- 自动回退到同一首歌的其他封面，修复旧歌单中的平台编号。退出内置清单的预设不再参与解析，咪咕不参与搜索和播放。
- 详见[音源清单与验证范围](SOURCES.md)。锁定到已移除来源的用户会恢复为自动选择。
- 修复本地内容 URI 读取问题，在放行音频前检查已知提示音与明显的曲长错配。
- 首页、搜索、音乐库和我的四个入口。个人收藏、最近播放和本地文件都可从音乐库进入。
- 全屏播放页可左右滑动切换封面、歌词、队列，横屏采用分栏布局。
- 新增按歌曲隔离的候选淘汰、播放器错误恢复、音源锁定和独立脚本回退。
- 使用与 Windows 端相同的规则样本和本地测试音。复测见 [播放维护说明](PLAYBACK.md)。

## 功能对照(桌面端 → 安卓端)

| 功能 | 状态 |
| --- | --- |
| 聚合搜索 | 支持 MusicFree 检索插件，按歌名和歌手归一合并，保留各平台的曲目标识。 |
| LX 自定义源 | 支持 QuickJS 宿主、按平台选择音质和失败换源。 |
| **播放模式**(v0.2.0 新增) | ✅ 列表循环/单曲循环(ExoPlayer 无缝)/随机;通知栏·全屏页·设置页同步 |
| **播放队列**(v0.2.0 新增) | ✅ 全屏播放页队列视图,点击即播,当前曲高亮 |
| 播放故障恢复 | 失败记录限于当前曲，最多尝试四份资源。耗尽后保留队列并提供重试。 |
| **搜索历史**(v0.2.0 新增) | ✅ 本地持久化 30 条,发现页快速复搜/清空 |
| **睡眠定时器**(v0.2.0 新增) | ✅ 15/30/60 分钟自动暂停 |
| **队列持久化**(v0.2.2 新增) | ✅ 重启恢复上次播放队列,空播放器点播放自动重播当前曲 |
| 每日推荐 | 查看轮换歌手的搜索结果，或使用私人漫游播放。 |
| **歌单批量下载**(v0.2.2 新增) | ✅ 歌单详情下载前 5 首(节流批量入队) |
| **搜索结果平台筛选**(v0.2.2 新增) | ✅ 按来源 chips 一键筛选 |
| **队列自动滚动**(v0.2.2 新增) | ✅ 队列视图打开/切歌时自动滚到当前曲 |
| 音质快切 | 当前在线歌曲按原进度重新准备，保留用户暂停意图。 |
| **发布混淆**(v0.2.2 新增) | ✅ APK 18.2MB → 6.2MB,ProGuard 规则覆盖 QuickJS/序列化 |
| 多源解析(质量链 flac→320k→128k 降级 + 音源顺序竞速 / 手动锁定) | ✅ |
| MusicFree 插件宿主(CommonJS + axios/he/crypto-js/cheerio/qs/big-integer/dayjs 垫片) | ✅ QuickJS 沙箱,脚本 keep-alive 仓库自动下载/缓存/升级 |
| HTTP 模板音源 | 可在应用内添加自己的模板，授权信息只用于用户配置的请求。 |
| 后台播放 + 通知栏控制 | ✅ Media3 MediaSessionService,自定义上一曲/下一曲按钮 |
| 播放队列自动连播 | ✅ 服务侧队列,播完自动切下一曲 |
| 歌词(LRC 同步滚动) | ✅ 兼容 `[mm:ss.xx]` 与酷我 `[ss.xx]` 时间戳,点行跳转 |
| 封面(搜索惰性补图 + 播放页) | ✅ |
| 自建歌单(新建/删除/加歌/移歌/搜索结果一键保存) | ✅ JSON 持久化,与桌面端同构 |
| 下载(MediaStore 写入 Music/LISN,含标题/歌手/专辑元数据) | ✅ 进度/取消/重试/清空 |
| 本地音乐库扫描 | ✅ |
| 音源中心(健康状态/延迟/测试/开关/升级/解析模式) | ✅ |
| 设置(默认音质/解析模式/自动检查更新) | ✅ |
| 每日推荐 / 热搜词 | ✅ 与桌面端同池同哈希 |

本地库使用 Android 媒体库元数据。桌面端 ID3 写入逻辑仅用于 Windows。

## 构建与安装

```bash
# 本机已配置 D:\Android 为 SDK 根(local.properties 已指向)
./gradlew :app:assembleDebug     # 调试包
./gradlew :app:assembleRelease   # 签名正式包
# 产物:app/build/outputs/apk/{debug,release}/
```

Windows 下用 `gradlew.bat`。JDK 17(AGP 8.7.3 / Kotlin 2.4.10)。

签名构建输出位于 `app/build/outputs/apk/release/`。公开下载请使用上方 Release。

## 应用图标

图标由 `tools/gen_icon.py`(PIL)程序化生成,风格与应用一致:深空 aurora 渐变底 + 白色玻璃感双音符 + 青/粉声波弧线。产出:

- `mipmap-*/ic_launcher.png` / `ic_launcher_round.png`(mdpi~xxxhdpi legacy 图标,圆角/圆形遮罩)
- `drawable-nodpi/ic_launcher_background.png`(aurora 全出血底)、`ic_launcher_foreground.png`(音符,居中 66% 安全区)、`ic_launcher_mono.png`(Android 13+ 主题图标单色层)
- 修改图标后重跑:`python tools/gen_icon.py`

## 签名

- Keystore:`keystore/lisn-release.jks`(已 gitignore,**请自行备份,丢失将无法同签名更新**)
- 在本地创建未纳入 Git 的 `keystore/release.properties`，使用 `storePassword`、`keyAlias`、`keyPassword` 三个属性。也可在受信任的构建环境中使用 `LISN_STORE_PASSWORD`、`LISN_KEY_ALIAS` 和 `LISN_KEY_PASSWORD`。请勿将真实凭据、签名文件或构建日志提交到仓库。

## 架构

```
app/src/main/java/com/glass/lisn/
├── engine/                    # 音源引擎(对应桌面端 electron/main/sources)
│   ├── Spi.kt                 # SourceProvider 接口 / 质量链 / ResolveError
│   ├── GdProvider.kt          # 旧版适配器，默认不注册
│   ├── HttpGenericProvider.kt # HTTP 模板音源
│   ├── MfShims.kt             # QuickJS 垫片:axios/he/crypto-js/cheerio/qs/big-integer/dayjs/setTimeout
│   ├── MusicFreeHost.kt       # 插件沙箱宿主(CommonJS 包装 + 顶层 await 取值)
│   ├── MusicFreeManager.kt    # 插件源管理(下载/缓存/升级/开关)
│   ├── SourceRegistry.kt      # 聚合搜索合并 + 解析竞速 + 封面/歌词
│   └── Http.kt                # OkHttp 封装 + crypto/bigint/jsoup 树
├── data/                      # SettingsStore / PlaylistStore(JSON)/ DownloadManager(MediaStore)
├── player/
│   ├── PlaybackService.kt     # MediaSessionService:服务侧队列、按需解析、自动连播、自定义通知按钮
│   └── PlayerClient.kt        # MediaController 封装(StateFlow + 会话广播)
└── ui/                        # Compose:发现/搜索/歌单/下载/本地/音源/设置 + 迷你播放条 + 全屏播放页(歌词)
```

### 实现要点(踩坑记录)

1. **quickjs-kt 1.0.x 的 `evaluate` 不会自动解包 Promise**:取异步结果必须用顶层 await —— `evaluate<T>("await plugin.search(...)")`(官方集成测试的标准用法)。
2. **Kotlin Map ↔ JS 对象的自动转换在 Promise 解析边界不可靠**:垫片边界一律传 **JSON 字符串**,JS 侧 `JSON.parse`、Kotlin 侧 `kotlinx.serialization`,零转换歧义。
3. **big-integer 垫片**:内部 `modPow` 结果是十六进制字符串,需与用户入口(十进制默认)分开包装,否则 `BigInteger("cc5..", 10)` 直接 NumberFormatException。
4. **酷我歌词时间戳是 `[ss.xx]` 秒制**,LRC 解析需兼容两种格式。
5. compileSdk 36(quickjs-kt 1.0.15 要求),`android.suppressUnsupportedCompileSdk=36`。

## 隐私与隔离

- 应用数据全部在自身沙箱(`filesDir` 的 `engine/`、`mf-sources/` 与 JSON 存储),不读写设备外任何应用数据。
- 联网时会连接插件来源、搜索服务和用户选择的音频服务。第三方脚本由各自作者维护，请只启用可信插件。
- 设备回归仅在独立 QA 模拟器运行，操作见 [播放维护说明](PLAYBACK.md)。

> 主题:初音未来配色与背景插画 · 画作「千年」(asahi_kuroi),依 piapro character license 非商用使用
