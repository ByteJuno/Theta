package io.github.bytejuno.theta.plugin.hyperos.power;

import android.content.Context;
import io.github.bytejuno.theta.plugin.hyperos.HyperOsHook.Feature;
import android.os.Bundle;
import android.os.SystemClock;
import io.github.bytejuno.thetacore.sdk.HookEnvironment;
import io.github.bytejuno.thetacore.sdk.HookPlugin;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Enabled by selecting this plugin for the system slot. No settings or assistant role writes. */
public final class PowerHook implements HookPlugin {
    private static final String SHORTCUT = "com.miui.server.input.util.ShortCutActionsUtils";
    private final Gate gate = new Gate();

    static boolean assistant(Object function, Object source) {
        return "launch_voice_assistant".equals(function) &&
            ("long_press_power_key".equals(source) || "imperceptible_press_power_key".equals(source));
    }

    // Another dispatch may arrive from another thread while the wakeup call is still in flight.
    // Never swallow a call before a launch has actually succeeded or hold a lock during IPC.
    static final class Gate {
        private long last = -1;
        private boolean starting;
        boolean dispatch(LongSupplier clock, BooleanSupplier launch) {
            synchronized (this) {
                long now = clock.getAsLong();
                if (last >= 0 && now >= last && now - last < 750) return true;
                if (starting) return false;
                starting = true;
            }
            boolean sent = false;
            try {
                sent = launch.getAsBoolean();
                return sent;
            } catch (RuntimeException | LinkageError unavailable) {
                return false;
            } finally {
                synchronized (this) {
                    starting = false;
                    if (sent) last = clock.getAsLong();
                }
            }
        }
    }

    @Override public void install(HookEnvironment env) {
        if (!"system".equals(env.getTarget()) && !"android".equals(env.getTarget())
            && !"system_server".equals(env.getTarget())) return;
        try {
            Class<?> actions = Class.forName(SHORTCUT, false, env.getClassLoader());
            Field context = actions.getDeclaredField("mContext");
            if (!Context.class.isAssignableFrom(context.getType())) return;
            context.setAccessible(true);
            int count = 0;
            for (Class<?>[] signature : new Class<?>[][] {
                {String.class, String.class, Bundle.class, boolean.class},
                {String.class, String.class, Bundle.class, boolean.class, String.class}
            }) {
                try {
                    Method method = actions.getDeclaredMethod("triggerFunction", signature);
                    if (method.getReturnType() != boolean.class) continue;
                    env.beforeDeclaredMethod(method, call -> {
                        Object[] args = call.getArgs();
                        if (args.length != signature.length || !assistant(args[0], args[1])) return;
                        try {
                            Object owner = context.get(call.getThisObject());
                            if (owner instanceof Context caller && Feature.POWER.enabled(caller)
                                && gate.dispatch(SystemClock::uptimeMillis,
                                    () -> env.launchThetaWakeup(owner, null, false))) call.returnEarly(true);
                        } catch (IllegalAccessException | RuntimeException | LinkageError unavailable) {
                            // Preserve the original system shortcut.
                        }
                    });
                    count++;
                } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                    // HyperOS versions expose different overloads.
                }
            }
            env.logDiagnostic("HyperOS power shortcut hooks: " + count);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            env.logDiagnostic("HyperOS power shortcut unavailable");
        }
    }
}
