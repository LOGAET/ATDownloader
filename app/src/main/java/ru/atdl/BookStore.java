package ru.atdl;

import android.content.Context;

import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Локальная библиотека: для каждой книги храним уже скачанные главы (расшифрованный HTML),
 * картинки и сведения о сохранённом FB2. Благодаря этому при обновлении качаются только новые главы.
 *
 * files/books/{workId}/meta.json
 * files/books/{workId}/chapters/{chapterId}.html.gz  (с версии 1.7; старые .html читаются как раньше)
 * files/books/{workId}/img/…
 */
final class BookStore {

    final long workId;
    final File dir;
    private JSONObject meta;

    private BookStore(long workId, File dir) {
        this.workId = workId;
        this.dir = dir;
        File m = new File(dir, "meta.json");
        try {
            meta = m.exists() ? new JSONObject(readText(m)) : new JSONObject();
        } catch (Exception e) {
            meta = new JSONObject();
        }
    }

    private static File root(Context c) {
        return new File(c.getFilesDir(), "books");
    }

    static BookStore open(Context c, long workId) {
        File d = new File(root(c), String.valueOf(workId));
        //noinspection ResultOfMethodCallIgnored
        new File(d, "chapters").mkdirs();
        //noinspection ResultOfMethodCallIgnored
        new File(d, "img").mkdirs();
        return new BookStore(workId, d);
    }

    /** Все книги, которые уже хоть раз сохранялись, — сначала недавно обновлённые. */
    static List<BookStore> all(Context c) {
        List<BookStore> list = new ArrayList<>();
        File[] dirs = root(c).listFiles();
        if (dirs != null) {
            for (File d : dirs) {
                try {
                    long id = Long.parseLong(d.getName());
                    BookStore s = new BookStore(id, d);
                    if (s.meta.has("fileName")) list.add(s);
                } catch (NumberFormatException ignored) {
                }
            }
        }
        Collections.sort(list, (a, b) -> Long.compare(b.updatedAt(), a.updatedAt()));
        return list;
    }

    // ---------- главы ----------

    /**
     * Файл главы. Главы хранятся сжатыми (gzip, текст ужимается в 3–5 раз);
     * главы, скачанные до версии 1.7, лежат несжатыми .html — их тоже находим.
     */
    File chapterFile(long chapterId) {
        File gz = new File(dir, "chapters/" + chapterId + ".html.gz");
        if (gz.exists()) return gz;
        File plain = new File(dir, "chapters/" + chapterId + ".html");
        return plain.exists() ? plain : gz;
    }

    void writeChapter(long chapterId, String html) throws IOException {
        File tmp = new File(dir, "chapters/" + chapterId + "." + System.nanoTime() + ".tmp");
        try (OutputStream os = new GZIPOutputStream(new FileOutputStream(tmp), 16384)) {
            os.write(html.getBytes(StandardCharsets.UTF_8));
        }
        File gz = new File(dir, "chapters/" + chapterId + ".html.gz");
        if (!tmp.renameTo(gz)) throw new IOException("Не удалось сохранить главу");
        //noinspection ResultOfMethodCallIgnored
        new File(dir, "chapters/" + chapterId + ".html").delete(); // старая несжатая копия, если была
    }

    /** Сжимает главы, сохранённые до версии 1.7. Безопасно прерывать: каждая глава — отдельно. */
    void compressOldChapters() {
        File[] files = new File(dir, "chapters").listFiles((d, n) -> n.endsWith(".html"));
        if (files == null) return;
        for (File f : files) {
            try {
                long id = Long.parseLong(f.getName().substring(0, f.getName().length() - 5));
                writeChapter(id, readText(f));
            } catch (Exception ignored) {
                // глава останется несжатой — читается так же
            }
        }
    }

    File imagesDir() {
        return new File(dir, "img");
    }

    // ---------- сведения о книге ----------

    String title() {
        return meta.optString("title", "Книга " + workId);
    }

