# Car+助手 — 免 Root 车机应用启动器 & 虚拟屏悬浮歌词条

[**下载最新正式版 APK**](https://github.com/stlyx/carlauncher/releases/latest) · 在发布页的 **Assets** 中下载 `.apk` 文件（默认提供 `com.maxmpz.audioplayer` 标准版与 `com.netease.cloudmusic.iot` 备用包名版，后者不占用 Poweramp）。

一款极轻量（~55 KB、零第三方依赖）的 Android 车载辅助工具，面向 **ColorOS Car+ 车联（CarLife / ICCOA）** 等车机投屏场景：

- **免 Root 在车机横屏启动任意手机应用**：支持按包名模板编译、搜索过滤、长按置顶、同屏/同栈/避让栏启动切换。
- **车机虚拟屏左上角悬浮返回按钮**：打开子应用时自动在左侧 Dock 栏右侧显示可拖动悬浮返回键——**单击**通过无障碍服务在子应用内逐级返回（内置多屏焦点保护，避免误触手机端返回），**长按**直接一键回到 Car+助手（无需无障碍也可用），返回桌面或切回原车导航时自动隐藏。
- **车机虚拟屏点击穿透悬浮歌词条**：只读监听 **Apple Music**、**YouTube Music**（可切换「全部音乐」）的播放状态与进度，**不伪造 `MediaSession`、不抢媒体焦点、不暂停原播放器**，在导航等全屏应用上方叠加同步歌词。

---

## 核心特性

1. **三源同步 LRC 歌词（网易云 / LyricsPlus 聚合 / LRCLIB）+ 一键换源 & 本地缓存**
   - 自动清洗 Apple Music / YT Music 曲名与歌手后缀（如 `(Official Video)`、`(feat. ...)`、`- Topic`），过滤伴奏/翻唱/纯音乐占位结果；
   - 默认**优先使用网易云音乐接口**匹配同步时间轴歌词（自动合并双语翻译），未命中时依次回退 **LyricsPlus 社区聚合词源**（聚合 Apple Music / QQ 音乐 / Musixmatch 等毫秒级时间轴）与 **LRCLIB**，也可在设置中切换全局默认优先词源或配置自建 LyricsPlus HTTPS 节点；
   - 歌词不准确时，点击状态栏 **「换歌词源」** 即可一键在网易云、LyricsPlus（默认/QQ/MXM 子源）、LRCLIB 及多候选版本间切换，并自动记住该曲目的选择；
   - 内存 + 磁盘双重缓存，重复听歌秒出歌词、隧道无网照常同步。
2. **车机虚拟屏（Mirage Display）多策略挂载**
   - 在车机屏打开本应用时自动捕获当前虚拟屏 `Display`，按顺序尝试 `createWindowContext(API 31+)`、`createDisplayContext`、`Activity WindowManager` 挂载 `TYPE_APPLICATION_OVERLAY` 悬浮窗；
   - 默认启用 `FLAG_NOT_TOUCHABLE | FLAG_NOT_FOCUSABLE`，**触控完全穿透**，不遮挡导航地图缩放、拖动与点选；
   - 内置实时挂载诊断提示，可直观看到系统实际挂载的 `displayId`。
3. **左上角悬浮返回按钮（子应用无返回键救星）**
   - 自动避让左侧 `OCarDockBar` 侧边栏，在子应用左上角显示半透明圆形 `←` 返回悬浮窗，3 秒无操作自动淡化不遮挡视线；
   - 支持 **关闭（默认）/ 子应用显示 / 始终显示** 三档一键切换（默认关闭且不要求无障碍权限），支持自由拖动并记住车机屏位置，在设置中可一键复位；
   - **单击**通过标准无障碍服务（`CarBackAccessibilityService`）在车机虚拟屏当前子应用内触发系统返回（内置跨屏焦点检测与恢复，防止误触发手机屏返回）；**长按**（或未授权无障碍时单击）直接一键返回 Car+助手。
4. **丰富可调项 & 手机屏即时预览**
   - 支持开关悬浮歌词、监听范围切换（仅 Apple Music/YT Music 或全部音乐）、默认词源优先级切换（网易云 / Lyrics+ / LRCLIB）、自定义 LyricsPlus 聚合节点及单曲一键换源；
   - 支持位置锚点切换（顶部 / 底部 / 中上，底部 0dp 可紧贴屏底）、上下左右微调与一键复位；
   - 支持无背景透明模式（自动开启文字黑边描边，白天地图下依然清晰）与浅/深半透明胶囊背景切换；
   - 支持单/双行切换、大字号精细调节（14–48sp ±2sp 步进 + 快捷档位）、蓝牙音频延迟偏移（±0.2s 步进，点击偏移值归零）及清空缓存；
   - 支持**手机屏预览**，不上车即可先验证歌词匹配与外观；
   - 适配 Android 15+ Edge-to-Edge 状态栏与挖孔安全区，并提供「同屏 / 同栈 / 避让栏」启动模式切换；
   - 内置 **GitHub Releases 检查更新**：自动按当前安装包的包名匹配对应发布包，支持下载进度展示、SHA-256 校验与一键调起系统覆盖升级。

---

## 目录结构

```text
carlauncher/
├── AndroidManifest.template.xml   # Manifest 模板（构建时替换 __PKG_NAME__）
├── build.sh                       # 零 Gradle 一键编译/签名/安装脚本
├── res/                           # 图标与字符串资源
└── src/com/carlauncher/
    ├── MainActivity.java          # Material 3 响应式车机/手机应用启动器 UI
    ├── SettingsSheet.java         # Material 3 分组设置弹窗（车机双栏 / 手机底部抽屉）
    ├── UiKit.java                 # Material 3 Expressive 组件库（色阶卡片、M3 开关、分段选择器、矢量图标）
    ├── BackOverlayController.java # 车机虚拟屏左上角可拖动悬浮返回键控制
    ├── CarBackAccessibilityService.java # 无障碍返回分发与车机前台应用检测
    ├── LyricNotificationListener.java # NotificationListenerService 入口
    ├── LyricsEngine.java          # MediaSession 只读监听 + 200ms 歌词同步引擎
    ├── LyricsFetcher.java         # 网易云 + LyricsPlus 聚合 + LRCLIB 三源拉取与缓存
    ├── LrcParser.java             # 标准 LRC / 双语时间轴解析与二分查找
    ├── OverlayController.java     # 车机虚拟屏悬浮歌词条挂载与样式控制
    ├── AppUpdater.java            # GitHub Release 检查更新、SHA-256 校验与安装升级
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

默认包名为 `com.maxmpz.audioplayer`（ColorOS Car+ 投屏白名单内且豁免竖屏兼容框的横屏应用包名之一）。如果手机已安装 Poweramp，可使用 `--alt` 编译为备用白名单包名 `com.netease.cloudmusic.iot`（同样在 ColorOS Car+ 横屏虚拟屏白名单内，且不会与手机版网易云音乐 `com.netease.cloudmusic` 冲突）：

```bash
# 编译并安装默认包名 (com.maxmpz.audioplayer)
./build.sh --install
# 编译并安装备用包名 (com.netease.cloudmusic.iot，不占用 Poweramp)
./build.sh --alt --install
# 自定义任意包名或多设备指定序列号：
./build.sh --pkg com.netease.cloudmusic.iot --install --serial <device_serial>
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

2. 在输出中找 `installed=true` 的 `User`，并确认对应空间里装的是旧版 Car+助手（旧版名称为「车机应用」）。下面以 `system_clone`（用户 `10`）为例；请把 `10` 换成实际查到的用户 ID。命令会卸载该用户空间里的旧应用和数据，请勿加 `-k` 保留数据。

   ```sh
   adb shell pm uninstall --user 10 com.maxmpz.audioplayer
   ```

3. 确认所有空间中的旧版都已卸载，再安装[最新正式版 APK](https://github.com/stlyx/carlauncher/releases/latest)。之后使用同一正式签名发布的新版可以覆盖安装。

Poweramp 也使用 `com.maxmpz.audioplayer`。如果查到的是 Poweramp，请勿按上述步骤卸载——直接在[发布页](https://github.com/stlyx/carlauncher/releases/latest)下载备用包名版 `CarLauncher-vX.Y.Z-com.netease.cloudmusic.iot.apk`（或本地运行 `./build.sh --alt` 编译），它同样属于 ColorOS Car+ 横屏白名单包名，可与 Poweramp 及手机端网易云音乐（`com.netease.cloudmusic`）共存。

### 发布正式版

[发布工作流](.github/workflows/release.yml) 由版本标签触发，同时构建并发布两个包名的正式签名 APK 及其 SHA-256 校验文件到 GitHub Releases（文件名统一携带包名，方便应用内检查更新自动匹配）：

- `CarLauncher-vX.Y.Z-com.maxmpz.audioplayer.apk`：默认包名 `com.maxmpz.audioplayer`
- `CarLauncher-vX.Y.Z-com.netease.cloudmusic.iot.apk`：可选备用包名 `com.netease.cloudmusic.iot`（防止占用 Poweramp，同样享有 ColorOS Car+ 横屏白名单兼容性）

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

---

## 使用说明

1. **首次授权（手机端）**：
   - 打开「Car+助手」，点击状态条中的 **「1.授权悬浮窗」**、**「2.授权通知读取」**，若需在子应用内单击逐级返回，再点 **「3.授权无障碍」** 开启「Car+助手 悬浮返回键」；
   - 如果弹出「系统已拒绝向此应用授予权限」，请先[允许受限设置](#系统拒绝授予悬浮窗通知或无障碍权限)；
   - 在系统应用信息中允许后台运行 / 电池无限制，避免切后台被回收；
   - 可先点 **「手机屏预览」** 配合 Apple Music / YouTube Music 测试歌词与返回按钮效果，测完关闭预览。
2. **添加至 Car+ 车联**：
   - 在手机「设置 → 连接与共享 → Car+ 车联 → 投屏应用管理」中添加「Car+助手」。
3. **车机使用**：
   - 连接车机后在车机屏打开「Car+助手」（自动捕获车机虚拟屏并挂载悬浮歌词条与返回悬浮窗）；
   - 打开任意子应用后左上角自动出现 `←` 悬浮返回键：**单击**在子应用内返回上一级，**长按**直接回到 Car+助手，按住拖动可自由调整位置；
   - 在应用列表中打开导航或切回全屏地图，手机播放音乐即可在上方看到同步歌词；若某首歌匹配不准，点击状态栏 **「换歌词源」** 即可切换并记住新词源。

### 系统拒绝授予悬浮窗、通知或无障碍权限

手动安装 GitHub Releases 中的 APK 后，部分 Android / ColorOS 版本会将这几项授权列为受限设置。如果弹窗提示「系统已拒绝向此应用授予权限」，确认 APK 来自可信来源后，按以下步骤操作：

1. 返回手机桌面，长按「Car+助手」，进入 **应用信息**。
2. 点击右上角 **⋮**，选择 **允许受限设置**（有些系统显示为「允许使用受限设置」），按提示确认。
3. 回到 Car+助手，重新点 **授权悬浮窗**、**授权通知读取** 和 **授权无障碍**，分别打开对应的开关。通知读取的系统页面可能叫「设备和应用通知」，无障碍通常在「已下载的应用」中。

如果应用信息里找不到这个选项，确认打开的是安装 Car+助手的同一用户空间，然后点拒绝弹窗里的 **了解如何授予权限**，按本机提示操作。也可参考 [Android 官方说明](https://support.google.com/android/answer/12623953?hl=zh-Hans)。

---

## 行车安全与免责声明

- **行车安全第一**：请仅在停车或安全环境下调整设置，驾驶过程中请勿分心盯看歌词或操作非导航类应用。
- 本项目仅使用 Android 公开标准 API（`NotificationListenerService`、`AccessibilityService`、`MediaSessionManager`、`WindowManager`），不修改任何系统分区或第三方应用。
- 歌词内容来源于第三方公开接口（网易云公开接口 / LyricsPlus 开源聚合接口 / LRCLIB），版权归原作者及权利人所有，本项目仅作个人学习与车机辅助显示用途。

## License

[MIT](LICENSE)
