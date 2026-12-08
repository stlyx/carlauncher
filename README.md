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
- JDK 11+（`javac`）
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

本地构建默认读取 `~/.local/share/carlauncher/release-signing/release.jks` 和同目录的 `release.jks.pass`，使用别名 `carlauncher-release`。仓库维护者在该位置保存与 GitHub Actions 相同的正式签名库和口令，便可用 `./build.sh` 构建可覆盖安装正式版的 APK（包名不变，且版本号不低于已安装版本）。签名文件缺失时，构建会报错。

其他开发者可设置 `KEYSTORE`、`KEYSTORE_PASS`、`KEY_ALIAS`，使用自己的签名库；如果密钥口令与签名库口令不同，再设置 `KEY_PASS`。请将签名库和口令保存在仓库之外。

### 安装时提示签名冲突

从旧调试版换到正式版时，如果安装提示「签名冲突」或 `INSTALL_FAILED_UPDATE_INCOMPATIBLE`，先检查同一包名是否还装在别的用户空间。即使主空间已经卸载，ColorOS 的系统分身、应用分身或工作资料里也可能留有旧版。Android 会拒绝用不同签名覆盖同一个包名。

1. 连接 ADB 后，查看用户列表和该包在各用户的安装状态。在 aShellYou 里运行这些命令时，去掉 `adb shell` 前缀。

   ```sh
   adb shell pm list users
   adb shell dumpsys package com.maxmpz.audioplayer
   ```

2. 在输出中找 `installed=true` 的 `User`，并确认对应空间里装的是旧 CarLauncher。下面以 `system_clone`（用户 `10`）为例；请把 `10` 换成实际查到的用户 ID。命令会卸载该用户空间里的旧应用和数据，请勿加 `-k` 保留数据。

   ```sh
   adb shell pm uninstall --user 10 com.maxmpz.audioplayer
   ```

3. 确认所有空间中的旧版都已卸载，再安装[最新正式版 APK](https://github.com/stlyx/carlauncher/releases/latest)。之后使用同一正式签名发布的新版可以覆盖安装。

Poweramp 也使用 `com.maxmpz.audioplayer`。如果查到的是 Poweramp，请勿按上述步骤卸载。若要同时使用两者，可以用不同包名构建 CarLauncher，例如 `./build.sh --pkg com.carlauncher.app`，但可能不再享有默认包名带来的 Car+ 白名单兼容性。

### 发布正式版

[发布工作流](.github/workflows/release.yml) 由 `v<主版本>.<次版本>.<修订号>` 标签触发，签名并发布 `CarLauncher-vX.Y.Z.apk` 和对应的 `.sha256` 文件到 GitHub Releases，同时生成发布说明。正式版沿用默认包名 `com.maxmpz.audioplayer`。

在 GitHub 仓库的 **Settings → Secrets and variables → Actions** 中配置：

| Secret | 值 |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | 正式签名库文件的单行 Base64 编码 |
| `RELEASE_KEYSTORE_PASSWORD` | 签名库口令 |
| `RELEASE_KEY_ALIAS` | 签名密钥别名 |
| `RELEASE_KEY_PASSWORD` | 密钥口令；与签名库口令相同可留空 |

本仓库后续发版沿用已配置的签名 Secrets。为自己的仓库首次配置签名时，可用 `keytool` 生成签名库，用 GitHub CLI 写入编码后的 Secret：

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
   - 如果弹出「系统已拒绝向此应用授予权限」，请先[允许受限设置](#系统拒绝授予悬浮窗或通知读取权限)；
   - 在系统应用信息中允许后台运行 / 电池无限制，避免切后台被回收；
   - 可先点 **「手机屏预览」** 配合 Apple Music / YouTube Music 测试歌词效果，测完关闭预览。
2. **添加至 Car+ 车联**：
   - 在手机「设置 → 连接与共享 → Car+ 车联 → 投屏应用管理」中添加「车机应用」。
3. **车机使用**：
   - 连接车机后在车机屏打开「车机应用」（自动捕获车机虚拟屏并挂载悬浮歌词条）；
   - 点击顶栏 **「高德地图」**（或切回全屏高德导航），手机播放音乐即可在导航界面上方看到同步歌词。

### 系统拒绝授予悬浮窗或通知读取权限

手动安装 GitHub Releases 中的 APK 后，部分 Android / ColorOS 版本会将这两项授权列为受限设置。如果弹窗提示「系统已拒绝向此应用授予权限」，确认 APK 来自可信来源后，按以下步骤操作：

1. 返回手机桌面，长按「车机应用」，进入 **应用信息**。
2. 点击右上角 **⋮**，选择 **允许受限设置**（有些系统显示为「允许使用受限设置」），按提示确认。
3. 回到 CarLauncher，重新点 **授权悬浮窗** 和 **授权通知读取**，分别打开对应的开关。通知读取的系统页面可能叫「设备和应用通知」。

如果应用信息里找不到这个选项，确认打开的是安装 CarLauncher 的同一用户空间，然后点拒绝弹窗里的 **了解如何授予权限**，按本机提示操作。也可参考 [Android 官方说明](https://support.google.com/android/answer/12623953?hl=zh-Hans)。

---

## 行车安全与免责声明

- **行车安全第一**：请仅在停车或安全环境下调整设置，驾驶过程中请勿分心盯看歌词或操作非导航类应用。
- 本项目仅使用 Android 公开标准 API（`NotificationListenerService`、`MediaSessionManager`、`WindowManager`），不修改任何系统分区或第三方应用。
- 歌词内容来源于第三方公开接口（LRCLIB / 网易云公开接口），版权归原作者及权利人所有，本项目仅作个人学习与车机辅助显示用途。

## License

[MIT](LICENSE)
