package ru.atdl;

import android.util.Base64;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.Writer;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Собирает FB2 из глав и переводит HTML глав в разметку FB2. */
final class Fb2Writer {

    interface ImageLoader {
        /** Возвращает картинку (contentType + bytes) или null, если не удалось. */
        Downloader.Resp load(String url);
    }

    interface Progress {
        void onImage(int count);
    }

    private final ImageLoader images;
    private final boolean withImages;
    private final File cacheDir;
    private final Progress progress;
    private final Map<String, String> imageIds = new HashMap<>();   // url -> id (null = не удалось)
    private final List<String[]> binaries = new ArrayList<>();       // {id, type, path}
    private int imageFailures;

    Fb2Writer(ImageLoader images, boolean withImages, File cacheDir, Progress progress) {
        this.images = images;
        this.withImages = withImages;
        this.cacheDir = cacheDir;
        this.progress = progress;
    }

    /** Пишет FB2 прямо в поток: книга не держится в памяти целиком, картинки лежат во временных файлах. */
    void write(Downloader.Book b, Writer w) throws IOException {
            w.write("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            w.write("<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">\n");
            StringBuilder sb = new StringBuilder();
            sb.append("<description>\n<title-info>\n<genre>prose</genre>\n");
            appendAuthor(sb, b.author);
            sb.append("<book-title>").append(esc(b.title.isEmpty() ? "Книга " + b.workId : b.title)).append("</book-title>\n");
            if (!b.annotation.isEmpty()) {
                sb.append("<annotation>");
                for (String line : b.annotation.split("\n")) {
                    if (!line.trim().isEmpty()) sb.append("<p>").append(esc(line.trim())).append("</p>");
                }
                sb.append("</annotation>\n");
            }
            String coverId = null;
            if (b.coverUrl != null && withImages) coverId = registerImage(b.coverUrl, "cover");
            if (coverId != null) {
                sb.append("<coverpage><image l:href=\"#").append(coverId).append("\"/></coverpage>\n");
            }
            sb.append("<lang>ru</lang>\n</title-info>\n");
            sb.append("<document-info>\n<author><nickname>AT Загрузчик</nickname></author>\n");
            sb.append("<program-used>AT Загрузчик</program-used>\n");
            sb.append("<date>").append(new SimpleDateFormat("yyyy-MM-dd", Locale.US).format(new Date())).append("</date>\n");
            sb.append("<src-url>").append(esc(Downloader.BASE + "/work/" + b.workId)).append("</src-url>\n");
            sb.append("<id>author.today-").append(b.workId).append("</id>\n<version>1.0</version>\n");
            sb.append("</document-info>\n</description>\n");
            sb.append("<body>\n<title><p>").append(esc(b.author)).append("</p><p>").append(esc(b.title)).append("</p></title>\n");
            w.write(sb.toString());

            for (Downloader.Chapter ch : b.chapters) {
                w.write("<section>\n<title><p>" + esc(ch.title) + "</p></title>\n");
                String html = ch.html;
                if (html == null && ch.file != null && ch.file.exists()) html = BookStore.readText(ch.file);
                if (html == null) {
                    w.write("<p><emphasis>[Глава недоступна" + (ch.error != null ? ": " + esc(ch.error) : "") + "]</emphasis></p>\n");
                } else {
                    String body = htmlToFb2(html);
                    w.write(body.isEmpty() ? "<empty-line/>" : body);
                }
                w.write("</section>\n");
            }
            w.write("</body>\n");

            for (String[] bin : binaries) {
                w.write("<binary id=\"" + bin[0] + "\" content-type=\"" + bin[1] + "\">");
                writeBase64(new File(bin[2]), w);
                w.write("</binary>\n");
            }
            w.write("</FictionBook>\n");
            w.flush();
    }

    private static void writeBase64(File f, Writer w) throws IOException {
        byte[] buf = new byte[3 * 16384]; // кратно 3, чтобы куски склеивались без '='
        try (InputStream in = new FileInputStream(f)) {
            int n;
            while ((n = readFully(in, buf)) > 0) {
                w.write(Base64.encodeToString(buf, 0, n, Base64.NO_WRAP));
            }
        }
    }

