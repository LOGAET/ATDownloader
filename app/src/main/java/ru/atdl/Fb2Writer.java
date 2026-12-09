package ru.atdl;

import android.util.Base64;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Собирает FB2 из глав и переводит HTML глав в разметку FB2. */
final class Fb2Writer {

    interface ImageLoader {
        /** Возвращает {contentType, bytes} или null, если не удалось. */
        Downloader.Resp load(String url);
    }

    private final ImageLoader images;
    private final boolean withImages;
    private final Map<String, String> imageIds = new LinkedHashMap<>(); // url -> id
    private final List<String[]> binaries = new ArrayList<>();          // {id, type, base64}

    Fb2Writer(ImageLoader images, boolean withImages) {
        this.images = images;
        this.withImages = withImages;
    }

    String build(Downloader.Book b) {
        StringBuilder sb = new StringBuilder(1 << 20);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append("<FictionBook xmlns=\"http://www.gribuser.ru/xml/fictionbook/2.0\" xmlns:l=\"http://www.w3.org/1999/xlink\">\n");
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
        for (Downloader.Chapter ch : b.chapters) {
            sb.append("<section>\n<title><p>").append(esc(ch.title)).append("</p></title>\n");
            if (ch.html == null) {
                sb.append("<p><emphasis>[Глава недоступна").append(ch.error != null ? ": " + esc(ch.error) : "")
                        .append("]</emphasis></p>\n");
            } else {
                String body = htmlToFb2(ch.html);
                sb.append(body.isEmpty() ? "<empty-line/>" : body);
            }
            sb.append("</section>\n");
        }
        sb.append("</body>\n");

        for (String[] bin : binaries) {
            sb.append("<binary id=\"").append(bin[0]).append("\" content-type=\"").append(bin[1]).append("\">")
                    .append(bin[2]).append("</binary>\n");
        }
        sb.append("</FictionBook>\n");
        return sb.toString();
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

    private String registerImage(String url, String preferredId) {
        String abs = Downloader.absolute(url);
        if (imageIds.containsKey(abs)) return imageIds.get(abs);
        Downloader.Resp r = images.load(abs);
        if (r == null) return null;
        String id = preferredId != null ? preferredId : "img" + (binaries.size() + 1);
        String ext = r.contentType.endsWith("png") ? ".png" : ".jpg";
        id = id + ext;
        binaries.add(new String[]{id, r.contentType, Base64.encodeToString(r.bytes, Base64.NO_WRAP)});
        imageIds.put(abs, id);
        return id;
    }

    // ---------- HTML -> FB2 ----------

    private static final Pattern TAG = Pattern.compile("<(/?)([a-zA-Z][a-zA-Z0-9]*)([^>]*)>|<!--[\\s\\S]*?-->");
    private static final Pattern SRC = Pattern.compile("src\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE);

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
