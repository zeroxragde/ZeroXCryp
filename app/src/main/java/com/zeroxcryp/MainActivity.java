package com.zeroxcryp;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.hardware.fingerprint.FingerprintManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.text.method.HideReturnsTransformationMethod;
import android.text.method.PasswordTransformationMethod;
import android.view.DragEvent;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.SecretKey;

public class MainActivity extends Activity {
    private static final String TAB_NOTES = "notes";
    private static final String TAB_ACCESSES = "accesses";
    private static final String TAB_PROFILE = "profile";

    private static final String SORT_CUSTOM = "custom";
    private static final String SORT_NEWEST = "newest";
    private static final String SORT_OLDEST = "oldest";
    private static final String SORT_AZ = "az";
    private static final float CONTENT_SIDE_DP = 16f;
    private static final float NAV_TAB_MARGIN_DP = 4f;

    private ApiClient apiClient;
    private SessionStore sessionStore;

    // Sensitive vault key exists ONLY in memory while authenticated.
    private SecretKey vaultKey;

    private String userName = "";
    private String userEmail = "";
    private int userSessionDays = 0;
    private boolean userSessionConfigured = false;
    private boolean userSessionNeverExpires = true;
    private String userCreatedAt = "";

    private final List<VaultItem> allItems = new ArrayList<>();

    private String authMode = "login";
    private String activeTab = TAB_NOTES;
    private String sortMode = SORT_CUSTOM;
    private String searchQuery = "";
    private boolean isRefreshing = false;
    private String draggingItemId = null;
    private boolean dragDropHandled = false;

    // Dashboard dynamic view references
    private TextView headerGreetingView;
    private TextView noteCountBadge;
    private TextView accessCountBadge;
    private TextView sortLabelView;
    private LinearLayout toolbarContainer;
    private LinearLayout listContainer;
    private FrameLayout contentHost;
    private ScrollView listScrollView;
    private ScrollView profileScrollView;
    private FrameLayout fabButton;
    private ProgressBar headerSpinner;

    private View navNotesTab;
    private View navAccessesTab;
    private View navProfileTab;
    private ImageView navNotesIcon;
    private ImageView navAccessesIcon;
    private ImageView navProfileIcon;
    private TextView navNotesText;
    private TextView navAccessesText;
    private TextView navProfileText;

    // Profile tab references
    private EditText profileNameInput;
    private EditText profileDaysInput;
    private View profileDaysGroup;
    private TextView profileNeverBtn;
    private TextView profileDaysBtn;
    private TextView profileSessionStatus;
    private boolean profileNeverSelected = true;
    private TextView profileErrorText;
    private TextView profileDisplayName;
    private TextView profileAvatar;
    private TextView profileNotesStat;
    private TextView profileAccessesStat;
    private TextView profileSaveBtn;

