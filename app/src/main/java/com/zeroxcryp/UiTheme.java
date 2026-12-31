package com.zeroxcryp;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.text.InputType;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Shared dark theme palette, drawable builders, and formatting helpers.
 */
public final class UiTheme {
    // Core dark palette
    public static final int BG = Color.parseColor("#090D15");
    public static final int SURFACE = Color.parseColor("#111827");
    public static final int SURFACE_ALT = Color.parseColor("#151E30");
    public static final int INPUT_BG = Color.parseColor("#0D1420");
    public static final int BORDER = Color.parseColor("#1F2937");
    public static final int BORDER_STRONG = Color.parseColor("#2A3950");

    public static final int BLUE = Color.parseColor("#3B82F6");
    public static final int BLUE_DARK = Color.parseColor("#2563EB");
    public static final int BLUE_SOFT = Color.parseColor("#1E3A68");
    public static final int BLUE_TEXT = Color.parseColor("#93C5FD");

    public static final int GREEN = Color.parseColor("#10B981");
    public static final int GREEN_BG = Color.parseColor("#0E1F1A");
    public static final int GREEN_BORDER = Color.parseColor("#1D4E3E");
    public static final int GREEN_TEXT = Color.parseColor("#6EE7B7");

    public static final int RED = Color.parseColor("#EF4444");
    public static final int RED_BG = Color.parseColor("#251318");
    public static final int RED_BORDER = Color.parseColor("#5C252E");
    public static final int RED_TEXT = Color.parseColor("#FCA5A5");

    public static final int AMBER = Color.parseColor("#E7A83E");
    public static final int AMBER_BG = Color.parseColor("#1E180D");
    public static final int AMBER_BORDER = Color.parseColor("#5C441D");

    public static final int TEXT = Color.parseColor("#F1F5F9");
    public static final int MUTED = Color.parseColor("#94A3B8");
    public static final int SUBTLE = Color.parseColor("#64748B");

    // Exact card accent palette matching web/app.js COLORS array
    public static final String[] CARD_COLORS = {
        "#3977F6", // Azul
        "#9C67F5", // Morado
        "#13B889", // Verde
        "#F05D70", // Rojo
        "#E7A83E", // Ámbar
        "#23A8C6"  // Cian
    };

    public static final String[] CARD_COLOR_LABELS = {
        "Azul",
        "Morado",
        "Verde",
        "Rojo",
        "Ámbar",
        "Cian"
    };

    private UiTheme() {
    }

