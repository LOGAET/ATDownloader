package ru.atdl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.net.Uri;

import java.util.ArrayList;
import java.util.List;

/** Меню действий над скачанной книгой — общее для «Моих книг» и экрана «Место на телефоне». */
final class BookActions {

    interface Host {
        /** Запустить загрузку (экран возвращает задание на главный экран). */
        void download(long[] ids, boolean full, String label);

        /** Открыть экран цикла. */
        void openSeries(long seriesId, String name);

        /** Книгу удалили из списка. */
        void onDeleted(BookStore b);
    }

    static void show(Activity a, BookStore b, boolean offerSeries, Host host) {
        List<String> names = new ArrayList<>();
        List<Runnable> acts = new ArrayList<>();
        names.add("Обновить (докачать новые главы)");
        acts.add(() -> host.download(new long[]{b.workId}, false, null));
        names.add("Перекачать полностью");
        acts.add(() -> host.download(new long[]{b.workId}, true, null));
        names.add("Открыть файл");
        acts.add(() -> MainActivity.openFile(a, b.fileLocation()));
        if (offerSeries && b.seriesId() > 0) {
            names.add("Весь цикл «" + b.seriesName() + "»");
            acts.add(() -> host.openSeries(b.seriesId(), b.seriesName()));
        }
        names.add("Открыть на сайте");
        acts.add(() -> {
            // Само приложение тоже умеет открывать такие ссылки — исключаем его из выбора
            Intent view = new Intent(Intent.ACTION_VIEW, Uri.parse(Downloader.BASE + "/work/" + b.workId));
            Intent chooser = Intent.createChooser(view, "Открыть в браузере");
            chooser.putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, new ComponentName[]{
                    new ComponentName(a, MainActivity.class)});
            try {
                a.startActivity(chooser);
            } catch (Exception ignored) {
            }
        });
        names.add("Удалить из списка");
        acts.add(() -> confirmDelete(a, b, host));
        new AlertDialog.Builder(a)
                .setTitle(b.title())
                .setItems(names.toArray(new String[0]), (d, which) -> acts.get(which).run())
                .show();
    }

    static void confirmDelete(Activity a, BookStore b, Host host) {
        new AlertDialog.Builder(a)
                .setMessage("Удалить «" + b.title() + "» из списка? Сохранённые главы будут удалены, сам FB2 в Загрузках останется.")
                .setPositiveButton("Удалить", (d, w) -> {
                    b.delete();
                    host.onDeleted(b);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private BookActions() {}
}
