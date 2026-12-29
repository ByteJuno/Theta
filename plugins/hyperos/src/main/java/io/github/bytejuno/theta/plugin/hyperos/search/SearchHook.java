package io.github.bytejuno.theta.plugin.hyperos.search;

import android.app.Service;
import io.github.bytejuno.theta.plugin.hyperos.HyperOsHook.Feature;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.PermissionInfo;
import android.content.pm.ServiceInfo;
import io.github.bytejuno.thetacore.sdk.HookEnvironment;
import io.github.bytejuno.thetacore.sdk.HookPlugin;
import java.lang.reflect.Method;

/** Separate opt-in XiaoAI slot. Never starts a disabled service or grants a permission. */
public final class SearchHook implements HookPlugin {
    private static final String TARGET = "com.miui.voiceassist";
    private static final String SERVICE = "com.xiaomi.voiceassistant.VoiceService";
    private static final String PROVIDER = "com.google.android.googlequicksearchbox";
    private static final String SEARCH = "android.app.contextualsearch.action.LAUNCH_CONTEXTUAL_SEARCH";

    static int entry(String action, String function, String trigger, String from) {
        if (!Intent.ACTION_ASSIST.equals(action) || !"start_screen_recognition".equals(function)
                || !"NavLongPress".equals(trigger)) return 0;
        if ("long_press_home_key".equals(from)) return 2;
        return "long_press_fullscreen_gesture_line".equals(from) || "two_gesture_long_press".equals(from) ? 1 : 0;
    }

    static boolean protectedService(boolean exported, int permissionLevel) {
        return !exported || permissionLevel == PermissionInfo.PROTECTION_SIGNATURE;
    }

    private static boolean eligible(Service service) throws PackageManager.NameNotFoundException {
        if (!TARGET.equals(service.getPackageName())) return false;
        int system = ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP;
        if ((service.getApplicationInfo().flags & system) == 0) return false;
        PackageManager pm = service.getPackageManager();
        ServiceInfo info = pm.getServiceInfo(new ComponentName(service, SERVICE),
            PackageManager.ComponentInfoFlags.of(0));
        int level = info.permission == null ? -1 : pm.getPermissionInfo(info.permission, 0).getProtection();
        return protectedService(info.exported, level);
    }

    @SuppressWarnings("DiscouragedApi")
    private static boolean search(Context context, int entry) throws ReflectiveOperationException {
        if (context.checkSelfPermission("android.permission.ACCESS_CONTEXTUAL_SEARCH")
                != PackageManager.PERMISSION_GRANTED) return false;
        int config = context.getResources().getIdentifier("config_defaultContextualSearchPackageName", "string", "android");
        if (config == 0 || !PROVIDER.equals(context.getString(config))) return false;
        if (context.getPackageManager().queryIntentActivities(new Intent(SEARCH).setPackage(PROVIDER),
                PackageManager.ResolveInfoFlags.of(0)).isEmpty()) return false;
        Class<?> type = Class.forName("android.app.contextualsearch.ContextualSearchManager");
        Object manager = context.getSystemService(type);
        if (manager == null) return false;
        Method start = manager.getClass().getMethod("startContextualSearch", int.class);
        if (start.getReturnType() != void.class && start.getReturnType() != boolean.class) return false;
        Object result = start.invoke(manager, entry);
        return start.getReturnType() == void.class || Boolean.TRUE.equals(result);
    }

    @Override public void install(HookEnvironment env) {
        if (!TARGET.equals(env.getTarget())) return;
        try {
            Class<?> type = Class.forName(SERVICE, false, env.getClassLoader());
            if (!Service.class.isAssignableFrom(type)) return;
            Method method = type.getDeclaredMethod("onStartCommand", Intent.class, int.class, int.class);
            if (method.getReturnType() != int.class) return;
            env.beforeDeclaredMethod(method, call -> {
                Object[] args = call.getArgs();
                if (!(call.getThisObject() instanceof Service service) || args.length != 3 ||
                    !(args[0] instanceof Intent intent) || !(args[2] instanceof Integer startId)) return;
                try {
                    int point = entry(intent.getAction(), intent.getStringExtra("voice_assist_function_key"),
                        intent.getStringExtra("triggerType"), intent.getStringExtra("voice_assist_start_from_key"));
                    if (point == 0 || !Feature.SEARCH.enabled(service) || !eligible(service) || !search(service, point)) return;
                } catch (ReflectiveOperationException | PackageManager.NameNotFoundException |
                         RuntimeException | LinkageError unavailable) {
                    return;
                }
                call.returnEarly(Service.START_NOT_STICKY);
                try {
                    if (service.stopSelfResult(startId)) service.stopForeground(Service.STOP_FOREGROUND_REMOVE);
                } catch (RuntimeException ignored) {
                    // Never run a second search after a successful dispatch.
                }
            });
            env.logDiagnostic("HyperOS navigation search hook installed");
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            env.logDiagnostic("HyperOS navigation search unavailable");
        }
    }
}
