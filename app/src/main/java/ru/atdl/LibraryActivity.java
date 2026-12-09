package ru.atdl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * «Мои книги». Два режима:
 *  - общий список: книги и циклы (цикл, из которого скачано 2+ книги, — одна карточка);
 *  - экран цикла (EXTRA_SERIES_ID): книги цикла по порядку, включая ещё не скачанные —
 *    их список берётся с сайта при открытии.
 */
public class LibraryActivity extends Activity {

    static final String EXTRA_IDS = "ids";
    static final String EXTRA_FULL = "full";
    static final String EXTRA_LABEL = "label";
    static final String EXTRA_SERIES_ID = "seriesId";
    static final String EXTRA_SERIES_NAME = "seriesName";
    /** Экран цикла: книги по месту в приложении, самые тяжёлые сверху. */
    static final String EXTRA_SORT_SIZE = "sortBySize";

    private static final int REQ_SERIES = 1;

    /** Группа книг одного цикла в общем списке. */
    private static final class Group {
        long seriesId;
        String name = "";
        final List<BookStore> books = new ArrayList<>();

        long updatedAt() {
            long t = 0;
            for (BookStore b : books) t = Math.max(t, b.updatedAt());
            return t;
        }
    }

    private long seriesId;          // > 0 — экран цикла
    private boolean sortBySize;
    /** Место в приложении по книгам (считается только в режиме сортировки по размеру). */
    private final Map<Long, StorageStats.Usage> sizes = new HashMap<>();
    private String seriesName = "";
    private Downloader.Series online; // список цикла с сайта (экран цикла)
    private String onlineError;

    private final List<Object> items = new ArrayList<>(); // BookStore | Group | Downloader.SeriesEntry
    private BaseAdapter adapter;
    private View empty;
    private ListView list;
    private TextView summary, summarySize, hint;
    private Button updateAll, downloadMissing;
    private final Map<Long, Bitmap> thumbs = new HashMap<>();
    private final Map<Long, Bitmap> remoteThumbs = new HashMap<>();
    private final SimpleDateFormat df = new SimpleDateFormat("dd.MM.yy 'в' HH:mm", Locale.getDefault());
    private volatile boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        seriesId = getIntent().getLongExtra(EXTRA_SERIES_ID, 0);
        String sn = getIntent().getStringExtra(EXTRA_SERIES_NAME);
        seriesName = sn == null ? "" : sn;
        sortBySize = getIntent().getBooleanExtra(EXTRA_SORT_SIZE, false);

        setContentView(R.layout.activity_library);
        android.widget.Toolbar toolbar = findViewById(R.id.toolbar);
        setActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        if (seriesId > 0) {
            toolbar.setTitle(seriesName.isEmpty() ? "Цикл" : seriesName);
            toolbar.setSubtitle(sortBySize ? "Цикл · по размеру" : "Цикл");
        }

        list = findViewById(R.id.list);
        empty = findViewById(R.id.empty);
        findViewById(R.id.emptyAction).setOnClickListener(v -> finish());

        View header = getLayoutInflater().inflate(R.layout.library_header, list, false);
        summary = header.findViewById(R.id.summary);
        summarySize = header.findViewById(R.id.summarySize);
        hint = header.findViewById(R.id.hint);
        updateAll = header.findViewById(R.id.updateAll);
        downloadMissing = header.findViewById(R.id.downloadMissing);
        updateAll.setOnClickListener(v -> finishWith(downloadedIds(), false,
                seriesId > 0 ? seriesLabel() : "Обновление «Моих книг»"));
        downloadMissing.setOnClickListener(v -> finishWith(missingIds(), false, seriesLabel()));
        if (seriesId > 0) updateAll.setText("Обновить цикл");
        list.addHeaderView(header, null, false);

