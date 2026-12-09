# AT Загрузчик — скачивание книг с author.today в FB2 (Android)

Простое приложение на чистой Java, без библиотек. Нативного кода нет, поэтому APK работает на arm64-v8a и на любом другом процессоре. Нужен Android 7.0 или новее.

## Как пользоваться
1. **Войти.** Откроется author.today во встроенном браузере. Это WebView на движке Chromium, тот же, что в Chrome. Войдите любым способом и нажмите «Готово». Приложение сохранит куки сайта.
   - Другой вариант — **«Вставить куки»**: вставьте строку `Cookie` из Chrome на ПК (DevTools → Network → любой запрос к author.today → Request Headers → Cookie).
2. Вставьте ссылку на книгу `https://author.today/work/123456` вручную или кнопкой «Из буфера». Можно и так: в Chrome на телефоне нажмите **Поделиться → AT Загрузчик**.
3. Нажмите **«Скачать FB2»**. Файл сохранится в `Загрузки/AuthorToday/Автор - Название.fb2`.

Скачиваются только главы, доступные вашему аккаунту: бесплатные и купленные.

## Как это работает (по схеме AuthorTodayExtractor)
- `GET /reader/{workId}`: из HTML берутся `chapters: [...]` и `userId`.
- `GET /reader/{workId}/chapter?id={chapterId}` с `X-Requested-With: XMLHttpRequest` возвращает JSON с зашифрованным `data.text`. Ключ приходит в заголовке ответа `Reader-Secret`.
- Расшифровка: `key = reverse(secret) + "@_@" + userId`, затем `text[i] ^= key[i % key.length]`.
- HTML глав переводится в FB2, обложка и иллюстрации встраиваются base64.

## Сборка
**Через GitHub (без установки SDK):** загрузите проект в репозиторий. Workflow `.github/workflows/build.yml` соберёт APK, и его можно скачать в Actions → последний запуск → Artifacts.

**Локально:** нужны JDK 17+ и Android SDK (platform 35). Укажите путь к SDK в `local.properties` (`sdk.dir=...`) или через `ANDROID_HOME`.
```
./gradlew assembleRelease
# app/build/outputs/apk/release/app-release.apk  (подписан debug-ключом, ставится сразу)
```
