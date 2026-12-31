package com.zeroxcryp;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Private SharedPreferences store containing ONLY the session JWT token and
 * local biometric unlock preferences.
 * Never persists vault_key_b64, encryption phrases, or user passwords.
 */
public final class SessionStore {
    private static final String PREFS_NAME = "zeroxcryp_session";
    private static final String KEY_TOKEN = "zeroxcryp_token";
    private static final String KEY_BIOMETRIC_ENABLED = "biometric_enabled";
    private static final String KEY_BIOMETRIC_PREF_SET = "biometric_pref_set";
    private static final String KEY_HAS_LOGGED_IN_WITH_PASSWORD = "has_logged_in_with_password";
    private static final String LEGACY_PREF_SERVER_URL = "server_url";
    private static final String LEGACY_PREF_API_TOKEN = "api_token";

    private final SharedPreferences prefs;

    public SessionStore(Context context) {
        this.prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public String getToken() {
        return prefs.getString(KEY_TOKEN, "");
    }

    public void saveToken(String token) {
        String clean = token == null ? "" : token.trim();
        if (clean.isEmpty()) {
            clear();
        } else {
            prefs.edit().putString(KEY_TOKEN, clean).apply();
        }
    }

    public void clear() {
        prefs.edit().remove(KEY_TOKEN).apply();
    }

    public boolean hasToken() {
        return !getToken().isEmpty();
    }

    public boolean isBiometricEnabled() {
        return prefs.getBoolean(KEY_BIOMETRIC_ENABLED, false);
    }

    public void setBiometricEnabled(boolean enabled) {
        prefs.edit()
            .putBoolean(KEY_BIOMETRIC_ENABLED, enabled)
            .putBoolean(KEY_BIOMETRIC_PREF_SET, true)
            .apply();
    }

    public boolean hasLoggedInWithPassword() {
        return prefs.getBoolean(KEY_HAS_LOGGED_IN_WITH_PASSWORD, false);
    }

    /**
     * Marks that the user completed a password login (or registration).
     * Enables biometric unlock automatically on first login if hardware/enrollment is available.
     * Preserves an explicit user toggle made previously in Profile.
     */
    public void markPasswordLoginSuccess(boolean biometricAvailable) {
        SharedPreferences.Editor editor = prefs.edit();
        editor.putBoolean(KEY_HAS_LOGGED_IN_WITH_PASSWORD, true);
        if (!prefs.contains(KEY_BIOMETRIC_PREF_SET) && biometricAvailable) {
            editor.putBoolean(KEY_BIOMETRIC_ENABLED, true);
            editor.putBoolean(KEY_BIOMETRIC_PREF_SET, true);
        }
        editor.apply();
    }

    public static void cleanupLegacyPrefs(SharedPreferences activityPrefs) {
        if (activityPrefs == null) return;
        if (activityPrefs.contains(LEGACY_PREF_API_TOKEN)
            || activityPrefs.contains(LEGACY_PREF_SERVER_URL)) {
            activityPrefs.edit()
                .remove(LEGACY_PREF_API_TOKEN)
                .remove(LEGACY_PREF_SERVER_URL)
                .apply();
        }
    }
}
