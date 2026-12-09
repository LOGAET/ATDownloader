package ru.atdl;

import android.content.Context;

import org.json.JSONObject;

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

/**
 * Локальная библиотека: для каждой книги храним уже скачанные главы (расшифрованный HTML),
 * картинки и сведения о сохранённом FB2. Благодаря этому при обновлении качаются только новые главы.
 *
 * files/books/{workId}/meta.json
 * files/books/{workId}/chapters/{chapterId}.html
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

    File chapterFile(long chapterId) {
        return new File(dir, "chapters/" + chapterId + ".html");
    }

    void writeChapter(long chapterId, String html) throws IOException {
        File tmp = new File(dir, "chapters/" + chapterId + ".tmp");
        try (OutputStream os = new FileOutputStream(tmp)) {
            os.write(html.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(chapterFile(chapterId))) throw new IOException("Не удалось сохранить главу");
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
        File tmp = new File(dir, "meta.tmp");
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

    static String readText(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] data = new byte[(int) f.length()];
            int off = 0, n;
            while (off < data.length && (n = in.read(data, off, data.length - off)) > 0) off += n;
            return new String(data, 0, off, StandardCharsets.UTF_8);
        }
    }
}
