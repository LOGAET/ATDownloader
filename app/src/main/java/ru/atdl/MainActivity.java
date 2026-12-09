package ru.atdl;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.text.InputType;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity implements DownloadService.Observer {

    private static final int REQ_LOGIN = 1;
    private static final int REQ_LIBRARY = 3;
    private static final int REQ_STORAGE = 5;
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
    private TextView progressJob;
    private TextView progressCaption;
    private ProgressBar progress;
    private Button downloadBtn;
    private Button seriesBtn;
    private Button progressSeriesBtn;
    private TextView librarySubtitle;
    private Button updateAllBtn;
    private Button openBtn;
    private CheckBox imagesBox;
    private CheckBox fullBox;

    /** Идёт получение списка книг цикла (до запуска загрузки). */
    private boolean fetching;
    private int shownLogLines;
    private int libraryCount;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        refreshAuth();
        refreshLibraryButton();
        handleIntent(getIntent());
    }

    @Override
    protected void onStart() {
        super.onStart();
        DownloadService.setObserver(this); // сразу отрисует текущее состояние загрузки
        refreshLibraryButton();
    }

    @Override
    protected void onStop() {
        DownloadService.setObserver(null);
        super.onStop();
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
        seriesBtn = findViewById(R.id.seriesBtn);
        imagesBox = findViewById(R.id.imagesBox);
        fullBox = findViewById(R.id.fullBox);
        progressCard = findViewById(R.id.progressCard);
        progressIcon = findViewById(R.id.progressIcon);
        progressTitle = findViewById(R.id.progressTitle);
        progressPercent = findViewById(R.id.progressPercent);
        progressJob = findViewById(R.id.progressJob);
        progressCaption = findViewById(R.id.progressCaption);
        progress = findViewById(R.id.progress);
        openBtn = findViewById(R.id.openBtn);
        progressSeriesBtn = findViewById(R.id.progressSeriesBtn);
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
        seriesBtn.setOnClickListener(v -> onSeriesClick());
        urlEdit.setOnEditorActionListener((v, actionId, e) -> {
            if (actionId != EditorInfo.IME_ACTION_GO) return false;
            if (!DownloadService.isRunning()) onDownloadClick();
            return true;
        });

        findViewById(R.id.libraryCard).setOnClickListener(v -> showLibrary());
        updateAllBtn.setOnClickListener(v -> updateAll());
        openBtn.setOnClickListener(v -> openFile(this, DownloadService.state.lastFile));
        progressSeriesBtn.setOnClickListener(v -> {
            long sid = DownloadService.state.seriesId;
            if (sid > 0) fetchSeries(sid);
        });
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
        libraryCount = n;
        long size = 0;
        for (BookStore b : all) size += b.size();
        int series = LibraryActivity.seriesCardCount(all); // так же, как карточки в «Моих книгах»
        StringBuilder sub = new StringBuilder();
        if (n == 0) {
            sub.append("Пока пусто");
        } else {
            sub.append(n).append(' ').append(plural(n, "книга", "книги", "книг"));
            if (series > 0) sub.append(" · ").append(series).append(' ')
                    .append(plural(series, "цикл", "цикла", "циклов"));
            if (size > 0) sub.append(" · ").append(LibraryActivity.formatSize(size));
        }
        librarySubtitle.setText(sub);
        updateAllBtn.setEnabled(n > 0 && !DownloadService.isRunning() && !fetching);
    }

    private void toggleLog() {
        boolean show = log.getVisibility() != View.VISIBLE;
        log.setVisibility(show ? View.VISIBLE : View.GONE);
        logChevron.animate().rotation(show ? 180f : 0f).setDuration(150).start();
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
        menu.add(0, 3, 0, "Место на телефоне");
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
        if (item.getItemId() == 3) {
            startActivityForResult(new Intent(this, StorageActivity.class), REQ_STORAGE);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGIN) refreshAuth();
        if (requestCode == REQ_LIBRARY || requestCode == REQ_STORAGE) {
            refreshLibraryButton();
            if (resultCode == RESULT_OK && data != null) {
                long[] ids = data.getLongArrayExtra(LibraryActivity.EXTRA_IDS);
                if (ids != null && ids.length > 0) {
                    startJobs(ids, data.getBooleanExtra(LibraryActivity.EXTRA_FULL, false),
                            data.getStringExtra(LibraryActivity.EXTRA_LABEL));
                }
            }
        }
    }

    // ================= библиотека =================

    private void showLibrary() {
        startActivityForResult(new Intent(this, LibraryActivity.class), REQ_LIBRARY);
    }

    private void updateAll() {
        List<BookStore> all = BookStore.all(this);
        long[] ids = new long[all.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = all.get(i).workId;
        if (ids.length > 0) startJobs(ids, false, "Обновление «Моих книг»");
    }

    // ================= загрузка =================

    private void onDownloadClick() {
        if (DownloadService.isRunning()) {
            DownloadService.cancel(this);
            return;
        }
        if (fetching) return;
        String url = Downloader.extractUrl(urlEdit.getText().toString());
        long seriesId = Downloader.parseSeriesId(url);
        if (seriesId > 0) {
            fetchSeries(seriesId);
            return;
        }
        long id = Downloader.parseWorkId(url);
        if (id <= 0) {
            Toast.makeText(this, "Нужна ссылка на книгу (author.today/work/123456) или на цикл (author.today/work/series/123)", Toast.LENGTH_LONG).show();
            return;
        }
        startJobs(new long[]{id}, fullBox.isChecked(), null);
    }

    /** «Скачать весь цикл»: по ссылке на цикл — сразу, по ссылке на книгу — сначала узнаём её цикл. */
    private void onSeriesClick() {
        if (DownloadService.isRunning() || fetching) {
            Toast.makeText(this, "Дождитесь окончания текущей загрузки", Toast.LENGTH_SHORT).show();
            return;
        }
        String url = Downloader.extractUrl(urlEdit.getText().toString());
        long seriesId = Downloader.parseSeriesId(url);
        if (seriesId > 0) {
            fetchSeries(seriesId);
            return;
        }
        long workId = Downloader.parseWorkId(url);
        if (workId <= 0) {
            Toast.makeText(this, "Вставьте ссылку на книгу из цикла или на сам цикл", Toast.LENGTH_LONG).show();
            return;
        }
        showFetching("Ищу цикл этой книги…");
        Downloader dl = new Downloader(Prefs.cookie(this), Prefs.userAgent(this));
        new Thread(() -> {
            try {
                Downloader.Book b = dl.info(workId);
                runOnUiThread(() -> {
                    if (isGone()) return;
                    if (b.seriesId > 0) {
                        fetchSeries(b.seriesId);
                    } else {
                        fetching = false;
                        progressCard.setVisibility(View.GONE);
                        refreshControls();
                        Toast.makeText(this, "«" + b.title + "» не входит в цикл", Toast.LENGTH_LONG).show();
                    }
                });
            } catch (Exception e) {
                runOnUiThread(() -> showFetchError(Downloader.describe(e)));
            }
        }).start();
    }

    private void fetchSeries(long seriesId) {
        showFetching("Получаю список книг цикла…");
        Downloader dl = new Downloader(Prefs.cookie(this), Prefs.userAgent(this));
        new Thread(() -> {
            try {
                Downloader.Series s = dl.series(seriesId, (d, t, msg) -> runOnUiThread(() -> progressCaption.setText(msg)));
                runOnUiThread(() -> {
                    fetching = false;
                    if (isGone()) return; // экран закрыт или пересоздан — диалог показать уже нельзя
                    progressCard.setVisibility(View.GONE);
                    refreshControls();
                    DownloadService.setObserver(this); // вернуть карточку прошлой загрузки, если была
                    askSeries(s);
                });
            } catch (Exception e) {
                runOnUiThread(() -> showFetchError(Downloader.describe(e)));
            }
        }).start();
    }

    private void showFetching(String caption) {
        fetching = true;
        progressCard.setVisibility(View.VISIBLE);
        progressIcon.setImageResource(R.drawable.ic_series);
        progressIcon.setImageTintList(color(R.color.brand_amber));
        progressTitle.setText("Цикл");
        progressPercent.setVisibility(View.GONE);
        progressJob.setVisibility(View.GONE);
        progressCaption.setText(caption);
        progress.setIndeterminate(true);
        openBtn.setVisibility(View.GONE);
        progressSeriesBtn.setVisibility(View.GONE);
        refreshControls();
    }

    private void showFetchError(String msg) {
        fetching = false;
        if (isGone()) return;
        progress.setIndeterminate(false);
        progress.setProgress(0);
        progressIcon.setImageResource(R.drawable.ic_error);
        progressIcon.setImageTintList(color(R.color.error));
        progressTitle.setText("Не удалось получить цикл");
        progressCaption.setText(msg);
        refreshControls();
    }

    private boolean isGone() {
        return isFinishing() || isDestroyed();
    }

    /** Диалог: скачать все книги цикла, только новые или начиная с номера. */
    private void askSeries(Downloader.Series s) {
        Set<Long> have = new HashSet<>();
        for (BookStore b : BookStore.all(this)) have.add(b.workId);
        List<Downloader.SeriesEntry> fresh = new ArrayList<>();
        for (Downloader.SeriesEntry e : s.books) if (!have.contains(e.workId)) fresh.add(e);
        int total = s.books.size();
        int already = total - fresh.size();

        View v = getLayoutInflater().inflate(R.layout.dialog_series, null);
        ((TextView) v.findViewById(R.id.seriesTitle)).setText(s.name.isEmpty() ? "Цикл" : "Цикл «" + s.name + "»");
        StringBuilder sum = new StringBuilder();
        sum.append(total).append(' ').append(plural(total, "книга", "книги", "книг"));
        if (already > 0) sum.append(" · уже в «Моих книгах»: ").append(already);
        if (total == 0) {
            sum.setLength(0);
            sum.append("В цикле только аудиокниги (").append(s.audiobooks.size()).append(") — их нельзя скачать в FB2.");
        } else if (!s.audiobooks.isEmpty()) {
            sum.append("\nАудиокниги (").append(s.audiobooks.size()).append(") пропускаю — их нельзя скачать в FB2.");
        }
        if (total > 0) sum.append("\nКаждая книга сохранится отдельным FB2. Загрузка идёт в фоне — можно свернуть приложение.");
        ((TextView) v.findViewById(R.id.seriesSummary)).setText(sum);

        AlertDialog dlg = new AlertDialog.Builder(this).setView(v).create();
        String label = s.name.isEmpty() ? "Цикл" : "Цикл «" + s.name + "»";
        Button all = v.findViewById(R.id.seriesAll);
        Button onlyNew = v.findViewById(R.id.seriesNew);
        Button from = v.findViewById(R.id.seriesFrom);
        all.setText(already > 0 ? "Скачать и обновить все (" + total + ")" : "Скачать все (" + total + ")");
        all.setEnabled(total > 0);
        onlyNew.setText(fresh.isEmpty() ? "Новых книг нет — все уже скачаны" : "Только новые (" + fresh.size() + ")");
        onlyNew.setEnabled(!fresh.isEmpty());
        onlyNew.setVisibility(already > 0 ? View.VISIBLE : View.GONE);
        from.setEnabled(total > 1);
        all.setOnClickListener(b -> {
            dlg.dismiss();
            startJobs(ids(s.books), fullBox.isChecked(), label);
        });
        onlyNew.setOnClickListener(b -> {
            dlg.dismiss();
            startJobs(ids(fresh), fullBox.isChecked(), label);
        });
        from.setOnClickListener(b -> {
            dlg.dismiss();
            int suggest = fresh.isEmpty() ? s.books.get(0).num : fresh.get(0).num;
            askStartNumber(s, suggest, label);
        });
        v.findViewById(R.id.seriesCancel).setOnClickListener(b -> dlg.dismiss());
        dlg.show();
    }

    private void askStartNumber(Downloader.Series s, int suggest, String label) {
        EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(suggest));
        et.setSelectAllOnFocus(true);
        FrameLayout box = new FrameLayout(this);
        int p = dp(24);
        box.setPadding(p, dp(8), p, 0);
        box.addView(et);
        int last = s.books.get(s.books.size() - 1).num;
        new AlertDialog.Builder(this)
                .setTitle("С какой книги начать?")
                .setMessage("Номер книги в цикле, от " + s.books.get(0).num + " до " + last + ".")
                .setView(box)
                .setPositiveButton("Скачать", (d, w) -> {
                    int n;
                    try {
                        n = Integer.parseInt(et.getText().toString().trim());
                    } catch (NumberFormatException e) {
                        return;
                    }
                    List<Downloader.SeriesEntry> pick = new ArrayList<>();
                    for (Downloader.SeriesEntry e : s.books) if (e.num >= n) pick.add(e);
                    if (pick.isEmpty()) {
                        Toast.makeText(this, "В цикле нет книг с номером " + n + " и дальше", Toast.LENGTH_LONG).show();
                    } else {
                        startJobs(ids(pick), fullBox.isChecked(), label);
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private static long[] ids(List<Downloader.SeriesEntry> list) {
        long[] r = new long[list.size()];
        for (int i = 0; i < r.length; i++) r[i] = list.get(i).workId;
        return r;
    }

    private void startJobs(long[] ids, boolean full, String label) {
        if (DownloadService.isRunning() || fetching) {
            Toast.makeText(this, "Дождитесь окончания текущей загрузки", Toast.LENGTH_SHORT).show();
            return;
        }
        if (Build.VERSION.SDK_INT < 29
                && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, 2);
            return;
        }
        // Уведомление с прогрессом. Если запретить — загрузка всё равно пойдёт, просто без уведомления.
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4);
        }
        shownLogLines = 0;
        log.setText("");
        DownloadService.start(this, ids, full, imagesBox.isChecked(), label);
    }

    // ================= отображение состояния загрузки =================

    @Override
    public void onState(DownloadService.State s, String line) {
        if (fetching) return; // карточка занята получением списка цикла
        if (line != null) {
            appendLog(s, line);
        } else {
            log.setText(String.join("\n", s.log));
            if (!s.log.isEmpty()) log.append("\n");
            shownLogLines = s.log.size();
        }
        logCount.setText(s.logTotal == 0 ? "" : s.logTotal + " " + plural(s.logTotal, "запись", "записи", "записей"));

        if (!s.running && s.result == DownloadService.RESULT_NONE) {
            progressCard.setVisibility(View.GONE);
            refreshControls();
            return;
        }
        progressCard.setVisibility(View.VISIBLE);
        progress.setIndeterminate(false);
        progress.setProgress(s.percent);
        progressCaption.setText(s.caption);
        String job = s.label;
        if (s.books == 1 && !s.bookTitle.isEmpty()) job = "«" + s.bookTitle + "»";
        progressJob.setText(job);
        progressJob.setVisibility(job.isEmpty() ? View.GONE : View.VISIBLE);

        if (s.running) {
            progressIcon.setImageResource(R.drawable.ic_download);
            progressIcon.setImageTintList(color(R.color.brand_amber));
            progressTitle.setText(s.books > 1 ? "Книга " + (s.bookIndex + 1) + " из " + s.books : "Загрузка…");
            progressPercent.setVisibility(View.VISIBLE);
            progressPercent.setText(s.percent + "%");
        } else if (s.result == DownloadService.RESULT_CANCELLED) {
            progressIcon.setImageResource(R.drawable.ic_close);
            progressIcon.setImageTintList(color(R.color.text_secondary));
            progressTitle.setText("Загрузка отменена");
            progressPercent.setVisibility(View.GONE);
        } else if (s.result == DownloadService.RESULT_OFFLINE) {
            progressIcon.setImageResource(R.drawable.ic_cloud_off);
            progressIcon.setImageTintList(color(R.color.error));
            progressTitle.setText("Нет интернета");
            progressPercent.setVisibility(View.GONE);
            progressCaption.setText((s.books > 1 ? "Готово книг: " + s.bookIndex + " из " + s.books + ". " : "")
                    + "Скачанное сохранено — запустите ещё раз, когда появится связь, и загрузка продолжится.");
        } else if (s.result == DownloadService.RESULT_FAILED) {
            progressIcon.setImageResource(R.drawable.ic_error);
            progressIcon.setImageTintList(color(R.color.error));
            progressTitle.setText("Не удалось скачать");
            progressPercent.setVisibility(View.GONE);
        } else {
            progressIcon.setImageResource(R.drawable.ic_check_circle);
            progressIcon.setImageTintList(color(R.color.status_done));
            progressTitle.setText(s.books > 1 ? "Обновлено книг: " + s.updated + " из " + s.books : "Готово");
            progressPercent.setVisibility(View.VISIBLE);
            progressPercent.setText("100%");
        }
        boolean hasFile = !s.running && s.books == 1 && s.lastFile != null;
        openBtn.setVisibility(hasFile ? View.VISIBLE : View.GONE);
        // После книги из цикла — предложить скачать весь цикл
        boolean offerSeries = !s.running && s.books == 1 && s.seriesId > 0 && s.result == DownloadService.RESULT_OK;
        progressSeriesBtn.setVisibility(offerSeries ? View.VISIBLE : View.GONE);
        if (!s.running) refreshLibraryButton();
        refreshControls();
    }

    private void appendLog(DownloadService.State s, String line) {
        if (shownLogLines >= 600) { // журнал в памяти ограничен — перерисовываем целиком
            log.setText(String.join("\n", s.log));
            log.append("\n");
            shownLogLines = s.log.size();
            return;
        }
        log.append(line + "\n");
        shownLogLines++;
    }

    /** Кнопки в зависимости от того, идёт ли загрузка. */
    private void refreshControls() {
        boolean running = DownloadService.isRunning();
        if (running) {
            downloadBtn.setText("Отмена");
            downloadBtn.setBackgroundResource(R.drawable.btn_tonal);
            downloadBtn.setTextColor(color(R.color.btn_tonal_text));
        } else {
            downloadBtn.setText("Скачать FB2");
            downloadBtn.setBackgroundResource(R.drawable.btn_filled);
            downloadBtn.setTextColor(color(R.color.btn_filled_text));
        }
        downloadBtn.setEnabled(!fetching);
        seriesBtn.setEnabled(!running && !fetching);
        updateAllBtn.setEnabled(!running && !fetching && libraryCount > 0);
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
