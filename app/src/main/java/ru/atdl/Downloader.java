package ru.atdl;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/**
 * Загрузка книги с author.today через веб-читалку, по той же схеме, что AuthorTodayExtractor:
 *  1) /reader/{workId}           — HTML, в нём список глав (chapters: [...]) и userId;
 *  2) /reader/{workId}/chapter?id={chapterId} — JSON с зашифрованным текстом главы,
 *     ключ приходит в заголовке ответа Reader-Secret;
 *  3) расшифровка: key = reverse(secret) + "@_@" + userId; text[i] ^= key[i % key.length].
 * Доступны только главы, которые открыты вашему аккаунту (бесплатные или купленные).
 */
final class Downloader {

    static final String BASE = "https://author.today";

    interface Listener {
        void onProgress(int done, int total, String message);
    }

    static final class Chapter {
        long id;
        String title;
        String html;      // расшифрованный HTML главы, пока он в памяти
        File file;        // сохранённая глава (null — глава недоступна)
        String error;
    }

    static final class Book {
        long workId;
        String title = "";
        String author = "";
        String annotation = "";
        String coverUrl;
        String coverThumbUrl;  // маленькая обложка для списка книг
        String status = "";    // «Завершена» / «В процессе» / «Заморожена»
        String userId = "";
        long seriesId;         // цикл, в который входит книга (0 — не входит)
        String seriesName = "";
        int seriesNum;         // номер книги в цикле (0 — не указан)
        int newChapters;  // сколько глав скачано в этот раз
        final List<Chapter> chapters = new ArrayList<>();
    }

    private final String cookie;
    private final String userAgent;
    private volatile boolean cancelled;

    Downloader(String cookie, String userAgent) {
        this.cookie = cookie == null ? "" : cookie;
        this.userAgent = userAgent;
    }

    void cancel() {
        cancelled = true;
    }

    /** Книга цикла на странице /work/series/{id}. */
    static final class SeriesEntry {
        int num;          // номер в цикле
        long workId;
        boolean audiobook;
        String title = "";
        String author = "";
        String coverUrl;
    }

    static final class Series {
        long id;
        String name = "";
        final List<SeriesEntry> books = new ArrayList<>();      // текстовые книги по порядку
        final List<SeriesEntry> audiobooks = new ArrayList<>(); // аудиокниги — их не качаем
    }

