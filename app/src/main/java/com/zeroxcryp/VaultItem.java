package com.zeroxcryp;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Locale;

/**
 * Model representing a ZeroXCryp vault item (note or access).
 * Matches web/app.js JSON plaintext schema exactly:
 * - note:   { "title": "...", "body": "..." }
 * - access: { "title": "...", "url": "...", "username": "...", "password": "..." }
 *   (optional "notes" field is preserved when non-empty and ignored safely by web).
 */
public final class VaultItem {
    public static final String TYPE_NOTE = "note";
    public static final String TYPE_ACCESS = "access";

    public String id;
    public String itemType;
    public String cardColor;
    public int sortOrder;
    public String createdAt;
    public String updatedAt;
    public String ciphertext;
    public String nonce;
    public boolean legacyLocked;

    // Decrypted fields
    public String title = "";
    public String body = "";
    public String url = "";
    public String username = "";
    public String password = "";
    public String notes = "";

    public boolean isNote() {
        return TYPE_NOTE.equals(itemType);
    }

    public boolean isAccess() {
        return TYPE_ACCESS.equals(itemType);
    }

    public String getSafeColor() {
        return UiTheme.safeCardColor(cardColor);
    }

    public String getDisplayDomain() {
        String clean = url == null ? "" : url.trim();
        if (clean.isEmpty()) {
            return "Acceso privado";
        }
        String host = UiTheme.extractHost(clean);
        return host != null ? host : clean;
    }

    public String getInitialLetter() {
        String base = isAccess()
            ? (!title.trim().isEmpty() ? title.trim() : getDisplayDomain())
            : (!title.trim().isEmpty() ? title.trim() : "N");
        if (base.isEmpty()) return "Z";
        return base.substring(0, 1).toUpperCase(Locale.ROOT);
    }

    public JSONObject toPayloadJson() throws JSONException {
        JSONObject payload = new JSONObject();
        payload.put("title", title == null ? "" : title.trim());
        if (isNote()) {
            payload.put("body", body == null ? "" : body);
        } else {
            payload.put("url", url == null ? "" : url.trim());
            payload.put("username", username == null ? "" : username.trim());
            payload.put("password", password == null ? "" : password);
            if (notes != null && !notes.trim().isEmpty()) {
                payload.put("notes", notes.trim());
            }
        }
        return payload;
    }

    public void applyDecryptedPayload(JSONObject payload) {
        this.legacyLocked = false;
        this.title = payload.optString("title", "");
        if (isNote()) {
            this.body = payload.optString("body", "");
            this.url = "";
            this.username = "";
            this.password = "";
            this.notes = "";
        } else {
            this.url = payload.optString("url", "");
            this.username = payload.optString("username", "");
            this.password = payload.optString("password", "");
            this.notes = payload.optString("notes", "");
            this.body = "";
        }
    }

    public boolean matchesQuery(String lowerQuery) {
        if (lowerQuery == null || lowerQuery.isEmpty()) return true;
        if (legacyLocked) return false;
        String haystack = (
            (title == null ? "" : title) + " "
                + (body == null ? "" : body) + " "
                + (url == null ? "" : url) + " "
                + (username == null ? "" : username) + " "
                + (notes == null ? "" : notes)
        ).toLowerCase(Locale.ROOT);
        return haystack.contains(lowerQuery);
    }

    public static VaultItem fromEncryptedJson(JSONObject obj) {
        VaultItem item = new VaultItem();
        item.id = obj.optString("id", "");
        item.itemType = obj.optString("item_type", TYPE_NOTE);
        item.cardColor = UiTheme.safeCardColor(obj.optString("card_color", UiTheme.CARD_COLORS[0]));
        item.sortOrder = obj.optInt("sort_order", 0);
        item.createdAt = obj.optString("created_at", "");
        item.updatedAt = obj.optString("updated_at", "");
        item.ciphertext = obj.optString("ciphertext", "");
        item.nonce = obj.optString("nonce", "");
        item.legacyLocked = false;
        return item;
    }
}
