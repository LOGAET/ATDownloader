package ru.atdl;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.InputType;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.BufferedWriter;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;

public class MainActivity extends Activity {

    private static final int REQ_LOGIN = 1;

    private EditText urlEdit;
    private TextView authStatus;
    private TextView log;
    private ProgressBar progress;
    private Button downloadBtn;
    private Button openBtn;
    private CheckBox imagesBox;

    private Downloader current;
    private Uri lastFile;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        refreshAuth();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIntent(intent);
    }

    private void handleIntent(Intent intent) {
        if (intent == null) return;
        String text = null;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            text = intent.getStringExtra(Intent.EXTRA_TEXT);
        } else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            text = intent.getData().toString();
        }
        if (text != null) urlEdit.setText(Downloader.extractUrl(text));
    }

    private void buildUi() {
        int pad = dp(16);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root);

        authStatus = new TextView(this);
        authStatus.setTextSize(15);
        root.addView(authStatus);

        LinearLayout authRow = row();
        Button login = button("Войти", v -> startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN));
        Button cookieBtn = button("Вставить куки", v -> pasteCookieDialog());
        Button logout = button("Выйти", v -> {
            Prefs.logout(this);
            refreshAuth();
        });
        authRow.addView(login, weight());
        authRow.addView(cookieBtn, weight());
        authRow.addView(logout, weight());
        root.addView(authRow);

        TextView label = new TextView(this);
        label.setText("\nСсылка на книгу (author.today/work/…):");
        root.addView(label);

        urlEdit = new EditText(this);
        urlEdit.setHint("https://author.today/work/123456");
        urlEdit.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        urlEdit.setSingleLine(true);
        root.addView(urlEdit);

        LinearLayout r2 = row();
        r2.addView(button("Из буфера", v -> {
            ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cb.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence t = clip.getItemAt(0).coerceToText(this);
                urlEdit.setText(Downloader.extractUrl(String.valueOf(t)));
            }
        }), weight());
        downloadBtn = button("Скачать FB2", v -> startDownload());
        r2.addView(downloadBtn, weight());
        root.addView(r2);

        imagesBox = new CheckBox(this);
        imagesBox.setText("Обложка и иллюстрации");
        imagesBox.setChecked(true);
        root.addView(imagesBox);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        root.addView(progress);

        openBtn = button("Открыть файл", v -> openLast());
        openBtn.setEnabled(false);
        root.addView(openBtn);

        log = new TextView(this);
        log.setTextIsSelectable(true);
        log.setPadding(0, dp(8), 0, 0);
        root.addView(log);

        setContentView(scroll);
    }

    private void refreshAuth() {
        String c = Prefs.cookie(this);
        if (c.isEmpty()) {
            authStatus.setText("Не авторизован: доступны только бесплатные книги.");
        } else if (LoginActivity.looksLoggedIn(c)) {
            authStatus.setText("Авторизован ✓");
        } else {
            authStatus.setText("Куки сохранены (вход не подтверждён).");
        }
    }

    private void pasteCookieDialog() {
        EditText et = new EditText(this);
        et.setHint("LoginCookie=...; другие=...");
        et.setText(Prefs.cookie(this));
        new AlertDialog.Builder(this)
                .setTitle("Строка Cookie для author.today")
                .setMessage("Например, скопированная из Chrome на ПК (DevTools → Network → заголовок Cookie).")
                .setView(et)
                .setPositiveButton("Сохранить", (d, w) -> {
                    Prefs.saveCookie(this, et.getText().toString().trim());
                    refreshAuth();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGIN) refreshAuth();
    }

    private void startDownload() {
        if (current != null) {
            current.cancel();
            return;
        }
        String input = Downloader.extractUrl(urlEdit.getText().toString());
        if (Downloader.parseWorkId(input) <= 0) {
            Toast.makeText(this, "Нужна ссылка вида https://author.today/work/123456", Toast.LENGTH_LONG).show();
            return;
        }
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
            return;
        }
        final boolean withImages = imagesBox.isChecked();
        final Downloader dl = new Downloader(Prefs.cookie(this), Prefs.userAgent(this));
        current = dl;
        downloadBtn.setText("Отмена");
        openBtn.setEnabled(false);
        log.setText("");
        progress.setProgress(0);

        new Thread(() -> {
            try {
                Downloader.Book book = dl.download(input, (done, total, msg) -> runOnUiThread(() -> {
                    if (total > 0) progress.setProgress(done * 100 / total);
                    appendLog(msg);
                }));
                ui("userId: " + (book.userId.isEmpty() ? "не найден (гость)" : book.userId));
                int bad = 0;
                for (Downloader.Chapter ch : book.chapters) if (ch.html == null) bad++;
                if (bad > 0) ui("Недоступно глав: " + bad + " (не куплены или нужен вход)");

                ui(withImages ? "Собираю FB2 и качаю картинки…" : "Собираю FB2…");
                final String[] lastImgErr = {null};
                final int[] errCount = {0};
                Fb2Writer w = new Fb2Writer(url -> {
                    try {
                        return dl.image(url);
                    } catch (Throwable e) { // включая OutOfMemoryError — не роняем приложение
                        errCount[0]++;
                        String msg = e instanceof OutOfMemoryError ? "не хватило памяти" : e.getMessage();
                        if (errCount[0] <= 3) ui("Картинка пропущена (" + msg + "): " + shortUrl(url));
                        lastImgErr[0] = msg;
                        return null;
                    }
                }, withImages, getCacheDir(), n -> {
                    if (n % 5 == 0) ui("Картинок загружено: " + n);
                });
                String name = fileName(book) + ".fb2";
                Uri uri = save(name, w, book);
                lastFile = uri;
                if (withImages) {
                    ui("Картинок в книге: " + w.imageCount()
                            + (w.imageFailures() > 0 ? ", пропущено: " + w.imageFailures() : ""));
                }
                ui("Готово: Загрузки/AuthorToday/" + name);
                runOnUiThread(() -> openBtn.setEnabled(true));
            } catch (Throwable e) {
                String msg = e instanceof OutOfMemoryError
                        ? "не хватило памяти. Попробуйте снять галочку «Обложка и иллюстрации»."
                        : e.getMessage();
                ui("Ошибка: " + msg);
            } finally {
                runOnUiThread(() -> {
                    current = null;
                    downloadBtn.setText("Скачать FB2");
                });
            }
        }).start();
    }

    private static String fileName(Downloader.Book b) {
        String n = (b.author.isEmpty() ? "" : b.author.split(",")[0].trim() + " - ") + (b.title.isEmpty() ? String.valueOf(b.workId) : b.title);
        n = n.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_").trim();
        if (n.length() > 120) n = n.substring(0, 120);
        return n;
    }

    private static String shortUrl(String url) {
        if (url.startsWith("data:")) return "встроенная картинка";
        return url.length() > 80 ? url.substring(0, 80) + "…" : url;
    }

    /** Пишет книгу прямо в файл в «Загрузках»; при ошибке недописанный файл удаляется. */
    private Uri save(String name, Fb2Writer fb2, Downloader.Book book) throws Exception {
        String mime = "application/x-fictionbook+xml";
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, mime);
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AuthorToday");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Exception("Не удалось создать файл в Загрузках");
            try {
                try (OutputStream os = getContentResolver().openOutputStream(uri);
                     Writer wr = new BufferedWriter(new OutputStreamWriter(os, StandardCharsets.UTF_8), 65536)) {
                    fb2.write(book, wr);
                }
                v.clear();
                v.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(uri, v, null, null);
                return uri;
            } catch (Throwable t) {
                try {
                    getContentResolver().delete(uri, null, null);
                } catch (Exception ignored) {
                }
                throw t;
            }
        } else {
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AuthorToday");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File f = new File(dir, name);
            try (Writer wr = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8), 65536)) {
                fb2.write(book, wr);
            } catch (Throwable t) {
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                throw t;
            }
            return null; // на старых Android открываем через файловый менеджер
        }
    }

    private void openLast() {
        if (lastFile == null) {
            Toast.makeText(this, "Файл в папке Загрузки/AuthorToday", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(lastFile, "application/x-fictionbook+xml");
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            startActivity(Intent.createChooser(i, "Открыть книгу"));
        } catch (Exception e) {
            Toast.makeText(this, "Нет приложения для FB2 (поставьте читалку, например FBReader)", Toast.LENGTH_LONG).show();
        }
    }

    private void ui(String msg) {
        runOnUiThread(() -> appendLog(msg));
    }

    private void appendLog(String msg) {
        log.append(msg + "\n");
    }

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        return r;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private Button button(String text, android.view.View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
