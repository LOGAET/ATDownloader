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

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

public class MainActivity extends Activity {

    private static final int REQ_LOGIN = 1;
    private static final String MIME = "application/x-fictionbook+xml";

    private EditText urlEdit;
    private TextView authStatus;
    private Button authBtn;
    private TextView log;
    private ProgressBar progress;
    private Button downloadBtn;
    private Button libraryBtn;
    private Button updateAllBtn;
    private Button openBtn;
    private CheckBox imagesBox;
    private CheckBox fullBox;

    private volatile Downloader current;
    private volatile boolean cancelAll;
    private String lastFile;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        refreshAuth();
        refreshLibraryButton();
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

    // ================= интерфейс =================

    private void buildUi() {
        int pad = dp(16);
        ScrollView scroll = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(pad, pad, pad, pad);
        // Фокус на контейнере, а не на поле ссылки: иначе экран при открытии прокручивается вниз
        root.setFocusableInTouchMode(true);
        scroll.addView(root);

        LinearLayout authRow = row();
        authRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        authStatus = new TextView(this);
        authStatus.setTextSize(15);
        authRow.addView(authStatus, weight());
        authBtn = button("Войти", v -> {
            if (Prefs.cookie(this).isEmpty()) {
                startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN);
            } else {
                new AlertDialog.Builder(this)
                        .setMessage("Выйти из аккаунта author.today в приложении?")
                        .setPositiveButton("Выйти", (d, w) -> {
                            Prefs.logout(this);
                            refreshAuth();
                        })
                        .setNegativeButton("Отмена", null)
                        .show();
            }
        });
        authRow.addView(authBtn);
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
        downloadBtn = button("Скачать FB2", v -> onDownloadClick());
        r2.addView(downloadBtn, weight());
        root.addView(r2);

        imagesBox = new CheckBox(this);
        imagesBox.setText("Обложка и иллюстрации");
        imagesBox.setChecked(true);
        root.addView(imagesBox);

        fullBox = new CheckBox(this);
        fullBox.setText("Перекачать все главы заново (если автор правил старые)");
        root.addView(fullBox);

        LinearLayout r3 = row();
        libraryBtn = button("Мои книги", v -> showLibrary());
        updateAllBtn = button("Обновить все", v -> updateAll());
        r3.addView(libraryBtn, weight());
        r3.addView(updateAllBtn, weight());
        root.addView(r3);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        root.addView(progress);

        openBtn = button("Открыть файл", v -> openFile(lastFile));
        openBtn.setEnabled(false);
        root.addView(openBtn);

        log = new TextView(this);
        log.setTextIsSelectable(true);
        log.setPadding(0, dp(8), 0, 0);
        root.addView(log);

