package com.zeroxcryp;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.webkit.JavascriptInterface;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {
    private static final int BG = Color.rgb(9, 13, 21);
    private static final int CARD = Color.rgb(17, 24, 39);
    private static final int TEXT = Color.rgb(237, 243, 255);
    private static final int MUTED = Color.rgb(139, 153, 177);
    private static final int BLUE = Color.rgb(57, 133, 255);
    private WebView webView;
    private LinearLayout root;
    private EditText serverField;

    private final class NativeBridge {
        @JavascriptInterface public void openServerSettings() {
            runOnUiThread(() -> showServerSetup(getPreferences(MODE_PRIVATE).getString("server_url", "")));
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE);
        String saved = getPreferences(MODE_PRIVATE).getString("server_url", "");
        if (!saved.isEmpty()) openWebApp(saved); else showServerSetup("");
    }

    private int dp(float size) { return (int) (size * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable rounded(int color, int border, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color); shape.setCornerRadius(dp(radius));
        if (border != 0) shape.setStroke(dp(1), border);
        return shape;
    }

    private TextView label(String value, float size, int color, boolean bold) {
        TextView text = new TextView(this); text.setText(value); text.setTextSize(size); text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        text.setIncludeFontPadding(false); return text;
    }

    private void showServerSetup(String value) {
        root = new LinearLayout(this); root.setOrientation(LinearLayout.VERTICAL); root.setPadding(dp(25), dp(24), dp(25), dp(28)); root.setBackgroundColor(BG);
        LinearLayout brand = new LinearLayout(this); brand.setGravity(Gravity.CENTER_VERTICAL);
        TextView mark = label("Z×", 17, Color.WHITE, true); mark.setGravity(Gravity.CENTER); mark.setBackground(rounded(BLUE, 0, 12));
        brand.addView(mark, new LinearLayout.LayoutParams(dp(42), dp(42)));
        LinearLayout brandText = new LinearLayout(this); brandText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams brandParams = new LinearLayout.LayoutParams(-2, -2); brandParams.leftMargin = dp(10); brand.addView(brandText, brandParams);
        brandText.addView(label("ZeroXCryp", 18, TEXT, true));
        TextView tag = label("PRIVATE SPACE", 8, MUTED, true); tag.setLetterSpacing(.12f); tag.setPadding(0, dp(4), 0, 0); brandText.addView(tag);
        root.addView(brand);

        TextView eyebrow = label("CONEXIÓN SEGURA", 10, 0xFF70A8FF, true); eyebrow.setLetterSpacing(.15f);
        LinearLayout.LayoutParams eyebrowParams = new LinearLayout.LayoutParams(-1, -2); eyebrowParams.topMargin = dp(58); root.addView(eyebrow, eyebrowParams);
        TextView title = label("Conecta tu\nespacio privado.", 35, TEXT, false); title.setTypeface(Typeface.create("serif", Typeface.NORMAL));
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(-1, -2); titleParams.topMargin = dp(13); root.addView(title, titleParams);
        TextView copy = label("Escribe la dirección del servidor ZeroXCryp donde están la web y la API Python.", 13, MUTED, false); copy.setLineSpacing(dp(4), 1f);
        LinearLayout.LayoutParams copyParams = new LinearLayout.LayoutParams(-1, -2); copyParams.topMargin = dp(13); root.addView(copy, copyParams);

        LinearLayout form = new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(16), dp(6), dp(16), dp(16)); form.setBackground(rounded(CARD, 0xFF26354A, 16));
        LinearLayout.LayoutParams formParams = new LinearLayout.LayoutParams(-1, -2); formParams.topMargin = dp(25); root.addView(form, formParams);
        TextView fieldLabel = label("DIRECCIÓN DEL SERVIDOR", 10, 0xFFB6C5DC, true); fieldLabel.setLetterSpacing(.06f);
        LinearLayout.LayoutParams fieldLabelParams = new LinearLayout.LayoutParams(-1, -2); fieldLabelParams.topMargin = dp(11); fieldLabelParams.bottomMargin = dp(8); form.addView(fieldLabel, fieldLabelParams);
        serverField = new EditText(this); serverField.setSingleLine(true); serverField.setText(value); serverField.setHint("https://tudominio.com"); serverField.setHintTextColor(0xFF60708A); serverField.setTextColor(TEXT); serverField.setTextSize(13); serverField.setPadding(dp(12), 0, dp(12), 0); serverField.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_URI); serverField.setBackground(rounded(0xFF0D1420, 0xFF2A3950, 9));
        form.addView(serverField, new LinearLayout.LayoutParams(-1, dp(48)));
        Button connect = new Button(this); connect.setText("Abrir ZeroXCryp  →"); connect.setAllCaps(false); connect.setTextColor(Color.WHITE); connect.setTextSize(13); connect.setTypeface(Typeface.DEFAULT, Typeface.BOLD); connect.setBackground(rounded(BLUE, 0, 10));
        LinearLayout.LayoutParams connectParams = new LinearLayout.LayoutParams(-1, dp(50)); connectParams.topMargin = dp(14); form.addView(connect, connectParams);
        connect.setOnClickListener(v -> {
            String server = normalizeServer(serverField.getText().toString());
            if (server == null) { Toast.makeText(this, "Escribe una dirección HTTPS válida.", Toast.LENGTH_LONG).show(); return; }
            getPreferences(MODE_PRIVATE).edit().putString("server_url", server).apply(); openWebApp(server);
        });
        TextView note = label("En producción usa HTTPS para proteger la sesión. Puedes cambiar esta dirección desde los ajustes de Android cuando migres el servidor.", 10, MUTED, false); note.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(-1, -2); noteParams.topMargin = dp(14); form.addView(note, noteParams);
        setContentView(root);
    }

    private String normalizeServer(String raw) {
        String value = raw == null ? "" : raw.trim();
        if (value.isEmpty()) return null;
        if (!value.matches("(?i)^https?://.*")) value = "https://" + value;
        Uri uri = Uri.parse(value);
        if (uri.getHost() == null || !"https".equalsIgnoreCase(uri.getScheme())) return null;
        String clean = uri.buildUpon().fragment(null).query(null).build().toString();
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        return clean;
    }

    private void openWebApp(String server) {
        String clean = normalizeServer(server);
        if (clean == null) { showServerSetup(""); return; }
        webView = new WebView(this); webView.setBackgroundColor(BG);
        WebSettings settings = webView.getSettings(); settings.setJavaScriptEnabled(true); settings.setDomStorageEnabled(true); settings.setDatabaseEnabled(false); settings.setAllowFileAccess(false); settings.setAllowContentAccess(false); settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        webView.addJavascriptInterface(new NativeBridge(), "ZeroXCrypNative");
        webView.setWebViewClient(new WebViewClient() {
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl(); Uri base = Uri.parse(clean);
                if (uri.getHost() != null && uri.getHost().equalsIgnoreCase(base.getHost()) && uri.getScheme().equalsIgnoreCase(base.getScheme())) return false;
                try { startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, uri)); } catch (Exception ignored) { }
                return true;
            }
            @Override public void onReceivedError(WebView view, android.webkit.WebResourceRequest request, android.webkit.WebResourceError error) {
                if (request.isForMainFrame()) showServerSetup(clean);
            }
        });
        setContentView(webView); webView.loadUrl(clean + "/");
    }

    @Override public void onBackPressed() {
        if (webView != null && webView.canGoBack()) webView.goBack();
        else super.onBackPressed();
    }
}