        adapter = new BaseAdapter() {
            @Override public int getCount() { return items.size(); }
            @Override public Object getItem(int i) { return items.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public int getViewTypeCount() { return 2; }
            @Override public int getItemViewType(int i) { return items.get(i) instanceof Group ? 1 : 0; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                Object it = items.get(i);
                if (it instanceof Group) {
                    SeriesRow r = convert != null ? (SeriesRow) convert.getTag() : new SeriesRow(parent);
                    bindSeries(r, (Group) it);
                    return r.root;
                }
                Row r = convert != null ? (Row) convert.getTag() : new Row(parent);
                if (it instanceof BookStore) bindRow(r, (BookStore) it);
                else bindMissing(r, (Downloader.SeriesEntry) it);
                return r.root;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> onItemClick(items.get(pos - list.getHeaderViewsCount())));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            Object it = items.get(pos - list.getHeaderViewsCount());
            if (it instanceof BookStore) confirmDelete((BookStore) it);
            else if (it instanceof Group) confirmDeleteGroup((Group) it);
            return true;
        });

        reload();
        if (seriesId > 0) loadOnline();
        else fillMissingSeriesInfo();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }

    // ---------- данные ----------

    private void reload() {
        items.clear();
        List<BookStore> all = BookStore.all(this);
        if (seriesId > 0) {
            List<BookStore> mine = new ArrayList<>();
            for (BookStore b : all) if (b.seriesId() == seriesId) mine.add(b);
            // Склеиваем скачанные книги и недостающие с сайта по номеру в цикле
            Map<Long, Object> byWork = new LinkedHashMap<>();
            if (online != null) for (Downloader.SeriesEntry e : online.books) byWork.put(e.workId, e);
            for (BookStore b : mine) byWork.put(b.workId, b);
            items.addAll(byWork.values());
            Collections.sort(items, (a, b) -> Integer.compare(numOf(a), numOf(b)));
            if (sortBySize) {
                // Скачанные — по месту в приложении (тяжёлые сверху), нескачанные — после, по номерам
                for (BookStore b : mine) if (!sizes.containsKey(b.workId)) sizes.put(b.workId, StorageStats.of(b));
                Collections.sort(items, (a, b) -> {
                    boolean da = a instanceof BookStore, db = b instanceof BookStore;
                    if (da && db) return Long.compare(sizeOf((BookStore) b), sizeOf((BookStore) a));
                    if (da != db) return da ? -1 : 1;
                    return Integer.compare(numOf(a), numOf(b));
                });
            }
            if (online != null && !online.name.isEmpty()) seriesName = online.name;
        } else {
            Map<Long, Group> groups = new LinkedHashMap<>();
            for (BookStore b : all) {
                if (b.seriesId() <= 0) continue;
                Group g = groups.get(b.seriesId());
                if (g == null) {
                    g = new Group();
                    g.seriesId = b.seriesId();
                    g.name = b.seriesName();
                    groups.put(g.seriesId, g);
                }
                g.books.add(b);
            }
            List<Object> top = new ArrayList<>();
            for (BookStore b : all) {
                Group g = b.seriesId() > 0 ? groups.get(b.seriesId()) : null;
                if (g == null || g.books.size() < MIN_BOOKS_FOR_SERIES_CARD) top.add(b); // одна книга из цикла — обычная карточка
            }
            for (Group g : groups.values()) {
                if (g.books.size() < MIN_BOOKS_FOR_SERIES_CARD) continue;
                Collections.sort(g.books, (a, b) -> Integer.compare(numOf(a), numOf(b)));
                top.add(g);
            }
            Collections.sort(top, (a, b) -> Long.compare(updatedOf(b), updatedOf(a)));
            items.addAll(top);
        }
        adapter.notifyDataSetChanged();
        refreshHeader();
    }

    /** Цикл показывается отдельной карточкой, только если из него скачано столько книг. */
    static final int MIN_BOOKS_FOR_SERIES_CARD = 2;

    /** Сколько циклов-карточек будет в «Моих книгах» — одно правило для всех экранов. */
    static int seriesCardCount(List<BookStore> all) {
        Map<Long, Integer> perSeries = new HashMap<>();
        for (BookStore b : all) {
            if (b.seriesId() > 0) perSeries.merge(b.seriesId(), 1, Integer::sum);
        }
        int n = 0;
        for (int c : perSeries.values()) if (c >= MIN_BOOKS_FOR_SERIES_CARD) n++;
        return n;
    }

    private long sizeOf(BookStore b) {
        StorageStats.Usage u = sizes.get(b.workId);
        return u == null ? 0 : u.total();
    }

    private static int numOf(Object o) {
        int n = o instanceof BookStore ? ((BookStore) o).seriesNum() : ((Downloader.SeriesEntry) o).num;
        return n > 0 ? n : Integer.MAX_VALUE; // без номера — в конец
    }

    private static long updatedOf(Object o) {
        return o instanceof Group ? ((Group) o).updatedAt() : ((BookStore) o).updatedAt();
    }

    private List<BookStore> downloaded() {
        List<BookStore> r = new ArrayList<>();
        for (Object o : items) {
            if (o instanceof BookStore) r.add((BookStore) o);
            else if (o instanceof Group) r.addAll(((Group) o).books);
        }
        return r;
    }

    private long[] downloadedIds() {
        List<BookStore> d = downloaded();
        long[] ids = new long[d.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = d.get(i).workId;
        return ids;
    }

    private long[] missingIds() {
        List<Long> r = new ArrayList<>();
        for (Object o : items) if (o instanceof Downloader.SeriesEntry) r.add(((Downloader.SeriesEntry) o).workId);
        long[] ids = new long[r.size()];
        for (int i = 0; i < ids.length; i++) ids[i] = r.get(i);
        return ids;
    }

    private String seriesLabel() {
        return seriesName.isEmpty() ? "Цикл" : "Цикл «" + seriesName + "»";
    }

    private void refreshHeader() {
        List<BookStore> d = downloaded();
        long size = 0;
        for (BookStore b : d) size += b.size();
        int n = d.size();
        int missing = missingIds().length;
        boolean running = DownloadService.isRunning();

        if (seriesId > 0) {
            android.widget.Toolbar tb = findViewById(R.id.toolbar);
            tb.setTitle(seriesName.isEmpty() ? "Цикл" : seriesName);
            int total = online != null ? online.books.size() : n;
            summary.setText(online != null
                    ? "Скачано " + n + " из " + total + " " + MainActivity.plural(total, "книги", "книг", "книг")
                    : n + " " + MainActivity.plural(n, "книга", "книги", "книг"));
            StringBuilder sub = new StringBuilder();
            if (sortBySize) {
                long inApp = 0;
                for (BookStore b : d) inApp += sizeOf(b);
                sub.append(formatSize(inApp)).append(" в приложении");
            } else {
                sub.append(size > 0 ? formatSize(size) : "Файлы");
                sub.append(" в Загрузках/AuthorToday");
            }
            if (online != null && !online.audiobooks.isEmpty()) {
                sub.append("\nАудиокниги цикла (").append(online.audiobooks.size()).append(") не показаны");
            }
            summarySize.setText(sub);
            downloadMissing.setVisibility(missing > 0 ? View.VISIBLE : View.GONE);
            downloadMissing.setText("Докачать (" + missing + ")");
            downloadMissing.setEnabled(!running);
            updateAll.setVisibility(n > 0 ? View.VISIBLE : View.GONE);
            if (online == null && onlineError == null) hint.setText("Проверяю цикл на сайте…");
            else if (onlineError != null) hint.setText(onlineError + " Показаны только скачанные книги цикла.");
            else hint.setText(missing > 0
                    ? "Бледные карточки — книги, которых ещё нет на телефоне. Нажмите, чтобы скачать."
                    : "Все книги цикла скачаны. Нажмите на книгу, чтобы обновить или открыть.");
            if (sortBySize) hint.setText("Сверху — книги, которые занимают больше всего места в приложении. " + hint.getText());
        } else {
            int series = seriesCardCount(downloaded());
            String s = n + " " + MainActivity.plural(n, "книга", "книги", "книг");
            if (series > 0) s += " · " + series + " " + MainActivity.plural(series, "цикл", "цикла", "циклов");
            summary.setText(s);
            summarySize.setText(size > 0 ? formatSize(size) + " в Загрузках/AuthorToday" : "Файлы в Загрузках/AuthorToday");
        }
        updateAll.setEnabled(n > 0 && !running);
        boolean none = items.isEmpty() && (seriesId == 0 || online != null || onlineError != null);
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        list.setVisibility(none ? View.GONE : View.VISIBLE);
    }

    /** Экран цикла: список книг с сайта, чтобы показать и нескачанные. */
    private void loadOnline() {
        Downloader dl = new Downloader(Prefs.cookie(this), Prefs.userAgent(this));
        new Thread(() -> {
            try {
                Downloader.Series s = dl.series(seriesId, null);
                runOnUiThread(() -> {
                    if (destroyed) return;
                    online = s;
                    reload();
                    loadRemoteCovers(dl);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (destroyed) return;
                    onlineError = Downloader.describe(e);
                    refreshHeader();
                });
            }
        }, "series").start();
    }

    /** Обложки нескачанных книг — маленькие картинки со страницы цикла. */
    private void loadRemoteCovers(Downloader dl) {
        List<Downloader.SeriesEntry> need = new ArrayList<>();
        for (Object o : items) if (o instanceof Downloader.SeriesEntry && ((Downloader.SeriesEntry) o).coverUrl != null) need.add((Downloader.SeriesEntry) o);
        if (need.isEmpty()) return;
        int maxSide = dp(92);
        new Thread(() -> {
            for (Downloader.SeriesEntry e : need) {
                if (destroyed) return;
                try {
                    byte[] bytes = dl.image(e.coverUrl).bytes;
                    BitmapFactory.Options o = new BitmapFactory.Options();
                    o.inJustDecodeBounds = true;
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                    int sample = 1;
                    while (o.outHeight / (sample * 2) >= maxSide) sample *= 2;
                    o = new BitmapFactory.Options();
                    o.inSampleSize = sample;
                    Bitmap bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
                    runOnUiThread(() -> {
                        remoteThumbs.put(e.workId, bmp);
                        adapter.notifyDataSetChanged();
                    });
                } catch (Throwable ignored) {
                    // без обложки — заглушка
                }
            }
        }, "covers").start();
    }

    /**
     * Книги, скачанные до версии 1.7, не знают свой цикл. Узнаём его по странице книги
     * (без глав, один запрос на книгу) и заодно сжимаем их сохранённые главы.
     */
    private void fillMissingSeriesInfo() {
        if (DownloadService.isRunning()) return; // не пишем в те же файлы одновременно с загрузкой
        List<BookStore> todo = new ArrayList<>();
        for (BookStore b : BookStore.all(this)) if (!b.seriesChecked()) todo.add(b);
        if (todo.isEmpty()) return;
        String normalHint = hint.getText().toString();
        Downloader dl = new Downloader(Prefs.cookie(this), Prefs.userAgent(this));
        new Thread(() -> {
            int done = 0;
            for (BookStore b : todo) {
                if (destroyed || DownloadService.isRunning()) break;
                final int n = ++done;
                runOnUiThread(() -> hint.setText("Ищу циклы у ранее скачанных книг: " + n + " из " + todo.size() + "…"));
                try {
                    Downloader.Book info = dl.info(b.workId);
                    if (destroyed || DownloadService.isRunning()) break;
                    b.saveSeries(info);
                    b.compressOldChapters();
                    Thread.sleep(300);
                } catch (Exception e) {
                    break; // нет связи — попробуем в следующий раз
                }
            }
            runOnUiThread(() -> {
                if (destroyed) return;
                hint.setText(normalHint);
                reload();
            });
        }, "series-info").start();
    }

    // ---------- строка книги ----------

    private class Row {
        final View root, card;
        final ImageView cover;
        final ImageButton more;
        final TextView title, author, seriesLine, num, status, newBadge, info, date;
        Object item;

        Row(ViewGroup parent) {
            root = getLayoutInflater().inflate(R.layout.item_book, parent, false);
            root.setTag(this);
            card = root.findViewById(R.id.card);
            cover = root.findViewById(R.id.cover);
            cover.setClipToOutline(true); // скруглённые углы обложки по форме фона
            more = root.findViewById(R.id.more);
            title = root.findViewById(R.id.title);
            author = root.findViewById(R.id.author);
            seriesLine = root.findViewById(R.id.seriesLine);
            num = root.findViewById(R.id.num);
            status = root.findViewById(R.id.status);
            newBadge = root.findViewById(R.id.newBadge);
            info = root.findViewById(R.id.info);
            date = root.findViewById(R.id.date);
            more.setOnClickListener(v -> {
                if (item != null) onItemClick(item);
            });
        }
    }

    private void bindRow(Row r, BookStore b) {
        r.item = b;
        r.card.setAlpha(1f);
        r.title.setText(b.title());
        r.author.setText(b.author().isEmpty() ? "Автор неизвестен" : b.author());
        r.more.setImageResource(R.drawable.ic_more_vert);
        r.more.setImageTintList(color(R.color.text_tertiary));
        r.more.setContentDescription("Действия");

        // Номер в цикле — на экране цикла плашкой, в общем списке строкой «Цикл …»
        if (seriesId > 0) {
            r.seriesLine.setVisibility(View.GONE);
            r.num.setVisibility(b.seriesNum() > 0 ? View.VISIBLE : View.GONE);
            r.num.setText("№" + b.seriesNum());
        } else {
            r.num.setVisibility(View.GONE);
            if (b.seriesId() > 0 && !b.seriesName().isEmpty()) {
                r.seriesLine.setVisibility(View.VISIBLE);
                r.seriesLine.setText(b.seriesName() + (b.seriesNum() > 0 ? ", №" + b.seriesNum() : ""));
            } else {
                r.seriesLine.setVisibility(View.GONE);
            }
        }

        String st = b.status();
        if (st.isEmpty()) {
            r.status.setVisibility(View.GONE);
        } else {
            r.status.setVisibility(View.VISIBLE);
            r.status.setText(st);
            int fg, bg;
            if ("Завершена".equals(st)) {
                fg = R.color.status_done; bg = R.color.status_done_bg;
            } else if ("Заморожена".equals(st)) {
                fg = R.color.status_frozen; bg = R.color.status_frozen_bg;
            } else {
                fg = R.color.status_progress; bg = R.color.status_progress_bg;
            }
            r.status.setTextColor(color(fg));
            r.status.setCompoundDrawableTintList(color(fg));
            r.status.setBackgroundTintList(color(bg));
        }

        if (b.lastNew() > 0) {
            r.newBadge.setVisibility(View.VISIBLE);
            r.newBadge.setText("+" + b.lastNew() + " " + MainActivity.plural(b.lastNew(), "глава", "главы", "глав"));
        } else {
            r.newBadge.setVisibility(View.GONE);
        }

        StringBuilder info = new StringBuilder();
        int ch = b.chapterCount();
        info.append(ch).append(' ').append(MainActivity.plural(ch, "глава", "главы", "глав"));
        if (b.missingCount() > 0) info.append(" (недоступно ").append(b.missingCount()).append(")");
        if (b.size() > 0) info.append(" · ").append(formatSize(b.size()));
        r.info.setVisibility(View.VISIBLE);
        if (sortBySize) info.append("\nВ приложении ").append(formatSize(sizeOf(b)));
        r.info.setText(info);
        r.date.setVisibility(View.VISIBLE);
        r.date.setText("Обновлено " + df.format(new Date(b.updatedAt())));
        setCover(r.cover, thumb(b));
    }

    /** Книга цикла, которой ещё нет на телефоне: бледная карточка с кнопкой загрузки. */
    private void bindMissing(Row r, Downloader.SeriesEntry e) {
        r.item = e;
        r.card.setAlpha(0.62f);
        r.title.setText(e.title.isEmpty() ? "Книга " + e.workId : e.title);
        r.author.setText(e.author.isEmpty() ? "Автор неизвестен" : e.author);
        r.seriesLine.setVisibility(View.GONE);
        r.num.setVisibility(e.num > 0 ? View.VISIBLE : View.GONE);
        r.num.setText("№" + e.num);
        r.status.setVisibility(View.VISIBLE);
        r.status.setText("Не скачана");
        r.status.setTextColor(color(R.color.text_secondary));
        r.status.setCompoundDrawableTintList(color(R.color.text_tertiary));
        r.status.setBackgroundTintList(color(R.color.surface_variant));
        r.newBadge.setVisibility(View.GONE);
        r.info.setVisibility(View.GONE);
        r.date.setVisibility(View.GONE);
        r.more.setImageResource(R.drawable.ic_download);
        r.more.setImageTintList(color(R.color.accent));
        r.more.setContentDescription("Скачать");
        setCover(r.cover, remoteThumbs.get(e.workId));
    }

    private void setCover(ImageView v, Bitmap bmp) {
        if (bmp != null) {
            v.setScaleType(ImageView.ScaleType.CENTER_CROP);
            v.setImageBitmap(bmp);
        } else {
            v.setScaleType(ImageView.ScaleType.CENTER);
            v.setImageResource(R.drawable.ic_book_placeholder);
        }
    }

    // ---------- карточка цикла ----------

    private class SeriesRow {
        final View root;
        final ImageView[] covers = new ImageView[3];
        final TextView title, author, count, newBadge, info;

        SeriesRow(ViewGroup parent) {
            root = getLayoutInflater().inflate(R.layout.item_series, parent, false);
            root.setTag(this);
            covers[0] = root.findViewById(R.id.cover1);
            covers[1] = root.findViewById(R.id.cover2);
            covers[2] = root.findViewById(R.id.cover3);
            for (ImageView c : covers) c.setClipToOutline(true);
            title = root.findViewById(R.id.title);
            author = root.findViewById(R.id.author);
            count = root.findViewById(R.id.count);
            newBadge = root.findViewById(R.id.newBadge);
            info = root.findViewById(R.id.info);
        }
    }

    private void bindSeries(SeriesRow r, Group g) {
        r.title.setText(g.name.isEmpty() ? "Цикл" : g.name);
        // Авторы цикла — без повторов, по первым книгам
        List<String> authors = new ArrayList<>();
        for (BookStore b : g.books) {
            for (String a : b.author().split(",")) {
                a = a.trim();
                if (!a.isEmpty() && !authors.contains(a)) authors.add(a);
            }
        }
        r.author.setText(authors.isEmpty() ? "Автор неизвестен" : String.join(", ", authors));
        int n = g.books.size();
        r.count.setText(n + " " + MainActivity.plural(n, "книга", "книги", "книг"));

        int newCh = 0, newBooks = 0;
        long size = 0;
        for (BookStore b : g.books) {
            size += b.size();
            if (b.lastNew() > 0) {
                newCh += b.lastNew();
                newBooks++;
            }
        }
        if (newCh > 0) {
            r.newBadge.setVisibility(View.VISIBLE);
            r.newBadge.setText("+" + newCh + " " + MainActivity.plural(newCh, "глава", "главы", "глав")
                    + (newBooks > 1 ? " в " + newBooks + " " + MainActivity.plural(newBooks, "книге", "книгах", "книгах") : ""));
        } else {
            r.newBadge.setVisibility(View.GONE);
        }
        r.info.setText((size > 0 ? formatSize(size) + " · " : "") + "обновлено " + df.format(new Date(g.updatedAt())));

        for (int i = 0; i < 3; i++) {
            if (i < g.books.size()) {
                r.covers[i].setVisibility(View.VISIBLE);
                setCover(r.covers[i], thumb(g.books.get(i)));
            } else {
                r.covers[i].setVisibility(View.INVISIBLE);
            }
        }
    }

    // ---------- обложки ----------

    private Bitmap thumb(BookStore b) {
        if (thumbs.containsKey(b.workId)) return thumbs.get(b.workId);
        Bitmap bmp = null;
        File f = b.coverThumb();
        if (f.exists()) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outHeight / (sample * 2) >= dp(92)) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        }
        thumbs.put(b.workId, bmp);
        return bmp;
    }

    static String formatSize(long bytes) {
        if (bytes < 1024 * 1024) return Math.max(1, bytes / 1024) + " КБ";
        return String.format(Locale.getDefault(), "%.1f МБ", bytes / (1024.0 * 1024.0));
    }

    // ---------- действия ----------

    private void onItemClick(Object it) {
        if (it instanceof Group) openSeries(((Group) it).seriesId, ((Group) it).name);
        else if (it instanceof BookStore) actions((BookStore) it);
        else if (it instanceof Downloader.SeriesEntry) {
            Downloader.SeriesEntry e = (Downloader.SeriesEntry) it;
            if (DownloadService.isRunning()) {
                busy();
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle(e.title)
                    .setMessage("Скачать книгу №" + e.num + " цикла?")
                    .setPositiveButton("Скачать", (d, w) -> finishWith(new long[]{e.workId}, false, null))
                    .setNegativeButton("Отмена", null)
                    .show();
        }
    }

    private void openSeries(long id, String name) {
        startActivityForResult(new Intent(this, LibraryActivity.class)
                .putExtra(EXTRA_SERIES_ID, id).putExtra(EXTRA_SERIES_NAME, name), REQ_SERIES);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_SERIES) return;
        if (resultCode == RESULT_OK && data != null) {
            setResult(RESULT_OK, data); // экран цикла попросил загрузку — передаём на главный экран
            finish();
            return;
        }
        thumbs.clear();
        reload(); // в цикле могли удалить книги
    }

    private final BookActions.Host host = new BookActions.Host() {
        @Override public void download(long[] ids, boolean full, String label) { finishWith(ids, full, label); }
        @Override public void openSeries(long id, String name) { LibraryActivity.this.openSeries(id, name); }
        @Override public void onDeleted(BookStore b) {
            thumbs.remove(b.workId);
            sizes.remove(b.workId);
            reload();
        }
    };

    private void actions(BookStore b) {
        BookActions.show(this, b, seriesId == 0, host);
    }

    private void confirmDelete(BookStore b) {
        BookActions.confirmDelete(this, b, host);
    }

    private void confirmDeleteGroup(Group g) {
        int n = g.books.size();
        new AlertDialog.Builder(this)
                .setMessage("Удалить из списка весь цикл «" + g.name + "» (" + n + " " + MainActivity.plural(n, "книга", "книги", "книг")
                        + ")? Сохранённые главы будут удалены, файлы FB2 в Загрузках останутся.")
                .setPositiveButton("Удалить", (d, w) -> {
                    for (BookStore b : g.books) {
                        b.delete();
                        thumbs.remove(b.workId);
                    }
                    reload();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void finishWith(long[] ids, boolean full, String label) {
        if (ids.length == 0) return;
        if (DownloadService.isRunning()) {
            busy();
            return;
        }
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_IDS, ids).putExtra(EXTRA_FULL, full)
                .putExtra(EXTRA_LABEL, label));
        finish();
    }

    private void busy() {
        android.widget.Toast.makeText(this, "Дождитесь окончания текущей загрузки", android.widget.Toast.LENGTH_SHORT).show();
    }

    private ColorStateList color(int res) {
        return getResources().getColorStateList(res, getTheme());
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