    private static int readFully(InputStream in, byte[] buf) throws IOException {
        int total = 0;
        while (total < buf.length) {
            int n = in.read(buf, total, buf.length - total);
            if (n < 0) break;
            total += n;
        }
        return total;
    }

    int imageCount() {
        return binaries.size();
    }

    int imageFailures() {
        return imageFailures;
    }

    private static void appendAuthor(StringBuilder sb, String author) {
        String a = author == null ? "" : author.split(",")[0].trim();
        sb.append("<author>");
        if (a.isEmpty()) {
            sb.append("<nickname>Неизвестный автор</nickname>");
        } else {
            String[] parts = a.split("\\s+");
            if (parts.length >= 2) {
                sb.append("<first-name>").append(esc(parts[0])).append("</first-name>");
                sb.append("<last-name>").append(esc(a.substring(parts[0].length()).trim())).append("</last-name>");
            } else {
                sb.append("<nickname>").append(esc(a)).append("</nickname>");
            }
        }
        sb.append("</author>\n");
    }

    private String registerImage(String rawUrl, String preferredId) {
        String url = decodeEntities(rawUrl).trim();
        if (url.isEmpty()) return null;
        if (!url.startsWith("data:")) url = Downloader.absolute(url);
        if (imageIds.containsKey(url)) return imageIds.get(url);
        String id = null;
        String base = (preferredId != null ? preferredId : "img" + (binaries.size() + 1));
        try {
            // Картинки кэшируются в папке книги: при дозагрузке глав старые не качаются заново
            String key = "i" + Integer.toHexString(url.hashCode()) + "_" + url.length();
            File jpg = new File(cacheDir, key + ".jpg");
            File png = new File(cacheDir, key + ".png");
            if (jpg.exists() || png.exists()) {
                boolean isPng = png.exists();
                id = base + (isPng ? ".png" : ".jpg");
                binaries.add(new String[]{id, isPng ? "image/png" : "image/jpeg", (isPng ? png : jpg).getAbsolutePath()});
            } else if (imageFailures < 15 || !binaries.isEmpty()) {
                // После множества ошибок подряд картинки больше не пробуем — книга важнее
                Downloader.Resp r = images.load(url);
                if (r != null && r.bytes != null && r.bytes.length > 0) {
                    boolean isPng = r.contentType.endsWith("png");
                    id = base + (isPng ? ".png" : ".jpg");
                    File f = isPng ? png : jpg;
                    File tmp = new File(cacheDir, key + ".tmp");
                    try (OutputStream os = new FileOutputStream(tmp)) {
                        os.write(r.bytes);
                    }
                    if (!tmp.renameTo(f)) throw new IOException("Не удалось сохранить картинку");
                    binaries.add(new String[]{id, r.contentType, f.getAbsolutePath()});
                    if (progress != null) progress.onImage(binaries.size());
                } else {
                    imageFailures++;
                }
            }
        } catch (Throwable t) { // в т.ч. OutOfMemoryError на огромной картинке
            imageFailures++;
            id = null;
        }
        imageIds.put(url, id);
        return id;
    }

    // ---------- HTML -> FB2 ----------

