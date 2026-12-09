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
import android.widget.ImageView;
import android.widget.ListView;
import android.widget.TextView;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Каталог скачанных книг: обложка, название, автор, статус, число глав, размер. */
public class LibraryActivity extends Activity {

    static final String EXTRA_IDS = "ids";
    static final String EXTRA_FULL = "full";

    private List<BookStore> books;
    private BaseAdapter adapter;
    private View empty;
    private ListView list;
    private TextView summary, summarySize;
    private final Map<Long, Bitmap> thumbs = new HashMap<>();
    private final SimpleDateFormat df = new SimpleDateFormat("dd.MM.yy 'в' HH:mm", Locale.getDefault());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_library);
        android.widget.Toolbar toolbar = findViewById(R.id.toolbar);
        setActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> finish());

        list = findViewById(R.id.list);
        empty = findViewById(R.id.empty);
        findViewById(R.id.emptyAction).setOnClickListener(v -> finish());

        View header = getLayoutInflater().inflate(R.layout.library_header, list, false);
        summary = header.findViewById(R.id.summary);
        summarySize = header.findViewById(R.id.summarySize);
        Button updateAll = header.findViewById(R.id.updateAll);
        updateAll.setOnClickListener(v -> {
            long[] ids = new long[books.size()];
            for (int i = 0; i < ids.length; i++) ids[i] = books.get(i).workId;
            finishWith(ids, false);
        });
        list.addHeaderView(header, null, false);

        books = BookStore.all(this);
        adapter = new BaseAdapter() {
            @Override public int getCount() { return books.size(); }
            @Override public Object getItem(int i) { return books.get(i); }
            @Override public long getItemId(int i) { return books.get(i).workId; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                Row r = convert != null ? (Row) convert.getTag() : new Row(parent);
                bindRow(r, books.get(i));
                return r.root;
            }
        };
        list.setAdapter(adapter);
        // Позиции сдвинуты на 1 из-за шапки списка
        list.setOnItemClickListener((p, v, pos, id) -> actions(books.get(pos - list.getHeaderViewsCount())));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            confirmDelete(books.get(pos - list.getHeaderViewsCount()));
            return true;
        });
        refreshState();
    }

    private void refreshState() {
        boolean none = books.isEmpty();
        empty.setVisibility(none ? View.VISIBLE : View.GONE);
        list.setVisibility(none ? View.GONE : View.VISIBLE);
        long size = 0;
        for (BookStore b : books) size += b.size();
        int n = books.size();
        summary.setText(n + " " + MainActivity.plural(n, "книга", "книги", "книг"));
        summarySize.setText(size > 0 ? formatSize(size) + " в Загрузках/AuthorToday" : "Файлы в Загрузках/AuthorToday");
    }

    // ---------- строка списка ----------

    private class Row {
        final View root;
        final ImageView cover, more;
        final TextView title, author, status, newBadge, info, date;
        BookStore book;

        Row(ViewGroup parent) {
            root = getLayoutInflater().inflate(R.layout.item_book, parent, false);
            root.setTag(this);
            cover = root.findViewById(R.id.cover);
            cover.setClipToOutline(true); // скруглённые углы обложки по форме фона
            more = root.findViewById(R.id.more);
            title = root.findViewById(R.id.title);
            author = root.findViewById(R.id.author);
            status = root.findViewById(R.id.status);
            newBadge = root.findViewById(R.id.newBadge);
            info = root.findViewById(R.id.info);
            date = root.findViewById(R.id.date);
            more.setOnClickListener(v -> {
                if (book != null) actions(book);
            });
        }
    }

    private void bindRow(Row r, BookStore b) {
        r.book = b;
        r.title.setText(b.title());
        r.author.setText(b.author().isEmpty() ? "Автор неизвестен" : b.author());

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
            ColorStateList fgc = getResources().getColorStateList(fg, getTheme());
            r.status.setTextColor(fgc);
            r.status.setCompoundDrawableTintList(fgc);
            r.status.setBackgroundTintList(getResources().getColorStateList(bg, getTheme()));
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
        r.info.setText(info);
        r.date.setText("Обновлено " + df.format(new Date(b.updatedAt())));

        Bitmap bmp = thumb(b);
        if (bmp != null) {
            r.cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            r.cover.setImageBitmap(bmp);
        } else {
            r.cover.setScaleType(ImageView.ScaleType.CENTER);
            r.cover.setImageResource(R.drawable.ic_book_placeholder);
        }
    }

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

    private void actions(BookStore b) {
        String[] items = {"Обновить (докачать новые главы)", "Перекачать полностью", "Открыть файл", "Открыть на сайте", "Удалить из списка"};
        new AlertDialog.Builder(this)
                .setTitle(b.title())
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0: finishWith(new long[]{b.workId}, false); break;
                        case 1: finishWith(new long[]{b.workId}, true); break;
                        case 2: MainActivity.openFile(this, b.fileLocation()); break;
                        case 3:
                            // Само приложение тоже умеет открывать такие ссылки — исключаем его из выбора
                            Intent view = new Intent(Intent.ACTION_VIEW,
                                    android.net.Uri.parse(Downloader.BASE + "/work/" + b.workId));
                            Intent chooser = Intent.createChooser(view, "Открыть в браузере");
                            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new android.content.ComponentName[]{
                                    new android.content.ComponentName(this, MainActivity.class)});
                            try {
                                startActivity(chooser);
                            } catch (Exception ignored) {
                            }
                            break;
                        case 4: confirmDelete(b); break;
                    }
                })
                .show();
    }

    private void confirmDelete(BookStore b) {
        new AlertDialog.Builder(this)
                .setMessage("Удалить «" + b.title() + "» из списка? Сохранённые главы будут удалены, сам FB2 в Загрузках останется.")
                .setPositiveButton("Удалить", (d, w) -> {
                    b.delete();
                    books.remove(b);
                    thumbs.remove(b.workId);
                    adapter.notifyDataSetChanged();
                    refreshState();
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void finishWith(long[] ids, boolean full) {
        if (ids.length == 0) return;
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_IDS, ids).putExtra(EXTRA_FULL, full));
        finish();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
