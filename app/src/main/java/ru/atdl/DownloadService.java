package ru.atdl;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.MediaStore;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;

/**
 * Загрузка книг в фоне. Служба переднего плана с уведомлением: Android не остановит её,
 * даже если выключить экран или свернуть приложение — это важно для циклов в десятки книг.
 * Экран приложения только показывает состояние (State) и подписывается на изменения.
 */
public class DownloadService extends Service {

    static final String ACTION_START = "ru.atdl.START";
    static final String ACTION_CANCEL = "ru.atdl.CANCEL";
    static final String EXTRA_IDS = "ids";
    static final String EXTRA_FULL = "full";
    static final String EXTRA_IMAGES = "images";
    static final String EXTRA_LABEL = "label";

    private static final String CHANNEL = "downloads";
    private static final String CHANNEL_DONE = "downloads_done";
    private static final int NOTIF_PROGRESS = 1;
    private static final int NOTIF_DONE = 2;
    private static final String MIME = "application/x-fictionbook+xml";
    private static final int LOG_LIMIT = 400;

    static final int RESULT_NONE = 0, RESULT_OK = 1, RESULT_FAILED = 2, RESULT_CANCELLED = 3, RESULT_OFFLINE = 4;

    /** Паузы перед повторами, если пропала связь (смена Wi-Fi на мобильную сеть и т. п.). */
    private static final int[] RETRY_DELAYS_SEC = {10, 20, 40};

    /** Состояние загрузки. Меняется и читается только в главном потоке. */
    static final class State {
        boolean running;
        String label = "";        // «Цикл „…“» — для нескольких книг из цикла
        int books, bookIndex;     // всего книг в задании и номер текущей (с 0)
        int percent;              // общий прогресс задания
        String caption = "";      // последнее сообщение
        String bookTitle = "";
        final ArrayDeque<String> log = new ArrayDeque<>();
        int logTotal;
        String lastFile;
        int result = RESULT_NONE;
        int updated, failed;
        long seriesId;            // цикл последней скачанной книги (для «Скачать весь цикл»)
        String seriesName = "";
    }

    interface Observer {
        /** line != null — добавилась строка журнала; null — просто обновить всё. */
        void onState(State s, String line);
    }

    static final State state = new State();
    private static Observer observer;
    private static final Handler main = new Handler(Looper.getMainLooper());

    static void setObserver(Observer o) {
        observer = o;
        if (o != null) o.onState(state, null);
    }

    static boolean isRunning() {
        return state.running;
    }

    static void start(Context c, long[] ids, boolean full, boolean images, String label) {
        Intent i = new Intent(c, DownloadService.class).setAction(ACTION_START)
                .putExtra(EXTRA_IDS, ids).putExtra(EXTRA_FULL, full)
                .putExtra(EXTRA_IMAGES, images).putExtra(EXTRA_LABEL, label == null ? "" : label);
        if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
        else c.startService(i);
    }

    static void cancel(Context c) {
        c.startService(new Intent(c, DownloadService.class).setAction(ACTION_CANCEL));
    }

    // ================= служба =================

