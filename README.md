# TVCast 投屏接收端（Android TV）

**中文名：电视投屏接收端** ｜ 中文关键词：投屏 / 无线投屏 / 屏幕镜像 / 安卓电视 / 电视盒子 / DLNA / AirPlay / Miracast
**中文标签**：投屏 无线投屏 屏幕镜像 手机投屏 安卓电视 电视盒子 无线显示 镜像投屏 大屏投屏

**GitHub Topics**：ndroid-tv 	v-box ndroid dlna dlna-receiver irplay irplay-receiver miracast miracast-receiver screen-casting screen-mirroring wireless-display exoplayer media3 uxplay java

> GitHub 的 Topics 只允许小写 ASCII，中文标签写不进去，所以中文关键词放在这里与仓库描述中（两者都会被 GitHub 搜索索引）。




![License](https://img.shields.io/badge/License-GPL--3.0-blue)
![Platform](https://img.shields.io/badge/Platform-Android%20TV-green)
![minSdk](https://img.shields.io/badge/minSdk-30-brightgreen)
![ABI](https://img.shields.io/badge/ABI-armeabi--v7a-orange)
![Language](https://img.shields.io/badge/Language-Java-red)
![Release](https://img.shields.io/github/v/release/wangguimin15/tvcast-receiver)


把 Android TV / 电视盒子变成一台**投屏接收端**：同一台电视同时接受 **DLNA**、**AirPlay 镜像** 与 **Miracast** 三种投屏，手机、平板、Mac 都能直接投过来。

> 纯 Java（无 AndroidX、无第三方 Java 依赖）+ 自编译原生库，构建过程不依赖 Gradle/AGP。

![主界面](docs/screenshots/01-main.png)

| 设备设置 | 设备能力诊断 |
|---|---|
| ![设置](docs/screenshots/02-settings.png) | ![诊断](docs/screenshots/03-diagnostics.png) |

> 截图中的设备名、IP 已打码。

---

## 功能

| 能力 | 说明 | 默认状态 |
|---|---|---|
| **DLNA** | 手机相册 / 视频 App 里的「投屏」按钮，SSDP + HTTP 服务 | 开启 |
| **AirPlay** | iPhone / iPad / Mac 的「屏幕镜像」，基于 UxPlay 协议栈 + 系统硬解 | 开启 |
| **Miracast** | 安卓手机「无线投屏」，P2P 组 + WFD IE 广播（非 root） | 手动开启 |

其他特性：

- **设备名统一**：设置里改一次，DLNA / AirPlay / Miracast 三端同步生效；
- **开机自启**：通过持久化 `JobScheduler` 任务拉起，不依赖 `BOOT_COMPLETED`（部分电视 ROM 会拦截该广播）；
- **状态面板**：右上角胶囊 + 三个按钮的圆点，实时反映各服务开关与镜像状态；
- **播放信息浮层**：左上角标题、右下角分辨率与帧率，可自动隐藏；
- **设备能力诊断**：一键生成 CPU / ABI / 内存 / 解码器 / Wi-Fi Direct / 端口占用报告；
- **完全退出**：右下角入口，二次确认后停止全部服务并结束进程。

## 下载

- 预构建 APK（**调试签名**，仅供侧载测试）：[Releases](https://github.com/wangguimin15/tvcast-receiver/releases/latest)
- 自行构建（可换成你自己的签名）：见下方「构建」

## 环境要求

- 电视 / 盒子：**Android 11（API 30）及以上**，`armeabi-v7a`（多数 MTK 电视芯片；arm64 设备可运行 v7a）；
- Miracast 额外需要硬件支持 Wi-Fi Direct，且系统允许应用创建 P2P 组；
- 构建：Windows + PowerShell、JDK 17、Android SDK（build-tools 34、platform 34）、Android NDK r26d、CMake 3.22+。

## 仓库结构

```
tvcast-receiver/
├── tvcast/                 # 应用源码（Java + 资源 + 清单）
│   ├── src/
│   ├── res/
│   ├── AndroidManifest.xml
│   └── build.ps1           # 打包脚本（aapt2 / javac / d8 / apksigner）
├── scripts/
│   └── build-uxplay.md     # 原生库（AirPlay）构建说明
├── patches/
│   └── 0001-tvcast-uxplay-modifications.patch
├── LICENSE                 # GPL-3.0
└── NOTICE                  # 第三方组件与许可
```

## 构建

### 1. 准备 `tools/` 目录

`build.ps1` 默认从仓库同级的 `tools/` 读取工具链，可用环境变量 `TVCAST_TOOLS` 覆盖：

```
<repo>/tools/
├── jdk17/                          # JDK 17
├── android-sdk/
│   ├── build-tools/34.0.0/
│   └── platforms/android-34/android.jar
├── media3/                         # Media3 相关 jar（ExoPlayer 等）
├── ijk/
│   ├── ijkplayer-java.jar          # 可选：FLV/HEVC 播放
│   └── jni/armeabi-v7a/*.so
└── airplay/out/libairplay-jni.so   # 由 scripts/build-uxplay.md 生成
```

未放置 `ijk/` 时 FLV 播放不可用；未放置 `airplay/` 时 AirPlay 不可用，其余功能正常。

### 2. 构建 AirPlay 原生库（可选）

见 [scripts/build-uxplay.md](scripts/build-uxplay.md)：从
[gzhanlei/uxplay-android](https://github.com/gzhanlei/uxplay-android) 克隆源码，
应用 `patches/0001-tvcast-uxplay-modifications.patch`，然后 `gradlew assembleDebug`，
把产物中的 `libairplay-jni.so` 放到 `tools/airplay/out/`。

### 3. 打包 APK

```powershell
powershell -ExecutionPolicy Bypass -File tvcast\build.ps1
```

产物：`tvcast\dist\TVCast-receiver.apk`。

首次构建会在 `tvcast/keystore/` 生成调试签名（已被 `.gitignore` 排除）。
**发布版本请替换为你自己的签名密钥。**

## 安装与使用

```bash
adb install -r tvcast/dist/TVCast-receiver.apk
```

1. 打开应用，DLNA 与 AirPlay 默认开启；
2. 手机 / Mac 在投屏列表中选择电视名称即可；
3. Miracast 需要点一下按钮开启（会创建 P2P 组，手机「无线投屏」可搜索到）；
4. 设置里可修改设备名、DLNA 端口、浮层与后台行为。

## Miracast 注意事项（重要）

Miracast 和 DLNA / AirPlay 完全不同：它不是普通应用层协议，而是 **Wi-Fi 直连（P2P）+ WFD**。
这决定了它能用与否很大程度上取决于电视 ROM，而不是本应用。

### 工作原理

```
手机（Source）                电视（Sink，本应用）
   │  P2P 发现/协商  ←──────→  Wi-Fi Direct 组（本应用为 GO，通常 192.168.49.1）
   │  WFD IE 广播     ←──────  hidden API WifiP2pManager.setWfdInfo() + setWfdSupport()
   │  RTSP（手机主动连 7236）→  本应用 WfdSession 应答 M1–M7
   │  MPEG-TS over RTP ─────→  TsDemuxer → MediaCodec → 画面/声音
```

### 不需要 root 的前提

| 条件 | 说明 |
|---|---|
| 硬件支持 Wi-Fi Direct | `PackageManager.hasSystemFeature(FEATURE_WIFI_DIRECT)` 为 true |
| ROM 未移除隐藏 API | `WifiP2pManager.setWfdInfo()` / `WifiP2pManager.setWfdSupport()` 仍可反射调用 |
| 系统允许创建 P2P 组 | 部分电视把 P2P 独占给系统「无线显示」服务，第三方应用 `createGroup` 会失败 |
| 未被系统自带投屏占用 | 原生 Miracast 开关打开时会占住 `p2p0`，需要先关掉系统自带投屏 |

本应用在 Sony BRAVIA（MTK MT5895，Android 12，32 位）上实测：**无 root 可以广播 WFD IE
并完成 Miracast 接收**（`dumpsys` 中可见 `WFD enabled: true, CtrlPort: 7236`）。

### 可能需要 root / 改 ROM 的情况

1. ROM 把 `setWfdInfo` 移除或加了签名权限校验（反射抛 `SecurityException`）；
2. 系统禁用了 P2P（`createGroup` 恒返回 ERROR），只能用系统自带投屏；
3. 需要自定义 WFD IE 字段（如 `wfd_uibc_capability`、低延迟档位），必须改系统 WFD 服务；
4. 需要把本应用注册成系统级 WFD sink（`android.net.wifi.p2p.WFD_*` 广播接收者），需要系统签名。

遇到以上情况时的建议：**优先用电视自带的「无线显示 / 屏幕镜像」功能**；它通常由
厂商的 WFD 服务实现，兼容性最好。本应用的 Miracast 适合"电视有 Wi-Fi Direct 但系统
没提供投屏入口"的机型。

### 其他注意点

- **同时只能有一个 Miracast 会话**；P2P 组被占用时新的连接会失败；
- P2P 通常走 2.4G 独立信道，和 Wi-Fi 抢信道时容易掉帧，建议电视走 5G 或有线；
- 分辨率档位按 `wfd_video_formats` 协商（本应用广播 1080p60 / 1080p30 / 720p60），
  实际出图取决于手机的编码能力与电视解码能力；
- **Miracast 没有认证机制**：开启期间同网段设备都可能连上，不用时请关闭；
- 华为 / 小米 / 三星的「无线投屏」对 WFD IE 的解析差异较大，未做全机型验证。

## 用 AI 助手安装

如果你希望让 AI 助手（Claude Code / Cursor / Codex CLI 等）帮你安装、授权并验证，
可以直接复制 [docs/AI-INSTALL.md](docs/AI-INSTALL.md) 里的提示词，把电视 IP 填进去即可。

该提示词覆盖：连接 ADB → 校验 ABI → 安装 → 授权 → 启动 → 看日志确认 `ssdp:alive`
与 `_airplay._tcp` → 截图回报状态 → 判断 Miracast 是否可行。

## 已知限制

- **AirPlay 镜像**依赖 UxPlay 协议栈实现，H.264 为主，H.265 视设备解码能力；
- 返回键退出投屏后，会短暂拒绝新的 AirPlay 连接（3 秒），避免发送端的自动重连探测把界面重新拉起；
- **Miracast 发送端兼容性**取决于手机厂商（华为 / 小米 / 三星行为不同），未做全机型验证；
- `armeabi-v7a` 以外架构需要自行编译原生库；
- 未做 HDR / 4K 镜像优化，画面按解码器输出等比缩放。

## 关于商用

本项目以 **GPL-3.0** 发布，该许可证**允许商业使用**。

作者在此提一个**非强制的请求**：个人、家庭、学习研究用途欢迎直接使用；
如果是商业用途（预装到产品、随硬件销售、SaaS 等），希望你先联系作者说明场景。

> **重要说明**：上面这段属于作者意愿的表达，**不构成许可证条款**，也不产生法律约束力。
> GPL-3.0 第 10 条禁止在原许可证之上附加进一步限制，因此任何使用者仍可依 GPL-3.0
> 合法地商业使用本代码，只需履行 GPL 义务：分发时提供完整对应源码、保留版权与许可声明、
> 衍生作品同样以 GPL-3.0 分发。
> 即便移除内嵌的 UxPlay（GPL-3.0）组件，本仓库自身的代码**仍然**以 GPL-3.0 发布，
> GPL 义务不会因此解除。

## 许可证

Copyright (C) 2026 wangguimin15

本项目**全部自有代码**（	vcast/src、	vcast/res、构建脚本、文档）均以
**GNU General Public License v3.0** 发布，见 [LICENSE](LICENSE)。

这里采用的是 **GPL-3.0（而非 “or later”）**：你可以依 GPL-3.0 使用、修改、分发，
但不能改用 GPL-2.0，也不能换成更宽松的许可证。

需要说明两点：

1. AirPlay 接收功能内嵌了 [UxPlay](https://github.com/FDH2/UxPlay)（GPL-3.0）及其 Android 移植
   [uxplay-android](https://github.com/gzhanlei/uxplay-android)，这是本项目选择 GPL-3.0 的起因；
2. **即使移除这些第三方 GPL 组件**（删除 com.codelphi.airplay 与 libairplay-jni.so），
   本仓库自身的代码**仍然**以 GPL-3.0 发布，不会因此变成 MIT / Apache / 非商业许可。
   移除它们只是去掉了第三方依赖，不改变本仓库的授权。

GPL-3.0 允许商业使用；商业使用需履行 GPL 义务：分发时提供完整对应源码、保留版权与许可声明、
衍生作品同样以 GPL-3.0 分发。

如果你需要「禁止商用」或其它非 GPL 的授权，本仓库无法提供——那需要完全重写、不沿用本仓库的任何代码。

第三方组件与各自许可见 [NOTICE](NOTICE)。
