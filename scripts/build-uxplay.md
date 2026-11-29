# 构建 AirPlay 原生库（libairplay-jni.so）

本项目内嵌的 AirPlay 接收能力来自 [uxplay-android](https://github.com/gzhanlei/uxplay-android)
（UxPlay 的 Android 移植，GPL-3.0）。为了可选依赖与许可清晰，原生库不随仓库分发，
需要按下面步骤自行编译一次。

## 1. 准备

- Android Studio（自带 JDK 17 / CMake / Ninja），或手工安装：JDK 17 + Android SDK + NDK 26.1.10909125
- 网络可访问 GitHub（首次构建会下载 Gradle 与 AGP 依赖）

## 2. 克隆并打补丁

```powershell
git clone https://github.com/gzhanlei/uxplay-android.git
cd uxplay-android
python ..\scripts\apply_patch.py ..\patches\0001-tvcast-uxplay-modifications.patch
```

补丁做三件事（都服务于"返回键退出投屏"的体验）：

| 文件 | 改动 |
|---|---|
| `uxplay/lib/raop.h` / `raop.c` | 新增 `raop_stop_session()`：只关闭当前会话连接，保留 httpd 与 mDNS 广播 |
| 同上 | 新增 `raop_set_reject_window()`：冷却窗口内拒绝新的 RTSP 连接 |
| `app/src/main/cpp/airplay_jni.c` | 导出 `nativeStopSession()` / `nativeSetRejectWindow()` 给 Java |

## 3. 编译

```powershell
# 若 NDK 不在默认位置，在 uxplay-android/app/build.gradle 里加：
#   ndkPath "<你的 NDK 路径>"
#   ndkVersion "26.3.11579264"

.\gradlew assembleDebug
```

产物：

```
uxplay-android/app/build/outputs/apk/debug/app-debug.apk
uxplay-android/app/build/intermediates/.../armeabi-v7a/libairplay-jni.so
```

## 4. 放入本仓库

把 `libairplay-jni.so` 复制到：

```
<repo>/tools/airplay/out/libairplay-jni.so
```

之后 `tvcast/build.ps1` 会自动把它打进 APK 的 `lib/armeabi-v7a/`。
