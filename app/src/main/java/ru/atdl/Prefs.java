package ru.atdl;

import android.content.Context;
import android.content.SharedPreferences;
import android.webkit.CookieManager;
import android.webkit.WebSettings;

final class Prefs {
    private static final String NAME = "atdl";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    static void saveCookie(Context c, String cookie) {
        sp(c).edit().putString("cookie", cookie).apply();
    }

    static String cookie(Context c) {
        return sp(c).getString("cookie", "");
    }

    static void saveUserAgent(Context c, String ua) {
        sp(c).edit().putString("ua", ua).apply();
    }

    static String userAgent(Context c) {
        String ua = sp(c).getString("ua", "");
        if (ua.isEmpty()) {
            try {
                ua = WebSettings.getDefaultUserAgent(c);
            } catch (Exception e) {
                ua = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36";
            }
        }
        return ua;
    }

    static void logout(Context c) {
        sp(c).edit().remove("cookie").apply();
        CookieManager cm = CookieManager.getInstance();
        cm.removeAllCookies(null);
        cm.flush();
    }

    private Prefs() {}
}
