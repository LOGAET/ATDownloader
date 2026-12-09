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
import android.content.res.ColorStateList;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.ProgressBar;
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
    private ImageView authIcon;
    private TextView authTitle;
    private TextView authStatus;
    private Button authBtn;
    private TextView log;
    private TextView logCount;
    private ImageView logChevron;
    private View progressCard;
    private ImageView progressIcon;
    private TextView progressTitle;
    private TextView progressPercent;
    private TextView progressCaption;
    private ProgressBar progress;
    private Button downloadBtn;
    private TextView libraryBtn;
    private TextView librarySubtitle;
    private Button updateAllBtn;
    private Button openBtn;
    private CheckBox imagesBox;
    private CheckBox fullBox;
    private int logLines;

    private volatile Downloader current;
    private volatile boolean cancelAll;
    private volatile int failedBooks;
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
        setContentView(R.layout.activity_main);
        setActionBar(findViewById(R.id.toolbar));

        authIcon = findViewById(R.id.authIcon);
        authTitle = findViewById(R.id.authTitle);
        authStatus = findViewById(R.id.authStatus);
        authBtn = findViewById(R.id.authBtn);
        urlEdit = findViewById(R.id.urlEdit);
        downloadBtn = findViewById(R.id.downloadBtn);
        imagesBox = findViewById(R.id.imagesBox);
        fullBox = findViewById(R.id.fullBox);
        progressCard = findViewById(R.id.progressCard);
        progressIcon = findViewById(R.id.progressIcon);
        progressTitle = findViewById(R.id.progressTitle);
        progressPercent = findViewById(R.id.progressPercent);
        progressCaption = findViewById(R.id.progressCaption);
        progress = findViewById(R.id.progress);
        openBtn = findViewById(R.id.openBtn);
        libraryBtn = findViewById(R.id.libraryBtn);
        librarySubtitle = findViewById(R.id.librarySubtitle);
        updateAllBtn = findViewById(R.id.updateAllBtn);
        log = findViewById(R.id.log);
        logCount = findViewById(R.id.logCount);
        logChevron = findViewById(R.id.logChevron);

        authBtn.setOnClickListener(v -> {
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

        findViewById(R.id.pasteBtn).setOnClickListener(v -> {
            ClipboardManager cb = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            ClipData clip = cb.getPrimaryClip();
            if (clip != null && clip.getItemCount() > 0) {
                CharSequence t = clip.getItemAt(0).coerceToText(this);
                urlEdit.setText(Downloader.extractUrl(String.valueOf(t)));
            }
        });
        downloadBtn.setOnClickListener(v -> onDownloadClick());
        urlEdit.setOnEditorActionListener((v, actionId, e) -> {
            if (actionId != EditorInfo.IME_ACTION_GO) return false;
            if (current == null) onDownloadClick();
            return true;
        });

        findViewById(R.id.libraryCard).setOnClickListener(v -> showLibrary());
        updateAllBtn.setOnClickListener(v -> updateAll());
        openBtn.setOnClickListener(v -> openFile(lastFile));
        findViewById(R.id.logHeader).setOnClickListener(v -> toggleLog());

        findViewById(R.id.content).requestFocus();
    }

    private void refreshAuth() {
        String c = Prefs.cookie(this);
        if (c.isEmpty()) {
            authTitle.setText("Гость");
            authStatus.setText("Доступны только бесплатные главы");
            authBtn.setText("Войти");
            authBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_login, 0, 0, 0);
            tintIcon(authIcon, R.color.surface_variant, R.color.text_secondary);
        } else {
            authTitle.setText(LoginActivity.looksLoggedIn(c) ? "Вы вошли" : "Вход сохранён");
            authStatus.setText("Скачаются и купленные главы");
            authBtn.setText("Выйти");
            authBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_logout, 0, 0, 0);
            tintIcon(authIcon, R.color.accent_container, R.color.on_accent_container);
        }
    }

    private void refreshLibraryButton() {
        List<BookStore> all = BookStore.all(this);
        int n = all.size();
        long size = 0;
        for (BookStore b : all) size += b.size();
        libraryBtn.setText("Мои книги");
        librarySubtitle.setText(n > 0
                ? n + " " + plural(n, "книга", "книги", "книг") + (size > 0 ? " · " + LibraryActivity.formatSize(size) : "")
                : "Пока пусто");
        updateAllBtn.setEnabled(n > 0 && current == null);
    }

    private void toggleLog() {
        boolean show = log.getVisibility() != View.VISIBLE;
        log.setVisibility(show ? View.VISIBLE : View.GONE);
        logChevron.animate().rotation(show ? 180f : 0f).setDuration(150).start();
    }

    // ---------- карточка прогресса ----------

    private void showProgressStart(int books) {
        progressCard.setVisibility(View.VISIBLE);
        progressIcon.setImageResource(R.drawable.ic_download);
        progressIcon.setImageTintList(color(R.color.brand_amber));
        progressTitle.setText(books > 1 ? "Обновляю книги…" : "Загрузка…");
        progressPercent.setVisibility(View.VISIBLE);
        progressPercent.setText("0%");
        progressCaption.setText("Подготовка…");
        progress.setProgress(0);
        openBtn.setVisibility(View.GONE);
        openBtn.setEnabled(false);
        downloadBtn.setText("Отмена");
        downloadBtn.setBackgroundResource(R.drawable.btn_tonal);
        downloadBtn.setTextColor(color(R.color.btn_tonal_text));
    }

    private void showProgressEnd(int books, int updated) {
        downloadBtn.setText("Скачать FB2");
        downloadBtn.setBackgroundResource(R.drawable.btn_filled);
        downloadBtn.setTextColor(color(R.color.btn_filled_text));
        if (cancelAll) {
            progressIcon.setImageResource(R.drawable.ic_close);
            progressIcon.setImageTintList(color(R.color.text_secondary));
            progressTitle.setText("Загрузка отменена");
            progressPercent.setVisibility(View.GONE);
        } else if (failedBooks >= books) {
            progressIcon.setImageResource(R.drawable.ic_error);
            progressIcon.setImageTintList(color(R.color.error));
            progressTitle.setText("Не удалось скачать");
            progressPercent.setVisibility(View.GONE);
        } else {
            progressIcon.setImageResource(R.drawable.ic_check_circle);
            progressIcon.setImageTintList(color(R.color.status_done));
            progressTitle.setText(books > 1 ? "Обновлено книг: " + updated + " из " + books : "Готово");
            progress.setProgress(100);
            progressPercent.setText("100%");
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
    public boolean onCreateOptionsMenu(android.view.Menu menu) {
        // Пункты попадают в меню ⋮ на панели (Toolbar стоит вместо ActionBar)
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
        failedBooks = 0;
        current = new Downloader(cookie, ua); // занимаем «слот», чтобы не запустить вторую загрузку
        updateAllBtn.setEnabled(false);
        log.setText("");
        logLines = 0;
        logCount.setText("");
        showProgressStart(ids.size());

        new Thread(() -> {
            int updated = 0;
            try {
                for (int i = 0; i < ids.size() && !cancelAll; i++) {
                    if (ids.size() > 1) {
                        final String head = "Книга " + (i + 1) + " из " + ids.size();
                        runOnUiThread(() -> {
                            progressTitle.setText(head);
                            progress.setProgress(0);
                            progressPercent.setText("0%");
                        });
                        ui("\n=== " + head + " ===");
                    }
                    Downloader dl = new Downloader(cookie, ua);
                    current = dl;
                    try {
                        if (downloadOne(dl, ids.get(i), full, withImages)) updated++;
                    } catch (Throwable e) {
                        failedBooks++;
                        String msg = e instanceof OutOfMemoryError
                                ? "не хватило памяти. Попробуйте снять галочку «Обложка и иллюстрации»."
                                : e.getMessage();
                        ui("Ошибка: " + msg);
                    }
                }
                if (ids.size() > 1) ui("\nОбновлено книг: " + updated + " из " + ids.size());
            } finally {
                final int done = updated;
                runOnUiThread(() -> {
                    current = null;
                    showProgressEnd(ids.size(), done);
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
            if (total > 0) {
                int pct = done * 100 / total;
                progress.setProgress(pct);
                progressPercent.setText(pct + "%");
            }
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
            runOnUiThread(this::showOpenButton);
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
        runOnUiThread(this::showOpenButton);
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
        String line = msg.trim();
        if (!line.isEmpty()) {
            progressCaption.setText(line.replace("=== ", "").replace(" ===", ""));
            logLines++;
            logCount.setText(logLines + " " + plural(logLines, "запись", "записи", "записей"));
        }
    }

    private void showOpenButton() {
        openBtn.setVisibility(View.VISIBLE);
        openBtn.setEnabled(true);
    }

    private void tintIcon(ImageView v, int bg, int fg) {
        v.setBackgroundTintList(color(bg));
        v.setImageTintList(color(fg));
    }

    private ColorStateList color(int res) {
        return getResources().getColorStateList(res, getTheme());
    }

    /** 1 книга, 2 книги, 5 книг. */
    static String plural(long n, String one, String few, String many) {
        long m100 = n % 100, m10 = n % 10;
        if (m100 >= 11 && m100 <= 14) return many;
        if (m10 == 1) return one;
        if (m10 >= 2 && m10 <= 4) return few;
        return many;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
