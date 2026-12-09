package ru.atdl;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

/**
 * Вход на author.today во встроенном браузере (WebView — тот же движок Chromium, что и в Chrome).
 * После входа забираем куки сайта и сохраняем их для загрузчика.
 */
public class LoginActivity extends Activity {

    private WebView web;
    private TextView hint;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        int pad = dp(8);
        bar.setPadding(pad, pad, pad, pad);

        hint = new TextView(this);
        hint.setText("Войдите в аккаунт, затем нажмите «Готово»");
        LinearLayout.LayoutParams hintLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(hint, hintLp);

        Button done = new Button(this);
        done.setText("Готово");
        done.setOnClickListener(v -> finishLogin());
        bar.addView(done);

        web = new WebView(this);
        root.addView(bar);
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

        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false; // всё (включая вход через VK/Google/Яндекс) открываем внутри WebView
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                String c = CookieManager.getInstance().getCookie(Downloader.BASE);
                if (c != null && looksLoggedIn(c)) {
                    hint.setText("Похоже, вход выполнен. Нажмите «Готово»");
                }
            }
        });

        web.loadUrl(Downloader.BASE + "/account/login");
    }

    static boolean looksLoggedIn(String cookie) {
        // author.today после входа ставит долгоживущую auth-куку (обычно LoginCookie)
        return cookie.contains("LoginCookie") || cookie.contains(".AspNet.ApplicationCookie");
    }

    private void finishLogin() {
        CookieManager cm = CookieManager.getInstance();
        cm.flush();
        String cookie = cm.getCookie(Downloader.BASE);
        if (cookie == null || cookie.isEmpty()) {
            Toast.makeText(this, "Куки не найдены — вы точно вошли?", Toast.LENGTH_LONG).show();
            return;
        }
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

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