    public static int dp(Context ctx, float dp) {
        return (int) (dp * ctx.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable rounded(Context ctx, int fillColor, int borderColor, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setCornerRadius(dp(ctx, radiusDp));
        if (borderColor != 0) {
            d.setStroke(Math.max(1, dp(ctx, 1)), borderColor);
        }
        return d;
    }

    public static GradientDrawable roundedGradient(Context ctx, int startColor, int endColor,
                                                   int borderColor, float radiusDp) {
        GradientDrawable d = new GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            new int[]{startColor, endColor}
        );
        d.setCornerRadius(dp(ctx, radiusDp));
        if (borderColor != 0) {
            d.setStroke(Math.max(1, dp(ctx, 1)), borderColor);
        }
        return d;
    }

    public static Drawable ripple(Context ctx, int fillColor, int borderColor,
                                  int rippleColor, float radiusDp) {
        GradientDrawable content = rounded(ctx, fillColor, borderColor, radiusDp);
        GradientDrawable mask = rounded(ctx, Color.WHITE, 0, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    public static Drawable rippleGradient(Context ctx, int startColor, int endColor,
                                          int borderColor, int rippleColor, float radiusDp) {
        GradientDrawable content = roundedGradient(ctx, startColor, endColor, borderColor, radiusDp);
        GradientDrawable mask = rounded(ctx, Color.WHITE, 0, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(rippleColor), content, mask);
    }

    public static GradientDrawable circle(int fillColor, int borderColor, int borderPx) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(fillColor);
        if (borderColor != 0 && borderPx > 0) {
            d.setStroke(borderPx, borderColor);
        }
        return d;
    }

    public static int withAlpha(int color, int alpha) {
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    public static String safeCardColor(String color) {
        if (color != null) {
            String upper = color.trim().toUpperCase(Locale.ROOT);
            for (String allowed : CARD_COLORS) {
                if (allowed.equals(upper)) return upper;
            }
            if (upper.matches("^#[0-9A-F]{6}$")) {
                return upper;
            }
        }
        return CARD_COLORS[0];
    }

    public static int parseColorSafe(String hex) {
        try {
            return Color.parseColor(safeCardColor(hex));
        } catch (Exception e) {
            return BLUE;
        }
    }

    public static TextView label(Context ctx, String text, float sizeSp, int color, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(sizeSp);
        tv.setTextColor(color);
        if (bold) {
            tv.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        tv.setIncludeFontPadding(false);
        return tv;
    }

    public static TextView eyebrow(Context ctx, String text, int color) {
        TextView tv = label(ctx, text.toUpperCase(Locale.ROOT), 10f, color, true);
        tv.setLetterSpacing(0.12f);
        return tv;
    }

    public static ImageView icon(Context ctx, int resId, int tintColor, float sizeDp) {
        ImageView iv = new ImageView(ctx);
        iv.setImageResource(resId);
        iv.setColorFilter(tintColor);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int px = dp(ctx, sizeDp);
        iv.setLayoutParams(new LinearLayout.LayoutParams(px, px));
        return iv;
    }

    public static EditText styledInput(Context ctx, String hint, int inputType) {
        EditText et = new EditText(ctx);
        et.setHint(hint);
        et.setHintTextColor(SUBTLE);
        et.setTextColor(TEXT);
        et.setTextSize(14f);
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 12));
        et.setBackground(rounded(ctx, INPUT_BG, BORDER_STRONG, 10));
        et.setGravity(Gravity.CENTER_VERTICAL);
        return et;
    }

    public static String extractHost(String raw) {
        if (raw == null) return null;
        String clean = raw.trim();
        if (clean.isEmpty() || clean.contains(" ")) return null;
        boolean hasScheme = clean.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
        if (!hasScheme && !clean.contains(".") && !clean.toLowerCase(Locale.ROOT).startsWith("localhost")) {
            return null;
        }
        try {
            Uri uri = Uri.parse(hasScheme ? clean : "https://" + clean);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return null;
            return uri.getHost();
        } catch (Exception e) {
            return null;
        }
    }

    public static String normalizeOpenableUrl(String raw) {
        if (raw == null) return null;
        String clean = raw.trim();
        if (clean.isEmpty() || clean.contains(" ")) return null;
        boolean hasScheme = clean.matches("^[a-zA-Z][a-zA-Z0-9+.-]*://.*");
        if (!hasScheme && !clean.contains(".") && !clean.toLowerCase(Locale.ROOT).startsWith("localhost")) {
            return null;
        }
        try {
            String candidate = hasScheme ? clean : "https://" + clean;
            Uri uri = Uri.parse(candidate);
            String scheme = uri.getScheme();
            if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) return null;
            return uri.getHost() == null ? null : uri.toString();
        } catch (Exception e) {
            return null;
        }
    }

    public static Date parseIsoDate(String iso) {
        if (iso == null || iso.trim().isEmpty()) return new Date();
        String s = iso.trim();
        String[] patterns = {
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ss.SSSZ",
            "yyyy-MM-dd HH:mm:ss"
        };
        for (String pattern : patterns) {
            try {
                SimpleDateFormat sdf = new SimpleDateFormat(pattern, Locale.US);
                sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
                Date d = sdf.parse(s);
                if (d != null) return d;
            } catch (ParseException ignored) {
            }
        }
        return new Date();
    }

    public static String formatDate(String iso) {
        Date date = parseIsoDate(iso);
        SimpleDateFormat out = new SimpleDateFormat("dd MMM yyyy", new Locale("es", "MX"));
        return out.format(date);
    }

    public static String nowIsoUtc() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }

    public static int passwordInputType(boolean visible) {
        return visible
            ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
            : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    }
}
