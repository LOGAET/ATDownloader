package ru.atdl;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * «Место на телефоне»: сколько занимают внутри приложения текст глав, картинки и служебное,
 * плюс самые тяжёлые книги и циклы. FB2-файлы в «Загрузках» не учитываются.
 */
public class StorageActivity extends Activity {

    private static final int TOP = 10;
    private static final int REQ_LIBRARY = 1;

    private static final class Item {
        BookStore book;              // для книги
        long seriesId;               // для цикла
        String seriesName = "";
        final List<BookStore> books = new ArrayList<>();
        final StorageStats.Usage usage = new StorageStats.Usage();
    }

    private volatile boolean destroyed;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_storage);
        android.widget.Toolbar toolbar = findViewById(R.id.toolbar);
        setActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());
        compute();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        super.onDestroy();
    }

    /** Подсчёт в фоне: обход файлов может занять заметное время на большой библиотеке. */
    private void compute() {
        findViewById(R.id.loading).setVisibility(View.VISIBLE);
        new Thread(() -> {
            List<BookStore> all = BookStore.all(this);
            List<Item> books = new ArrayList<>();
            StorageStats.Usage sum = new StorageStats.Usage();
            Map<Long, Item> series = new LinkedHashMap<>();
            for (BookStore b : all) {
                Item it = new Item();
                it.book = b;
                it.usage.add(StorageStats.of(b));
                sum.add(it.usage);
                books.add(it);
                if (b.seriesId() > 0) {
                    Item s = series.get(b.seriesId());
                    if (s == null) {
                        s = new Item();
                        s.seriesId = b.seriesId();
                        s.seriesName = b.seriesName();
                        series.put(s.seriesId, s);
                    }
                    s.books.add(b);
                    s.usage.add(it.usage);
                }
            }
            List<Item> seriesList = new ArrayList<>();
            for (Item s : series.values()) {
                if (s.books.size() >= LibraryActivity.MIN_BOOKS_FOR_SERIES_CARD) seriesList.add(s);
            }
            Collections.sort(books, (a, b) -> Long.compare(b.usage.total(), a.usage.total()));
            Collections.sort(seriesList, (a, b) -> Long.compare(b.usage.total(), a.usage.total()));
            runOnUiThread(() -> {
                if (!destroyed) show(sum, books, seriesList);
            });
        }, "storage").start();
    }

    private void show(StorageStats.Usage sum, List<Item> books, List<Item> series) {
        findViewById(R.id.loading).setVisibility(View.GONE);
        boolean none = books.isEmpty();
        findViewById(R.id.empty).setVisibility(none ? View.VISIBLE : View.GONE);
        findViewById(R.id.scroll).setVisibility(none ? View.GONE : View.VISIBLE);
        if (none) return;

        // Диаграмма и легенда — порядок сегментов фиксирован: текст, картинки, прочее
        long[] values = {sum.text, sum.images, sum.other};
        int[] colors = {getColor(R.color.chart_text), getColor(R.color.chart_images), getColor(R.color.chart_other)};
        String[] names = {"Текст глав", "Картинки", "Обложки и служебное"};
        ((DonutView) findViewById(R.id.donut)).setData(values, colors, size(sum.total()), "в приложении");
        LinearLayout legend = findViewById(R.id.legend);
        legend.removeAllViews();
        for (int i = 0; i < values.length; i++) legend.addView(legendRow(colors[i], names[i], values[i], sum.total(), i > 0));

        fill(findViewById(R.id.topBooks), books, false);
        fill(findViewById(R.id.topSeries), series, true);
        findViewById(R.id.noSeries).setVisibility(series.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private View legendRow(int color, String name, long value, long total, boolean gapTop) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        View sw = new View(this);
        sw.setBackgroundResource(R.drawable.legend_swatch);
        sw.setBackgroundTintList(android.content.res.ColorStateList.valueOf(color));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(12), dp(12));
        slp.topMargin = dp(4);
        slp.setMarginEnd(dp(8));
        row.addView(sw, slp);
        TextView n = new TextView(this);
        n.setTextAppearance(R.style.Text_Atdl_Body);
        n.setTextSize(14);
        n.setText(name);
        TextView v = new TextView(this);
        v.setTextAppearance(R.style.Text_Atdl_Secondary);
        int pct = total > 0 ? Math.round(value * 100f / total) : 0;
        v.setText(size(value) + " · " + (value > 0 && pct == 0 ? "<1" : String.valueOf(pct)) + "%");
        v.setFontFeatureSettings("tnum");
        v.setGravity(android.view.Gravity.END);
        n.setPaddingRelative(0, 0, dp(8), 0);
        row.addView(n, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(v, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (gapTop) lp.topMargin = dp(12);
        row.setLayoutParams(lp);
        return row;
    }

    private void fill(LinearLayout box, List<Item> items, boolean isSeries) {
        box.removeAllViews();
        long max = items.isEmpty() ? 1 : Math.max(1, items.get(0).usage.total());
        for (int i = 0; i < Math.min(TOP, items.size()); i++) {
            Item it = items.get(i);
            View row = getLayoutInflater().inflate(R.layout.item_storage_row, box, false);
            ImageView cover = row.findViewById(R.id.cover);
            cover.setClipToOutline(true);
            BookStore coverBook = isSeries ? firstByNum(it.books) : it.book;
            Bitmap bmp = thumb(coverBook);
            if (bmp != null) {
                cover.setImageBitmap(bmp);
            } else {
                cover.setScaleType(ImageView.ScaleType.CENTER);
                cover.setImageResource(R.drawable.ic_book_placeholder);
            }
            ((TextView) row.findViewById(R.id.title)).setText(isSeries
                    ? (it.seriesName.isEmpty() ? "Цикл" : it.seriesName) : it.book.title());
            ((TextView) row.findViewById(R.id.size)).setText(size(it.usage.total()));
            String detail = "картинки " + size(it.usage.images) + " · текст " + size(it.usage.text);
            if (isSeries) {
                int n = it.books.size();
                detail = n + " " + MainActivity.plural(n, "книга", "книги", "книг") + " · " + detail;
            }
            ((TextView) row.findViewById(R.id.detail)).setText(detail);
            ((ProgressBar) row.findViewById(R.id.meter)).setProgress((int) (it.usage.total() * 1000 / max));
            row.setOnClickListener(v -> {
                if (isSeries) openSeries(it.seriesId, it.seriesName, true);
                else BookActions.show(this, it.book, true, host);
            });
            box.addView(row);
        }
    }

    private static BookStore firstByNum(List<BookStore> list) {
        BookStore best = list.get(0);
        for (BookStore b : list) {
            if (b.seriesNum() > 0 && (best.seriesNum() <= 0 || b.seriesNum() < best.seriesNum())) best = b;
        }
        return best;
    }

    // ---------- действия ----------

    private final BookActions.Host host = new BookActions.Host() {
        @Override public void download(long[] ids, boolean full, String label) {
            if (DownloadService.isRunning()) {
                android.widget.Toast.makeText(StorageActivity.this, "Дождитесь окончания текущей загрузки", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            setResult(RESULT_OK, new Intent().putExtra(LibraryActivity.EXTRA_IDS, ids)
                    .putExtra(LibraryActivity.EXTRA_FULL, full).putExtra(LibraryActivity.EXTRA_LABEL, label));
            finish();
        }
        @Override public void openSeries(long id, String name) { StorageActivity.this.openSeries(id, name, false); }
        @Override public void onDeleted(BookStore b) { compute(); }
    };

    private void openSeries(long id, String name, boolean bySize) {
        startActivityForResult(new Intent(this, LibraryActivity.class)
                .putExtra(LibraryActivity.EXTRA_SERIES_ID, id)
                .putExtra(LibraryActivity.EXTRA_SERIES_NAME, name)
                .putExtra(LibraryActivity.EXTRA_SORT_SIZE, bySize), REQ_LIBRARY);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_LIBRARY) return;
        if (resultCode == RESULT_OK && data != null) {
            setResult(RESULT_OK, data); // загрузку запускает главный экран
            finish();
            return;
        }
        compute(); // в цикле могли удалить книги
    }

    // ---------- мелочи ----------

    private final Map<Long, Bitmap> thumbs = new HashMap<>();

    private Bitmap thumb(BookStore b) {
        if (thumbs.containsKey(b.workId)) return thumbs.get(b.workId);
        Bitmap bmp = null;
        File f = b.coverThumb();
        if (f.exists()) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outHeight / (sample * 2) >= dp(52)) sample *= 2;
            o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            bmp = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        }
        thumbs.put(b.workId, bmp);
        return bmp;
    }

    private static String size(long bytes) {
        if (bytes <= 0) return "0 КБ";
        if (bytes < 1024 * 1024) return Math.max(1, bytes / 1024) + " КБ";
        return String.format(Locale.getDefault(), "%.1f МБ", bytes / (1024.0 * 1024.0));
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
