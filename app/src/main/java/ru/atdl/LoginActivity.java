package ru.atdl;

import android.app.Activity;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Вход на author.today во встроенном браузере (движок Chromium — как в Chrome).
 * Отдельный Chrome не может передать куки другому приложению, поэтому входим здесь.
 * После успешного входа окно закрывается само и возвращает в приложение.
 */
public class LoginActivity extends Activity {

    private WebView web;
    private TextView hint;
    private ProgressBar loading;
    private boolean finished;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(8);
        bar.setPadding(pad * 2, pad, pad, pad);
        bar.setGravity(android.view.Gravity.CENTER_VERTICAL);

        hint = new TextView(this);
        hint.setText("Войдите любым способом — приложение само вернётся назад");
        bar.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button done = new Button(this);
        done.setText("Готово");
        done.setAllCaps(false);
        done.setOnClickListener(v -> finishLogin(true));
        bar.addView(done);

        loading = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loading.setIndeterminate(true);

        web = new WebView(this);
        root.addView(bar);
        root.addView(loading, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(web, true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        // Google и некоторые другие сервисы не пускают вход из WebView по пометке "; wv" в User-Agent.
        // Убираем её — для сайтов браузер выглядит как обычный Chrome.
        s.setUserAgentString(chromeLikeUserAgent(s.getUserAgentString()));

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false; // всё (включая вход через VK/Google/Яндекс) открываем внутри
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                loading.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                loading.setVisibility(View.GONE);
                checkLoggedIn(url);
            }
        });

        web.loadUrl(Downloader.BASE + "/account/login");
    }

    static String chromeLikeUserAgent(String ua) {
        if (ua == null) return null;
        return ua.replace("; wv)", ")").replaceAll("Version/\\d+(\\.\\d+)* ", "");
    }

    /** Есть ли среди кук авторизационная (имя куки зависит от версии сайта). */
    static boolean looksLoggedIn(String cookie) {
        return cookie != null && (cookie.contains("LoginCookie") || cookie.contains(".AspNet.ApplicationCookie")
                || cookie.contains(".AspNetCore.Identity"));
    }

    private void checkLoggedIn(String url) {
        if (finished || url == null || !url.startsWith(Downloader.BASE)) return;
        // Пока на странице входа — ждём
        if (url.contains("/account/login") || url.contains("/account/register")) return;
        String cookie = CookieManager.getInstance().getCookie(Downloader.BASE);
        if (looksLoggedIn(cookie)) {
            finishLogin(false);
            return;
        }
        // Запасная проверка: у вошедшего пользователя на странице есть ссылка выхода
        web.evaluateJavascript(
                "(function(){return /\\/account\\/(logoff|logout)/i.test(document.documentElement.innerHTML)})()",
                v -> {
                    if ("true".equals(v)) finishLogin(false);
                });
    }

    private void finishLogin(boolean manual) {
        if (finished) return;
        CookieManager cm = CookieManager.getInstance();
        cm.flush();
        String cookie = cm.getCookie(Downloader.BASE);
        if (cookie == null || cookie.isEmpty()) {
            Toast.makeText(this, "Куки не найдены — вы точно вошли?", Toast.LENGTH_LONG).show();
            return;
        }
        if (manual && !looksLoggedIn(cookie)) {
            Toast.makeText(this, "Вход не подтверждён — сохраняю как есть", Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(this, "Вход выполнен ✓", Toast.LENGTH_SHORT).show();
        }
        finished = true;
        Prefs.saveCookie(this, cookie);
        Prefs.saveUserAgent(this, web.getSettings().getUserAgentString());
        setResult(RESULT_OK);
        finish();
    }

    @Override
    public void onBackPressed() {
        if (web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        web.destroy();
        super.onDestroy();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
