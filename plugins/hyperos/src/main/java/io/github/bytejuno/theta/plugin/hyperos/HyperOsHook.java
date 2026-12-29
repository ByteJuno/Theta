package io.github.bytejuno.theta.plugin.hyperos;

import android.content.Context;
import android.provider.Settings;
import io.github.bytejuno.theta.plugin.hyperos.power.PowerHook;
import io.github.bytejuno.theta.plugin.hyperos.search.SearchHook;
import io.github.bytejuno.thetacore.sdk.HookEnvironment;
import io.github.bytejuno.thetacore.sdk.HookPlugin;

/** Single install, two independently enabled scopes. Read user intent again on every gesture. */
public final class HyperOsHook implements HookPlugin {
    public enum Feature {
        POWER("system", "theta_hyperos_power_assistant"),
        SEARCH("com.miui.voiceassist", "theta_hyperos_navigation_search");

        public final String target;
        private final String key;

        Feature(String target, String key) {
            this.target = target;
            this.key = key;
        }

        public String readCommand() {
            return "settings --user current get secure " + key;
        }

        public String updateCommand(boolean enabled) {
            return "settings --user current put secure " + key + (enabled ? " 1" : " 0") + " && " + readCommand();
        }

        public boolean enabled(Context context) {
            try {
                return "1".equals(Settings.Secure.getString(context.getContentResolver(), key));
            } catch (RuntimeException unavailable) {
                return false;
            }
        }

        static Feature forTarget(String target) {
            if ("android".equals(target) || "system_server".equals(target)) return POWER;
            for (Feature feature : values()) if (feature.target.equals(target)) return feature;
            return null;
        }
    }

    @Override public void install(HookEnvironment environment) {
        Feature feature = Feature.forTarget(environment.getTarget());
        if (feature == Feature.POWER) new PowerHook().install(environment);
        if (feature == Feature.SEARCH) new SearchHook().install(environment);
    }
}
