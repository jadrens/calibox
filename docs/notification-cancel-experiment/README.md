# Notification cancel experiment (archived, not part of the build)

中文版：[docs/zh/notification-cancel-experiment.md](../zh/notification-cancel-experiment.md).

This records the `app_process` notification-cancel experiment done on 2026-09-27 on an Android 15 / API 35, arm64-v8a device. The original Java code is in `NotificationCancel.java` in this directory, and the C++ exit call is in `main.cpp.fragment`. They are only a historical backup and **not the current deployment**.

## Why, and what was chosen

`mihomod` called `cmd notification post` as UID 2000 with the notification tag `mihomo`. That notification did not go away when the service stopped. The device's `cmd notification post --help` supports `-c activity`, but `cmd notification` has no subcommand to cancel a notification; `snooze` is not a cancel and the notification can come back when it expires. So a Dex that calls the notification service, run only on exit, was tried.

The experiment did cancel the notification, but it needed an extra Dex artifact, a JDK/`d8` build step, an `app_process` launch and internal Android framework interfaces. For the need at hand this was not worth it. The final approach kept `cmd notification post` and, on a normal exit, updated the notification with the **same tag `mihomo`** to the title "Stopped", replacing the original rather than adding another; the stopped notification no longer carries the intent that opens the local web page. It does not actually remove the notification; this is a deliberate simplification.

## Key findings and pitfalls

1. Getting a Context directly through `ActivityThread.systemMain()` throws because the main thread has not called `Looper.prepare()`; calling `Looper.prepareMainLooper()` first lets it continue.
2. Calling the public `NotificationManager.cancel(tag, id)` through that system Context, the system identifies the caller as `android:2000`, while the original notification belongs to `com.android.shell`, so it throws `SecurityException`. Using `createPackageContext("com.android.shell", ...)` alone did not fix the actual `opPkg` identity.
3. Switching to reflection on `INotificationManager.cancelNotificationWithTag`, passing `com.android.shell` explicitly as both package and op package: called as shell UID 2000, a temporary test notification disappeared from `cmd notification list`; called as root UID 0 it was refused with `Caller com.android.shell:0 cannot post for pkg com.android.shell`.
4. `/data/adb` on the device is root-only (0700). Even when the Dex file itself is readable, the shell UID cannot traverse the directory by path. Pointing the classpath at an inherited `/proc/self/fd/3` was tried; the device's ART did not find the `NotificationCancel` class, so this cannot be treated as a verified approach.
5. Finally, `app_process` loaded the Dex as root first, then the Java code called `android.system.Os.setgid(2000)` and `setuid(2000)` before making the Binder cancel request. The temporary test notification disappeared, and it still worked with the test Dex made readable by root only (0600). The temporary files on the device were deleted afterwards.

After the NDK C++ build, the old build flow also ran:

```sh
javac --release 8 -Xlint:-options -d "$java_classes" src/NotificationCancel.java
d8 --min-api 34 --output "$java_dex" "$java_classes/NotificationCancel.class"
jar --create --file "$notification_staged" -C "$java_dex" classes.dex
```

and put the JAR at `dist/notification-cancel.jar`. The current `build.sh` no longer has these steps, and `dist/` no longer contains the JAR.

## Limits

The experiment was verified only on the device above. `INotificationManager` is an internal interface whose method signatures and permission rules may change between Android versions or ROMs; the code only handles the four- and five-argument forms seen during testing. Nothing can run exit cleanup when the process is killed with `SIGKILL`. The archived code should not be taken as a general notification-cancel implementation.

References: [AOSP NotificationShellCmd](https://android.googlesource.com/platform/frameworks/base/+/master/services/core/java/com/android/server/notification/NotificationShellCmd.java), [Android NotificationManager.cancel](https://developer.android.com/reference/android/app/NotificationManager#cancel(java.lang.String,%20int)).
