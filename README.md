# CarLauncher — 免 Root 车机应用启动器 & 虚拟屏悬浮歌词条

[**下载最新正式版 APK**](https://github.com/stlyx/carlauncher/releases/latest) · 在发布页的 **Assets** 中选择 `CarLauncher-vX.Y.Z.apk`。

一款极轻量（~45 KB、零第三方依赖）的 Android 车载辅助工具，面向 **ColorOS Car+ 车联（CarLife / ICCOA）** 等车机投屏场景：

- **免 Root 在车机横屏启动任意手机应用**：支持按包名模板编译、搜索过滤、长按置顶、同屏/同栈启动切换，以及顶栏一键启动高德地图。
- **车机虚拟屏点击穿透悬浮歌词条**：只读监听 **Apple Music**、**YouTube Music**（可切换「全部音乐」）的播放状态与进度，**不伪造 `MediaSession`、不抢媒体焦点、不暂停原播放器**，在高德地图全屏导航上方叠加半透明同步歌词。

---

## 核心特性

1. **双源同步 LRC 歌词 + 本地缓存**
   - 自动清洗 Apple Music / YT Music 曲名与歌手后缀（如 `(Official Video)`、`(feat. ...)`、`- Topic`）；
   - 接入 **LRCLIB** 与 **网易云音乐** 双源匹配同步时间轴歌词，支持双语翻译合并；
   - 内存 + 磁盘双重缓存，重复听歌秒出歌词、隧道无网照常同步。
2. **车机虚拟屏（Mirage Display）多策略挂载**
   - 在车机屏打开本应用时自动捕获当前虚拟屏 `Display`，按顺序尝试 `createWindowContext(API 31+)`、`createDisplayContext`、`Activity WindowManager` 挂载 `TYPE_APPLICATION_OVERLAY` 悬浮窗；
   - 默认启用 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`，**触控完全穿透**，不遮挡高德地图缩放、拖动与点选；
   - 内置实时挂载诊断提示，可直观看到系统实际挂载的 `displayId`。
3. **丰富可调项 & 手机屏即时预览**
   - 支持开关悬浮歌词、监听范围切换（仅 Apple Music/YT Music 或全部音乐）、位置锚点切换（顶部 / 底部 / 中上，底部 0dp 可紧贴屏底）、上下左右微调与一键复位；
   - 支持无背景透明模式（自动开启文字黑边描边，白天地图下依然清晰）与浅/深半透明胶囊背景切换；
   - 支持单/双行切换、大字号精细调节（14–48sp ±2sp 步进 + 快捷档位）、蓝牙音频延迟偏移（±0.2s 步进，点击偏移值归零）及清空缓存；
   - 支持**手机屏预览**，不上车即可先验证歌词匹配与外观；
   - 适配 Android 15+ Edge-to-Edge 状态栏与挖孔安全区，并提供「同屏 / 同栈 / 避让栏」启动模式切换。

---

## 目录结构

```text
CarLauncher/
├── AndroidManifest.template.xml   # Manifest 模板（构建时替换 __PKG_NAME__）
├── build.sh                       # 零 Gradle 一键编译/签名/安装脚本
├── res/                           # 图标与字符串资源
└── src/com/carlauncher/
    ├── MainActivity.java          # 车机应用启动器 UI + 歌词控制/设置面板
    ├── LyricNotificationListener.java # NotificationListenerService 入口
    ├── LyricsEngine.java          # MediaSession 只读监听 + 200ms 歌词同步引擎
    ├── LyricsFetcher.java         # LRCLIB + 网易云双源 LRC 拉取与缓存
    ├── LrcParser.java             # 标准 LRC / 双语时间轴解析与二分查找
    ├── OverlayController.java     # 车机虚拟屏悬浮歌词条挂载与样式控制
    └── LyricPrefs.java            # 歌词设置持久化
```

---

## 构建与安装

### 环境依赖
- JDK 11+（`javac`、`keytool`）
- Android SDK Build-Tools（`aapt2`、`d8`、`zipalign`、`apksigner`）及 Android Platform（API 35+）
- `zip`、`adb`（可选，用于直接安装）

### 一键编译

在项目根目录运行：

```bash
./build.sh
```

默认包名为 `com.maxmpz.audioplayer`（ColorOS Car+ 投屏白名单内且豁免竖屏兼容框的横屏应用包名之一），如需更换包名或直接通过 ADB 安装：

```bash
./build.sh --pkg com.maxmpz.audioplayer --install
# 多设备时指定序列号：
./build.sh --pkg com.maxmpz.audioplayer --install --serial <device_serial>
```

> 首次构建会在项目根目录生成本地调试签名库 `debug.jks`，并把随机口令保存在 `debug.jks.pass`。两者均已加入忽略规则，应私下备份，以便用同一签名覆盖安装。已有签名库若没有口令文件，可通过环境变量 `KEYSTORE_PASS` 提供原口令；使用自有签名库时同时设置 `KEYSTORE`，并按需设置 `KEY_ALIAS` 和 `KEY_PASS`。

### 发布正式版

[发布工作流](.github/workflows/release.yml) 由 `v<主版本>.<次版本>.<修订号>` 标签触发，签名并发布 `CarLauncher-vX.Y.Z.apk` 和对应的 `.sha256` 文件到 GitHub Releases，同时生成发布说明。正式版沿用默认包名 `com.maxmpz.audioplayer`。

在 GitHub 仓库的 **Settings → Secrets and variables → Actions** 中配置：

| Secret | 值 |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | 正式签名库文件的单行 Base64 编码 |
| `RELEASE_KEYSTORE_PASSWORD` | 签名库口令 |
| `RELEASE_KEY_ALIAS` | 签名密钥别名 |
| `RELEASE_KEY_PASSWORD` | 密钥口令；与签名库口令相同可留空 |

如果还没有正式签名库，可在本地用 `keytool` 生成。使用 GitHub CLI 可直接写入编码后的 Secret：

```bash
keytool -genkeypair -keystore release.jks -alias carlauncher-release -keyalg RSA -keysize 3072 -validity 10000
base64 < release.jks | tr -d '\n' | gh secret set RELEASE_KEYSTORE_BASE64
```

私下备份正式签名库和口令；后续版本需要使用同一签名才能覆盖安装。首个正式版沿用当前 APK 的 `versionName`（`9.10.1`）和 `versionCode`（`1000000001`）。后续发版时，在 `AndroidManifest.template.xml` 更新 `android:versionName` 并递增 `android:versionCode`，提交后为该提交创建并推送与 `versionName` 一致的标签。首版命令如下；如果标签已在本地创建，只需推送：

```bash
git tag -a v9.10.1 -m 'CarLauncher v9.10.1'
git push origin v9.10.1
```

---

## 使用说明

1. **首次授权（手机端）**：
   - 打开「车机应用」，点击状态条中的 **「1.授权悬浮窗」** 与 **「2.授权通知读取」**；
   - 在系统应用信息中允许后台运行 / 电池无限制，避免切后台被回收；
   - 可先点 **「手机屏预览」** 配合 Apple Music / YouTube Music 测试歌词效果，测完关闭预览。
2. **添加至 Car+ 车联**：
   - 在手机「设置 → 连接与共享 → Car+ 车联 → 投屏应用管理」中添加「车机应用」。
3. **车机使用**：
   - 连接车机后在车机屏打开「车机应用」（自动捕获车机虚拟屏并挂载悬浮歌词条）；
   - 点击顶栏 **「高德地图」**（或切回全屏高德导航），手机播放音乐即可在导航界面上方看到同步歌词。

---

## 行车安全与免责声明

- **行车安全第一**：请仅在停车或安全环境下调整设置，驾驶过程中请勿分心盯看歌词或操作非导航类应用。
- 本项目仅使用 Android 公开标准 API（`NotificationListenerService`、`MediaSessionManager`、`WindowManager`），不修改任何系统分区或第三方应用。
- 歌词内容来源于第三方公开接口（LRCLIB / 网易云公开接口），版权归原作者及权利人所有，本项目仅作个人学习与车机辅助显示用途。

## License

[MIT](LICENSE)