    private volatile Downloader current;
    private volatile boolean cancelAll;
    private volatile boolean offline;        // задание остановлено: нет связи
    private volatile boolean everConnected;  // сайт хоть раз ответил в этом задании
    private PowerManager.WakeLock wakeLock;
    private long lastNotify;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            cancelAll = true;
            Downloader d = current;
            if (d != null) d.cancel();
            if (!state.running) stopSelf();
            return START_NOT_STICKY;
        }
        // Уведомление нужно показать сразу (за 5 секунд), иначе система закроет службу
        goForeground(buildProgress("Подготовка…", 0, true));
        if (state.running || intent == null) return START_NOT_STICKY; // экран не даёт запустить вторую загрузку
        long[] ids = intent.getLongArrayExtra(EXTRA_IDS);
        if (ids == null || ids.length == 0) {
            stopSelf();
            return START_NOT_STICKY;
        }
        begin(ids, intent.getBooleanExtra(EXTRA_FULL, false), intent.getBooleanExtra(EXTRA_IMAGES, true),
                intent.getStringExtra(EXTRA_LABEL));
        return START_NOT_STICKY;
    }

    /** Android 15: у фоновой синхронизации есть лимит времени — аккуратно останавливаемся. */
    @Override
    public void onTimeout(int startId, int fgsType) {
        cancelAll = true;
        Downloader d = current;
        if (d != null) d.cancel();
        stopSelf();
    }

    private void goForeground(Notification n) {
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_PROGRESS, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        else startForeground(NOTIF_PROGRESS, n);
    }

    private void begin(long[] ids, boolean full, boolean withImages, String label) {
        State s = state;
        s.running = true;
        s.label = label == null ? "" : label;
        s.books = ids.length;
        s.bookIndex = 0;
        s.percent = 0;
        s.caption = "Подготовка…";
        s.bookTitle = "";
        s.log.clear();
        s.logTotal = 0;
        s.lastFile = null;
        s.result = RESULT_NONE;
        s.updated = 0;
        s.failed = 0;
        s.seriesId = 0;
        s.seriesName = "";
        notifyObserver(null);

        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "atdl:download");
        wakeLock.acquire(6 * 60 * 60 * 1000L);

        final String cookie = Prefs.cookie(this);
        final String ua = Prefs.userAgent(this);
        cancelAll = false;
        offline = false;
        everConnected = false;
        new Thread(() -> {
            int updated = 0, failed = 0;
            try {
                for (int i = 0; i < ids.length && !cancelAll; i++) {
                    final int idx = i;
                    post(() -> {
                        state.bookIndex = idx;
                        state.bookTitle = "";
                        state.percent = idx * 100 / ids.length;
                    });
                    if (ids.length > 1) ui("\n=== Книга " + (i + 1) + " из " + ids.length + " ===");
                    Downloader dl = new Downloader(cookie, ua);
                    current = dl;
                    if (cancelAll) break;
                    for (int attempt = 0; ; attempt++) {
                        try {
                            if (downloadOne(dl, ids[i], full, withImages)) updated++;
                            everConnected = true;
                            break;
                        } catch (Throwable e) {
                            if (cancelAll) break;
                            if (Downloader.isNetworkError(e)) {
                                // Без связи с самого начала — не ждём зря. Иначе связь, скорее всего,
                                // пропала ненадолго: ждём и пробуем ту же книгу ещё раз (главы уже сохранены).
                                if (everConnected && attempt < RETRY_DELAYS_SEC.length) {
                                    int sec = RETRY_DELAYS_SEC[attempt];
                                    ui("Нет связи с author.today. Повтор через " + sec + " с…");
                                    if (!sleepUnlessCancelled(sec)) break;
                                    dl = new Downloader(cookie, ua);
                                    current = dl;
                                    continue;
                                }
                                offline = true;
                                ui("Нет связи с author.today — загрузка остановлена. Уже скачанные главы сохранены: "
                                        + "запустите загрузку ещё раз, когда появится интернет, и она продолжится с того же места.");
                                break;
                            }
                            everConnected = true; // сайт ответил, просто с ошибкой
                            failed++;
                            String msg = e instanceof OutOfMemoryError
                                    ? "не хватило памяти. Попробуйте снять галочку «Обложка и иллюстрации»."
                                    : Downloader.describe(e);
                            ui("Ошибка: " + msg);
                            break;
                        }
                    }
                    if (offline) break;
                }
                if (ids.length > 1 && !offline) ui("\nОбновлено книг: " + updated + " из " + ids.length
                        + (failed > 0 ? ", с ошибкой: " + failed : ""));
            } catch (Throwable t) {
                ui("Ошибка: " + Downloader.describe(t)); // на всякий случай: служба не должна падать
            } finally {
                final int up = updated, fl = failed;
                post(() -> finish(up, fl));
            }
        }, "download").start();
    }

    /** @return false, если загрузку отменили во время ожидания. */
    private boolean sleepUnlessCancelled(int sec) {
        for (int i = 0; i < sec * 4; i++) {
            if (cancelAll) return false;
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                return false;
            }
        }
        return !cancelAll;
    }

    private void finish(int updated, int failed) {
        State s = state;
        s.running = false;
        s.updated = updated;
        s.failed = failed;
        if (cancelAll) {
            s.result = RESULT_CANCELLED;
        } else if (offline) {
            s.result = RESULT_OFFLINE;
        } else if (failed >= s.books) {
            s.result = RESULT_FAILED;
        } else {
            s.result = RESULT_OK;
            s.percent = 100;
        }
        current = null;
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        notifyObserver(null);

        // Итог — отдельным уведомлением, которое можно смахнуть
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
        String title, text;
        if (s.result == RESULT_CANCELLED) {
            title = "Загрузка отменена";
            text = s.books > 1 ? "Готово книг: " + s.bookIndex + " из " + s.books : s.caption;
        } else if (s.result == RESULT_OFFLINE) {
            title = "Нет интернета — загрузка остановлена";
            text = (s.books > 1 ? "Готово книг: " + s.bookIndex + " из " + s.books + ". " : "")
                    + "Запустите ещё раз, когда появится связь — продолжится с того же места.";
        } else if (s.result == RESULT_FAILED) {
            title = "Не удалось скачать";
            text = s.caption;
        } else {
            title = s.books > 1 ? (s.label.isEmpty() ? "Книги обновлены" : s.label) : "Книга готова";
            text = s.books > 1
                    ? "Обновлено книг: " + updated + " из " + s.books + (failed > 0 ? ", с ошибкой: " + failed : "")
                    : (s.bookTitle.isEmpty() ? s.caption : "«" + s.bookTitle + "»");
        }
        nm().notify(NOTIF_DONE, builder(CHANNEL_DONE).setSmallIcon(R.drawable.ic_stat_book)
                .setContentTitle(title).setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openApp()).setAutoCancel(true).build());
        stopSelf();
    }

    @Override
    public void onDestroy() {
        cancelAll = true;
        Downloader d = current;
        if (d != null) d.cancel();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
    }

    // ================= прогресс и уведомления =================

    private void onChapterProgress(int done, int total, String msg) {
        if (done > 0) everConnected = true; // предыдущая глава получила ответ сайта
        post(() -> {
            if (total > 0) {
                int pct = done * 100 / total;
                state.percent = state.books > 1 ? (state.bookIndex * 100 + pct) / state.books : pct;
            }
            addLog(msg);
        });
    }

    private void noteBook(Downloader.Book b) {
        post(() -> {
            state.bookTitle = b.title;
            state.seriesId = b.seriesId;
            state.seriesName = b.seriesName;
            notifyObserver(null);
        });
    }

    private void setLastFile(String location) {
        post(() -> {
            state.lastFile = location;
            notifyObserver(null);
        });
    }

    private void ui(String msg) {
        post(() -> addLog(msg));
    }

    private void addLog(String msg) {
        State s = state;
        s.log.addLast(msg);
        while (s.log.size() > LOG_LIMIT) s.log.removeFirst();
        s.logTotal++;
        String line = msg.trim();
        if (!line.isEmpty()) s.caption = line.replace("=== ", "").replace(" ===", "");
        notifyObserver(msg);
        updateNotification();
    }

    private void post(Runnable r) {
        main.post(r);
    }

    private static void notifyObserver(String line) {
        if (observer != null) observer.onState(state, line);
    }

    private void updateNotification() {
        if (!state.running) return;
        long now = SystemClock.uptimeMillis();
        if (now - lastNotify < 700) return; // система всё равно не даёт обновлять чаще
        lastNotify = now;
        nm().notify(NOTIF_PROGRESS, buildProgress(state.caption, state.percent, false));
    }

    private Notification buildProgress(String text, int percent, boolean indeterminate) {
        State s = state;
        String title;
        if (s.books > 1) title = (s.label.isEmpty() ? "Обновление" : s.label) + " · книга " + (s.bookIndex + 1) + " из " + s.books;
        else title = s.bookTitle.isEmpty() ? "Загрузка книги" : s.bookTitle;
        Intent cancel = new Intent(this, DownloadService.class).setAction(ACTION_CANCEL);
        PendingIntent pc = PendingIntent.getService(this, 1, cancel, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return builder(CHANNEL).setSmallIcon(R.drawable.ic_stat_download)
                .setContentTitle(title)
                .setContentText(text)
                .setProgress(100, percent, indeterminate)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(openApp())
                .addAction(new Notification.Action.Builder(null, "Отмена", pc).build())
                .build();
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private NotificationManager nm() {
        return (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
    }

    @SuppressWarnings("deprecation")
    private Notification.Builder builder(String channel) {
        if (Build.VERSION.SDK_INT < 26) return new Notification.Builder(this);
        NotificationManager nm = nm();
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Загрузка книг", NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
        if (nm.getNotificationChannel(CHANNEL_DONE) == null) {
            nm.createNotificationChannel(new NotificationChannel(CHANNEL_DONE, "Загрузка завершена", NotificationManager.IMPORTANCE_DEFAULT));
        }
        return new Notification.Builder(this, channel);
    }

    // ================= загрузка одной книги =================

    /** @return true, если файл книги записан (новые главы или первая загрузка). */
    private boolean downloadOne(Downloader dl, long workId, boolean full, boolean withImages) throws Exception {
        BookStore store = BookStore.open(this, workId);
        store.compressOldChapters(); // главы из версий до 1.7 — сжимаем заодно
        boolean firstTime = store.fileName().isEmpty();

        Downloader.Book book = dl.download(workId, store, full, this::onChapterProgress);
        noteBook(book);
        if (!book.status.isEmpty()) ui("Статус: " + book.status);
        saveThumb(dl, book, store);
        int missing = 0;
        for (Downloader.Chapter ch : book.chapters) if (ch.file == null) missing++;
        if (missing > 0) ui("Недоступно глав: " + missing + " (не куплены или нужен вход)");

        boolean fileGone = !firstTime && !fileExists(store.fileLocation());
        if (!firstTime && !full && book.newChapters == 0 && !fileGone) {
            store.saveInfo(book, store.fileName(), store.fileLocation(), store.size()); // статус/обложка могли смениться
            ui("«" + book.title + "»: новых глав нет, файл не менялся.");
            setLastFile(store.fileLocation());
            return false;
        }
        if (book.chapters.size() == missing) throw new Exception("Ни одной доступной главы — файл не создан.");

        ui(withImages ? "Собираю FB2 и картинки…" : "Собираю FB2…");
        final int[] errCount = {0};
        final boolean[] netLost = {false};
        Fb2Writer w = new Fb2Writer(url -> {
            if (netLost[0]) return null; // связи нет — не ждём таймаут на каждой картинке
            try {
                return dl.image(url);
            } catch (Throwable e) { // включая OutOfMemoryError — не роняем приложение
                if (Downloader.isNetworkError(e)) {
                    netLost[0] = true;
                    return null;
                }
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
        if (netLost[0]) {
            // Пропала связь посреди картинок — не сохраняем книгу без них. Скачанные картинки
            // лежат в кэше книги, при повторе докачаются только остальные.
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new java.net.SocketException("нет связи при загрузке картинок");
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
        setLastFile(location);

        if (withImages && (w.imageCount() > 0 || w.imageFailures() > 0)) {
            ui("Картинок в книге: " + w.imageCount() + (w.imageFailures() > 0 ? ", пропущено: " + w.imageFailures() : ""));
        }
        if (firstTime) ui("Готово: Загрузки/AuthorToday/" + name);
        else ui("Обновлено (+" + book.newChapters + " гл.): Загрузки/AuthorToday/" + name);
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

}