    private static final Pattern TAG = Pattern.compile("<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*)>|<!--[\\s\\S]*?-->");
    private static final Pattern SRC = Pattern.compile("(?:data-src|data-original|src)\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);

    private static String inlineFb2(String tag) {
        switch (tag) {
            case "b": case "strong": return "strong";
            case "i": case "em": return "emphasis";
            case "s": case "strike": case "del": return "strikethrough";
            case "sup": return "sup";
            case "sub": return "sub";
            default: return null;
        }
    }

    private StringBuilder out;
    private StringBuilder para;
    private boolean paraHasText;
    private boolean inHeading;
    private final List<String> open = new ArrayList<>();

    String htmlToFb2(String html) {
        out = new StringBuilder(html.length() + 256);
        para = new StringBuilder();
        paraHasText = false;
        inHeading = false;
        open.clear();

        Matcher m = TAG.matcher(html);
        int pos = 0;
        while (m.find()) {
            text(html.substring(pos, m.start()));
            pos = m.end();
            if (m.group(2) == null) continue; // комментарий
            boolean closing = !m.group(1).isEmpty();
            String tag = m.group(2).toLowerCase(Locale.ROOT);
            String attrs = m.group(3);
            String inl = inlineFb2(tag);
            if (inl != null) {
                if (closing) closeInline(inl);
                else {
                    open.add(inl);
                    para.append('<').append(inl).append('>');
                }
                continue;
            }
            switch (tag) {
                case "p": case "div": case "li": case "blockquote": case "tr": case "ul": case "ol": case "table":
                    flush();
                    break;
                case "br":
                    flush();
                    break;
                case "h1": case "h2": case "h3": case "h4": case "h5": case "h6":
                    flush();
                    inHeading = !closing;
                    break;
                case "hr":
                    flush();
                    out.append("<empty-line/>\n");
                    break;
                case "img":
                    if (!closing && withImages) {
                        Matcher s = SRC.matcher(attrs);
                        if (s.find()) {
                            String id = registerImage(s.group(1), null);
                            if (id != null) {
                                flush();
                                out.append("<image l:href=\"#").append(id).append("\"/>\n");
                            }
                        }
                    }
                    break;
                default:
                    break; // span, a, font и прочее — просто текст
            }
        }
        text(html.substring(pos));
        flush();
        open.clear();
        return out.toString();
    }

    private void text(String raw) {
        if (raw.isEmpty()) return;
        String t = decodeEntities(raw).replaceAll("[\\r\\n\\t]+", " ");
        if (!t.trim().isEmpty()) paraHasText = true;
        para.append(esc(t));
    }

    private void closeInline(String inl) {
        int idx = open.lastIndexOf(inl);
        if (idx < 0) return;
        for (int i = open.size() - 1; i >= idx; i--) para.append("</").append(open.get(i)).append('>');
        open.remove(idx);
        for (int i = idx; i < open.size(); i++) para.append('<').append(open.get(i)).append('>');
    }

    private void flush() {
        for (int i = open.size() - 1; i >= 0; i--) para.append("</").append(open.get(i)).append('>');
        if (paraHasText) {
            String p = para.toString().trim();
            String el = inHeading ? "subtitle" : "p";
            out.append('<').append(el).append('>').append(p).append("</").append(el).append(">\n");
        }
        para.setLength(0);
        paraHasText = false;
        for (String o : open) para.append('<').append(o).append('>');
    }

    // ---------- утилиты ----------

    static String htmlToPlain(String html) {
        if (html == null) return "";
        return decodeEntities(html.replaceAll("<[^>]+>", ""));
    }

    private static final Pattern ENTITY = Pattern.compile("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z]+);");

    static String decodeEntities(String s) {
        if (s.indexOf('&') < 0) return s;
        Matcher m = ENTITY.matcher(s);
        StringBuilder sb = new StringBuilder(s.length());
        int pos = 0;
        while (m.find()) {
            sb.append(s, pos, m.start());
            String e = m.group(1);
            String rep;
            try {
                if (e.startsWith("#x") || e.startsWith("#X")) rep = new String(Character.toChars(Integer.parseInt(e.substring(2), 16)));
                else if (e.startsWith("#")) rep = new String(Character.toChars(Integer.parseInt(e.substring(1))));
                else rep = named(e);
            } catch (Exception ex) {
                rep = null;
            }
            sb.append(rep != null ? rep : m.group());
            pos = m.end();
        }
        sb.append(s.substring(pos));
        return sb.toString();
    }

    private static String named(String e) {
        switch (e) {
            case "amp": return "&";
            case "lt": return "<";
            case "gt": return ">";
            case "quot": return "\"";
            case "apos": return "'";
            case "nbsp": return "\u00A0";
            case "mdash": return "—";
            case "ndash": return "–";
            case "laquo": return "«";
            case "raquo": return "»";
            case "hellip": return "…";
            case "bdquo": return "„";
            case "ldquo": return "“";
            case "rdquo": return "”";
            case "lsquo": return "‘";
            case "rsquo": return "’";
            case "copy": return "©";
            case "shy": return "";
            default: return null;
        }
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': sb.append("&amp;"); break;
                case '<': sb.append("&lt;"); break;
                case '>': sb.append("&gt;"); break;
                case '"': sb.append("&quot;"); break;
                default:
                    // выбрасываем управляющие символы, недопустимые в XML
                    if (c >= 0x20 || c == '\n' || c == '\t' || c == '\r') sb.append(c);
            }
        }
        return sb.toString();
    }
}