    private Dialog activeDialog;
    private CancellationSignal biometricCancelSignal;
    private boolean biometricPromptInFlight = false;
    private boolean biometricNegativeClicked = false;
    private String prefillLoginEmail = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().setStatusBarColor(UiTheme.BG);
        getWindow().setNavigationBarColor(UiTheme.BG);
        getWindow().setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE
        );

        SessionStore.cleanupLegacyPrefs(getPreferences(MODE_PRIVATE));
        sessionStore = new SessionStore(this);
        apiClient = new ApiClient();

        restoreSessionOrShowAuth();
    }

    @Override
    protected void onDestroy() {
        cancelBiometricPrompt();
        dismissActiveDialog();
        if (apiClient != null) {
            apiClient.shutdown();
        }
        vaultKey = null;
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (activeDialog != null && activeDialog.isShowing()) {
            activeDialog.dismiss();
            return;
        }
        if (vaultKey != null && !TAB_NOTES.equals(activeTab)) {
            selectTab(TAB_NOTES);
            return;
        }
        super.onBackPressed();
    }

    private int dp(float val) {
        return UiTheme.dp(this, val);
    }

    private void dismissActiveDialog() {
        if (activeDialog != null && activeDialog.isShowing()) {
            try {
                activeDialog.dismiss();
            } catch (Exception ignored) {
            }
        }
        activeDialog = null;
    }

    private void showToast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private void hideKeyboard(View v) {
        if (v == null) return;
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
        }
    }

    private void copyToClipboard(String label, String text, String toastMsg) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text == null ? "" : text));
            showToast(toastMsg);
        } else {
            showToast("No se pudo acceder al portapapeles.");
        }
    }

    // -------------------------------------------------------------------------
    // Session restoration & auth flow
    // -------------------------------------------------------------------------

    private void restoreSessionOrShowAuth() {
        String savedToken = sessionStore.getToken();
        if (savedToken.isEmpty()) {
            apiClient.setBearerToken("");
            showAuthView("");
            return;
        }
        apiClient.setBearerToken(savedToken);
        if (isBiometricAvailable() && sessionStore.isBiometricEnabled()) {
            showBiometricLockView();
            return;
        }
        verifySessionAndOpenDashboard();
    }

    private void verifySessionAndOpenDashboard() {
        showSplashView("Verificando sesión…");
        apiClient.getMe(new ApiClient.Callback<JSONObject>() {
            @Override
            public void onSuccess(JSONObject result) {
                try {
                    applyUserJson(result);
                    String keyB64 = result.optString("vault_key_b64", "");
                    vaultKey = VaultCrypto.importKey(keyB64);
                    loadItemsAndOpenDashboard(true);
                } catch (Exception e) {
                    clearSessionState();
                    showAuthView("No se pudo importar la clave de cifrado.");
                }
            }

            @Override
            public void onError(ApiClient.ApiError error) {
                if (error.isNetworkError || error.statusCode == 503 || error.statusCode == 0) {
                    showConnectionErrorView(error.getMessage());
                } else {
                    clearSessionState();
                    showAuthView(error.statusCode == 401 ? "" : error.getMessage());
                }
            }
        });
    }

    @SuppressWarnings("deprecation")
    private boolean isBiometricAvailable() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                BiometricManager bm = getSystemService(BiometricManager.class);
                if (bm == null) return false;
                int res = bm.canAuthenticate(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.BIOMETRIC_WEAK
                );
                return res == BiometricManager.BIOMETRIC_SUCCESS;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                BiometricManager bm = getSystemService(BiometricManager.class);
                if (bm == null) return false;
                return bm.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager pm = getPackageManager();
                if (pm == null || !pm.hasSystemFeature(PackageManager.FEATURE_FINGERPRINT)) {
                    return false;
                }
                FingerprintManager fm = (FingerprintManager) getSystemService(Context.FINGERPRINT_SERVICE);
                return fm != null && fm.isHardwareDetected() && fm.hasEnrolledFingerprints();
            }
            return false;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void cancelBiometricPrompt() {
        biometricPromptInFlight = false;
        if (biometricCancelSignal != null) {
            try {
                biometricCancelSignal.cancel();
            } catch (Exception ignored) {
            }
            biometricCancelSignal = null;
        }
    }

    private void showBiometricLockView() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setBackgroundColor(UiTheme.BG);
        root.setPadding(dp(24), dp(32), dp(24), dp(28));

        LinearLayout brandWrap = new LinearLayout(this);
        brandWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        brandWrap.addView(buildBrandHeader(false));
        root.addView(brandWrap, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(dp(24), dp(28), dp(24), dp(24));
        card.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 18));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cardLp.topMargin = dp(28);
        root.addView(card, cardLp);

        FrameLayout iconWrap = new FrameLayout(this);
        iconWrap.setBackground(UiTheme.rounded(this, UiTheme.BLUE_SOFT, UiTheme.BLUE, 18));
        iconWrap.addView(UiTheme.icon(this, R.drawable.ic_shield, UiTheme.BLUE_TEXT, 30),
            new FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER));
        card.addView(iconWrap, new LinearLayout.LayoutParams(dp(64), dp(64)));

        TextView title = UiTheme.label(this, "Bóveda bloqueada", 22f, UiTheme.TEXT, true);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, dp(18), 0, 0);
        card.addView(title);

        TextView copy = UiTheme.label(
            this,
            "Verifica tu huella o rostro para desbloquear tu sesión guardada en ZeroXCryp.",
            13.5f,
            UiTheme.MUTED,
            false
        );
        copy.setGravity(Gravity.CENTER);
        copy.setLineSpacing(dp(3), 1f);
        copy.setPadding(0, dp(8), 0, 0);
        card.addView(copy);

        TextView statusView = buildErrorText("");
        statusView.setGravity(Gravity.CENTER);
        card.addView(statusView, matchWrapTop(dp(14), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView unlockBtn = buildPrimaryButton("Desbloquear con biometría");
        card.addView(unlockBtn, matchWrapTop(dp(20), dp(48)));
        unlockBtn.setOnClickListener(v -> promptBiometricUnlock(statusView));

        TextView usePasswordBtn = buildSecondaryButton("Usar contraseña");
        card.addView(usePasswordBtn, matchWrapTop(dp(10), dp(46)));
        usePasswordBtn.setOnClickListener(v -> {
            cancelBiometricPrompt();
            clearSessionState();
            authMode = "login";
            showAuthView("");
        });

        setContentView(root);
        root.post(() -> promptBiometricUnlock(statusView));
    }

    private void promptBiometricUnlock(TextView statusView) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            verifySessionAndOpenDashboard();
            return;
        }
        if (!isBiometricAvailable()) {
            verifySessionAndOpenDashboard();
            return;
        }
        if (biometricPromptInFlight) {
            return;
        }
        cancelBiometricPrompt();
        showInlineError(statusView, "");
        biometricNegativeClicked = false;
        biometricPromptInFlight = true;
        biometricCancelSignal = new CancellationSignal();

        try {
            BiometricPrompt.Builder builder = new BiometricPrompt.Builder(this)
                .setTitle("Desbloquear ZeroXCryp")
                .setSubtitle("Confirma tu identidad para abrir tu bóveda")
                .setNegativeButton("Usar contraseña", getMainExecutor(), (dialog, which) -> {
                    biometricNegativeClicked = true;
                    cancelBiometricPrompt();
                    clearSessionState();
                    authMode = "login";
                    showAuthView("");
                });

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_STRONG
                        | BiometricManager.Authenticators.BIOMETRIC_WEAK
                );
            }

            BiometricPrompt prompt = builder.build();
            prompt.authenticate(
                biometricCancelSignal,
                getMainExecutor(),
                new BiometricPrompt.AuthenticationCallback() {
                    @Override
                    public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                        biometricPromptInFlight = false;
                        biometricCancelSignal = null;
                        if (isFinishing() || isDestroyed()) return;
                        verifySessionAndOpenDashboard();
                    }

                    @Override
                    public void onAuthenticationFailed() {
                        if (isFinishing() || isDestroyed()) return;
                        showInlineError(statusView, "Biometría no reconocida. Intenta de nuevo.");
                    }

                    @Override
                    public void onAuthenticationError(int errorCode, CharSequence errString) {
                        biometricPromptInFlight = false;
                        biometricCancelSignal = null;
                        if (biometricNegativeClicked || isFinishing() || isDestroyed()) return;
                        if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_CANCELED
                            || errorCode == BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED) {
                            showInlineError(statusView, "Desbloqueo cancelado. Pulsa el botón para reintentar.");
                        } else if (errString != null && errString.length() > 0) {
                            showInlineError(statusView, errString.toString());
                        } else {
                            showInlineError(statusView, "No se pudo validar tu biometría.");
                        }
                    }
                }
            );
        } catch (Throwable t) {
            biometricPromptInFlight = false;
            biometricCancelSignal = null;
            showInlineError(statusView, "Error al iniciar biometría. Puedes usar tu contraseña.");
        }
    }

    private void applyUserJson(JSONObject obj) {
        if (obj == null) return;
        if (obj.has("name")) userName = obj.optString("name", userName);
        if (obj.has("email")) userEmail = obj.optString("email", userEmail);
        if (obj.has("session_days_configured")) {
            userSessionConfigured = obj.optBoolean("session_days_configured", userSessionConfigured);
        }
        if (obj.has("session_days")) {
            userSessionDays = Math.max(0, obj.optInt("session_days", userSessionDays));
        }
        if (obj.has("session_never_expires")) {
            userSessionNeverExpires = obj.optBoolean("session_never_expires", userSessionDays == 0);
        } else if (obj.has("session_days")) {
            userSessionNeverExpires = (userSessionDays == 0);
        }
        if (obj.has("created_at")) userCreatedAt = obj.optString("created_at", userCreatedAt);
    }

    private void clearSessionState() {
        cancelBiometricPrompt();
        sessionStore.clear();
        apiClient.setBearerToken("");
        vaultKey = null;
        allItems.clear();
        userName = "";
        userEmail = "";
        userSessionDays = 0;
        userSessionConfigured = false;
        userSessionNeverExpires = true;
        profileNeverSelected = true;
        userCreatedAt = "";
        searchQuery = "";
        sortMode = SORT_CUSTOM;
        activeTab = TAB_NOTES;
        draggingItemId = null;
        dragDropHandled = false;
        dismissActiveDialog();
    }

    private void handleUnauthorized(String message) {
        clearSessionState();
        showAuthView(message == null || message.isEmpty()
            ? "Tu sesión expiró; inicia sesión nuevamente."
            : message);
    }

    private void loadItemsAndOpenDashboard(boolean openDashboardAfter) {
        if (vaultKey == null) {
            handleUnauthorized("La clave de cifrado no está disponible.");
            return;
        }
        isRefreshing = true;
        if (headerSpinner != null) headerSpinner.setVisibility(View.VISIBLE);
        apiClient.listItems(new ApiClient.Callback<JSONArray>() {
            @Override
            public void onSuccess(JSONArray array) {
                isRefreshing = false;
                if (headerSpinner != null) headerSpinner.setVisibility(View.GONE);
                allItems.clear();
                for (int i = 0; i < array.length(); i++) {
                    JSONObject obj = array.optJSONObject(i);
                    if (obj == null) continue;
                    VaultItem item = VaultItem.fromEncryptedJson(obj);
                    try {
                        JSONObject plain = VaultCrypto.decrypt(vaultKey, item.nonce, item.ciphertext);
                        item.applyDecryptedPayload(plain);
                    } catch (Exception ex) {
                        // AEADBadTagException or corrupt payload -> show as legacyLocked without crashing
                        item.legacyLocked = true;
                        item.title = getString(R.string.legacy_locked_title);
                    }
                    allItems.add(item);
                }
                if (openDashboardAfter) {
                    showDashboardView();
                } else {
                    refreshDashboardContent();
                }
            }

            @Override
            public void onError(ApiClient.ApiError error) {
                isRefreshing = false;
                if (headerSpinner != null) headerSpinner.setVisibility(View.GONE);
                if (error.statusCode == 401) {
                    handleUnauthorized(error.getMessage());
                } else if (openDashboardAfter) {
                    showConnectionErrorView(error.getMessage());
                } else {
                    showToast(error.getMessage());
                }
            }
        });
    }

    // -------------------------------------------------------------------------
    // Brand Header Component
    // -------------------------------------------------------------------------

    private LinearLayout buildBrandHeader(boolean compact) {
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);

        int logoSize = dp(compact ? 36 : 44);
        FrameLayout logoBox = new FrameLayout(this);
        logoBox.setBackground(UiTheme.roundedGradient(this, 0xFF3B82F6, 0xFF254EDB, 0xFF5594FF, 12));
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.ic_launcher);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams imgLp = new FrameLayout.LayoutParams(logoSize, logoSize);
        logoBox.addView(logo, imgLp);
        brand.addView(logoBox, new LinearLayout.LayoutParams(logoSize, logoSize));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        colLp.leftMargin = dp(11);
        brand.addView(textCol, colLp);

        textCol.addView(UiTheme.label(this, "ZeroXCryp", compact ? 16f : 20f, UiTheme.TEXT, true));
        TextView tagline = UiTheme.eyebrow(this, getString(R.string.brand_tagline), UiTheme.SUBTLE);
        tagline.setTextSize(8.5f);
        tagline.setPadding(0, dp(2), 0, 0);
        textCol.addView(tagline);
        return brand;
    }

    private LinearLayout buildEncryptedBadge() {
        LinearLayout badge = new LinearLayout(this);
        badge.setOrientation(LinearLayout.HORIZONTAL);
        badge.setGravity(Gravity.CENTER_VERTICAL);
        badge.setPadding(dp(9), dp(5), dp(10), dp(5));
        badge.setBackground(UiTheme.rounded(this, UiTheme.GREEN_BG, UiTheme.GREEN_BORDER, 999));

        View dot = new View(this);
        dot.setBackground(UiTheme.circle(UiTheme.GREEN, 0, 0));
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotLp.rightMargin = dp(6);
        badge.addView(dot, dotLp);

        badge.addView(UiTheme.label(this, getString(R.string.encrypted_badge), 9.5f, UiTheme.GREEN_TEXT, true));
        return badge;
    }

    // -------------------------------------------------------------------------
    // Splash View
    // -------------------------------------------------------------------------

    private void showSplashView(String subtitle) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(UiTheme.BG);
        root.setPadding(dp(32), dp(32), dp(32), dp(32));

        root.addView(buildBrandHeader(false));

        ProgressBar spinner = new ProgressBar(this);
        spinner.setIndeterminate(true);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        spLp.topMargin = dp(28);
        root.addView(spinner, spLp);

        TextView label = UiTheme.label(this, subtitle, 13f, UiTheme.MUTED, false);
        LinearLayout.LayoutParams lbLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lbLp.topMargin = dp(14);
        root.addView(label, lbLp);

        setContentView(root);
    }

    // -------------------------------------------------------------------------
    // Connection Error View
    // -------------------------------------------------------------------------

    private void showConnectionErrorView(String detailMessage) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(UiTheme.BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(24), dp(32), dp(24), dp(28));
        root.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(root);

        root.addView(buildBrandHeader(false));

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(24), dp(22), dp(22));
        card.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 18));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cardLp.topMargin = dp(28);
        root.addView(card, cardLp);

        LinearLayout iconWrap = new LinearLayout(this);
        iconWrap.setGravity(Gravity.CENTER);
        iconWrap.setBackground(UiTheme.rounded(this, UiTheme.RED_BG, UiTheme.RED_BORDER, 14));
        iconWrap.addView(UiTheme.icon(this, R.drawable.ic_wifi_off, UiTheme.RED, 24));
        card.addView(iconWrap, new LinearLayout.LayoutParams(dp(48), dp(48)));

        TextView title = UiTheme.label(this, "Sin conexión al servidor", 21f, UiTheme.TEXT, true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        tLp.topMargin = dp(16);
        card.addView(title, tLp);

        String copyText = (detailMessage == null || detailMessage.trim().isEmpty())
            ? "No se pudo conectar con ZeroXCryp. Verifica que el servidor esté activo e intenta de nuevo."
            : detailMessage;
        TextView copy = UiTheme.label(this, copyText, 13.5f, UiTheme.MUTED, false);
        copy.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cLp.topMargin = dp(8);
        card.addView(copy, cLp);

        TextView retryBtn = buildPrimaryButton("Reintentar");
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(48)
        );
        rLp.topMargin = dp(22);
        card.addView(retryBtn, rLp);
        retryBtn.setOnClickListener(v -> restoreSessionOrShowAuth());

        String altUrl = apiClient.getAlternateLocalUrl();
        if (altUrl != null) {
            TextView altBtn = buildSecondaryButton("Probar " + altUrl);
            LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)
            );
            aLp.topMargin = dp(10);
            card.addView(altBtn, aLp);
            altBtn.setOnClickListener(v -> {
                apiClient.setBaseUrl(altUrl);
                restoreSessionOrShowAuth();
            });
        }

        if (sessionStore.hasToken()) {
            TextView goLogin = UiTheme.label(this, "Volver al inicio de sesión", 12.5f, UiTheme.BLUE_TEXT, true);
            goLogin.setGravity(Gravity.CENTER);
            goLogin.setPadding(dp(8), dp(14), dp(8), dp(4));
            card.addView(goLogin);
            goLogin.setOnClickListener(v -> {
                clearSessionState();
                showAuthView("");
            });
        }

        setContentView(scroll);
    }

    // -------------------------------------------------------------------------
    // Auth View (Login / Register native tabs)
    // -------------------------------------------------------------------------

    private void showAuthView(String initialError) {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(UiTheme.BG);
        scroll.setFillViewport(true);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22), dp(28), dp(22), dp(32));
        scroll.addView(root);

        // Top brand row + AES badge
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout brand = buildBrandHeader(false);
        LinearLayout.LayoutParams brandLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        topRow.addView(brand, brandLp);
        topRow.addView(buildEncryptedBadge());
        root.addView(topRow);

        // Hero tagline
        TextView hero = UiTheme.label(
            this,
            "Tus notas y accesos, cifrados en tu dispositivo.",
            13.5f,
            UiTheme.MUTED,
            false
        );
        hero.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        heroLp.topMargin = dp(18);
        root.addView(hero, heroLp);

        // Card container
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(20), dp(18), dp(20), dp(22));
        card.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER, 18));
        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        cardLp.topMargin = dp(20);
        root.addView(card, cardLp);

        // Segmented tabs: Iniciar sesión | Crear cuenta
        LinearLayout tabs = new LinearLayout(this);
        tabs.setOrientation(LinearLayout.HORIZONTAL);
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabs.setBackground(UiTheme.rounded(this, UiTheme.INPUT_BG, UiTheme.BORDER, 12));
        card.addView(tabs, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        boolean isLogin = "login".equals(authMode);
        TextView loginTab = buildSegmentTab(getString(R.string.auth_login_tab), isLogin);
        TextView registerTab = buildSegmentTab(getString(R.string.auth_register_tab), !isLogin);
        tabs.addView(loginTab, new LinearLayout.LayoutParams(0, dp(40), 1f));
        tabs.addView(registerTab, new LinearLayout.LayoutParams(0, dp(40), 1f));

        loginTab.setOnClickListener(v -> {
            if (!"login".equals(authMode)) {
                authMode = "login";
                showAuthView("");
            }
        });
        registerTab.setOnClickListener(v -> {
            if (!"register".equals(authMode)) {
                authMode = "register";
                showAuthView("");
            }
        });

        LinearLayout formArea = new LinearLayout(this);
        formArea.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams formLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        formLp.topMargin = dp(20);
        card.addView(formArea, formLp);

        if (isLogin) {
            buildLoginForm(formArea, initialError);
        } else {
            buildRegisterForm(formArea, initialError);
        }

        // Security footer
        LinearLayout foot = new LinearLayout(this);
        foot.setOrientation(LinearLayout.HORIZONTAL);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        footLp.topMargin = dp(20);
        root.addView(foot, footLp);
        foot.addView(UiTheme.icon(this, R.drawable.ic_shield, UiTheme.GREEN, 14));
        TextView footText = UiTheme.label(this, "  Cifrado local AES-256-GCM · App nativa", 11.5f, UiTheme.SUBTLE, false);
        foot.addView(footText);

        setContentView(scroll);
    }

    private TextView buildSegmentTab(String text, boolean active) {
        TextView tab = UiTheme.label(this, text, 13f, active ? UiTheme.TEXT : UiTheme.MUTED, active);
        tab.setGravity(Gravity.CENTER);
        if (active) {
            tab.setBackground(UiTheme.rounded(this, UiTheme.BLUE_SOFT, UiTheme.BLUE, 9));
        } else {
            tab.setBackground(UiTheme.ripple(this, Color.TRANSPARENT, 0, 0x22FFFFFF, 9));
        }
        return tab;
    }

    private void buildLoginForm(LinearLayout container, String initialError) {
        container.addView(UiTheme.label(this, "Qué bueno verte.", 22f, UiTheme.TEXT, true));
        TextView sub = UiTheme.label(this, "Entra a tu espacio personal para ver tus notas y accesos.", 12.5f, UiTheme.MUTED, false);
        sub.setPadding(0, dp(4), 0, dp(14));
        container.addView(sub);

        container.addView(fieldLabel("CORREO ELECTRÓNICO", 4));
        EditText emailInput = UiTheme.styledInput(
            this, "tu@correo.com",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        );
        if (prefillLoginEmail != null && !prefillLoginEmail.isEmpty()) {
            emailInput.setText(prefillLoginEmail);
        }
        container.addView(emailInput, matchWrapTop(dp(6), dp(48)));

        container.addView(fieldLabel("CONTRASEÑA DE CUENTA", 14));
        PasswordFieldWrap passWrap = buildPasswordField("Tu contraseña de cuenta");
        container.addView(passWrap.container, matchWrapTop(dp(6), dp(48)));

        LinearLayout forgotRow = new LinearLayout(this);
        forgotRow.setOrientation(LinearLayout.HORIZONTAL);
        forgotRow.setGravity(Gravity.END);
        TextView forgotLink = UiTheme.label(this, "¿Olvidaste tu contraseña?", 12f, UiTheme.BLUE_TEXT, true);
        forgotLink.setPadding(dp(8), dp(8), dp(2), dp(2));
        forgotRow.addView(forgotLink);
        container.addView(forgotRow, matchWrapTop(dp(2), ViewGroup.LayoutParams.WRAP_CONTENT));
        forgotLink.setOnClickListener(v -> {
            hideKeyboard(v);
            openForgotPasswordDialog(emailInput.getText().toString().trim());
        });

        TextView errorView = buildErrorText(initialError);
        container.addView(errorView, matchWrapTop(dp(10), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView recoverLockedBtn = buildSecondaryButton("Recuperar contraseña por correo");
        recoverLockedBtn.setVisibility(View.GONE);
        container.addView(recoverLockedBtn, matchWrapTop(dp(10), dp(44)));
        recoverLockedBtn.setOnClickListener(v -> {
            hideKeyboard(v);
            openForgotPasswordDialog(emailInput.getText().toString().trim());
        });

        TextView submitBtn = buildPrimaryButton("Entrar a mi espacio");
        container.addView(submitBtn, matchWrapTop(dp(14), dp(48)));

        TextView foot = UiTheme.label(
            this,
            "Tu bóveda se descifra automáticamente en memoria al iniciar sesión.",
            11f,
            UiTheme.SUBTLE,
            false
        );
        foot.setLineSpacing(dp(2), 1f);
        container.addView(foot, matchWrapTop(dp(14), ViewGroup.LayoutParams.WRAP_CONTENT));

        submitBtn.setOnClickListener(v -> {
            hideKeyboard(v);
            String email = emailInput.getText().toString().trim();
            String password = passWrap.input.getText().toString();
            prefillLoginEmail = email;
            if (email.isEmpty() || !email.contains("@")) {
                showInlineError(errorView, "Escribe un correo electrónico válido.");
                return;
            }
            if (password.isEmpty()) {
                showInlineError(errorView, "Escribe tu contraseña.");
                return;
            }
            showInlineError(errorView, "");
            recoverLockedBtn.setVisibility(View.GONE);
            submitBtn.setEnabled(false);
            submitBtn.setText("Entrando…");

            apiClient.login(email, password, new ApiClient.Callback<JSONObject>() {
                @Override
                public void onSuccess(JSONObject result) {
                    try {
                        String jwt = result.optString("token", "");
                        String keyB64 = result.optString("vault_key_b64", "");
                        if (jwt.isEmpty() || keyB64.isEmpty()) {
                            throw new IllegalStateException("No se recibió la clave de cifrado de la sesión.");
                        }
                        SecretKey imported = VaultCrypto.importKey(keyB64);
                        sessionStore.saveToken(jwt);
                        sessionStore.markPasswordLoginSuccess(isBiometricAvailable());
                        apiClient.setBearerToken(jwt);
                        vaultKey = imported;
                        applyUserJson(result);
                        loadItemsAndOpenDashboard(true);
                    } catch (Exception e) {
                        clearSessionState();
                        submitBtn.setEnabled(true);
                        submitBtn.setText("Entrar a mi espacio");
                        showInlineError(errorView, e.getMessage());
                    }
                }

                @Override
                public void onError(ApiClient.ApiError error) {
                    submitBtn.setEnabled(true);
                    submitBtn.setText("Entrar a mi espacio");
                    showInlineError(errorView, error.getMessage());
                    recoverLockedBtn.setVisibility(error.statusCode == 423 ? View.VISIBLE : View.GONE);
                }
            });
        });
    }

    private void openForgotPasswordDialog(String prefillEmail) {
        Dialog dialog = createDarkDialog();
        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 18));

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(20), dp(18), dp(20), dp(20));
        scroll.addView(inner);

        // Header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        TextView eyebrow = UiTheme.eyebrow(this, "RECUPERACIÓN · PASO 1 DE 2", UiTheme.BLUE_TEXT);
        TextView title = UiTheme.label(this, "Recuperar contraseña", 20f, UiTheme.TEXT, true);
        titleCol.addView(eyebrow);
        titleCol.addView(title);
        head.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout closeBtn = buildIconButton(R.drawable.ic_close, UiTheme.MUTED, 36);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        head.addView(closeBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        inner.addView(head);

        // Step 1 container
        LinearLayout step1 = new LinearLayout(this);
        step1.setOrientation(LinearLayout.VERTICAL);
        TextView step1Copy = UiTheme.label(
            this,
            "Ingresa tu correo registrado. Te enviaremos un código de 6 dígitos (expira en 15 minutos) para desbloquear tu cuenta.",
            12.5f,
            UiTheme.MUTED,
            false
        );
        step1Copy.setLineSpacing(dp(2), 1f);
        step1.addView(step1Copy, matchWrapTop(dp(10), ViewGroup.LayoutParams.WRAP_CONTENT));

        step1.addView(fieldLabel("CORREO ELECTRÓNICO", 14));
        EditText step1Email = UiTheme.styledInput(
            this, "tu@correo.com",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        );
        if (prefillEmail != null && !prefillEmail.isEmpty()) step1Email.setText(prefillEmail);
        step1.addView(step1Email, matchWrapTop(dp(6), dp(46)));

        TextView step1Error = buildErrorText("");
        step1.addView(step1Error, matchWrapTop(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView step1Info = UiTheme.label(this, "", 12f, UiTheme.GREEN_TEXT, false);
        step1Info.setLineSpacing(dp(2), 1f);
        step1Info.setPadding(dp(12), dp(9), dp(12), dp(9));
        step1Info.setBackground(UiTheme.rounded(this, UiTheme.GREEN_BG, UiTheme.GREEN_BORDER, 9));
        step1Info.setVisibility(View.GONE);
        step1.addView(step1Info, matchWrapTop(dp(10), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView sendCodeBtn = buildPrimaryButton("Enviar código");
        step1.addView(sendCodeBtn, matchWrapTop(dp(16), dp(46)));

        TextView haveCodeBtn = buildSecondaryButton("Ya tengo un código");
        step1.addView(haveCodeBtn, matchWrapTop(dp(10), dp(44)));
        inner.addView(step1);

        // Step 2 container
        LinearLayout step2 = new LinearLayout(this);
        step2.setOrientation(LinearLayout.VERTICAL);
        step2.setVisibility(View.GONE);
        TextView step2Copy = UiTheme.label(
            this,
            "Escribe el código de 6 dígitos que enviamos a tu correo y asigna una nueva contraseña. Tus datos cifrados permanecerán intactos.",
            12.5f,
            UiTheme.MUTED,
            false
        );
        step2Copy.setLineSpacing(dp(2), 1f);
        step2.addView(step2Copy, matchWrapTop(dp(10), ViewGroup.LayoutParams.WRAP_CONTENT));

        step2.addView(fieldLabel("CORREO ELECTRÓNICO", 14));
        EditText step2Email = UiTheme.styledInput(
            this, "tu@correo.com",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        );
        if (prefillEmail != null && !prefillEmail.isEmpty()) step2Email.setText(prefillEmail);
        step2.addView(step2Email, matchWrapTop(dp(6), dp(46)));

        step2.addView(fieldLabel("CÓDIGO DE 6 DÍGITOS", 12));
        EditText codeInput = UiTheme.styledInput(this, "000000", InputType.TYPE_CLASS_NUMBER);
        codeInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(6)});
        codeInput.setGravity(Gravity.CENTER);
        codeInput.setLetterSpacing(0.28f);
        codeInput.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        codeInput.setTextSize(18f);
        step2.addView(codeInput, matchWrapTop(dp(6), dp(48)));

        step2.addView(fieldLabel("NUEVA CONTRASEÑA (12+ CARACTERES)", 12));
        PasswordFieldWrap newPassWrap = buildPasswordField("Mínimo 12 caracteres");
        step2.addView(newPassWrap.container, matchWrapTop(dp(6), dp(46)));

        step2.addView(fieldLabel("CONFIRMAR NUEVA CONTRASEÑA", 12));
        PasswordFieldWrap confirmPassWrap = buildPasswordField("Repite tu nueva contraseña");
        step2.addView(confirmPassWrap.container, matchWrapTop(dp(6), dp(46)));

        TextView step2Error = buildErrorText("");
        step2.addView(step2Error, matchWrapTop(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout step2Actions = new LinearLayout(this);
        step2Actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView backBtn = buildSecondaryButton("Volver");
        step2Actions.addView(backBtn, new LinearLayout.LayoutParams(0, dp(46), 1f));
        TextView resetBtn = buildPrimaryButton("Cambiar contraseña");
        LinearLayout.LayoutParams rbLp = new LinearLayout.LayoutParams(0, dp(46), 1.4f);
        rbLp.leftMargin = dp(10);
        step2Actions.addView(resetBtn, rbLp);
        step2.addView(step2Actions, matchWrapTop(dp(16), ViewGroup.LayoutParams.WRAP_CONTENT));
        inner.addView(step2);

        Runnable showStep1 = () -> {
            eyebrow.setText("RECUPERACIÓN · PASO 1 DE 2");
            title.setText("Recuperar contraseña");
            step1.setVisibility(View.VISIBLE);
            step2.setVisibility(View.GONE);
            showInlineError(step2Error, "");
        };
        Runnable showStep2 = () -> {
            eyebrow.setText("RECUPERACIÓN · PASO 2 DE 2");
            title.setText("Nueva contraseña");
            String e = step1Email.getText().toString().trim();
            if (!e.isEmpty()) step2Email.setText(e);
            step1.setVisibility(View.GONE);
            step2.setVisibility(View.VISIBLE);
            showInlineError(step1Error, "");
        };

        haveCodeBtn.setOnClickListener(v -> showStep2.run());
        backBtn.setOnClickListener(v -> {
            String e = step2Email.getText().toString().trim();
            if (!e.isEmpty()) step1Email.setText(e);
            showStep1.run();
        });

        sendCodeBtn.setOnClickListener(v -> {
            hideKeyboard(v);
            String email = step1Email.getText().toString().trim();
            if (email.isEmpty() || !email.contains("@")) {
                showInlineError(step1Error, "Escribe un correo electrónico válido.");
                return;
            }
            showInlineError(step1Error, "");
            step1Info.setVisibility(View.GONE);
            sendCodeBtn.setEnabled(false);
            sendCodeBtn.setText("Enviando…");

            apiClient.forgotPassword(email, new ApiClient.Callback<JSONObject>() {
                @Override
                public void onSuccess(JSONObject result) {
                    sendCodeBtn.setEnabled(true);
                    sendCodeBtn.setText("Enviar código");
                    String msg = result.optString(
                        "message",
                        "Si el correo está registrado, enviamos un código de 6 dígitos (expira en 15 minutos)."
                    );
                    step1Info.setText(msg);
                    step1Info.setVisibility(View.VISIBLE);
                    step2Email.setText(email);
                    showStep2.run();
                    showToast("Revisa tu correo para el código de 6 dígitos.");
                }

                @Override
                public void onError(ApiClient.ApiError error) {
                    sendCodeBtn.setEnabled(true);
                    sendCodeBtn.setText("Enviar código");
                    showInlineError(step1Error, error.getMessage());
                }
            });
        });

        resetBtn.setOnClickListener(v -> {
            hideKeyboard(v);
            String email = step2Email.getText().toString().trim();
            String code = codeInput.getText().toString().trim();
            String newPassword = newPassWrap.input.getText().toString();
            String confirmPassword = confirmPassWrap.input.getText().toString();

            if (email.isEmpty() || !email.contains("@")) {
                showInlineError(step2Error, "Escribe un correo electrónico válido.");
                return;
            }
            if (!code.matches("^\\d{6}$")) {
                showInlineError(step2Error, "El código debe ser de exactamente 6 dígitos.");
                return;
            }
            if (newPassword.length() < 12) {
                showInlineError(step2Error, "La nueva contraseña debe tener al menos 12 caracteres.");
                return;
            }
            if (!newPassword.equals(confirmPassword)) {
                showInlineError(step2Error, "Las nuevas contraseñas no coinciden.");
                return;
            }
            showInlineError(step2Error, "");
            resetBtn.setEnabled(false);
            resetBtn.setText("Actualizando…");

            apiClient.resetPassword(email, code, newPassword, new ApiClient.Callback<JSONObject>() {
                @Override
                public void onSuccess(JSONObject result) {
                    dialog.dismiss();
                    prefillLoginEmail = email;
                    showAuthView("");
                    showToast(result.optString(
                        "message",
                        "Contraseña actualizada y cuenta desbloqueada."
                    ));
                }

                @Override
                public void onError(ApiClient.ApiError error) {
                    resetBtn.setEnabled(true);
                    resetBtn.setText("Cambiar contraseña");
                    showInlineError(step2Error, error.getMessage());
                }
            });
        });

        showDialogWithView(dialog, scroll);
    }

    private void buildRegisterForm(LinearLayout container, String initialError) {
        container.addView(UiTheme.label(this, "Crea tu espacio.", 22f, UiTheme.TEXT, true));
        TextView sub = UiTheme.label(this, "Crea tu cuenta para guardar tus notas y accesos cifrados.", 12.5f, UiTheme.MUTED, false);
        sub.setPadding(0, dp(4), 0, dp(12));
        container.addView(sub);

        container.addView(fieldLabel("NOMBRE", 4));
        EditText nameInput = UiTheme.styledInput(
            this, "Cómo te llamas",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS
        );
        container.addView(nameInput, matchWrapTop(dp(6), dp(46)));

        container.addView(fieldLabel("CORREO ELECTRÓNICO", 12));
        EditText emailInput = UiTheme.styledInput(
            this, "tu@correo.com",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        );
        container.addView(emailInput, matchWrapTop(dp(6), dp(46)));

        container.addView(fieldLabel("CONTRASEÑA DE CUENTA (12+ caracteres)", 12));
        PasswordFieldWrap passWrap = buildPasswordField("Mínimo 12 caracteres");
        container.addView(passWrap.container, matchWrapTop(dp(6), dp(46)));

        container.addView(fieldLabel("CONFIRMAR CONTRASEÑA", 12));
        PasswordFieldWrap passConfirmWrap = buildPasswordField("Repite tu contraseña");
        container.addView(passConfirmWrap.container, matchWrapTop(dp(6), dp(46)));

        container.addView(fieldLabel("FRASE DE CIFRADO (8+ caracteres)", 12));
        PasswordFieldWrap phraseWrap = buildPasswordField("Mínimo 8 caracteres");
        container.addView(phraseWrap.container, matchWrapTop(dp(6), dp(46)));

        TextView phraseHint = UiTheme.label(
            this,
            "Se combina con el salt del sistema para cifrar tus datos en la base de datos. No volverá a pedirse al iniciar sesión.",
            11f,
            UiTheme.SUBTLE,
            false
        );
        phraseHint.setLineSpacing(dp(2), 1f);
        container.addView(phraseHint, matchWrapTop(dp(6), ViewGroup.LayoutParams.WRAP_CONTENT));

        container.addView(fieldLabel("CONFIRMAR FRASE DE CIFRADO", 12));
        PasswordFieldWrap phraseConfirmWrap = buildPasswordField("Repite tu frase de cifrado");
        container.addView(phraseConfirmWrap.container, matchWrapTop(dp(6), dp(46)));

        TextView errorView = buildErrorText(initialError);
        container.addView(errorView, matchWrapTop(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView submitBtn = buildPrimaryButton("Crear mi espacio");
        container.addView(submitBtn, matchWrapTop(dp(16), dp(48)));

        submitBtn.setOnClickListener(v -> {
            hideKeyboard(v);
            String name = nameInput.getText().toString().trim();
            String email = emailInput.getText().toString().trim();
            String password = passWrap.input.getText().toString();
            String passwordConfirm = passConfirmWrap.input.getText().toString();
            String phrase = phraseWrap.input.getText().toString();
            String phraseConfirm = phraseConfirmWrap.input.getText().toString();

            if (name.isEmpty()) {
                showInlineError(errorView, "Escribe tu nombre.");
                return;
            }
            if (email.isEmpty() || !email.contains("@")) {
                showInlineError(errorView, "Escribe un correo electrónico válido.");
                return;
            }
            if (password.length() < 12) {
                showInlineError(errorView, "La contraseña debe tener al menos 12 caracteres.");
                return;
            }
            if (!password.equals(passwordConfirm)) {
                showInlineError(errorView, "Las contraseñas de cuenta no coinciden.");
                return;
            }
            if (phrase.length() < 8) {
                showInlineError(errorView, "La frase de cifrado debe tener al menos 8 caracteres.");
                return;
            }
            if (!phrase.equals(phraseConfirm)) {
                showInlineError(errorView, "Las frases de cifrado no coinciden.");
                return;
            }

            showInlineError(errorView, "");
            submitBtn.setEnabled(false);
            submitBtn.setText("Creando cuenta…");

            apiClient.register(name, email, password, phrase, new ApiClient.Callback<JSONObject>() {
                @Override
                public void onSuccess(JSONObject result) {
                    try {
                        String jwt = result.optString("token", "");
                        String keyB64 = result.optString("vault_key_b64", "");
                        if (jwt.isEmpty() || keyB64.isEmpty()) {
                            throw new IllegalStateException("No se recibió la clave de cifrado de la sesión.");
                        }
                        SecretKey imported = VaultCrypto.importKey(keyB64);
                        sessionStore.saveToken(jwt);
                        sessionStore.markPasswordLoginSuccess(isBiometricAvailable());
                        apiClient.setBearerToken(jwt);
                        vaultKey = imported;
                        applyUserJson(result);
                        allItems.clear();
                        activeTab = TAB_NOTES;
                        showDashboardView();
                        showToast("Espacio creado y cifrado activo.");
                    } catch (Exception e) {
                        clearSessionState();
                        submitBtn.setEnabled(true);
                        submitBtn.setText("Crear mi espacio");
                        showInlineError(errorView, e.getMessage());
                    }
                }

                @Override
                public void onError(ApiClient.ApiError error) {
                    submitBtn.setEnabled(true);
                    submitBtn.setText("Crear mi espacio");
                    showInlineError(errorView, error.getMessage());
                }
            });
        });
    }

    // -------------------------------------------------------------------------
    // Main Native Dashboard (Header + Content + FAB + Bottom Navigation)
    // -------------------------------------------------------------------------

    private void showDashboardView() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(UiTheme.BG);

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // 1. Top Header Bar
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setBackgroundColor(UiTheme.BG);
        header.setPadding(dp(CONTENT_SIDE_DP), dp(14), dp(CONTENT_SIDE_DP), dp(10));

        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout brand = buildBrandHeader(true);
        headerRow.addView(brand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        headerRow.addView(buildEncryptedBadge());

        headerSpinner = new ProgressBar(this);
        headerSpinner.setIndeterminate(true);
        headerSpinner.setVisibility(View.GONE);
        LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        spLp.leftMargin = dp(8);
        headerRow.addView(headerSpinner, spLp);

        FrameLayout refreshBtn = buildIconButton(R.drawable.ic_refresh, UiTheme.MUTED, 36);
        LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        refLp.leftMargin = dp(8);
        headerRow.addView(refreshBtn, refLp);
        refreshBtn.setOnClickListener(v -> {
            if (!isRefreshing) {
                loadItemsAndOpenDashboard(false);
                showToast("Sincronizando bóveda…");
            }
        });

        header.addView(headerRow);

        headerGreetingView = UiTheme.label(this, greetingText(), 13f, UiTheme.MUTED, false);
        headerGreetingView.setPadding(dp(2), dp(8), 0, 0);
        header.addView(headerGreetingView);

        column.addView(header);

        // Subtle divider
        View headerDivider = new View(this);
        headerDivider.setBackgroundColor(UiTheme.BORDER);
        column.addView(headerDivider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.75f))));

        // 2. Toolbar (Search + Sort) — visible on Notes & Accesses tabs
        toolbarContainer = new LinearLayout(this);
        toolbarContainer.setOrientation(LinearLayout.HORIZONTAL);
        toolbarContainer.setGravity(Gravity.CENTER_VERTICAL);
        toolbarContainer.setPadding(dp(CONTENT_SIDE_DP), dp(12), dp(CONTENT_SIDE_DP), dp(10));

        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(dp(12), 0, dp(8), 0);
        searchWrap.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 12));

        searchWrap.addView(UiTheme.icon(this, R.drawable.ic_search, UiTheme.SUBTLE, 18));

        EditText searchInput = new EditText(this);
        searchInput.setHint(getString(R.string.search_hint));
        searchInput.setHintTextColor(UiTheme.SUBTLE);
        searchInput.setTextColor(UiTheme.TEXT);
        searchInput.setTextSize(13.5f);
        searchInput.setSingleLine(true);
        searchInput.setBackground(null);
        searchInput.setPadding(dp(8), dp(10), dp(4), dp(10));
        searchInput.setText(searchQuery);
        searchWrap.addView(searchInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView clearSearch = UiTheme.icon(this, R.drawable.ic_close, UiTheme.SUBTLE, 18);
        clearSearch.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
        clearSearch.setPadding(dp(4), dp(4), dp(4), dp(4));
        searchWrap.addView(clearSearch, new LinearLayout.LayoutParams(dp(28), dp(28)));

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                searchQuery = s == null ? "" : s.toString().trim().toLowerCase(Locale.ROOT);
                clearSearch.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                renderItemCards();
            }

            @Override
            public void afterTextChanged(Editable s) {
            }
        });
        clearSearch.setOnClickListener(v -> searchInput.setText(""));

        toolbarContainer.addView(searchWrap, new LinearLayout.LayoutParams(0, dp(44), 1f));

        LinearLayout sortBtn = new LinearLayout(this);
        sortBtn.setOrientation(LinearLayout.HORIZONTAL);
        sortBtn.setGravity(Gravity.CENTER_VERTICAL);
        sortBtn.setPadding(dp(11), 0, dp(11), 0);
        sortBtn.setBackground(UiTheme.ripple(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 0x22FFFFFF, 12));
        sortBtn.addView(UiTheme.icon(this, R.drawable.ic_sort, UiTheme.BLUE_TEXT, 16));
        sortLabelView = UiTheme.label(this, sortDisplayName(sortMode), 11.5f, UiTheme.TEXT, true);
        sortLabelView.setPadding(dp(6), 0, 0, 0);
        sortBtn.addView(sortLabelView);
        LinearLayout.LayoutParams sortLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        sortLp.leftMargin = dp(8);
        toolbarContainer.addView(sortBtn, sortLp);
        sortBtn.setOnClickListener(this::showSortMenu);

        column.addView(toolbarContainer, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        // 3. Main Scrollable Content Host
        contentHost = new FrameLayout(this);
        column.addView(contentHost, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        // Notes / Accesses list scroll
        listScrollView = new ScrollView(this);
        listScrollView.setPadding(0, 0, 0, 0);
        listScrollView.setClipToPadding(false);
        listScrollView.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        listScrollView.setFillViewport(true);
        listScrollView.setVerticalScrollBarEnabled(false);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setClipToPadding(false);
        listContainer.setPadding(dp(CONTENT_SIDE_DP), dp(2), dp(CONTENT_SIDE_DP), dp(92));
        attachContainerDragListener(listContainer);
        listScrollView.addView(listContainer, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        contentHost.addView(listScrollView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // Profile scroll
        profileScrollView = new ScrollView(this);
        profileScrollView.setPadding(0, 0, 0, 0);
        profileScrollView.setClipToPadding(false);
        profileScrollView.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        profileScrollView.setFillViewport(true);
        profileScrollView.setVerticalScrollBarEnabled(false);
        profileScrollView.setVisibility(View.GONE);
        profileScrollView.addView(buildProfileView(), new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));
        contentHost.addView(profileScrollView, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        // 4. Floating Action Button (+) inside contentHost so it always clears the bottom nav bar
        fabButton = new FrameLayout(this);
        fabButton.setBackground(UiTheme.rippleGradient(this, UiTheme.BLUE, UiTheme.BLUE_DARK, 0xFF60A5FA, 0x44FFFFFF, 18));
        fabButton.setElevation(dp(8));
        ImageView plus = UiTheme.icon(this, R.drawable.ic_plus, Color.WHITE, 26);
        FrameLayout.LayoutParams plusLp = new FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER);
        fabButton.addView(plus, plusLp);
        fabButton.setOnClickListener(v -> {
            if (TAB_ACCESSES.equals(activeTab)) {
                openEditorDialog(null, VaultItem.TYPE_ACCESS);
            } else {
                openEditorDialog(null, VaultItem.TYPE_NOTE);
            }
        });

        FrameLayout.LayoutParams fabLp = new FrameLayout.LayoutParams(dp(56), dp(56), Gravity.BOTTOM | Gravity.END);
        fabLp.rightMargin = dp(CONTENT_SIDE_DP);
        fabLp.bottomMargin = dp(16);
        contentHost.addView(fabButton, fabLp);

        // 5. Bottom Navigation Bar
        View navDivider = new View(this);
        navDivider.setBackgroundColor(UiTheme.BORDER);
        column.addView(navDivider, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.75f))));

        column.addView(buildBottomNavBar(), new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ));

        setContentView(root);
        selectTab(activeTab);
    }

    private LinearLayout buildBottomNavBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(UiTheme.SURFACE);
        int sidePad = dp(CONTENT_SIDE_DP - NAV_TAB_MARGIN_DP);
        bar.setPadding(sidePad, dp(7), sidePad, dp(7));

        NavHolder notesHolder = buildNavItem(R.drawable.ic_notes, getString(R.string.tab_notes), true);
        navNotesTab = notesHolder.root;
        navNotesIcon = notesHolder.icon;
        navNotesText = notesHolder.text;
        noteCountBadge = notesHolder.badge;
        navNotesTab.setOnClickListener(v -> selectTab(TAB_NOTES));
        bar.addView(navNotesTab, buildNavTabLayoutParams());

        NavHolder accessHolder = buildNavItem(R.drawable.ic_key, getString(R.string.tab_accesses), true);
        navAccessesTab = accessHolder.root;
        navAccessesIcon = accessHolder.icon;
        navAccessesText = accessHolder.text;
        accessCountBadge = accessHolder.badge;
        navAccessesTab.setOnClickListener(v -> selectTab(TAB_ACCESSES));
        bar.addView(navAccessesTab, buildNavTabLayoutParams());

        NavHolder profileHolder = buildNavItem(R.drawable.ic_profile, getString(R.string.tab_profile), false);
        navProfileTab = profileHolder.root;
        navProfileIcon = profileHolder.icon;
        navProfileText = profileHolder.text;
        navProfileTab.setOnClickListener(v -> selectTab(TAB_PROFILE));
        bar.addView(navProfileTab, buildNavTabLayoutParams());

        return bar;
    }

    private LinearLayout.LayoutParams buildNavTabLayoutParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        );
        lp.leftMargin = dp(NAV_TAB_MARGIN_DP);
        lp.rightMargin = dp(NAV_TAB_MARGIN_DP);
        return lp;
    }

    private static final class NavHolder {
        LinearLayout root;
        ImageView icon;
        TextView text;
        TextView badge;
    }

    private NavHolder buildNavItem(int iconRes, String labelText, boolean withBadge) {
        NavHolder h = new NavHolder();
        LinearLayout item = new LinearLayout(this);
        item.setOrientation(LinearLayout.VERTICAL);
        item.setGravity(Gravity.CENTER);
        item.setMinimumHeight(dp(56));
        item.setPadding(dp(12), dp(8), dp(12), dp(8));
        item.setBackground(UiTheme.ripple(this, Color.TRANSPARENT, 0, 0x22FFFFFF, 14));

        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER);
        iconRow.setMinimumHeight(dp(22));
        h.icon = UiTheme.icon(this, iconRes, UiTheme.MUTED, 20);
        iconRow.addView(h.icon);

        if (withBadge) {
            h.badge = UiTheme.label(this, "0", 9.5f, UiTheme.MUTED, true);
            h.badge.setGravity(Gravity.CENTER);
            h.badge.setMinWidth(dp(18));
            h.badge.setPadding(dp(5), dp(1), dp(5), dp(1));
            h.badge.setBackground(UiTheme.rounded(this, UiTheme.SURFACE_ALT, UiTheme.BORDER_STRONG, 999));
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            bLp.leftMargin = dp(4);
            iconRow.addView(h.badge, bLp);
        }

        LinearLayout.LayoutParams iconRowLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        iconRowLp.gravity = Gravity.CENTER_HORIZONTAL;
        item.addView(iconRow, iconRowLp);

        h.text = UiTheme.label(this, labelText, 11f, UiTheme.MUTED, false);
        h.text.setGravity(Gravity.CENTER);
        h.text.setTextAlignment(View.TEXT_ALIGNMENT_CENTER);
        h.text.setSingleLine(true);
        h.text.setPadding(0, dp(4), 0, 0);
        LinearLayout.LayoutParams textLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        textLp.gravity = Gravity.CENTER_HORIZONTAL;
        item.addView(h.text, textLp);

        h.root = item;
        return h;
    }

    private void selectTab(String tab) {
        activeTab = tab;
        boolean onProfile = TAB_PROFILE.equals(tab);
        if (toolbarContainer != null) {
            toolbarContainer.setVisibility(onProfile ? View.GONE : View.VISIBLE);
        }
        if (listScrollView != null) {
            listScrollView.setVisibility(onProfile ? View.GONE : View.VISIBLE);
        }
        if (profileScrollView != null) {
            profileScrollView.setVisibility(onProfile ? View.VISIBLE : View.GONE);
        }
        if (fabButton != null) {
            fabButton.setVisibility(onProfile ? View.GONE : View.VISIBLE);
        }

        updateNavHighlight(navNotesTab, navNotesIcon, navNotesText, TAB_NOTES.equals(tab));
        updateNavHighlight(navAccessesTab, navAccessesIcon, navAccessesText, TAB_ACCESSES.equals(tab));
        updateNavHighlight(navProfileTab, navProfileIcon, navProfileText, TAB_PROFILE.equals(tab));

        refreshDashboardContent();
        if (onProfile) {
            fetchLatestProfile();
        }
    }

    private void updateNavHighlight(View container, ImageView icon, TextView text, boolean active) {
        if (container == null) return;
        if (active) {
            container.setBackground(UiTheme.ripple(
                this,
                UiTheme.withAlpha(UiTheme.BLUE, 34),
                UiTheme.withAlpha(UiTheme.BLUE, 72),
                0x22FFFFFF,
                14
            ));
            icon.setColorFilter(UiTheme.BLUE_TEXT);
            text.setTextColor(UiTheme.BLUE_TEXT);
            text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        } else {
            container.setBackground(UiTheme.ripple(this, Color.TRANSPARENT, 0, 0x22FFFFFF, 14));
            icon.setColorFilter(UiTheme.MUTED);
            text.setTextColor(UiTheme.MUTED);
            text.setTypeface(Typeface.DEFAULT, Typeface.NORMAL);
        }
    }

    private void refreshDashboardContent() {
        if (headerGreetingView != null) {
            headerGreetingView.setText(greetingText());
        }
        int noteCount = countByType(VaultItem.TYPE_NOTE);
        int accessCount = countByType(VaultItem.TYPE_ACCESS);
        if (noteCountBadge != null) noteCountBadge.setText(String.valueOf(noteCount));
        if (accessCountBadge != null) accessCountBadge.setText(String.valueOf(accessCount));
        if (profileNotesStat != null) profileNotesStat.setText(String.valueOf(noteCount));
        if (profileAccessesStat != null) profileAccessesStat.setText(String.valueOf(accessCount));
        if (profileDisplayName != null) profileDisplayName.setText(userName.isEmpty() ? userEmail : userName);
        if (profileAvatar != null) profileAvatar.setText(firstInitial(userName.isEmpty() ? userEmail : userName));
        if (sortLabelView != null) sortLabelView.setText(sortDisplayName(sortMode));

        if (!TAB_PROFILE.equals(activeTab)) {
            renderItemCards();
        }
    }

    private int countByType(String type) {
        int c = 0;
        for (VaultItem item : allItems) {
            if (type.equals(item.itemType)) c++;
        }
        return c;
    }

    private String greetingText() {
        String source = userName == null || userName.trim().isEmpty() ? userEmail : userName.trim();
        if (source == null || source.isEmpty()) return "Tu bóveda cifrada.";
        String first = source.split("\\s+")[0];
        return "Hola, " + first + " · Tus datos están cifrados.";
    }

    private String firstInitial(String s) {
        if (s == null || s.trim().isEmpty()) return "Z";
        return s.trim().substring(0, 1).toUpperCase(Locale.ROOT);
    }

    // -------------------------------------------------------------------------
    // Sorting & Rendering Cards
    // -------------------------------------------------------------------------

    private String sortDisplayName(String mode) {
        if (SORT_NEWEST.equals(mode)) return "Recientes";
        if (SORT_OLDEST.equals(mode)) return "Antiguos";
        if (SORT_AZ.equals(mode)) return "A-Z";
        return "Orden";
    }

    private void showSortMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(Menu.NONE, 1, 1, (SORT_CUSTOM.equals(sortMode) ? "✓ " : "") + "Personalizado");
        menu.getMenu().add(Menu.NONE, 2, 2, (SORT_NEWEST.equals(sortMode) ? "✓ " : "") + "Más recientes");
        menu.getMenu().add(Menu.NONE, 3, 3, (SORT_OLDEST.equals(sortMode) ? "✓ " : "") + "Más antiguos");
        menu.getMenu().add(Menu.NONE, 4, 4, (SORT_AZ.equals(sortMode) ? "✓ " : "") + "A-Z");
        menu.setOnMenuItemClickListener(mi -> {
            switch (mi.getItemId()) {
                case 1: sortMode = SORT_CUSTOM; break;
                case 2: sortMode = SORT_NEWEST; break;
                case 3: sortMode = SORT_OLDEST; break;
                case 4: sortMode = SORT_AZ; break;
                default: return false;
            }
            if (sortLabelView != null) sortLabelView.setText(sortDisplayName(sortMode));
            renderItemCards();
            return true;
        });
        menu.show();
    }

    private List<VaultItem> currentSectionSorted() {
        String targetType = TAB_ACCESSES.equals(activeTab) ? VaultItem.TYPE_ACCESS : VaultItem.TYPE_NOTE;
        List<VaultItem> section = new ArrayList<>();
        for (VaultItem item : allItems) {
            if (targetType.equals(item.itemType)) {
                section.add(item);
            }
        }
        if (SORT_NEWEST.equals(sortMode)) {
            Collections.sort(section, (a, b) -> {
                Date da = UiTheme.parseIsoDate(a.updatedAt);
                Date db = UiTheme.parseIsoDate(b.updatedAt);
                return db.compareTo(da);
            });
        } else if (SORT_OLDEST.equals(sortMode)) {
            Collections.sort(section, (a, b) -> {
                Date da = UiTheme.parseIsoDate(a.updatedAt);
                Date db = UiTheme.parseIsoDate(b.updatedAt);
                return da.compareTo(db);
            });
        } else if (SORT_AZ.equals(sortMode)) {
            Collections.sort(section, new Comparator<VaultItem>() {
                @Override
                public int compare(VaultItem a, VaultItem b) {
                    if (a.legacyLocked != b.legacyLocked) return a.legacyLocked ? 1 : -1;
                    return a.title.compareToIgnoreCase(b.title);
                }
            });
        }
        return section;
    }

    private void renderItemCards() {
        if (listContainer == null) return;
        listContainer.removeAllViews();

        List<VaultItem> sorted = currentSectionSorted();
        boolean canReorder = searchQuery.isEmpty();
        List<VaultItem> visible = new ArrayList<>();
        for (VaultItem item : sorted) {
            if (item.matchesQuery(searchQuery)) {
                visible.add(item);
            }
        }

        if (visible.isEmpty()) {
            listContainer.addView(buildEmptyState(!searchQuery.isEmpty()));
            return;
        }

        for (int i = 0; i < visible.size(); i++) {
            VaultItem item = visible.get(i);
            View card;
            if (item.legacyLocked) {
                card = buildLegacyLockedCard(item, i, visible.size(), canReorder);
            } else if (item.isNote()) {
                card = buildNoteCard(item, i, visible.size(), canReorder);
            } else {
                card = buildAccessCard(item, i, visible.size(), canReorder);
            }
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            );
            lp.topMargin = i == 0 ? dp(4) : dp(11);
            listContainer.addView(card, lp);
        }
    }

    private View buildEmptyState(boolean isSearch) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setPadding(dp(28), dp(42), dp(28), dp(42));
        box.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER, 16));

        FrameLayout iconWrap = new FrameLayout(this);
        iconWrap.setBackground(UiTheme.rounded(this, UiTheme.BLUE_SOFT, UiTheme.BORDER_STRONG, 14));
        int iconRes = TAB_ACCESSES.equals(activeTab) ? R.drawable.ic_key : R.drawable.ic_notes;
        iconWrap.addView(UiTheme.icon(this, iconRes, UiTheme.BLUE_TEXT, 24),
            new FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER));
        box.addView(iconWrap, new LinearLayout.LayoutParams(dp(52), dp(52)));

        String title;
        String copy;
        if (isSearch) {
            title = "Sin resultados";
            copy = "Prueba con otro término de búsqueda.";
        } else if (TAB_ACCESSES.equals(activeTab)) {
            title = "Todavía no hay accesos";
            copy = "Pulsa el botón + para guardar tu primer acceso cifrado.";
        } else {
            title = "Todavía no hay notas";
            copy = "Pulsa el botón + para crear tu primera nota privada.";
        }

        TextView t = UiTheme.label(this, title, 17f, UiTheme.TEXT, true);
        t.setPadding(0, dp(16), 0, dp(6));
        box.addView(t);

        TextView c = UiTheme.label(this, copy, 13f, UiTheme.MUTED, false);
        c.setGravity(Gravity.CENTER);
        c.setLineSpacing(dp(3), 1f);
        box.addView(c);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = dp(18);
        box.setLayoutParams(lp);
        return box;
    }

    private View buildCardShell(int accentColor, boolean locked) {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.HORIZONTAL);
        int bg = locked ? UiTheme.AMBER_BG : UiTheme.SURFACE;
        int border = locked ? UiTheme.AMBER_BORDER : UiTheme.BORDER_STRONG;
        outer.setBackground(UiTheme.ripple(this, bg, border, 0x20FFFFFF, 14));
        outer.setClipToOutline(true);

        View bar = new View(this);
        bar.setBackgroundColor(accentColor);
        outer.addView(bar, new LinearLayout.LayoutParams(dp(5), ViewGroup.LayoutParams.MATCH_PARENT));

        return outer;
    }

    private View buildNoteCard(VaultItem item, int index, int total, boolean canReorder) {
        int accent = UiTheme.parseColorSafe(item.getSafeColor());
        LinearLayout shell = (LinearLayout) buildCardShell(accent, false);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(13), dp(8), dp(13));
        shell.addView(body, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        // Top row: chip + date + menu
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        TextView chip = UiTheme.label(this, "NOTA", 9.5f, accent, true);
        chip.setLetterSpacing(0.08f);
        chip.setPadding(dp(7), dp(3), dp(7), dp(3));
        chip.setBackground(UiTheme.rounded(this, UiTheme.withAlpha(accent, 30), UiTheme.withAlpha(accent, 80), 6));
        top.addView(chip);

        TextView date = UiTheme.label(this, UiTheme.formatDate(item.updatedAt), 11f, UiTheme.SUBTLE, false);
        date.setPadding(dp(9), 0, 0, 0);
        top.addView(date, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (canReorder) {
            top.addView(buildDragHandleLabel(UiTheme.SUBTLE));
        }

        FrameLayout menuBtn = buildIconButton(R.drawable.ic_more_vert, UiTheme.MUTED, 34);
        menuBtn.setOnClickListener(v -> showCardPopupMenu(v, item, index, total, canReorder));
        top.addView(menuBtn, new LinearLayout.LayoutParams(dp(34), dp(34)));
        body.addView(top);

        // Title
        TextView title = UiTheme.label(
            this,
            item.title.trim().isEmpty() ? "Sin título" : item.title.trim(),
            15.5f,
            UiTheme.TEXT,
            true
        );
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(0, dp(6), dp(6), dp(4));
        body.addView(title);

        // Preview
        String previewText = item.body == null ? "" : item.body.trim();
        TextView preview = UiTheme.label(
            this,
            previewText.isEmpty() ? "Nota vacía" : previewText,
            13f,
            previewText.isEmpty() ? UiTheme.SUBTLE : UiTheme.MUTED,
            false
        );
        preview.setMaxLines(3);
        preview.setEllipsize(TextUtils.TruncateAt.END);
        preview.setLineSpacing(dp(2.5f), 1f);
        preview.setPadding(0, 0, dp(8), 0);
        body.addView(preview);

        shell.setOnClickListener(v -> openEditorDialog(item, VaultItem.TYPE_NOTE));
        attachCardDragAndDrop(shell, item, canReorder);
        return shell;
    }

    private View buildAccessCard(VaultItem item, int index, int total, boolean canReorder) {
        int accent = UiTheme.parseColorSafe(item.getSafeColor());
        LinearLayout shell = (LinearLayout) buildCardShell(accent, false);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(13), dp(8), dp(13));
        shell.addView(body, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        // Colored initial badge
        TextView badge = UiTheme.label(this, item.getInitialLetter(), 16f, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(UiTheme.rounded(this, UiTheme.withAlpha(accent, 52), UiTheme.withAlpha(accent, 140), 11));
        top.addView(badge, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hLp.leftMargin = dp(12);
        top.addView(heading, hLp);

        String displayTitle = item.title.trim().isEmpty() ? item.getDisplayDomain() : item.title.trim();
        TextView title = UiTheme.label(this, displayTitle, 15.5f, UiTheme.TEXT, true);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(title);

        TextView domain = UiTheme.label(this, item.getDisplayDomain(), 12f, UiTheme.MUTED, false);
        domain.setMaxLines(1);
        domain.setEllipsize(TextUtils.TruncateAt.END);
        domain.setPadding(0, dp(2), 0, 0);
        heading.addView(domain);

        if (canReorder) {
            top.addView(buildDragHandleLabel(UiTheme.SUBTLE));
        }

        FrameLayout menuBtn = buildIconButton(R.drawable.ic_more_vert, UiTheme.MUTED, 34);
        menuBtn.setOnClickListener(v -> showCardPopupMenu(v, item, index, total, canReorder));
        top.addView(menuBtn, new LinearLayout.LayoutParams(dp(34), dp(34)));

        body.addView(top);

        // Divider inside card
        View sep = new View(this);
        sep.setBackgroundColor(UiTheme.BORDER);
        LinearLayout.LayoutParams sepLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.75f)));
        sepLp.topMargin = dp(11);
        sepLp.rightMargin = dp(6);
        body.addView(sep, sepLp);

        // Bottom info row: username + date
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        meta.setPadding(0, dp(9), dp(6), 0);

        String userDisplay = item.username.trim().isEmpty() ? "Sin usuario" : item.username.trim();
        TextView userTxt = UiTheme.label(this, userDisplay, 12.5f, UiTheme.TEXT, false);
        userTxt.setMaxLines(1);
        userTxt.setEllipsize(TextUtils.TruncateAt.END);
        meta.addView(userTxt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView date = UiTheme.label(this, UiTheme.formatDate(item.updatedAt), 10.5f, UiTheme.SUBTLE, false);
        date.setPadding(dp(8), 0, 0, 0);
        meta.addView(date);
        body.addView(meta);

        shell.setOnClickListener(v -> openAccessDetailDialog(item));
        attachCardDragAndDrop(shell, item, canReorder);
        return shell;
    }

    private View buildLegacyLockedCard(VaultItem item, int index, int total, boolean canReorder) {
        LinearLayout shell = (LinearLayout) buildCardShell(UiTheme.AMBER, true);

        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(13), dp(8), dp(13));
        shell.addView(body, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);

        FrameLayout lockBadge = new FrameLayout(this);
        lockBadge.setBackground(UiTheme.rounded(this, UiTheme.withAlpha(UiTheme.AMBER, 40), UiTheme.AMBER_BORDER, 10));
        lockBadge.addView(UiTheme.icon(this, R.drawable.ic_lock, UiTheme.AMBER, 18),
            new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
        top.addView(lockBadge, new LinearLayout.LayoutParams(dp(38), dp(38)));

        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        hLp.leftMargin = dp(11);
        top.addView(heading, hLp);

        heading.addView(UiTheme.label(this, getString(R.string.legacy_locked_title), 14.5f, UiTheme.AMBER, true));
        TextView date = UiTheme.label(this, UiTheme.formatDate(item.updatedAt), 11f, UiTheme.SUBTLE, false);
        date.setPadding(0, dp(2), 0, 0);
        heading.addView(date);

        if (canReorder) {
            top.addView(buildDragHandleLabel(UiTheme.withAlpha(UiTheme.AMBER, 175)));
        }

        FrameLayout menuBtn = buildIconButton(R.drawable.ic_more_vert, UiTheme.AMBER, 34);
        menuBtn.setOnClickListener(v -> showCardPopupMenu(v, item, index, total, canReorder));
        top.addView(menuBtn, new LinearLayout.LayoutParams(dp(34), dp(34)));

        body.addView(top);

        TextView hint = UiTheme.label(this, getString(R.string.legacy_locked_hint), 12f, UiTheme.MUTED, false);
        hint.setPadding(0, dp(8), dp(6), 0);
        hint.setLineSpacing(dp(2), 1f);
        body.addView(hint);

        shell.setOnClickListener(v -> showToast("Cifrado con clave anterior. Puedes reordenarlo o eliminarlo."));
        attachCardDragAndDrop(shell, item, canReorder);
        return shell;
    }

    private void showCardPopupMenu(View anchor, VaultItem item, int index, int total, boolean canReorder) {
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu menu = popup.getMenu();
        final int ID_OPEN = 1;
        final int ID_EDIT = 2;
        final int ID_COPY_BODY = 3;
        final int ID_COPY_USER = 4;
        final int ID_COPY_PASS = 5;
        final int ID_COPY_URL = 6;
        final int ID_UP = 7;
        final int ID_DOWN = 8;
        final int ID_DELETE = 9;

        if (!item.legacyLocked) {
            menu.add(Menu.NONE, ID_OPEN, 1, "Abrir");
            menu.add(Menu.NONE, ID_EDIT, 2, "Editar");
            if (item.isAccess()) {
                menu.add(Menu.NONE, ID_COPY_USER, 3, "Copiar usuario");
                menu.add(Menu.NONE, ID_COPY_PASS, 4, "Copiar contraseña");
                if (item.url != null && !item.url.trim().isEmpty()) {
                    menu.add(Menu.NONE, ID_COPY_URL, 5, "Copiar URL");
                }
            } else {
                menu.add(Menu.NONE, ID_COPY_BODY, 3, "Copiar contenido");
            }
        }
        android.view.MenuItem upItem = menu.add(Menu.NONE, ID_UP, 6, "Subir ↑");
        upItem.setEnabled(canReorder && index > 0);
        android.view.MenuItem downItem = menu.add(Menu.NONE, ID_DOWN, 7, "Bajar ↓");
        downItem.setEnabled(canReorder && index < total - 1);
        menu.add(Menu.NONE, ID_DELETE, 8, "Eliminar");

        popup.setOnMenuItemClickListener(mi -> {
            switch (mi.getItemId()) {
                case ID_OPEN:
                    if (item.isNote()) openEditorDialog(item, VaultItem.TYPE_NOTE);
                    else openAccessDetailDialog(item);
                    return true;
                case ID_EDIT:
                    openEditorDialog(item, item.itemType);
                    return true;
                case ID_COPY_BODY:
                    copyToClipboard("Nota ZeroXCryp", item.body, "Contenido copiado.");
                    return true;
                case ID_COPY_USER:
                    copyToClipboard("Usuario ZeroXCryp", item.username, "Usuario copiado.");
                    return true;
                case ID_COPY_PASS:
                    copyToClipboard("Contraseña ZeroXCryp", item.password, "Contraseña copiada.");
                    return true;
                case ID_COPY_URL:
                    copyToClipboard("URL ZeroXCryp", item.url, "URL copiada.");
                    return true;
                case ID_UP:
                    moveItem(item.id, -1);
                    return true;
                case ID_DOWN:
                    moveItem(item.id, 1);
                    return true;
                case ID_DELETE:
                    confirmDeleteItem(item);
                    return true;
                default:
                    return false;
            }
        });
        popup.show();
    }

    private TextView buildDragHandleLabel(int tintColor) {
        TextView grip = UiTheme.label(this, "⋮⋮", 13.5f, tintColor, true);
        grip.setGravity(Gravity.CENTER);
        grip.setLetterSpacing(-0.08f);
        grip.setPadding(dp(4), dp(4), dp(2), dp(4));
        grip.setContentDescription("Mantén presionada la tarjeta para arrastrar y reordenar");
        grip.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(32)));
        return grip;
    }

    private GradientDrawable buildDropHighlightDrawable() {
        GradientDrawable d = new GradientDrawable();
        d.setColor(UiTheme.withAlpha(UiTheme.BLUE, 38));
        d.setCornerRadius(dp(14));
        d.setStroke(dp(2), UiTheme.BLUE);
        return d;
    }

    private void autoScrollForDrag(View targetView, float localY, boolean isContainer) {
        if (listScrollView == null) return;
        float yInContainer = isContainer ? localY : (targetView.getTop() + localY);
        float yInViewport = yInContainer - listScrollView.getScrollY();
        int threshold = dp(68);
        int step = dp(12);
        if (yInViewport < threshold) {
            listScrollView.scrollBy(0, -step);
        } else if (yInViewport > listScrollView.getHeight() - threshold) {
            listScrollView.scrollBy(0, step);
        }
    }

    private void clearCardDragVisuals() {
        if (listContainer == null) return;
        for (int i = 0; i < listContainer.getChildCount(); i++) {
            View child = listContainer.getChildAt(i);
            child.setForeground(null);
            child.setAlpha(1f);
            child.setScaleX(1f);
            child.setScaleY(1f);
        }
    }

    private void attachContainerDragListener(LinearLayout container) {
        container.setOnDragListener((v, event) -> {
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return draggingItemId != null;
                case DragEvent.ACTION_DRAG_LOCATION:
                    autoScrollForDrag(v, event.getY(), true);
                    return true;
                case DragEvent.ACTION_DROP:
                    if (dragDropHandled || draggingItemId == null) return false;
                    String sourceId = draggingItemId;
                    float dropY = event.getY();
                    String nearestId = null;
                    float bestDist = Float.MAX_VALUE;
                    for (int i = 0; i < container.getChildCount(); i++) {
                        View child = container.getChildAt(i);
                        Object tag = child.getTag();
                        if (!(tag instanceof String)) continue;
                        float centerY = (child.getTop() + child.getBottom()) / 2f;
                        float dist = Math.abs(dropY - centerY);
                        if (dist < bestDist) {
                            bestDist = dist;
                            nearestId = (String) tag;
                        }
                    }
                    dragDropHandled = true;
                    clearCardDragVisuals();
                    if (nearestId != null && !nearestId.equals(sourceId)) {
                        reorderItemToTarget(sourceId, nearestId);
                        return true;
                    }
                    return false;
                case DragEvent.ACTION_DRAG_ENDED:
                    clearCardDragVisuals();
                    draggingItemId = null;
                    dragDropHandled = false;
                    return true;
                default:
                    return true;
            }
        });
    }

    private void attachCardDragAndDrop(View card, VaultItem item, boolean canReorder) {
        card.setTag(item.id);
        if (!canReorder) {
            card.setOnLongClickListener(null);
            card.setOnDragListener(null);
            return;
        }
        card.setOnLongClickListener(v -> {
            if (currentSectionSorted().size() <= 1) return false;
            v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            draggingItemId = item.id;
            dragDropHandled = false;
            ClipData clip = ClipData.newPlainText("zeroxcryp_drag", item.id);
            View.DragShadowBuilder shadow = new View.DragShadowBuilder(v);
            boolean started = v.startDragAndDrop(clip, shadow, v, 0);
            if (started) {
                v.setAlpha(0.35f);
                v.setScaleX(0.97f);
                v.setScaleY(0.97f);
                v.setForeground(buildDropHighlightDrawable());
                return true;
            } else {
                draggingItemId = null;
                return false;
            }
        });
        card.setOnDragListener((v, event) -> {
            switch (event.getAction()) {
                case DragEvent.ACTION_DRAG_STARTED:
                    return draggingItemId != null;
                case DragEvent.ACTION_DRAG_ENTERED:
                    if (draggingItemId != null && !item.id.equals(draggingItemId)) {
                        v.setForeground(buildDropHighlightDrawable());
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    return true;
                case DragEvent.ACTION_DRAG_LOCATION:
                    autoScrollForDrag(v, event.getY(), false);
                    return true;
                case DragEvent.ACTION_DRAG_EXITED:
                    if (draggingItemId != null && !item.id.equals(draggingItemId)) {
                        v.setForeground(null);
                    }
                    return true;
                case DragEvent.ACTION_DROP:
                    v.setForeground(null);
                    String sourceId = draggingItemId;
                    if ((sourceId == null || sourceId.isEmpty())
                        && event.getClipData() != null
                        && event.getClipData().getItemCount() > 0) {
                        CharSequence txt = event.getClipData().getItemAt(0).getText();
                        sourceId = txt == null ? null : txt.toString();
                    }
                    dragDropHandled = true;
                    clearCardDragVisuals();
                    if (sourceId != null && !sourceId.equals(item.id)) {
                        reorderItemToTarget(sourceId, item.id);
                    }
                    return true;
                case DragEvent.ACTION_DRAG_ENDED:
                    v.setForeground(null);
                    v.setAlpha(1f);
                    v.setScaleX(1f);
                    v.setScaleY(1f);
                    if (v == event.getLocalState()) {
                        draggingItemId = null;
                        dragDropHandled = false;
                    }
                    return true;
                default:
                    return true;
            }
        });
    }

    private void reorderItemToTarget(String sourceId, String targetId) {
        if (sourceId == null || targetId == null || sourceId.equals(targetId)) return;
        List<VaultItem> section = currentSectionSorted();
        int fromIdx = -1;
        int toIdx = -1;
        for (int i = 0; i < section.size(); i++) {
            String id = section.get(i).id;
            if (sourceId.equals(id)) fromIdx = i;
            if (targetId.equals(id)) toIdx = i;
        }
        if (fromIdx == -1 || toIdx == -1 || fromIdx == toIdx) return;
        VaultItem moved = section.remove(fromIdx);
        section.add(toIdx, moved);
        String kind = TAB_ACCESSES.equals(activeTab) ? VaultItem.TYPE_ACCESS : VaultItem.TYPE_NOTE;
        applyAndPersistSectionOrder(kind, section);
    }

    private void moveItem(String itemId, int delta) {
        List<VaultItem> section = currentSectionSorted();
        int idx = -1;
        for (int i = 0; i < section.size(); i++) {
            if (section.get(i).id.equals(itemId)) {
                idx = i;
                break;
            }
        }
        int target = idx + delta;
        if (idx == -1 || target < 0 || target >= section.size()) return;
        Collections.swap(section, idx, target);
        String kind = TAB_ACCESSES.equals(activeTab) ? VaultItem.TYPE_ACCESS : VaultItem.TYPE_NOTE;
        applyAndPersistSectionOrder(kind, section);
    }

    private void applyAndPersistSectionOrder(String kind, List<VaultItem> newSection) {
        List<VaultItem> previousItems = new ArrayList<>(allItems);
        Map<String, Integer> previousSortOrders = new HashMap<>();
        for (VaultItem it : allItems) {
            previousSortOrders.put(it.id, it.sortOrder);
        }
        String previousSortMode = sortMode;

        List<VaultItem> others = new ArrayList<>();
        for (VaultItem it : allItems) {
            if (!kind.equals(it.itemType)) others.add(it);
        }
        List<String> orderedIds = new ArrayList<>();
        allItems.clear();
        for (int i = 0; i < newSection.size(); i++) {
            VaultItem it = newSection.get(i);
            it.sortOrder = i;
            orderedIds.add(it.id);
            allItems.add(it);
        }
        allItems.addAll(others);

        sortMode = SORT_CUSTOM;
        if (sortLabelView != null) sortLabelView.setText(sortDisplayName(sortMode));
        renderItemCards();

        apiClient.reorderItems(kind, orderedIds, new ApiClient.Callback<JSONObject>() {
            @Override
            public void onSuccess(JSONObject result) {
                // Saved on server
            }

            @Override
            public void onError(ApiClient.ApiError error) {
                allItems.clear();
                for (VaultItem it : previousItems) {
                    Integer prevOrder = previousSortOrders.get(it.id);
                    if (prevOrder != null) it.sortOrder = prevOrder;
                    allItems.add(it);
                }
                sortMode = previousSortMode;
                if (sortLabelView != null) sortLabelView.setText(sortDisplayName(sortMode));
                renderItemCards();
                if (error.statusCode == 401) handleUnauthorized(error.getMessage());
                else showToast(error.getMessage());
            }
        });
    }

    // -------------------------------------------------------------------------
    // Access Detail Dialog
    // -------------------------------------------------------------------------

    private void openAccessDetailDialog(VaultItem item) {
        if (vaultKey == null || item == null || item.legacyLocked) return;
        Dialog dialog = createDarkDialog();
        int accent = UiTheme.parseColorSafe(item.getSafeColor());

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 18));
        card.setClipToOutline(true);

        View topStripe = new View(this);
        topStripe.setBackgroundColor(accent);
        card.addView(topStripe, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(20), dp(18), dp(20), dp(20));
        card.addView(inner);

        // Header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        TextView badge = UiTheme.label(this, item.getInitialLetter(), 17f, Color.WHITE, true);
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(UiTheme.rounded(this, UiTheme.withAlpha(accent, 52), UiTheme.withAlpha(accent, 150), 11));
        head.addView(badge, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = dp(12);
        head.addView(titleCol, tLp);
        titleCol.addView(UiTheme.eyebrow(this, "ACCESO", accent));
        TextView title = UiTheme.label(
            this,
            item.title.trim().isEmpty() ? item.getDisplayDomain() : item.title.trim(),
            18f,
            UiTheme.TEXT,
            true
        );
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(title);

        FrameLayout closeBtn = buildIconButton(R.drawable.ic_close, UiTheme.MUTED, 36);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        head.addView(closeBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        inner.addView(head);

        // URL row
        inner.addView(buildDetailDivider());
        String openable = UiTheme.normalizeOpenableUrl(item.url);
        inner.addView(UiTheme.eyebrow(this, "URL O LUGAR", UiTheme.SUBTLE));
        TextView urlValue = UiTheme.label(
            this,
            item.url.trim().isEmpty() ? "Sin URL" : item.url.trim(),
            14f,
            openable != null ? UiTheme.BLUE_TEXT : UiTheme.MUTED,
            false
        );
        urlValue.setPadding(0, dp(4), 0, dp(2));
        if (openable != null) {
            urlValue.setOnClickListener(v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(openable)));
                } catch (Exception e) {
                    showToast("No se pudo abrir el enlace.");
                }
            });
        }
        inner.addView(urlValue);

        // Date row
        inner.addView(buildDetailDivider());
        inner.addView(UiTheme.eyebrow(this, "FECHA DE INGRESO", UiTheme.SUBTLE));
        TextView dateValue = UiTheme.label(this, UiTheme.formatDate(item.createdAt), 13.5f, UiTheme.TEXT, false);
        dateValue.setPadding(0, dp(4), 0, dp(2));
        inner.addView(dateValue);

        // Username row + copy button
        inner.addView(buildDetailDivider());
        inner.addView(UiTheme.eyebrow(this, "USUARIO", UiTheme.SUBTLE));
        LinearLayout userRow = new LinearLayout(this);
        userRow.setOrientation(LinearLayout.HORIZONTAL);
        userRow.setGravity(Gravity.CENTER_VERTICAL);
        userRow.setPadding(0, dp(4), 0, 0);
        TextView userValue = UiTheme.label(
            this,
            item.username.trim().isEmpty() ? "Sin usuario" : item.username.trim(),
            14.5f,
            UiTheme.TEXT,
            true
        );
        userRow.addView(userValue, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout copyUserBtn = buildIconButton(R.drawable.ic_copy, UiTheme.BLUE_TEXT, 36);
        copyUserBtn.setOnClickListener(v -> copyToClipboard("Usuario ZeroXCryp", item.username, "Usuario copiado."));
        userRow.addView(copyUserBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        inner.addView(userRow);

        // Password row + eye toggle + copy button
        inner.addView(buildDetailDivider());
        inner.addView(UiTheme.eyebrow(this, "CONTRASEÑA", UiTheme.SUBTLE));
        LinearLayout passRow = new LinearLayout(this);
        passRow.setOrientation(LinearLayout.HORIZONTAL);
        passRow.setGravity(Gravity.CENTER_VERTICAL);
        passRow.setPadding(0, dp(4), 0, 0);

        final boolean[] revealed = {false};
        TextView passValue = UiTheme.label(this, "••••••••••••", 15f, UiTheme.TEXT, true);
        passValue.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        passRow.addView(passValue, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout eyeBtn = buildIconButton(R.drawable.ic_eye, UiTheme.MUTED, 36);
        ImageView eyeIcon = (ImageView) eyeBtn.getChildAt(0);
        eyeBtn.setOnClickListener(v -> {
            revealed[0] = !revealed[0];
            if (revealed[0]) {
                passValue.setText(item.password.isEmpty() ? "Sin contraseña" : item.password);
                eyeIcon.setImageResource(R.drawable.ic_eye_off);
                eyeIcon.setColorFilter(UiTheme.BLUE_TEXT);
            } else {
                passValue.setText("••••••••••••");
                eyeIcon.setImageResource(R.drawable.ic_eye);
                eyeIcon.setColorFilter(UiTheme.MUTED);
            }
        });
        passRow.addView(eyeBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        FrameLayout copyPassBtn = buildIconButton(R.drawable.ic_copy, UiTheme.GREEN_TEXT, 36);
        LinearLayout.LayoutParams cpLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        cpLp.leftMargin = dp(4);
        copyPassBtn.setOnClickListener(v -> copyToClipboard("Contraseña ZeroXCryp", item.password, "Contraseña copiada."));
        passRow.addView(copyPassBtn, cpLp);
        inner.addView(passRow);

        // Optional notes
        if (item.notes != null && !item.notes.trim().isEmpty()) {
            inner.addView(buildDetailDivider());
            inner.addView(UiTheme.eyebrow(this, "NOTAS", UiTheme.SUBTLE));
            TextView notesVal = UiTheme.label(this, item.notes.trim(), 13f, UiTheme.MUTED, false);
            notesVal.setLineSpacing(dp(3), 1f);
            notesVal.setPadding(0, dp(4), 0, 0);
            inner.addView(notesVal);
        }

        // Actions: Edit | Delete
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        actLp.topMargin = dp(22);

        TextView deleteBtn = buildDangerButton("Eliminar");
        actions.addView(deleteBtn, new LinearLayout.LayoutParams(0, dp(44), 1f));
        deleteBtn.setOnClickListener(v -> {
            dialog.dismiss();
            confirmDeleteItem(item);
        });

        TextView editBtn = buildPrimaryButton("Editar");
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(0, dp(44), 1f);
        eLp.leftMargin = dp(10);
        actions.addView(editBtn, eLp);
        editBtn.setOnClickListener(v -> {
            dialog.dismiss();
            openEditorDialog(item, VaultItem.TYPE_ACCESS);
        });

        inner.addView(actions, actLp);

        showDialogWithView(dialog, card);
    }

    // -------------------------------------------------------------------------
    // Create / Edit Dialog (Note or Access)
    // -------------------------------------------------------------------------

    private void openEditorDialog(VaultItem existing, String type) {
        if (vaultKey == null || (existing != null && existing.legacyLocked)) return;
        final boolean isEdit = existing != null;
        final boolean isNote = VaultItem.TYPE_NOTE.equals(isEdit ? existing.itemType : type);
        final String[] selectedColor = {isEdit ? existing.getSafeColor() : UiTheme.CARD_COLORS[0]};

        Dialog dialog = createDarkDialog();

        ScrollView scroll = new ScrollView(this);
        scroll.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 18));

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(20), dp(18), dp(20), dp(20));
        scroll.addView(inner);

        // Header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        titleCol.addView(UiTheme.eyebrow(this, isEdit ? (isNote ? "TU NOTA" : "TU ACCESO") : (isNote ? "NUEVA NOTA" : "NUEVO ACCESO"), UiTheme.BLUE_TEXT));
        titleCol.addView(UiTheme.label(this, isEdit ? (isNote ? "Editar nota" : "Editar acceso") : (isNote ? "Nueva nota" : "Nuevo acceso"), 20f, UiTheme.TEXT, true));
        head.addView(titleCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        FrameLayout closeBtn = buildIconButton(R.drawable.ic_close, UiTheme.MUTED, 36);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
        head.addView(closeBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        inner.addView(head);

        // Fields
        EditText titleInput;
        final EditText bodyInput;
        final EditText urlInput;
        final EditText usernameInput;
        final PasswordFieldWrap passwordWrap;
        final EditText notesInput;

        inner.addView(fieldLabel(isNote ? "TÍTULO" : "NOMBRE DEL ACCESO", 16));
        titleInput = UiTheme.styledInput(
            this,
            isNote ? "Ponle un título" : "Correo, banco, red social…",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        );
        titleInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        if (isEdit) titleInput.setText(existing.title);
        inner.addView(titleInput, matchWrapTop(dp(6), dp(46)));

        if (isNote) {
            inner.addView(fieldLabel("CONTENIDO", 14));
            bodyInput = UiTheme.styledInput(
                this,
                "Escribe tu nota privada…",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            );
            bodyInput.setSingleLine(false);
            bodyInput.setGravity(Gravity.TOP | Gravity.START);
            bodyInput.setMinLines(5);
            bodyInput.setMaxLines(10);
            bodyInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(20000)});
            if (isEdit) bodyInput.setText(existing.body);
            inner.addView(bodyInput, matchWrapTop(dp(6), ViewGroup.LayoutParams.WRAP_CONTENT));
            urlInput = null;
            usernameInput = null;
            passwordWrap = null;
            notesInput = null;
        } else {
            bodyInput = null;

            inner.addView(fieldLabel("URL O LUGAR", 14));
            urlInput = UiTheme.styledInput(
                this, "https://ejemplo.com",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI
            );
            urlInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(500)});
            if (isEdit) urlInput.setText(existing.url);
            inner.addView(urlInput, matchWrapTop(dp(6), dp(46)));

            inner.addView(fieldLabel("USUARIO", 14));
            usernameInput = UiTheme.styledInput(
                this, "Tu usuario o correo",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
            );
            usernameInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(254)});
            if (isEdit) usernameInput.setText(existing.username);
            inner.addView(usernameInput, matchWrapTop(dp(6), dp(46)));

            inner.addView(fieldLabel("CONTRASEÑA", 14));
            passwordWrap = buildPasswordField("Tu contraseña");
            passwordWrap.input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2000)});
            if (isEdit) passwordWrap.input.setText(existing.password);
            inner.addView(passwordWrap.container, matchWrapTop(dp(6), dp(46)));

            inner.addView(fieldLabel("NOTAS (OPCIONAL)", 14));
            notesInput = UiTheme.styledInput(
                this,
                "PIN, notas adicionales, recuperación…",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            );
            notesInput.setSingleLine(false);
            notesInput.setGravity(Gravity.TOP | Gravity.START);
            notesInput.setMinLines(2);
            notesInput.setMaxLines(4);
            notesInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(4000)});
            if (isEdit && existing.notes != null) notesInput.setText(existing.notes);
            inner.addView(notesInput, matchWrapTop(dp(6), ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        // Visual color picker matching exact web/app.js COLORS hex values
        inner.addView(fieldLabel("COLOR DE TARJETA", 16));
        LinearLayout colorRow = new LinearLayout(this);
        colorRow.setOrientation(LinearLayout.HORIZONTAL);
        colorRow.setGravity(Gravity.CENTER_VERTICAL);
        final List<FrameLayout> swatches = new ArrayList<>();
        for (int i = 0; i < UiTheme.CARD_COLORS.length; i++) {
            final String hex = UiTheme.CARD_COLORS[i];
            final int colorVal = Color.parseColor(hex);
            FrameLayout swatch = new FrameLayout(this);
            swatch.setContentDescription(UiTheme.CARD_COLOR_LABELS[i]);
            ImageView check = UiTheme.icon(this, R.drawable.ic_check, Color.WHITE, 18);
            swatch.addView(check, new FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER));
            LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(dp(38), dp(38));
            if (i > 0) swLp.leftMargin = dp(10);
            colorRow.addView(swatch, swLp);
            swatches.add(swatch);

            swatch.setOnClickListener(v -> {
                selectedColor[0] = hex;
                updateColorSwatches(swatches, selectedColor[0]);
            });
        }
        updateColorSwatches(swatches, selectedColor[0]);
        inner.addView(colorRow, matchWrapTop(dp(10), ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView errorView = buildErrorText("");
        inner.addView(errorView, matchWrapTop(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT));

        // Buttons row
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams actLp = matchWrapTop(dp(18), ViewGroup.LayoutParams.WRAP_CONTENT);

        if (isEdit) {
            TextView delBtn = buildDangerButton("Borrar");
            actions.addView(delBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46)));
            delBtn.setPadding(dp(16), 0, dp(16), 0);
            delBtn.setOnClickListener(v -> {
                dialog.dismiss();
                confirmDeleteItem(existing);
            });
            View spacer = new View(this);
            actions.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        }

        TextView cancelBtn = buildSecondaryButton("Cancelar");
        cancelBtn.setPadding(dp(16), 0, dp(16), 0);
        LinearLayout.LayoutParams cLp = isEdit
            ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46))
            : new LinearLayout.LayoutParams(0, dp(46), 1f);
        actions.addView(cancelBtn, cLp);
        cancelBtn.setOnClickListener(v -> dialog.dismiss());

        TextView saveBtn = buildPrimaryButton(isEdit ? "Guardar" : "Crear");
        saveBtn.setPadding(dp(20), 0, dp(20), 0);
        LinearLayout.LayoutParams sLp = isEdit
            ? new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46))
            : new LinearLayout.LayoutParams(0, dp(46), 1f);
        sLp.leftMargin = dp(10);
        actions.addView(saveBtn, sLp);

        saveBtn.setOnClickListener(v -> {
            hideKeyboard(v);
            String title = titleInput.getText().toString().trim();
            if (title.isEmpty()) {
                showInlineError(errorView, "Escribe un título para guardar.");
                return;
            }
            showInlineError(errorView, "");

            VaultItem draft = new VaultItem();
            draft.id = isEdit ? existing.id : VaultCrypto.newItemId();
            draft.itemType = isNote ? VaultItem.TYPE_NOTE : VaultItem.TYPE_ACCESS;
            draft.cardColor = selectedColor[0];
            draft.sortOrder = isEdit ? existing.sortOrder : 0;
            draft.createdAt = isEdit ? existing.createdAt : UiTheme.nowIsoUtc();
            draft.updatedAt = UiTheme.nowIsoUtc();
            draft.title = title;
            if (isNote) {
                draft.body = bodyInput.getText().toString();
            } else {
                draft.url = urlInput.getText().toString().trim();
                draft.username = usernameInput.getText().toString().trim();
                draft.password = passwordWrap.input.getText().toString();
                draft.notes = notesInput.getText().toString().trim();
            }

            try {
                VaultCrypto.EncryptedData enc = VaultCrypto.encrypt(vaultKey, draft.toPayloadJson());
                draft.nonce = enc.nonceB64;
                draft.ciphertext = enc.ciphertextB64;

                JSONObject requestBody = new JSONObject();
                requestBody.put("id", draft.id);
                requestBody.put("item_type", draft.itemType);
                requestBody.put("card_color", draft.cardColor);
                requestBody.put("nonce", draft.nonce);
                requestBody.put("ciphertext", draft.ciphertext);

                saveBtn.setEnabled(false);
                saveBtn.setText("Guardando…");

                ApiClient.Callback<JSONObject> cb = new ApiClient.Callback<JSONObject>() {
                    @Override
                    public void onSuccess(JSONObject result) {
                        if (isEdit) {
                            for (int i = 0; i < allItems.size(); i++) {
                                if (allItems.get(i).id.equals(draft.id)) {
                                    allItems.set(i, draft);
                                    break;
                                }
                            }
                        } else {
                            allItems.add(0, draft);
                        }
                        dialog.dismiss();
                        refreshDashboardContent();
                        showToast(isEdit
                            ? "Cambios guardados."
                            : (isNote ? "Nota cifrada y guardada." : "Acceso cifrado y guardado."));
                    }

                    @Override
                    public void onError(ApiClient.ApiError error) {
                        saveBtn.setEnabled(true);
                        saveBtn.setText(isEdit ? "Guardar" : "Crear");
                        if (error.statusCode == 401) {
                            dialog.dismiss();
                            handleUnauthorized(error.getMessage());
                        } else {
                            showInlineError(errorView, error.getMessage());
                        }
                    }
                };

                if (isEdit) {
                    apiClient.updateItem(draft.id, requestBody, cb);
                } else {
                    apiClient.createItem(requestBody, cb);
                }
            } catch (Exception e) {
                saveBtn.setEnabled(true);
                saveBtn.setText(isEdit ? "Guardar" : "Crear");
                showInlineError(errorView, "No se pudo cifrar el registro.");
            }
        });

        inner.addView(actions, actLp);
        showDialogWithView(dialog, scroll);
    }

    private void updateColorSwatches(List<FrameLayout> swatches, String selectedHex) {
        for (int i = 0; i < swatches.size(); i++) {
            String hex = UiTheme.CARD_COLORS[i];
            boolean selected = hex.equalsIgnoreCase(selectedHex);
            int color = Color.parseColor(hex);
            FrameLayout swatch = swatches.get(i);
            swatch.setBackground(UiTheme.circle(
                color,
                selected ? Color.WHITE : 0x33FFFFFF,
                dp(selected ? 3 : 1)
            ));
            swatch.getChildAt(0).setVisibility(selected ? View.VISIBLE : View.GONE);
        }
    }

    // -------------------------------------------------------------------------
    // Delete Confirmation Dialog
    // -------------------------------------------------------------------------

    private void confirmDeleteItem(VaultItem item) {
        Dialog dialog = createDarkDialog();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(22), dp(22), dp(20));
        card.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.RED_BORDER, 18));

        LinearLayout iconBox = new LinearLayout(this);
        iconBox.setGravity(Gravity.CENTER);
        iconBox.setBackground(UiTheme.rounded(this, UiTheme.RED_BG, UiTheme.RED_BORDER, 12));
        iconBox.addView(UiTheme.icon(this, R.drawable.ic_trash, UiTheme.RED, 22));
        card.addView(iconBox, new LinearLayout.LayoutParams(dp(44), dp(44)));

        TextView title = UiTheme.label(this, "¿Eliminar este registro?", 19f, UiTheme.TEXT, true);
        card.addView(title, matchWrapTop(dp(14), ViewGroup.LayoutParams.WRAP_CONTENT));

        String targetName = item.legacyLocked
            ? "este elemento cifrado con clave anterior"
            : (item.title.trim().isEmpty() ? "este elemento" : "“" + item.title.trim() + "”");
        TextView copy = UiTheme.label(
            this,
            "Se eliminará permanentemente " + targetName + " de tu bóveda.",
            13.5f,
            UiTheme.MUTED,
            false
        );
        copy.setLineSpacing(dp(3), 1f);
        card.addView(copy, matchWrapTop(dp(8), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancelBtn = buildSecondaryButton("Cancelar");
        actions.addView(cancelBtn, new LinearLayout.LayoutParams(0, dp(46), 1f));
        cancelBtn.setOnClickListener(v -> dialog.dismiss());

        TextView confirmBtn = buildDangerSolidButton("Eliminar");
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(0, dp(46), 1f);
        dLp.leftMargin = dp(10);
        actions.addView(confirmBtn, dLp);
        confirmBtn.setOnClickListener(v -> {
            confirmBtn.setEnabled(false);
            confirmBtn.setText("Eliminando…");
            apiClient.deleteItem(item.id, new ApiClient.Callback<Void>() {
                @Override
                public void onSuccess(Void unused) {
                    for (int i = 0; i < allItems.size(); i++) {
                        if (allItems.get(i).id.equals(item.id)) {
                            allItems.remove(i);
                            break;
                        }
                    }
                    dialog.dismiss();
                    refreshDashboardContent();
                    showToast("Registro eliminado.");
                }

                @Override
                public void onError(ApiClient.ApiError error) {
                    confirmBtn.setEnabled(true);
                    confirmBtn.setText("Eliminar");
                    if (error.statusCode == 401) {
                        dialog.dismiss();
                        handleUnauthorized(error.getMessage());
                    } else {
                        showToast(error.getMessage());
                    }
                }
            });
        });

        card.addView(actions, matchWrapTop(dp(20), ViewGroup.LayoutParams.WRAP_CONTENT));
        showDialogWithView(dialog, card);
    }

    // -------------------------------------------------------------------------
    // Profile Tab
    // -------------------------------------------------------------------------

    private View buildProfileView() {
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(CONTENT_SIDE_DP), dp(14), dp(CONTENT_SIDE_DP), dp(36));

        // User identity card
        LinearLayout idCard = new LinearLayout(this);
        idCard.setOrientation(LinearLayout.HORIZONTAL);
        idCard.setGravity(Gravity.CENTER_VERTICAL);
        idCard.setPadding(dp(18), dp(18), dp(18), dp(18));
        idCard.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 16));

        profileAvatar = UiTheme.label(this, firstInitial(userName.isEmpty() ? userEmail : userName), 22f, Color.WHITE, true);
        profileAvatar.setGravity(Gravity.CENTER);
        profileAvatar.setBackground(UiTheme.circle(UiTheme.BLUE_SOFT, UiTheme.BLUE, dp(2)));
        idCard.addView(profileAvatar, new LinearLayout.LayoutParams(dp(56), dp(56)));

        LinearLayout idText = new LinearLayout(this);
        idText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams itLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        itLp.leftMargin = dp(14);
        idCard.addView(idText, itLp);

        profileDisplayName = UiTheme.label(this, userName.isEmpty() ? userEmail : userName, 18f, UiTheme.TEXT, true);
        idText.addView(profileDisplayName);
        TextView emailView = UiTheme.label(this, userEmail, 13f, UiTheme.MUTED, false);
        emailView.setPadding(0, dp(3), 0, 0);
        idText.addView(emailView);
        container.addView(idCard);

        // Quick stats row
        LinearLayout statsRow = new LinearLayout(this);
        statsRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams srLp = matchWrapTop(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT);

        LinearLayout notesStatCard = buildStatCard("NOTAS", String.valueOf(countByType(VaultItem.TYPE_NOTE)), UiTheme.BLUE_TEXT);
        profileNotesStat = (TextView) notesStatCard.getChildAt(0);
        statsRow.addView(notesStatCard, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout accessStatCard = buildStatCard("ACCESOS", String.valueOf(countByType(VaultItem.TYPE_ACCESS)), UiTheme.GREEN_TEXT);
        profileAccessesStat = (TextView) accessStatCard.getChildAt(0);
        LinearLayout.LayoutParams asLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        asLp.leftMargin = dp(10);
        statsRow.addView(accessStatCard, asLp);
        container.addView(statsRow, srLp);

        // Editable profile card
        LinearLayout formCard = new LinearLayout(this);
        formCard.setOrientation(LinearLayout.VERTICAL);
        formCard.setPadding(dp(18), dp(18), dp(18), dp(18));
        formCard.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 16));
        container.addView(formCard, matchWrapTop(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT));

        formCard.addView(UiTheme.eyebrow(this, "CONFIGURACIÓN DE CUENTA", UiTheme.BLUE_TEXT));

        formCard.addView(fieldLabel("NOMBRE", 14));
        profileNameInput = UiTheme.styledInput(
            this, "Tu nombre",
            InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_WORDS
        );
        profileNameInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(120)});
        profileNameInput.setText(userName);
        formCard.addView(profileNameInput, matchWrapTop(dp(6), dp(46)));

        profileSessionStatus = UiTheme.label(this, sessionStatusText(), 12f, UiTheme.BLUE_TEXT, true);
        profileSessionStatus.setPadding(dp(11), dp(8), dp(11), dp(8));
        profileSessionStatus.setBackground(UiTheme.rounded(this, UiTheme.INPUT_BG, UiTheme.BORDER_STRONG, 9));
        formCard.addView(profileSessionStatus, matchWrapTop(dp(14), ViewGroup.LayoutParams.WRAP_CONTENT));

        formCard.addView(fieldLabel("VENCIMIENTO DE SESIÓN", 14));
        LinearLayout sessionToggle = new LinearLayout(this);
        sessionToggle.setOrientation(LinearLayout.HORIZONTAL);
        sessionToggle.setPadding(dp(4), dp(4), dp(4), dp(4));
        sessionToggle.setBackground(UiTheme.rounded(this, UiTheme.INPUT_BG, UiTheme.BORDER, 11));
        profileNeverBtn = buildSegmentTab("Sin vencimiento", true);
        profileDaysBtn = buildSegmentTab("Por días", false);
        sessionToggle.addView(profileNeverBtn, new LinearLayout.LayoutParams(0, dp(38), 1f));
        sessionToggle.addView(profileDaysBtn, new LinearLayout.LayoutParams(0, dp(38), 1f));
        profileNeverBtn.setOnClickListener(v -> applyProfileSessionMode(true));
        profileDaysBtn.setOnClickListener(v -> applyProfileSessionMode(false));
        formCard.addView(sessionToggle, matchWrapTop(dp(6), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout daysGroup = new LinearLayout(this);
        daysGroup.setOrientation(LinearLayout.VERTICAL);
        daysGroup.addView(fieldLabel("DURACIÓN DE SESIÓN (1 – 90 DÍAS)", 12));
        profileDaysInput = UiTheme.styledInput(this, "1", InputType.TYPE_CLASS_NUMBER);
        profileDaysInput.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2)});
        profileDaysInput.setText(String.valueOf(Math.max(1, userSessionDays)));
        daysGroup.addView(profileDaysInput, matchWrapTop(dp(6), dp(46)));
        profileDaysGroup = daysGroup;
        formCard.addView(daysGroup, matchWrapTop(0, ViewGroup.LayoutParams.WRAP_CONTENT));

        syncProfileSessionUi();

        profileErrorText = buildErrorText("");
        formCard.addView(profileErrorText, matchWrapTop(dp(10), ViewGroup.LayoutParams.WRAP_CONTENT));

        profileSaveBtn = buildPrimaryButton("Guardar cambios");
        formCard.addView(profileSaveBtn, matchWrapTop(dp(16), dp(46)));
        profileSaveBtn.setOnClickListener(v -> saveProfileChanges());

        // Biometric security card
        LinearLayout bioCard = new LinearLayout(this);
        bioCard.setOrientation(LinearLayout.VERTICAL);
        bioCard.setPadding(dp(18), dp(16), dp(18), dp(16));
        bioCard.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER_STRONG, 16));
        container.addView(bioCard, matchWrapTop(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT));

        bioCard.addView(UiTheme.eyebrow(this, "SEGURIDAD BIOMÉTRICA", UiTheme.BLUE_TEXT));

        final boolean bioAvailable = isBiometricAvailable();
        LinearLayout bioRow = new LinearLayout(this);
        bioRow.setOrientation(LinearLayout.HORIZONTAL);
        bioRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = matchWrapTop(dp(10), ViewGroup.LayoutParams.WRAP_CONTENT);

        LinearLayout bioTextCol = new LinearLayout(this);
        bioTextCol.setOrientation(LinearLayout.VERTICAL);
        bioTextCol.addView(UiTheme.label(this, "Bloqueo biométrico", 14.5f, UiTheme.TEXT, true));
        TextView bioSubtitle = UiTheme.label(
            this,
            !bioAvailable
                ? "No disponible en este dispositivo"
                : (sessionStore.isBiometricEnabled()
                    ? "Activo · Solicita huella o rostro al abrir la app."
                    : "Desactivado · Abre tu sesión directamente."),
            12f,
            bioAvailable ? UiTheme.MUTED : UiTheme.AMBER,
            false
        );
        bioSubtitle.setPadding(0, dp(3), dp(10), 0);
        bioTextCol.addView(bioSubtitle);
        bioRow.addView(bioTextCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch bioSwitch = new Switch(this);
        bioSwitch.setChecked(bioAvailable && sessionStore.isBiometricEnabled());
        bioSwitch.setEnabled(bioAvailable);
        bioSwitch.setThumbTintList(new ColorStateList(
            new int[][]{{android.R.attr.state_checked}, {}},
            new int[]{UiTheme.BLUE_TEXT, UiTheme.SUBTLE}
        ));
        bioSwitch.setTrackTintList(new ColorStateList(
            new int[][]{{android.R.attr.state_checked}, {}},
            new int[]{UiTheme.withAlpha(UiTheme.BLUE, 130), UiTheme.BORDER_STRONG}
        ));
        if (bioAvailable) {
            bioSwitch.setOnCheckedChangeListener((buttonView, isChecked) -> {
                sessionStore.setBiometricEnabled(isChecked);
                bioSubtitle.setText(isChecked
                    ? "Activo · Solicita huella o rostro al abrir la app."
                    : "Desactivado · Abre tu sesión directamente.");
                showToast(isChecked ? "Bloqueo biométrico activado." : "Bloqueo biométrico desactivado.");
            });
        }
        bioRow.addView(bioSwitch);
        bioCard.addView(bioRow, brLp);

        // Connection status card
        LinearLayout statusCard = new LinearLayout(this);
        statusCard.setOrientation(LinearLayout.VERTICAL);
        statusCard.setPadding(dp(18), dp(16), dp(18), dp(16));
        statusCard.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER, 16));
        container.addView(statusCard, matchWrapTop(dp(12), ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout connRow = new LinearLayout(this);
        connRow.setOrientation(LinearLayout.HORIZONTAL);
        connRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = new View(this);
        dot.setBackground(UiTheme.circle(UiTheme.GREEN, 0, 0));
        connRow.addView(dot, new LinearLayout.LayoutParams(dp(9), dp(9)));
        TextView connTitle = UiTheme.label(this, "Conectado al servidor ZeroXCryp", 13.5f, UiTheme.GREEN_TEXT, true);
        connTitle.setPadding(dp(8), 0, 0, 0);
        connRow.addView(connTitle);
        statusCard.addView(connRow);

        TextView hostInfo = UiTheme.label(this, apiClient.getBaseUrl(), 12f, UiTheme.MUTED, false);
        hostInfo.setPadding(0, dp(6), 0, 0);
        statusCard.addView(hostInfo);

        TextView secInfo = UiTheme.label(
            this,
            "La clave AES-256-GCM vive únicamente en RAM y nunca se guarda en disco.",
            11.5f,
            UiTheme.SUBTLE,
            false
        );
        secInfo.setLineSpacing(dp(2), 1f);
        secInfo.setPadding(0, dp(8), 0, 0);
        statusCard.addView(secInfo);

        // Logout button
        TextView logoutBtn = buildDangerButton("Cerrar sesión");
        container.addView(logoutBtn, matchWrapTop(dp(16), dp(48)));
        logoutBtn.setOnClickListener(v -> {
            clearSessionState();
            authMode = "login";
            showAuthView("");
            showToast("Sesión cerrada.");
        });

        return container;
    }

    private LinearLayout buildStatCard(String labelText, String value, int valueColor) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(14), dp(14), dp(14), dp(14));
        card.setBackground(UiTheme.rounded(this, UiTheme.SURFACE, UiTheme.BORDER, 14));
        card.addView(UiTheme.label(this, value, 24f, valueColor, true));
        TextView lbl = UiTheme.eyebrow(this, labelText, UiTheme.SUBTLE);
        lbl.setPadding(0, dp(4), 0, 0);
        card.addView(lbl);
        return card;
    }

    private String sessionStatusText() {
        if (!userSessionConfigured && userSessionNeverExpires) {
            return "Sesión actual: Sin vencimiento (predeterminado en APK)";
        }
        if (userSessionNeverExpires || userSessionDays == 0) {
            return "Sesión actual: Sin vencimiento (configurado)";
        }
        return "Sesión actual: " + userSessionDays + (userSessionDays == 1 ? " día" : " días");
    }

    private void applyProfileSessionMode(boolean neverExpires) {
        profileNeverSelected = neverExpires;
        if (profileNeverBtn != null) {
            profileNeverBtn.setTextColor(neverExpires ? UiTheme.TEXT : UiTheme.MUTED);
            profileNeverBtn.setTypeface(Typeface.DEFAULT, neverExpires ? Typeface.BOLD : Typeface.NORMAL);
            profileNeverBtn.setBackground(neverExpires
                ? UiTheme.rounded(this, UiTheme.BLUE_SOFT, UiTheme.BLUE, 8)
                : UiTheme.ripple(this, Color.TRANSPARENT, 0, 0x22FFFFFF, 8));
        }
        if (profileDaysBtn != null) {
            boolean byDays = !neverExpires;
            profileDaysBtn.setTextColor(byDays ? UiTheme.TEXT : UiTheme.MUTED);
            profileDaysBtn.setTypeface(Typeface.DEFAULT, byDays ? Typeface.BOLD : Typeface.NORMAL);
            profileDaysBtn.setBackground(byDays
                ? UiTheme.rounded(this, UiTheme.BLUE_SOFT, UiTheme.BLUE, 8)
                : UiTheme.ripple(this, Color.TRANSPARENT, 0, 0x22FFFFFF, 8));
        }
        if (profileDaysGroup != null) {
            profileDaysGroup.setVisibility(neverExpires ? View.GONE : View.VISIBLE);
        }
        if (!neverExpires && profileDaysInput != null) {
            String current = profileDaysInput.getText().toString().trim();
            if (current.isEmpty() || "0".equals(current)) {
                profileDaysInput.setText(String.valueOf(Math.max(1, userSessionDays)));
            }
        }
    }

    private void syncProfileSessionUi() {
        if (profileSessionStatus != null) {
            profileSessionStatus.setText(sessionStatusText());
        }
        boolean never = userSessionNeverExpires || userSessionDays == 0;
        applyProfileSessionMode(never);
        if (!never && profileDaysInput != null) {
            profileDaysInput.setText(String.valueOf(Math.max(1, userSessionDays)));
        }
    }

    private void fetchLatestProfile() {
        apiClient.getProfile(new ApiClient.Callback<JSONObject>() {
            @Override
            public void onSuccess(JSONObject result) {
                applyUserJson(result);
                if (profileNameInput != null) profileNameInput.setText(userName);
                syncProfileSessionUi();
                if (profileDisplayName != null) profileDisplayName.setText(userName.isEmpty() ? userEmail : userName);
                if (profileAvatar != null) profileAvatar.setText(firstInitial(userName.isEmpty() ? userEmail : userName));
                if (headerGreetingView != null) headerGreetingView.setText(greetingText());
            }

            @Override
            public void onError(ApiClient.ApiError error) {
                if (error.statusCode == 401) {
                    handleUnauthorized(error.getMessage());
                } else if (profileErrorText != null) {
                    showInlineError(profileErrorText, error.getMessage());
                }
            }
        });
    }

    private void saveProfileChanges() {
        if (profileNameInput == null || profileDaysInput == null) return;
        hideKeyboard(profileNameInput);
        String name = profileNameInput.getText().toString().trim();
        if (name.isEmpty()) {
            showInlineError(profileErrorText, "El nombre no puede estar vacío.");
            return;
        }
        int days;
        if (profileNeverSelected) {
            days = 0;
        } else {
            String daysRaw = profileDaysInput.getText().toString().trim();
            try {
                days = Integer.parseInt(daysRaw);
            } catch (NumberFormatException e) {
                showInlineError(profileErrorText, "La duración de sesión debe ser un número entre 1 y 90.");
                return;
            }
            if (days < 1 || days > 90) {
                showInlineError(profileErrorText, "La duración de sesión debe estar entre 1 y 90 días.");
                return;
            }
        }

        showInlineError(profileErrorText, "");
        profileSaveBtn.setEnabled(false);
        profileSaveBtn.setText("Guardando…");

        final int savedDays = days;
        apiClient.updateProfile(name, days, new ApiClient.Callback<JSONObject>() {
            @Override
            public void onSuccess(JSONObject result) {
                profileSaveBtn.setEnabled(true);
                profileSaveBtn.setText("Guardar cambios");
                applyUserJson(result);
                String refreshedToken = result.optString("token", "");
                if (!refreshedToken.isEmpty()) {
                    sessionStore.saveToken(refreshedToken);
                    apiClient.setBearerToken(refreshedToken);
                }
                syncProfileSessionUi();
                refreshDashboardContent();
                showToast(savedDays == 0
                    ? "Perfil actualizado · Sesión sin vencimiento."
                    : ("Perfil actualizado · Sesión de " + savedDays + (savedDays == 1 ? " día." : " días.")));
            }

            @Override
            public void onError(ApiClient.ApiError error) {
                profileSaveBtn.setEnabled(true);
                profileSaveBtn.setText("Guardar cambios");
                if (error.statusCode == 401) {
                    handleUnauthorized(error.getMessage());
                } else {
                    showInlineError(profileErrorText, error.getMessage());
                }
            }
        });
    }

    // -------------------------------------------------------------------------
    // Reusable Native UI Helpers
    // -------------------------------------------------------------------------

    private static final class PasswordFieldWrap {
        final FrameLayout container;
        final EditText input;

        PasswordFieldWrap(FrameLayout container, EditText input) {
            this.container = container;
            this.input = input;
        }
    }

    private PasswordFieldWrap buildPasswordField(String hint) {
        FrameLayout wrap = new FrameLayout(this);
        int hiddenInputType = InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD;
        EditText input = UiTheme.styledInput(this, hint, hiddenInputType);
        input.setSingleLine(true);
        input.setInputType(hiddenInputType);
        input.setTypeface(Typeface.DEFAULT);
        input.setTransformationMethod(PasswordTransformationMethod.getInstance());
        input.setPadding(dp(14), dp(12), dp(48), dp(12));
        wrap.addView(input, new FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ));

        FrameLayout toggle = buildIconButton(R.drawable.ic_eye, UiTheme.MUTED, 38);
        ImageView eyeIcon = (ImageView) toggle.getChildAt(0);
        toggle.setContentDescription("Mostrar contraseña");
        FrameLayout.LayoutParams tLp = new FrameLayout.LayoutParams(dp(38), dp(38), Gravity.END | Gravity.CENTER_VERTICAL);
        tLp.rightMargin = dp(5);
        wrap.addView(toggle, tLp);

        final boolean[] visible = {false};
        toggle.setOnClickListener(v -> {
            visible[0] = !visible[0];
            input.setInputType(UiTheme.passwordInputType(visible[0]));
            input.setTypeface(Typeface.DEFAULT);
            input.setTransformationMethod(
                visible[0]
                    ? HideReturnsTransformationMethod.getInstance()
                    : PasswordTransformationMethod.getInstance()
            );
            int len = input.getText() == null ? 0 : input.getText().length();
            input.setSelection(len);
            eyeIcon.setImageResource(visible[0] ? R.drawable.ic_eye_off : R.drawable.ic_eye);
            eyeIcon.setColorFilter(visible[0] ? UiTheme.BLUE_TEXT : UiTheme.MUTED);
            toggle.setContentDescription(visible[0] ? "Ocultar contraseña" : "Mostrar contraseña");
        });

        return new PasswordFieldWrap(wrap, input);
    }

    private FrameLayout buildIconButton(int resId, int tintColor, float sizeDp) {
        FrameLayout frame = new FrameLayout(this);
        frame.setBackground(UiTheme.ripple(this, Color.TRANSPARENT, 0, 0x26FFFFFF, sizeDp / 2f));
        int iconSize = Math.round(sizeDp * 0.54f);
        ImageView iv = UiTheme.icon(this, resId, tintColor, iconSize);
        frame.addView(iv, new FrameLayout.LayoutParams(dp(iconSize), dp(iconSize), Gravity.CENTER));
        return frame;
    }

    private TextView buildPrimaryButton(String text) {
        TextView btn = UiTheme.label(this, text, 14f, Color.WHITE, true);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(UiTheme.rippleGradient(this, UiTheme.BLUE, UiTheme.BLUE_DARK, 0xFF60A5FA, 0x44FFFFFF, 11));
        return btn;
    }

    private TextView buildSecondaryButton(String text) {
        TextView btn = UiTheme.label(this, text, 13.5f, UiTheme.TEXT, true);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(UiTheme.ripple(this, UiTheme.SURFACE_ALT, UiTheme.BORDER_STRONG, 0x22FFFFFF, 11));
        return btn;
    }

    private TextView buildDangerButton(String text) {
        TextView btn = UiTheme.label(this, text, 13.5f, UiTheme.RED_TEXT, true);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(UiTheme.ripple(this, UiTheme.RED_BG, UiTheme.RED_BORDER, 0x33EF4444, 11));
        return btn;
    }

    private TextView buildDangerSolidButton(String text) {
        TextView btn = UiTheme.label(this, text, 13.5f, Color.WHITE, true);
        btn.setGravity(Gravity.CENTER);
        btn.setBackground(UiTheme.ripple(this, UiTheme.RED, 0xFFF87171, 0x44FFFFFF, 11));
        return btn;
    }

    private TextView fieldLabel(String text, float topMarginDp) {
        TextView tv = UiTheme.label(this, text, 10f, UiTheme.MUTED, true);
        tv.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        );
        lp.topMargin = dp(topMarginDp);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView buildErrorText(String message) {
        TextView tv = UiTheme.label(this, message == null ? "" : message, 12f, UiTheme.RED_TEXT, false);
        tv.setLineSpacing(dp(2), 1f);
        tv.setPadding(dp(12), dp(9), dp(12), dp(9));
        tv.setBackground(UiTheme.rounded(this, UiTheme.RED_BG, UiTheme.RED_BORDER, 9));
        tv.setVisibility(message == null || message.trim().isEmpty() ? View.GONE : View.VISIBLE);
        return tv;
    }

    private void showInlineError(TextView view, String message) {
        if (view == null) return;
        if (message == null || message.trim().isEmpty()) {
            view.setVisibility(View.GONE);
            view.setText("");
        } else {
            view.setText(message);
            view.setVisibility(View.VISIBLE);
        }
    }

    private View buildDetailDivider() {
        View v = new View(this);
        v.setBackgroundColor(UiTheme.BORDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(0.75f))
        );
        lp.topMargin = dp(12);
        lp.bottomMargin = dp(12);
        v.setLayoutParams(lp);
        return v;
    }

    private LinearLayout.LayoutParams matchWrapTop(int topMarginPx, int heightPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, heightPx
        );
        lp.topMargin = topMarginPx;
        return lp;
    }

    private Dialog createDarkDialog() {
        dismissActiveDialog();
        Dialog dialog = new Dialog(this, R.style.DarkDialog);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        activeDialog = dialog;
        return dialog;
    }

    private void showDialogWithView(Dialog dialog, View content) {
        dialog.setContentView(content);
        Window win = dialog.getWindow();
        if (win != null) {
            win.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
            int width = Math.min(getResources().getDisplayMetrics().widthPixels - dp(28), dp(460));
            win.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }
}
