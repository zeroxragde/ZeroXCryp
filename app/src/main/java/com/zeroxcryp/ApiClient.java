package com.zeroxcryp;

import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Pure Android HttpURLConnection REST client for ZeroXCryp API.
 * Runs all network I/O on a background ExecutorService and posts callbacks on the UI thread.
 */
public final class ApiClient {
    private static final String APP_TOKEN_HEADER = "X-App-Token";
    private static final String CLIENT_PLATFORM_HEADER = "X-Client-Platform";
    private static final String CLIENT_PLATFORM_VALUE = "android";
    private static final String EMULATOR_DEFAULT_HOST = "10.0.2.2";
    private static final String DEVICE_DEFAULT_HOST = "localhost";
    private static final String DEFAULT_LOCAL_URL = "http://10.0.2.2:8000";
    private static final int CONNECT_TIMEOUT_MS = 10_000;
    private static final int READ_TIMEOUT_MS = 15_000;

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private volatile String baseUrl;
    private volatile String bearerToken = "";

    public static final class ApiError extends Exception {
        public final int statusCode;
        public final boolean isNetworkError;

        public ApiError(int statusCode, String message, boolean isNetworkError) {
            super(message);
            this.statusCode = statusCode;
            this.isNetworkError = isNetworkError;
        }
    }

    public interface Callback<T> {
        void onSuccess(T result);

        void onError(ApiError error);
    }

    public ApiClient() {
        this.baseUrl = resolveInitialBaseUrl();
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String newBaseUrl) {
        String clean = normalizeBaseUrl(newBaseUrl);
        if (clean != null) {
            this.baseUrl = clean;
        }
    }

    public void setBearerToken(String token) {
        this.bearerToken = token == null ? "" : token.trim();
    }

    public String getAlternateLocalUrl() {
        String clean = normalizeBaseUrl(baseUrl);
        if (clean == null) return null;
        Uri uri = Uri.parse(clean);
        String host = uri.getHost();
        if (host == null || !isLocalDevHost(host)) return null;
        String altHost = EMULATOR_DEFAULT_HOST.equalsIgnoreCase(host)
            ? DEVICE_DEFAULT_HOST
            : EMULATOR_DEFAULT_HOST;
        return replaceHost(uri, altHost);
    }

    public void shutdown() {
        executor.shutdownNow();
    }

    public void login(String email, String password, Callback<JSONObject> callback) {
        JSONObject body = new JSONObject();
        try {
            body.put("email", email == null ? "" : email.trim());
            body.put("password", password == null ? "" : password);
        } catch (Exception e) {
            postError(callback, new ApiError(0, "No se pudo preparar la solicitud.", false));
            return;
        }
        requestJsonObject("POST", "/api/auth/login", body, false, callback);
    }

    public void register(String name, String email, String password, String vaultPhrase,
                         Callback<JSONObject> callback) {
        JSONObject body = new JSONObject();
        try {
            body.put("name", name == null ? "" : name.trim());
            body.put("email", email == null ? "" : email.trim());
            body.put("password", password == null ? "" : password);
            body.put("vault_key", vaultPhrase == null ? "" : vaultPhrase);
        } catch (Exception e) {
            postError(callback, new ApiError(0, "No se pudo preparar la solicitud.", false));
            return;
        }
        requestJsonObject("POST", "/api/auth/register", body, false, callback);
    }

    public void forgotPassword(String email, Callback<JSONObject> callback) {
        JSONObject body = new JSONObject();
        try {
            body.put("email", email == null ? "" : email.trim());
        } catch (Exception e) {
            postError(callback, new ApiError(0, "No se pudo preparar la solicitud.", false));
            return;
        }
        requestJsonObject("POST", "/api/auth/forgot-password", body, false, callback);
    }

    public void resetPassword(String email, String code, String newPassword,
                              Callback<JSONObject> callback) {
        JSONObject body = new JSONObject();
        try {
            body.put("email", email == null ? "" : email.trim());
            body.put("code", code == null ? "" : code.trim());
            body.put("new_password", newPassword == null ? "" : newPassword);
        } catch (Exception e) {
            postError(callback, new ApiError(0, "No se pudo preparar la solicitud.", false));
            return;
        }
        requestJsonObject("POST", "/api/auth/reset-password", body, false, callback);
    }

    public void getMe(Callback<JSONObject> callback) {
        requestJsonObject("GET", "/api/auth/me", null, true, callback);
    }

    public void getProfile(Callback<JSONObject> callback) {
        requestJsonObject("GET", "/api/profile", null, true, callback);
    }

    public void updateProfile(String name, int sessionDays, Callback<JSONObject> callback) {
        JSONObject body = new JSONObject();
        try {
            body.put("name", name == null ? "" : name.trim());
            body.put("session_days", sessionDays);
        } catch (Exception e) {
            postError(callback, new ApiError(0, "No se pudo preparar la solicitud.", false));
            return;
        }
        requestJsonObject("PATCH", "/api/profile", body, true, callback);
    }

