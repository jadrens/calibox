import java.lang.reflect.Method;

// Launched only at shutdown through app_process as UID 2000 (the same UID that
// posts the notification). This is not an Android application or a service.
public final class NotificationCancel {
    public static void main(String[] args) throws Exception {
        if (args.length != 2) throw new IllegalArgumentException("tag and id required");

        Class<?> binderClass = Class.forName("android.os.IBinder");
        Object binder = Class.forName("android.os.ServiceManager")
                .getMethod("getService", String.class).invoke(null, "notification");
        Object manager = Class.forName("android.app.INotificationManager$Stub")
                .getMethod("asInterface", binderClass).invoke(null, binder);
        int id = Integer.parseInt(args[1]);
        Method cancel = null;
        Object[] cancelArgs = null;
        for (Method method : manager.getClass().getMethods()) {
            if (!method.getName().equals("cancelNotificationWithTag")) continue;
            Class<?>[] types = method.getParameterTypes();
            if (types.length == 5) {
                cancel = method;
                cancelArgs = new Object[]{"com.android.shell", "com.android.shell", args[0], id, 0};
                break;
            }
            if (types.length == 4) {
                cancel = method;
                cancelArgs = new Object[]{"com.android.shell", args[0], id, 0};
                break;
            }
        }
        if (cancel == null)
            throw new NoSuchMethodException("INotificationManager.cancelNotificationWithTag");

        // The jar lives under root-only /data/adb. Load it as root, then use
        // the same UID as `cmd notification post` for the Binder call.
        Class<?> os = Class.forName("android.system.Os");
        os.getMethod("setgid", int.class).invoke(null, 2000);
        os.getMethod("setuid", int.class).invoke(null, 2000);
        cancel.invoke(manager, cancelArgs);
    }
}