    String author() {
        return meta.optString("author", "");
    }

    String fileName() {
        return meta.optString("fileName", "");
    }

    /** content:// (Android 10+) или путь к файлу (Android 7–9), куда записан FB2. */
    String fileLocation() {
        String s = meta.optString("file", "");
        return s.isEmpty() ? null : s;
    }

    int chapterCount() {
        return meta.optInt("chapters", 0);
    }

    int missingCount() {
        return meta.optInt("missing", 0);
    }

    long updatedAt() {
        return meta.optLong("updatedAt", 0);
    }

    String status() {
        return meta.optString("status", "");
    }

    long size() {
        return meta.optLong("size", 0);
    }

    int lastNew() {
        return meta.optInt("lastNew", 0);
    }

    // ---------- цикл ----------

    long seriesId() {
        return meta.optLong("seriesId", 0);
    }

    String seriesName() {
        return meta.optString("seriesName", "");
    }

    int seriesNum() {
        return meta.optInt("seriesNum", 0);
    }

    /** Сведения о цикле уже известны (книги до версии 1.7 их не хранили). */
    boolean seriesChecked() {
        return meta.optBoolean("seriesChecked", false);
    }

    /** Дописывает в meta.json только сведения о цикле, остальное не трогает. */
    void saveSeries(Downloader.Book b) throws Exception {
        File m = new File(dir, "meta.json");
        if (m.exists()) meta = new JSONObject(readText(m)); // свежая копия, чтобы не затереть чужие правки
        putSeries(b);
        writeMeta();
    }

    private void putSeries(Downloader.Book b) throws Exception {
        meta.put("seriesId", b.seriesId);
        meta.put("seriesName", b.seriesName);
        meta.put("seriesNum", b.seriesNum);
        meta.put("seriesChecked", true);
    }

    File coverThumb() {
        return new File(dir, "cover_thumb.jpg");
    }

    void saveInfo(Downloader.Book b, String fileName, String fileLocation, long size) throws Exception {
        meta.put("status", b.status);
        meta.put("size", size);
        meta.put("lastNew", b.newChapters);
        meta.put("title", b.title);
        meta.put("author", b.author);
        meta.put("fileName", fileName);
        meta.put("file", fileLocation == null ? "" : fileLocation);
        int missing = 0;
        for (Downloader.Chapter ch : b.chapters) if (ch.file == null) missing++;
        meta.put("chapters", b.chapters.size());
        meta.put("missing", missing);
        meta.put("updatedAt", System.currentTimeMillis());
        putSeries(b);
        writeMeta();
    }

    private void writeMeta() throws Exception {
        File tmp = new File(dir, "meta." + System.nanoTime() + ".tmp"); // своё имя у каждого писателя
        try (OutputStream os = new FileOutputStream(tmp)) {
            os.write(meta.toString().getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(new File(dir, "meta.json"))) throw new IOException("Не удалось сохранить сведения о книге");
    }

    void delete() {
        deleteRec(dir);
    }

    private static void deleteRec(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteRec(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** Читает текстовый файл; сжатый gzip распознаётся по сигнатуре и распаковывается. */
    static String readText(File f) throws IOException {
        byte[] data;
        try (InputStream in = new FileInputStream(f)) {
            data = new byte[(int) f.length()];
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) off += n;
            if (off < data.length) data = java.util.Arrays.copyOf(data, off);
        }
        if (data.length > 2 && (data[0] & 0xFF) == 0x1F && (data[1] & 0xFF) == 0x8B) {
            try (InputStream gz = new GZIPInputStream(new ByteArrayInputStream(data), 16384)) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream(data.length * 4);
                byte[] buf = new byte[16384];
                int n;
                while ((n = gz.read(buf)) > 0) bos.write(buf, 0, n);
                return new String(bos.toByteArray(), StandardCharsets.UTF_8);
            }
        }
        return new String(data, StandardCharsets.UTF_8);
    }
}