    public void listItems(Callback<JSONArray> callback) {
        requestJsonArray("GET", "/api/items", callback);
    }

    public void createItem(JSONObject body, Callback<JSONObject> callback) {
        requestJsonObject("POST", "/api/items", body, true, callback);
    }

    public void updateItem(String itemId, JSONObject body, Callback<JSONObject> callback) {
        requestJsonObject("PUT", "/api/items/" + Uri.encode(itemId), body, true, callback);
    }

    public void deleteItem(String itemId, Callback<Void> callback) {
        executor.execute(() -> {
            try {
                executeRequest("DELETE", "/api/items/" + Uri.encode(itemId), null, true);
                postSuccess(callback, null);
            } catch (ApiError err) {
                postError(callback, err);
            }
        });
    }

    public void reorderItems(String kind, List<String> orderedIds, Callback<JSONObject> callback) {
        JSONObject body = new JSONObject();
        try {
            body.put("kind", kind);
            JSONArray ids = new JSONArray();
            for (String id : orderedIds) {
                ids.put(id);
            }
            body.put("ids", ids);
        } catch (Exception e) {
            postError(callback, new ApiError(0, "No se pudo preparar el orden.", false));
            return;
        }
        requestJsonObject("PUT", "/api/items/reorder", body, true, callback);
    }

    private void requestJsonObject(String method, String path, JSONObject body, boolean includeAuth,
                                   Callback<JSONObject> callback) {
        executor.execute(() -> {
            try {
                String raw = executeRequest(method, path, body == null ? null : body.toString(), includeAuth);
                JSONObject obj = (raw == null || raw.trim().isEmpty()) ? new JSONObject() : new JSONObject(raw);
                postSuccess(callback, obj);
            } catch (ApiError err) {
                postError(callback, err);
            } catch (Exception e) {
                postError(callback, new ApiError(0, "Respuesta inválida del servidor.", false));
            }
        });
    }

    private void requestJsonArray(String method, String path, Callback<JSONArray> callback) {
        executor.execute(() -> {
            try {
                String raw = executeRequest(method, path, null, true);
                JSONArray arr = (raw == null || raw.trim().isEmpty()) ? new JSONArray() : new JSONArray(raw);
                postSuccess(callback, arr);
            } catch (ApiError err) {
                postError(callback, err);
            } catch (Exception e) {
                postError(callback, new ApiError(0, "Respuesta inválida del servidor.", false));
            }
        });
    }

    private String executeRequest(String method, String path, String jsonBody, boolean includeAuth)
        throws ApiError {
        try {
            return performOnce(method, path, jsonBody, includeAuth);
        } catch (ProtocolException pe) {
            // Some older Android HttpURLConnection stacks reject PATCH; API accepts PUT on /api/profile.
            if ("PATCH".equalsIgnoreCase(method)) {
                try {
                    return performOnce("PUT", path, jsonBody, includeAuth);
                } catch (IOException io) {
                    throw new ApiError(0, "No se pudo conectar con ZeroXCryp.", true);
                }
            }
            throw new ApiError(0, "Error de protocolo al conectar con ZeroXCryp.", true);
        } catch (ApiError apiError) {
            throw apiError;
        } catch (IOException io) {
            throw new ApiError(0, "No se pudo conectar con ZeroXCryp. Verifica tu red o servidor.", true);
        }
    }

    private String performOnce(String method, String path, String jsonBody, boolean includeAuth)
        throws IOException, ApiError {
        URL url = new URL(baseUrl + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty(CLIENT_PLATFORM_HEADER, CLIENT_PLATFORM_VALUE);

            String appToken = BuildConfig.APP_API_TOKEN;
            if (appToken != null && !appToken.isEmpty()) {
                conn.setRequestProperty(APP_TOKEN_HEADER, appToken);
            }
            if (includeAuth && !bearerToken.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + bearerToken);
            }

            if (jsonBody != null) {
                conn.setDoOutput(true);
                byte[] bytes = jsonBody.getBytes(StandardCharsets.UTF_8);
                conn.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream out = conn.getOutputStream()) {
                    out.write(bytes);
                }
            }

            int status = conn.getResponseCode();
            if (status == HttpURLConnection.HTTP_NO_CONTENT) {
                return "";
            }

            InputStream stream = status >= 200 && status < 300 ? conn.getInputStream() : conn.getErrorStream();
            String responseText = stream == null ? "" : readStream(stream);