    /** Ошибка связи (нет интернета, таймаут, обрыв), а не ответ сайта. */
    static boolean isNetworkError(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof java.net.UnknownHostException || t instanceof java.net.SocketException
                    || t instanceof java.io.InterruptedIOException || t instanceof javax.net.ssl.SSLException
                    || t instanceof java.io.EOFException) return true;
            if (t.getCause() == t) break;
        }
        return false;
    }

    /** Понятный текст ошибки для экрана. */
    static String describe(Throwable e) {
        if (isNetworkError(e)) return "Нет связи с author.today. Проверьте интернет.";
        if (e instanceof OutOfMemoryError) return "Не хватило памяти.";
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    /** Номер цикла из ссылки author.today/work/series/123 (иначе -1). */
    static long parseSeriesId(String input) {
        if (input == null) return -1;
        Matcher m = Pattern.compile("work/series/(\\d+)").matcher(input);
        return m.find() ? Long.parseLong(m.group(1)) : -1;
    }

    static long parseWorkId(String input) {
        if (input == null) return -1;
        if (parseSeriesId(input) > 0) return -1; // ссылка на цикл, а не на книгу
        Matcher m = Pattern.compile("(?:work|reader|audiobook)/(\\d+)").matcher(input);
        if (m.find()) return Long.parseLong(m.group(1));
        m = Pattern.compile("^\\s*(\\d+)\\s*$").matcher(input);
        if (m.find()) return Long.parseLong(m.group(1));
        return -1;
    }

    /** Ищет первую ссылку в тексте (Chrome при «Поделиться» присылает «Название https://...»). */
    static String extractUrl(String text) {
        if (text == null) return "";
        Matcher m = Pattern.compile("https?://\\S+").matcher(text);
        return m.find() ? m.group() : text.trim();
    }

    /**
     * Загружает книгу. Главы, уже лежащие в store, повторно не качаются (если не full):
     * так работает дозагрузка новых глав.
     */
    Book download(long workId, BookStore store, boolean full, Listener l) throws Exception {
        if (workId <= 0) throw new IOException("Не удалось найти номер книги в ссылке. Нужна ссылка вида https://author.today/work/123456");

        Book book = new Book();
        book.workId = workId;

        l.onProgress(0, 0, "Загружаю страницу книги…");
        String workHtml = get(BASE + "/work/" + workId, null, false).body;
        parseMeta(workHtml, book);

        l.onProgress(0, 0, "Загружаю читалку…");
        String readerHtml = get(BASE + "/reader/" + workId, BASE + "/work/" + workId, false).body;
        book.userId = findUserId(readerHtml);
        if (book.userId.isEmpty()) book.userId = findUserId(workHtml);

        JSONArray chapters = findChapters(readerHtml);
        if (chapters == null || chapters.length() == 0) {
            throw new IOException("Не нашёл список глав. Возможно, книга недоступна аккаунту или сайт изменил вёрстку.");
        }
        if (book.title.isEmpty()) {
            book.title = firstGroup(readerHtml, "<title>([^<]+)</title>");
        }

        int total = chapters.length();
        List<Chapter> toLoad = new ArrayList<>();
        for (int i = 0; i < total; i++) {
            JSONObject c = chapters.getJSONObject(i);
            Chapter ch = new Chapter();
            ch.id = c.getLong("id");
            ch.title = c.optString("title", "");
            if (ch.title.isEmpty() || "null".equals(ch.title)) ch.title = "Глава " + (i + 1);
            File f = store.chapterFile(ch.id);
            if (!full && f.exists()) ch.file = f;
            else toLoad.add(ch);
            book.chapters.add(ch);
        }
        l.onProgress(0, toLoad.size(), "Глав всего: " + total + ", уже скачано: " + (total - toLoad.size())
                + ", качаю: " + toLoad.size());

        for (int i = 0; i < toLoad.size(); i++) {
            if (cancelled) throw new IOException("Отменено");
            Chapter ch = toLoad.get(i);
            l.onProgress(i, toLoad.size(), "Глава " + (book.chapters.indexOf(ch) + 1) + "/" + total + ": " + ch.title);
            try {
                loadChapter(book, ch);
                if (ch.html != null) {
                    store.writeChapter(ch.id, ch.html);
                    ch.file = store.chapterFile(ch.id);
                    ch.html = null;
                    book.newChapters++;
                }
            } catch (Exception e) {
                // Пропала связь — останавливаемся, а не собираем книгу с дырами.
                // Скачанные главы уже сохранены: следующий запуск продолжит с этого места.
                if (isNetworkError(e)) throw e;
                ch.error = e.getMessage();
                ch.html = null;
            }
            Thread.sleep(350); // не долбим сайт
        }
        l.onProgress(toLoad.size(), toLoad.size(), toLoad.isEmpty() ? "Новых глав нет" : "Главы загружены");
        return book;
    }

    /** Только сведения о книге (название, автор, цикл) — без глав. */
    Book info(long workId) throws Exception {
        Book book = new Book();
        book.workId = workId;
        parseMeta(get(BASE + "/work/" + workId, null, false).body, book);
        return book;
    }

    /**
     * Список книг цикла. На странице цикла не больше 30 книг, дальше ?page=2, ?page=3…
     * Проходим страницы, пока есть ссылка на следующую.
     */
    Series series(long seriesId, Listener l) throws Exception {
        Series s = new Series();
        s.id = seriesId;
        java.util.Set<Long> seen = new java.util.HashSet<>();
        for (int page = 1; page <= 100; page++) {
            if (cancelled) throw new IOException("Отменено");
            if (l != null) l.onProgress(0, 0, page == 1 ? "Получаю список книг цикла…" : "Список книг цикла, страница " + page + "…");
            String url = BASE + "/work/series/" + seriesId + (page > 1 ? "?page=" + page : "");
            String html = get(url, page > 1 ? BASE + "/work/series/" + seriesId : null, false).body;
            if (page == 1) s.name = parseSeriesName(html);
            int added = 0;
            for (SeriesEntry e : parseSeriesPage(html)) {
                if (!seen.add(e.workId)) continue;
                (e.audiobook ? s.audiobooks : s.books).add(e);
                added++;
            }
            if (added == 0 || !html.contains("/work/series/" + seriesId + "?page=" + (page + 1) + "\"")) break;
            Thread.sleep(300);
        }
        if (s.books.isEmpty() && s.audiobooks.isEmpty()) {
            throw new IOException("Не нашёл книг на странице цикла. Возможно, цикл скрыт или сайт изменил вёрстку.");
        }
        return s;
    }

    static String parseSeriesName(String html) {
        String h = Fb2Writer.htmlToPlain(firstGroup(html, "<h1[^>]*>([\\s\\S]*?)</h1>")).replaceAll("\\s+", " ").trim();
        Matcher m = Pattern.compile("^Цикл\\s*«(.*)»$").matcher(h);
        if (m.find()) h = m.group(1).trim();
        return h;
    }

    /**
     * Книги со страницы цикла. Разметка для телефона и для компьютера разная, общее у них —
     * плашка с номером (label-row-index) и сразу за ней ссылка на книгу или аудиокнигу.
     */
    static List<SeriesEntry> parseSeriesPage(String html) {
        List<SeriesEntry> list = new ArrayList<>();
        Matcher m = Pattern.compile("label-row-index\">\\s*(\\d+)\\s*</span>(?:\\s|&nbsp;)*<a[^>]+href=\"/(work|audiobook)/(\\d+)\"[^>]*>([\\s\\S]*?)</a>").matcher(html);
        int prevEnd = 0;
        List<int[]> spans = new ArrayList<>();
        while (m.find()) {
            SeriesEntry e = new SeriesEntry();
            e.num = Integer.parseInt(m.group(1));
            e.audiobook = "audiobook".equals(m.group(2));
            e.workId = Long.parseLong(m.group(3));
            e.title = Fb2Writer.htmlToPlain(m.group(4)).replaceAll("\\s+", " ").trim();
            // Обложка — последняя картинка между предыдущей книгой и этой
            Matcher im = Pattern.compile("<img[^>]+src=\"([^\"]+)\"").matcher(html.substring(prevEnd, m.start()));
            String cover = null;
            while (im.find()) cover = im.group(1);
            if (cover != null) e.coverUrl = absolute(Fb2Writer.decodeEntities(cover));
            spans.add(new int[]{m.end()});
            prevEnd = m.end();
            list.add(e);
        }
        // Автор — первый блок book-author / work-author после ссылки на книгу
        for (int i = 0; i < list.size(); i++) {
            int from = spans.get(i)[0];
            int to = i + 1 < spans.size() ? spans.get(i + 1)[0] : html.length();
            String chunk = html.substring(from, Math.min(to, from + 4000));
            String a = firstGroup(chunk, "class=\"(?:book|work)-author[^\"]*\"[^>]*>([\\s\\S]*?)</div>");
            list.get(i).author = Fb2Writer.htmlToPlain(a).replaceAll("\\s+", " ").trim();
        }
        return list;
    }

    private void loadChapter(Book book, Chapter ch) throws Exception {
        String url = BASE + "/reader/" + book.workId + "/chapter?id=" + ch.id + "&_=" + System.currentTimeMillis();
        Resp r = get(url, BASE + "/reader/" + book.workId + "/" + ch.id, true);
        JSONObject json = new JSONObject(r.body);
        if (!json.optBoolean("isSuccessful", false)) {
            String msg = "Глава недоступна";
            JSONArray msgs = json.optJSONArray("messages");
            if (msgs != null && msgs.length() > 0) msg = msgs.optString(0, msg);
            ch.error = msg;
            return;
        }
        JSONObject data = json.getJSONObject("data");
        String encrypted = data.optString("text", "");
        String secret = r.readerSecret;
        if (secret == null || secret.isEmpty()) {
            // На всякий случай: в некоторых версиях ключ лежит прямо в JSON
            secret = data.optString("key", "");
        }
        if (secret.isEmpty()) throw new IOException("Нет ключа Reader-Secret в ответе");
        ch.html = decrypt(encrypted, secret, book.userId);
    }

    static String decrypt(String text, String secret, String userId) {
        String key = new StringBuilder(secret).reverse() + "@_@" + (userId == null ? "" : userId);
        int kl = key.length();
        StringBuilder sb = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            sb.append((char) (text.charAt(i) ^ key.charAt(i % kl)));
        }
        return sb.toString();
    }

    // ---------- разбор HTML ----------

    /** Разбирает страницу /work/{id}; поддерживает и мобильную, и десктопную вёрстку. */
    static void parseMeta(String html, Book b) {
        String t = firstGroup(html, "<h1[^>]*class=\"[^\"]*(?:card-title|book-title)[^\"]*\"[^>]*>([\\s\\S]*?)</h1>");
        if (t.isEmpty()) t = metaContent(html, "og:title");
        if (t.isEmpty()) t = firstGroup(html, "\"workTitle\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");
        b.title = Fb2Writer.htmlToPlain(t).replaceAll("\\s+", " ").trim();

        // Авторы: <span itemprop="author"><meta content="Имя" itemprop="name">…
        List<String> authors = new ArrayList<>();
        Matcher am = Pattern.compile("itemprop=\"author\"[^>]*>\\s*<meta\\s+content=\"([^\"]+)\"", Pattern.CASE_INSENSITIVE).matcher(html);
        while (am.find()) {
            String name = Fb2Writer.decodeEntities(am.group(1)).trim();
            if (!name.isEmpty() && !authors.contains(name)) authors.add(name);
        }
        if (authors.isEmpty()) {
            String a = firstGroup(html, "<div[^>]*class=\"[^\"]*(?:book-authors|card-author)[^\"]*\"[^>]*>([\\s\\S]*?)</div>");
            a = Fb2Writer.htmlToPlain(a).replaceAll("\\s+", " ").trim();
            if (!a.isEmpty()) authors.add(a);
        }
        b.author = String.join(", ", authors);

        String ann = firstGroup(html, "<div[^>]*class=\"[^\"]*(?:card-description|annotation)[^\"]*\"[^>]*>([\\s\\S]*?)</div>");
        if (ann.isEmpty()) ann = metaContent(html, "og:description");
        b.annotation = Fb2Writer.htmlToPlain(ann.replaceAll("(?i)<br\\s*/?>|</p>", "\n"))
                .replaceAll("[ \\t\\u00A0]+", " ").replaceAll("\\s*\n\\s*", "\n").trim();

        // Обложка: в мобильной вёрстке — coverUrl в параметрах кнопки покупки (маленькая, с ?width=…)
        String cover = Fb2Writer.decodeEntities(firstGroup(html, "\"coverUrl\"\\s*:\\s*\"([^\"]+)\""));
        if (cover.isEmpty()) cover = metaContent(html, "og:image");
        if (cover.isEmpty()) cover = firstGroup(html, "<img[^>]+class=\"[^\"]*cover-image[^\"]*\"[^>]+src=\"([^\"]+)\"");
        if (!cover.isEmpty()) {
            cover = absolute(cover);
            b.coverThumbUrl = cover;
            int q = cover.indexOf('?');
            b.coverUrl = q > 0 ? cover.substring(0, q) : cover; // полный размер — для FB2
        }

        // Статус: <label class="label label-success">…весь текст</label> / «в процессе»
        String label = firstGroup(html, "<label class=\"label label-[a-z]+\">([\\s\\S]{0,400}?)</label>");
        String st = Fb2Writer.htmlToPlain(label).replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
        if (html.contains("\"freezed\":true") || st.contains("заморож")) b.status = "Заморожена";
        else if (st.contains("весь текст") || st.contains("заверш")) b.status = "Завершена";
        else if (st.contains("в процессе")) b.status = "В процессе";
        else b.status = "";

        // Цикл: <span>Цикл: </span><a href="/work/series/1">Название</a><span>&nbsp;#2</span>
        Matcher sm = Pattern.compile("Цикл:\\s*</span>\\s*<a[^>]+href=\"/work/series/(\\d+)\"[^>]*>([\\s\\S]*?)</a>(?:\\s*<span>(?:\\s|&nbsp;)*#(\\d+))?").matcher(html);
        if (sm.find()) {
            b.seriesId = Long.parseLong(sm.group(1));
            b.seriesName = Fb2Writer.htmlToPlain(sm.group(2)).replaceAll("\\s+", " ").trim();
            b.seriesNum = sm.group(3) != null ? Integer.parseInt(sm.group(3)) : 0;
        }
    }

    private static String metaContent(String html, String prop) {
        String v = firstGroup(html, "<meta[^>]+property=\"" + Pattern.quote(prop) + "\"[^>]+content=\"([^\"]*)\"");
        if (v.isEmpty()) v = firstGroup(html, "<meta[^>]+content=\"([^\"]*)\"[^>]+property=\"" + Pattern.quote(prop) + "\"");
        return v;
    }

    private static String findUserId(String html) {
        String[] patterns = {
                "userId\\s*:\\s*['\"]?(\\d+)",
                "\"userId\"\\s*:\\s*(\\d+)",
                "data-user-id=\"(\\d+)\"",
                "app\\.user\\s*=\\s*\\{[^}]*?\\bid\\s*:\\s*(\\d+)",
        };
        for (String p : patterns) {
            String v = firstGroup(html, p);
            if (!v.isEmpty() && !"0".equals(v)) return v;
        }
        return "";
    }

    /** Находит в HTML читалки массив "chapters: [...]" и разбирает его как JSON. */
    static JSONArray findChapters(String html) {
        Matcher m = Pattern.compile("chapters\"?\\s*:\\s*\\[").matcher(html);
        while (m.find()) {
            int start = m.end() - 1;
            int end = matchBracket(html, start);
            if (end < 0) continue;
            try {
                JSONArray arr = new JSONArray(html.substring(start, end + 1));
                if (arr.length() > 0 && arr.optJSONObject(0) != null && arr.getJSONObject(0).has("id")) {
                    return arr;
                }
            } catch (Exception ignored) {
            }
        }
        return null;
    }

    private static int matchBracket(String s, int open) {
        int depth = 0;
        boolean inStr = false;
        char quote = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (inStr) {
                if (c == '\\') i++;
                else if (c == quote) inStr = false;
            } else if (c == '"' || c == '\'') {
                inStr = true;
                quote = c;
            } else if (c == '[' || c == '{') {
                depth++;
            } else if (c == ']' || c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    static String firstGroup(String s, String regex) {
        Matcher m = Pattern.compile(regex, Pattern.CASE_INSENSITIVE).matcher(s);
        return m.find() ? m.group(1) : "";
    }

    static String absolute(String url) {
        if (url.startsWith("//")) return "https:" + url;
        if (url.startsWith("/")) return BASE + url;
        return url;
    }

    // ---------- HTTP ----------

    static final class Resp {
        int code;
        String body;
        byte[] bytes;
        String contentType;
        String readerSecret;
    }

    Resp get(String url, String referer, boolean xhr) throws IOException {
        Resp r = request(url, referer, xhr);
        r.body = new String(r.bytes, StandardCharsets.UTF_8);
        if (r.code == 401 || r.code == 403) {
            throw new IOException("Доступ запрещён (" + r.code + "). Войдите в аккаунт заново.");
        }
        if (r.code >= 400) throw new IOException("HTTP " + r.code + " для " + url);
        return r;
    }

    private static final int MAX_IMAGE_SIDE = 1600;
    private static final int MAX_IMAGE_DOWNLOAD = 20 * 1024 * 1024;

    /**
     * Скачивает картинку и приводит её к JPEG/PNG (FB2 понимает только их).
     * Большие картинки уменьшаются до 1600px по большей стороне, чтобы не кончалась память
     * и книга не раздувалась.
     */
    Resp image(String url) throws IOException {
        Resp r;
        if (url.startsWith("data:")) {
            int comma = url.indexOf(',');
            if (comma < 0 || !url.substring(0, comma).contains("base64")) throw new IOException("data-URI без base64");
            r = new Resp();
            r.bytes = android.util.Base64.decode(url.substring(comma + 1), android.util.Base64.DEFAULT);
            r.contentType = url.substring(5, comma).split(";")[0];
        } else {
            if (!url.startsWith("http")) throw new IOException("Странный адрес картинки");
            r = request(url, BASE + "/", false);
            if (r.code >= 400) throw new IOException("HTTP " + r.code);
        }
        if (r.bytes.length == 0) throw new IOException("Пустой ответ");

        String ct = r.contentType == null ? "" : r.contentType.toLowerCase();
        boolean jpeg = isJpeg(r.bytes);
        boolean png = isPng(r.bytes);
        if (!jpeg && !png && ct.contains("text")) throw new IOException("Вместо картинки пришла страница");

        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(r.bytes, 0, r.bytes.length, bounds);
        int w = bounds.outWidth, h = bounds.outHeight;
        if (w <= 0 || h <= 0) throw new IOException("Не удалось прочитать картинку");

        boolean small = Math.max(w, h) <= MAX_IMAGE_SIDE && r.bytes.length <= 700 * 1024;
        if ((jpeg || png) && small) {
            r.contentType = jpeg ? "image/jpeg" : "image/png";
            return r;
        }

        // Перекодируем: уменьшаем через inSampleSize (декодирует сразу в меньшем размере — экономит память)
        int sample = 1;
        while (Math.max(w, h) / (sample * 2) >= MAX_IMAGE_SIDE) sample *= 2;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inSampleSize = sample;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        Bitmap bmp = BitmapFactory.decodeByteArray(r.bytes, 0, r.bytes.length, o);
        r.bytes = null;
        if (bmp == null) throw new IOException("Не удалось декодировать картинку");
        try {
            int bw = bmp.getWidth(), bh = bmp.getHeight();
            if (Math.max(bw, bh) > MAX_IMAGE_SIDE) {
                float k = (float) MAX_IMAGE_SIDE / Math.max(bw, bh);
                Bitmap scaled = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(bw * k)), Math.max(1, Math.round(bh * k)), true);
                if (scaled != bmp) {
                    bmp.recycle();
                    bmp = scaled;
                }
            }
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            bmp.compress(Bitmap.CompressFormat.JPEG, 85, bos);
            r.bytes = bos.toByteArray();
            r.contentType = "image/jpeg";
            return r;
        } finally {
            bmp.recycle();
        }
    }

    private static boolean isJpeg(byte[] b) {
        return b.length > 2 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8;
    }

    private static boolean isPng(byte[] b) {
        return b.length > 4 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
    }

    private Resp request(String url, String referer, boolean xhr) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(20000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", userAgent);
        c.setRequestProperty("Accept-Language", "ru-RU,ru;q=0.9,en;q=0.5");
        c.setRequestProperty("Accept-Encoding", "gzip");
        if (url.startsWith(BASE) && !cookie.isEmpty()) c.setRequestProperty("Cookie", cookie);
        if (referer != null) c.setRequestProperty("Referer", referer);
        if (xhr) {
            c.setRequestProperty("X-Requested-With", "XMLHttpRequest");
            c.setRequestProperty("Accept", "application/json, text/javascript, */*; q=0.01");
        } else {
            c.setRequestProperty("Accept", "text/html,application/xhtml+xml,image/avif,image/webp,*/*;q=0.8");
        }
        try {
            Resp r = new Resp();
            r.code = c.getResponseCode();
            r.contentType = c.getContentType();
            r.readerSecret = c.getHeaderField("Reader-Secret");
            InputStream in = r.code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in != null && "gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
            r.bytes = in == null ? new byte[0] : readAll(in, MAX_IMAGE_DOWNLOAD);
            return r;
        } finally {
            c.disconnect();
        }
    }

    private static byte[] readAll(InputStream in, int limit) throws IOException {
        try (InputStream is = in) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > limit) throw new IOException("Слишком большой ответ");
            }
            return bos.toByteArray();
        }
    }
}
