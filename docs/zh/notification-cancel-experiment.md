# 通知取消实验记录（已归档，不参与构建）

这份记录保留了 2026-09-27 在 Android 15 / API 35、arm64-v8a 设备上做过的 `app_process` 通知取消实验。原始 Java 代码见 [`NotificationCancel.java`](../notification-cancel-experiment/NotificationCancel.java)，C++ 退出调用见 [`main.cpp.fragment`](../notification-cancel-experiment/main.cpp.fragment)。English: [README.md](../notification-cancel-experiment/README.md)。它们只是历史备份，**不是当前部署方案**。

## 起因与最终取舍

`mihomod` 以 UID 2000 调用 `cmd notification post`，使用通知 tag `mihomo`。停机时这条通知不会自动消失。设备上的 `cmd notification post --help` 支持 `-c activity`，但 `cmd notification` 没有取消通知的子命令；`snooze` 不是取消，过期后还可能恢复。因此试过用一个仅在退出时执行的 Dex 调用通知服务。

实验确实能取消，但需要额外的 Dex 产物、JDK/`d8` 构建步骤、一次 `app_process` 启动，以及 Android Framework 内部接口。对当前需求，这些成本不值得。最终方案保留 `cmd notification post`，在正常退出时以**同一个 tag `mihomo`**更新通知标题为“已结束”，从而覆盖原通知而不是新增一条；结束通知不再带打开本地网页的 intent。它不会真正撤下通知，这是有意的简化。

## 关键实验与踩坑

1. 直接通过 `ActivityThread.systemMain()` 获取 Context 会因主线程未执行 `Looper.prepare()` 而异常；先执行 `Looper.prepareMainLooper()` 才能继续。
2. 通过该系统 Context 调用公开的 `NotificationManager.cancel(tag, id)`，系统把调用方识别为 `android:2000`，而原通知属于 `com.android.shell`，报 `SecurityException`。仅用 `createPackageContext("com.android.shell", ...)` 没有解决实际 `opPkg` 身份问题。
3. 改为反射 `INotificationManager.cancelNotificationWithTag`，明确传入 `com.android.shell` 作为包名和操作包名。以 shell UID 2000 调用后，一条临时测试通知从 `cmd notification list` 消失；以 root UID 0 调用则被拒绝，报 `Caller com.android.shell:0 cannot post for pkg com.android.shell`。
4. 设备上的 `/data/adb` 是 root-only（0700）。即使 Dex 文件自身可读，shell UID 也不能按路径进入目录。试过把 classpath 指向继承的 `/proc/self/fd/3`；设备上的 ART 没有找到 `NotificationCancel` 类，不能把这种做法当成已验证方案。
5. 最后让 `app_process` 先以 root 加载 Dex，再在 Java 代码中调用 `android.system.Os.setgid(2000)`、`setuid(2000)`，随后发出 Binder 取消请求。临时测试通知成功消失；把测试 Dex 设为仅 root 可读（0600）后仍成功。测试用的设备临时文件随后已删除。

旧构建流程在 NDK C++ 构建后还执行了：

```sh
javac --release 8 -Xlint:-options -d "$java_classes" src/NotificationCancel.java
d8 --min-api 34 --output "$java_dex" "$java_classes/NotificationCancel.class"
jar --create --file "$notification_staged" -C "$java_dex" classes.dex
```

然后把 JAR 放入 `dist/notification-cancel.jar`。当前 `build.sh` 已移除这些步骤，`dist/` 也不再包含该 JAR。

## 边界

实验只在上述设备上验证。`INotificationManager` 是内部接口，方法签名和权限规则可能随 Android 版本或 ROM 变化；代码只兼容测试时见到的四参数、五参数形式。进程被 `SIGKILL` 时无论如何都不能执行退出清理。归档代码不应直接视为通用的通知取消实现。

参考：[AOSP NotificationShellCmd](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/notification/NotificationShellCmd.java)、[Android NotificationManager.cancel](https://developer.android.com/reference/android/app/NotificationManager#cancel(java.lang.String,%20int))。
