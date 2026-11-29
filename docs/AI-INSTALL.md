# 用 AI 助手安装 TVCast（可直接复制的提示词）

下面这段提示词可以粘贴给支持执行命令的 AI 助手（Claude Code、Cursor、Codex CLI、
或任何能调用终端的 Agent）。它会按步骤安装 APK、授权、验证服务是否起来。

> 前提：你的电脑和电视在同一局域网，电视已开启 **ADB 调试**（Sony：设置 → 系统 →
> 关于 → 连续点「版本号」7 次 → 开发者选项 → USB 调试/网络调试），并且知道电视 IP。

---

## 提示词（复制以下全部内容）

```text
你是一名 Android TV 调试助手。请帮我在电视上安装并验证 TVCast 投屏接收端。

环境：
- 我的电脑：Windows，已安装 platform-tools（adb 可用）
- 电视 IP：<填入电视 IP，例如 192.168.1.50>
- 电视系统：Android TV 11 及以上
- 安装包：TVCast-receiver.apk（我会把它放在当前目录）

请严格按顺序执行，每步失败就停下来告诉我原因和补救办法：

1. 连接设备
   adb start-server
   adb connect <电视IP>:5555
   adb devices
   确认列表里出现 <电视IP>:5555 且状态为 device。若为 offline，先 adb disconnect 再重连。

2. 确认架构与系统版本
   adb shell getprop ro.product.cpu.abilist
   adb shell getprop ro.build.version.release
   APK 只包含 armeabi-v7a 原生库；如果 abilist 里没有 armeabi-v7a，请停止并告诉我。

3. 安装
   adb install -r TVCast-receiver.apk
   若提示 INSTALL_FAILED_UPDATE_INCOMPATIBLE，说明已装过不同签名的版本，
   执行 adb uninstall com.tvcast.receiver 后重装。

4. 授权（Android 12+ 需要）
   adb shell pm grant com.tvcast.receiver android.permission.POST_NOTIFICATIONS
   adb shell pm grant com.tvcast.receiver android.permission.ACCESS_FINE_LOCATION
   adb shell pm grant com.tvcast.receiver android.permission.NEARBY_WIFI_DEVICES

5. 启动并确认服务
   adb shell am start -n com.tvcast.receiver/.MainActivity
   adb logcat -c
   sleep 8
   adb logcat -d | findstr /C:"SSDP 已启动" /C:"已广播 ssdp:alive" /C:"_airplay._tcp"
   期望看到 DLNA 的 ssdp:alive 和 AirPlay 的 _airplay._tcp 注册日志。

6. 抓一张界面截图确认状态
   adb shell screencap -p /sdcard/tvcast.png
   adb pull /sdcard/tvcast.png .
   告诉我：右上角胶囊显示什么、DLNA/AirPlay/Miracast 三个按钮的圆点颜色。

7. 可选：设置设备名（手机投屏列表里看到的名字）
   通过应用界面「设备设置」修改，或直接告诉我你想用的名字，指导我在界面上操作。

8. 可选：验证 Miracast 是否可用
   adb shell dumpsys wifi | findstr /C:"WFD enabled"
   adb shell pm list features | findstr /C:"wifi.direct"
   如果 wifi.direct 不存在，明确告诉我"这台电视做不了 Miracast 接收端"。

注意：
- 不要修改系统分区，不要尝试 root。
- 不要卸载系统自带的投屏服务。
- 每一步把实际命令输出（截断到 20 行以内）贴给我。
```

---

## 手动安装（不使用 AI）

```bash
adb connect <电视IP>:5555
adb install -r TVCast-receiver.apk
adb shell appops set com.tvcast.receiver SYSTEM_ALERT_WINDOW allow   # 可选，便于镜像页自动弹出
adb shell am start -n com.tvcast.receiver/.MainActivity
```

在手机上打开「投屏」或 iPhone 的「屏幕镜像」，选择电视名称即可。

## 常见问题

| 现象 | 排查 |
|---|---|
| `adb connect` 被拒绝 | 电视的「网络调试」没开，或 IP 变了；在电视设置里重新开启 |
| 安装报 `INSTALL_FAILED_NO_MATCHING_ABIS` | 电视不是 armeabi-v7a/arm32，需要自行编译对应架构原生库 |
| 手机搜不到电视 | 确认电视和手机在同一 Wi-Fi；看应用「运行日志」是否有 `ssdp:alive` / `_airplay._tcp` |
| AirPlay 列表里能看到但连不上 | 退出投屏后有 3 秒冷却（故意拒绝新连接），等几秒再试 |
| Miracast 搜不到 | 见 README 的「Miracast 注意事项」，很多电视需要系统原生支持或 root |
