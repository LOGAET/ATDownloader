package ru.atdl;

import java.io.File;

/** Сколько места книга занимает внутри приложения (без FB2 в «Загрузках»). */
final class StorageStats {

    static final class Usage {
        long text;    // главы (chapters/)
        long images;  // иллюстрации (img/)
        long other;   // обложка для списка, meta.json и прочее служебное

        long total() {
            return text + images + other;
        }

        void add(Usage u) {
            text += u.text;
            images += u.images;
            other += u.other;
        }
    }

    static Usage of(BookStore b) {
        Usage u = new Usage();
        File[] kids = b.dir.listFiles();
        if (kids == null) return u;
        for (File k : kids) {
            if (k.isDirectory() && "chapters".equals(k.getName())) u.text += dirSize(k);
            else if (k.isDirectory() && "img".equals(k.getName())) u.images += dirSize(k);
            else u.other += k.isDirectory() ? dirSize(k) : k.length();
        }
        return u;
    }

    private static long dirSize(File d) {
        long sum = 0;
        File[] kids = d.listFiles();
        if (kids == null) return 0;
        for (File k : kids) sum += k.isDirectory() ? dirSize(k) : k.length();
        return sum;
    }

    private StorageStats() {}
}
