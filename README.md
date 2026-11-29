# TVCast 投屏接收端（Android TV）

把 Android TV / 电视盒子变成一台**投屏接收端**：同一台电视同时接受 **DLNA**、**AirPlay 镜像** 与 **Miracast** 三种投屏，手机、平板、Mac 都能直接投过来。

> 纯 Java（无 AndroidX、无第三方 Java 依赖）+ 自编译原生库，构建过程不依赖 Gradle/AGP。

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

## 已知限制

- **AirPlay 镜像**依赖 UxPlay 协议栈实现，H.264 为主，H.265 视设备解码能力；
- 返回键退出投屏后，会短暂拒绝新的 AirPlay 连接（3 秒），避免发送端的自动重连探测把界面重新拉起；
- **Miracast 发送端兼容性**取决于手机厂商（华为 / 小米 / 三星行为不同），未做全机型验证；
- `armeabi-v7a` 以外架构需要自行编译原生库；
- 未做 HDR / 4K 镜像优化，画面按解码器输出等比缩放。

## 许可证

本项目以 **GNU General Public License v3.0** 发布（见 [LICENSE](LICENSE)）。

原因：AirPlay 接收功能内嵌了 [UxPlay](https://github.com/FDH2/UxPlay)（GPL-3.0）及其 Android 移植
[uxplay-android](https://github.com/gzhanlei/uxplay-android)，GPL 的传染性要求整体以 GPL-3.0 分发。
如果你不需要 AirPlay，可以移除 `com.codelphi.airplay` 包与对应 native 库，其余代码可自行选择许可证。

第三方组件与各自许可见 [NOTICE](NOTICE)。
