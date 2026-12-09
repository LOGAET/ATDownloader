package ru.atdl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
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
    private TextView empty;
    private final Map<Long, Bitmap> thumbs = new HashMap<>();
    private final SimpleDateFormat df = new SimpleDateFormat("dd.MM.yy HH:mm", Locale.getDefault());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("Мои книги");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        Button updateAll = new Button(this);
        updateAll.setAllCaps(false);
        updateAll.setText("Обновить все (докачать новые главы)");
        updateAll.setOnClickListener(v -> {
            long[] ids = new long[books.size()];
            for (int i = 0; i < ids.length; i++) ids[i] = books.get(i).workId;
            finishWith(ids, false);
        });
        root.addView(updateAll);

        empty = new TextView(this);
        empty.setText("Пока пусто: скачайте книгу, и она появится здесь.");
        empty.setPadding(dp(16), dp(16), dp(16), dp(16));
        root.addView(empty);

        ListView list = new ListView(this);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        books = BookStore.all(this);
        adapter = new BaseAdapter() {
            @Override public int getCount() { return books.size(); }
            @Override public Object getItem(int i) { return books.get(i); }
            @Override public long getItemId(int i) { return books.get(i).workId; }
            @Override public View getView(int i, View convert, ViewGroup parent) {
                return bindRow(convert instanceof Row ? (Row) convert : new Row(), books.get(i));
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> actions(books.get(pos)));
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            confirmDelete(books.get(pos));
            return true;
        });
        updateAll.setEnabled(!books.isEmpty());
        empty.setVisibility(books.isEmpty() ? View.VISIBLE : View.GONE);
    }

    // ---------- строка списка ----------

    private class Row extends LinearLayout {
        final ImageView cover;
        final TextView title, author, status, info;

        Row() {
            super(LibraryActivity.this);
            setOrientation(HORIZONTAL);
            setPadding(dp(12), dp(10), dp(12), dp(10));

            cover = new ImageView(getContext());
            cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            cover.setBackgroundColor(0xFFE0E0E0);
            LayoutParams clp = new LayoutParams(dp(64), dp(92));
            clp.rightMargin = dp(12);
            addView(cover, clp);

            LinearLayout col = new LinearLayout(getContext());
            col.setOrientation(VERTICAL);
            title = text(16, Color.BLACK, 2);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            author = text(14, 0xFF555555, 1);
            status = text(12, Color.WHITE, 1);
            status.setPadding(dp(6), dp(1), dp(6), dp(1));
            info = text(12, 0xFF777777, 2);
            col.addView(title);
            col.addView(author);
            LayoutParams slp = new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(4);
            slp.bottomMargin = dp(2);
            col.addView(status, slp);
            col.addView(info);
            addView(col, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            setGravity(Gravity.CENTER_VERTICAL);
        }

        private TextView text(int sp, int color, int lines) {
            TextView t = new TextView(getContext());
            t.setTextSize(sp);
            t.setTextColor(color);
            t.setMaxLines(lines);
            t.setEllipsize(TextUtils.TruncateAt.END);
            return t;
        }
    }

    private View bindRow(Row r, BookStore b) {
        r.title.setText(b.title());
        r.author.setText(b.author().isEmpty() ? "Автор неизвестен" : b.author());

        String st = b.status();
        if (st.isEmpty()) {
            r.status.setVisibility(View.GONE);
        } else {
            r.status.setVisibility(View.VISIBLE);
            r.status.setText(st);
            int color = "Завершена".equals(st) ? 0xFF2E7D32 : "Заморожена".equals(st) ? 0xFF607D8B : 0xFF1565C0;
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(color);
            bg.setCornerRadius(dp(4));
            r.status.setBackground(bg);
        }

        StringBuilder info = new StringBuilder();
        info.append(b.chapterCount()).append(" гл.");
        if (b.missingCount() > 0) info.append(" (недоступно ").append(b.missingCount()).append(")");
        if (b.size() > 0) info.append(" · ").append(formatSize(b.size()));
        info.append("\nобновлено ").append(df.format(new Date(b.updatedAt())));
        if (b.lastNew() > 0) info.append(" · +").append(b.lastNew()).append(" гл.");
        r.info.setText(info);

        r.cover.setImageBitmap(thumb(b));
        return r;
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
                    empty.setVisibility(books.isEmpty() ? View.VISIBLE : View.GONE);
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