        setContentView(scroll);
        root.requestFocus();
    }

    private void refreshAuth() {
        String c = Prefs.cookie(this);
        if (c.isEmpty()) {
            authStatus.setText("Не авторизован: доступны только бесплатные главы");
            authBtn.setText("Войти");
        } else {
            authStatus.setText(LoginActivity.looksLoggedIn(c) ? "Авторизован ✓" : "Вход сохранён");
            authBtn.setText("Выйти");
        }
    }

    private void refreshLibraryButton() {
        int n = BookStore.all(this).size();
        libraryBtn.setText(n > 0 ? "Мои книги (" + n + ")" : "Мои книги");
        updateAllBtn.setEnabled(n > 0 && current == null);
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
    public boolean onCreateOptionsMenu(android.view.Menu menu) {
        menu.add(0, 1, 0, "Войти заново");
        menu.add(0, 2, 0, "Ввести куки вручную");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(android.view.MenuItem item) {
        if (item.getItemId() == 1) {
            startActivityForResult(new Intent(this, LoginActivity.class), REQ_LOGIN);
            return true;
        }
        if (item.getItemId() == 2) {
            pasteCookieDialog();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGIN) refreshAuth();
        if (requestCode == REQ_LIBRARY) {
            refreshLibraryButton();
            if (resultCode == RESULT_OK && data != null) {
                long[] ids = data.getLongArrayExtra(LibraryActivity.EXTRA_IDS);
                if (ids != null && ids.length > 0) {
                    List<Long> list = new ArrayList<>();
                    for (long id : ids) list.add(id);
                    startJobs(list, data.getBooleanExtra(LibraryActivity.EXTRA_FULL, false));
                }
            }
        }
    }

    // ================= библиотека =================

    private static final int REQ_LIBRARY = 3;

    private void showLibrary() {
        startActivityForResult(new Intent(this, LibraryActivity.class), REQ_LIBRARY);
    }

    private void updateAll() {
        List<Long> ids = new ArrayList<>();
        for (BookStore b : BookStore.all(this)) ids.add(b.workId);
        if (!ids.isEmpty()) startJobs(ids, false);
    }

    // ================= загрузка =================

    private void onDownloadClick() {
        if (current != null) {
            cancelAll = true;
            current.cancel();
            return;
        }
        long id = Downloader.parseWorkId(Downloader.extractUrl(urlEdit.getText().toString()));
        if (id <= 0) {
            Toast.makeText(this, "Нужна ссылка вида https://author.today/work/123456", Toast.LENGTH_LONG).show();
            return;
        }
        startJobs(Collections.singletonList(id), fullBox.isChecked());
    }

    private void startJobs(List<Long> ids, boolean full) {
        if (current != null) {
            Toast.makeText(this, "Дождитесь окончания текущей загрузки", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
            return;
        }
        final boolean withImages = imagesBox.isChecked();
        final String cookie = Prefs.cookie(this);
        final String ua = Prefs.userAgent(this);
        cancelAll = false;
        current = new Downloader(cookie, ua); // занимаем «слот», чтобы не запустить вторую загрузку
        downloadBtn.setText("Отмена");
        updateAllBtn.setEnabled(false);
        openBtn.setEnabled(false);
        log.setText("");
        progress.setProgress(0);

        new Thread(() -> {
            int updated = 0;
            try {
                for (int i = 0; i < ids.size() && !cancelAll; i++) {
                    if (ids.size() > 1) ui("\n=== Книга " + (i + 1) + " из " + ids.size() + " ===");
                    Downloader dl = new Downloader(cookie, ua);
                    current = dl;
                    try {
                        if (downloadOne(dl, ids.get(i), full, withImages)) updated++;
                    } catch (Throwable e) {
                        String msg = e instanceof OutOfMemoryError
                                ? "не хватило памяти. Попробуйте снять галочку «Обложка и иллюстрации»."
                                : e.getMessage();
                        ui("Ошибка: " + msg);
                    }
                }
                if (ids.size() > 1) ui("\nОбновлено книг: " + updated + " из " + ids.size());
            } finally {
                runOnUiThread(() -> {
                    current = null;
                    downloadBtn.setText("Скачать FB2");
                    refreshLibraryButton();
                });
            }
        }).start();
    }

    /** @return true, если файл книги записан (новые главы или первая загрузка). */
    private boolean downloadOne(Downloader dl, long workId, boolean full, boolean withImages) throws Exception {
        BookStore store = BookStore.open(this, workId);
        boolean firstTime = store.fileName().isEmpty();

        Downloader.Book book = dl.download(workId, store, full, (done, total, msg) -> runOnUiThread(() -> {
            if (total > 0) progress.setProgress(done * 100 / total);
            appendLog(msg);
        }));
        if (!book.status.isEmpty()) ui("Статус: " + book.status);
        saveThumb(dl, book, store);
        int missing = 0;
        for (Downloader.Chapter ch : book.chapters) if (ch.file == null) missing++;
        if (missing > 0) ui("Недоступно глав: " + missing + " (не куплены или нужен вход)");

        boolean fileGone = !firstTime && !fileExists(store.fileLocation());
        if (!firstTime && !full && book.newChapters == 0 && !fileGone) {
            store.saveInfo(book, store.fileName(), store.fileLocation(), store.size()); // статус/обложка могли смениться
            ui("«" + book.title + "»: новых глав нет, файл не менялся.");
            lastFile = store.fileLocation();
            runOnUiThread(() -> openBtn.setEnabled(true));
            return false;
        }
        if (book.chapters.size() == missing) throw new Exception("Ни одной доступной главы — файл не создан.");

        ui(withImages ? "Собираю FB2 и картинки…" : "Собираю FB2…");
        final int[] errCount = {0};
        Fb2Writer w = new Fb2Writer(url -> {
            try {
                return dl.image(url);
            } catch (Throwable e) { // включая OutOfMemoryError — не роняем приложение
                errCount[0]++;
                String msg = e instanceof OutOfMemoryError ? "не хватило памяти" : e.getMessage();
                if (errCount[0] <= 3) ui("Картинка пропущена (" + msg + "): " + shortUrl(url));
                return null;
            }
        }, withImages, store.imagesDir(), n -> {
            if (n % 5 == 0) ui("Картинок: " + n);
        });

        // Сначала пишем во временный файл: если что-то сломается, старая версия книги не пострадает
        File tmp = new File(getCacheDir(), "book_" + workId + ".fb2");
        try (Writer wr = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8), 65536)) {
            w.write(book, wr);
        } catch (Throwable t) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw t;
        }

        String name = firstTime ? fileName(book) + ".fb2" : store.fileName();
        long size = tmp.length();
        String location;
        try {
            location = publish(tmp, name, firstTime || fileGone ? null : store.fileLocation());
        } finally {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        store.saveInfo(book, name, location, size);
        lastFile = location;

        if (withImages && (w.imageCount() > 0 || w.imageFailures() > 0)) {
            ui("Картинок в книге: " + w.imageCount() + (w.imageFailures() > 0 ? ", пропущено: " + w.imageFailures() : ""));
        }
        if (firstTime) ui("Готово: Загрузки/AuthorToday/" + name);
        else ui("Обновлено (+" + book.newChapters + " гл.): Загрузки/AuthorToday/" + name);
        runOnUiThread(() -> openBtn.setEnabled(true));
        return true;
    }

    /** Маленькая обложка для каталога «Мои книги» (качается даже без галочки иллюстраций). */
    private void saveThumb(Downloader dl, Downloader.Book book, BookStore store) {
        if (book.coverThumbUrl == null) return;
        try {
            Downloader.Resp r = dl.image(book.coverThumbUrl);
            File tmp = new File(store.dir, "cover_thumb.tmp");
            try (OutputStream os = new FileOutputStream(tmp)) {
                os.write(r.bytes);
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.renameTo(store.coverThumb());
        } catch (Throwable ignored) {
            // без обложки в каталоге — не страшно
        }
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

    // ================= файлы =================

    private boolean fileExists(String location) {
        if (location == null) return false;
        if (location.startsWith("content://")) {
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(location))) {
                return in != null;
            } catch (Exception e) {
                return false;
            }
        }
        return new File(location).exists();
    }

    /**
     * Копирует готовый FB2 в «Загрузки/AuthorToday». Если книга уже сохранялась — перезаписывает
     * тот же файл; если его удалили или доступа нет — создаёт новый.
     * @return content:// (Android 10+) или путь к файлу
     */
    private String publish(File src, String name, String existing) throws Exception {
        if (Build.VERSION.SDK_INT >= 29) {
            if (existing != null && existing.startsWith("content://")) {
                Uri uri = Uri.parse(existing);
                try (OutputStream os = getContentResolver().openOutputStream(uri, "wt")) {
                    if (os == null) throw new Exception("нет доступа");
                    copy(src, os);
                    return existing;
                } catch (Exception e) {
                    ui("Старый файл недоступен (" + e.getMessage() + "), создаю новый");
                }
            }
            ContentValues v = new ContentValues();
            v.put(MediaStore.Downloads.DISPLAY_NAME, name);
            v.put(MediaStore.Downloads.MIME_TYPE, MIME);
            v.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/AuthorToday");
            v.put(MediaStore.Downloads.IS_PENDING, 1);
            Uri uri = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
            if (uri == null) throw new Exception("Не удалось создать файл в Загрузках");
            try {
                try (OutputStream os = getContentResolver().openOutputStream(uri)) {
                    copy(src, os);
                }
                v.clear();
                v.put(MediaStore.Downloads.IS_PENDING, 0);
                getContentResolver().update(uri, v, null, null);
                return uri.toString();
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
            File f = existing != null && !existing.startsWith("content://") ? new File(existing) : new File(dir, name);
            try (OutputStream os = new FileOutputStream(f)) {
                copy(src, os);
            }
            return f.getAbsolutePath();
        }
    }

    private static void copy(File src, OutputStream os) throws Exception {
        try (InputStream in = new FileInputStream(src)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    private void openFile(String location) {
        openFile(this, location);
    }

    static void openFile(Activity a, String location) {
        if (location == null || !location.startsWith("content://")) {
            Toast.makeText(a, "Файл в папке Загрузки/AuthorToday", Toast.LENGTH_LONG).show();
            return;
        }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(Uri.parse(location), MIME);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try {
            a.startActivity(Intent.createChooser(i, "Открыть книгу"));
        } catch (Exception e) {
            Toast.makeText(a, "Нет приложения для FB2 (поставьте читалку, например FBReader)", Toast.LENGTH_LONG).show();
        }
    }

    // ================= мелочи =================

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