            if (status < 200 || status >= 300) {
                String message = parseErrorDetail(responseText, status);
                throw new ApiError(status, message, false);
            }
            return responseText;
        } finally {
            conn.disconnect();
        }
    }

    private static String readStream(InputStream stream) throws IOException {
        try (InputStream in = stream; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[4096];
            int len;
            while ((len = in.read(buf)) != -1) {
                out.write(buf, 0, len);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static String parseErrorDetail(String responseText, int status) {
        if (responseText != null && !responseText.trim().isEmpty()) {
            try {
                JSONObject json = new JSONObject(responseText);
                Object detail = json.opt("detail");
                if (detail instanceof String) {
                    String msg = ((String) detail).trim();
                    if (!msg.isEmpty()) return msg;
                } else if (detail instanceof JSONArray) {
                    JSONArray arr = (JSONArray) detail;
                    List<String> msgs = new ArrayList<>();
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject entry = arr.optJSONObject(i);
                        if (entry != null) {
                            String m = entry.optString("msg", "").trim();
                            if (!m.isEmpty()) msgs.add(m);
                        }
                    }
                    if (!msgs.isEmpty()) {
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < msgs.size(); i++) {
                            if (i > 0) sb.append(" ");
                            sb.append(msgs.get(i));
                        }
                        return sb.toString();
                    }
                }
            } catch (Exception ignored) {
                // fallback below
            }
        }
        if (status == 401) return "Tu sesión expiró; inicia sesión nuevamente.";
        if (status == 423) return "Cuenta bloqueada por 5 intentos fallidos. Recupera tu contraseña con tu correo electrónico.";
        if (status == 503) return "El servidor no está disponible en este momento.";
        return "No se pudo completar la solicitud (HTTP " + status + ").";
    }

    private <T> void postSuccess(Callback<T> callback, T result) {
        mainHandler.post(() -> callback.onSuccess(result));
    }

    private <T> void postError(Callback<T> callback, ApiError error) {
        mainHandler.post(() -> callback.onError(error));
    }

    private static boolean isEmulator() {
        String fingerprint = Build.FINGERPRINT != null ? Build.FINGERPRINT.toLowerCase(Locale.ROOT) : "";
        String model = Build.MODEL != null ? Build.MODEL.toLowerCase(Locale.ROOT) : "";
        String manufacturer = Build.MANUFACTURER != null ? Build.MANUFACTURER.toLowerCase(Locale.ROOT) : "";
        String brand = Build.BRAND != null ? Build.BRAND.toLowerCase(Locale.ROOT) : "";
        String device = Build.DEVICE != null ? Build.DEVICE.toLowerCase(Locale.ROOT) : "";
        String product = Build.PRODUCT != null ? Build.PRODUCT.toLowerCase(Locale.ROOT) : "";
        String hardware = Build.HARDWARE != null ? Build.HARDWARE.toLowerCase(Locale.ROOT) : "";

        return fingerprint.startsWith("generic")
            || fingerprint.startsWith("unknown")
            || fingerprint.contains("emulator")
            || model.contains("google_sdk")
            || model.contains("emulator")
            || model.contains("android sdk built for")
            || manufacturer.contains("genymotion")
            || hardware.contains("goldfish")
            || hardware.contains("ranchu")
            || product.equals("sdk")
            || product.startsWith("sdk_")
            || product.contains("sdk_gphone")
            || product.contains("google_sdk")
            || product.contains("vbox86p")
            || product.contains("emulator")
            || product.contains("simulator")
            || (brand.startsWith("generic") && device.startsWith("generic"));
    }

    private static String resolveInitialBaseUrl() {
        String configured = normalizeBaseUrl(BuildConfig.API_BASE_URL);
        if (configured == null) {
            configured = DEFAULT_LOCAL_URL;
        }
        Uri uri = Uri.parse(configured);
        String host = uri.getHost();
        if (host != null && isLocalDevHost(host)) {
            String targetHost = isEmulator() ? EMULATOR_DEFAULT_HOST : DEVICE_DEFAULT_HOST;
            return replaceHost(uri, targetHost);
        }
        return configured;
    }

    private static boolean isLocalDevHost(String host) {
        return "localhost".equalsIgnoreCase(host)
            || "127.0.0.1".equalsIgnoreCase(host)
            || "10.0.2.2".equalsIgnoreCase(host);
    }

    private static String replaceHost(Uri uri, String newHost) {
        int port = uri.getPort();
        String authority = port > 0 ? newHost + ":" + port : newHost;
        String rebuilt = uri.buildUpon()
            .encodedAuthority(authority)
            .fragment(null)
            .query(null)
            .build()
            .toString();
        while (rebuilt.endsWith("/")) {
            rebuilt = rebuilt.substring(0, rebuilt.length() - 1);
        }
        return rebuilt;
    }

    private static String normalizeBaseUrl(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) return null;
        if (!value.matches("(?i)^https?://.*")) {
            String lower = value.toLowerCase(Locale.ROOT);
            boolean local = lower.startsWith("localhost")
                || lower.startsWith("127.0.0.1")
                || lower.startsWith("10.0.2.2");
            value = (local ? "http://" : "https://") + value;
        }
        Uri uri = Uri.parse(value);
        String host = uri.getHost();
        String scheme = uri.getScheme();
        if (host == null || scheme == null) return null;
        boolean https = "https".equalsIgnoreCase(scheme);
        boolean httpLocal = "http".equalsIgnoreCase(scheme) && isLocalDevHost(host);
        if (!https && !httpLocal) return null;
        String clean = uri.buildUpon().fragment(null).query(null).build().toString();
        while (clean.endsWith("/")) {
            clean = clean.substring(0, clean.length() - 1);
        }
        return clean;
    }
}
