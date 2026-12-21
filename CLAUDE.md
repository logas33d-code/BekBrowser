# BekBrowser — заметки проекта

Браузер для Android TV под пульт, со встроенным блокировщиком рекламы. Личный проект Бека.
Отвечать Беку по-русски. Бек работает в основном с телефона (приложение Claude), компьютер есть, но не обязателен.

## Устройства
- **Xiaomi TV Box S (3rd Gen)**: Google TV, 2 ГБ ОЗУ, 4×A55, **32-битная система** (arm64 APK не запускается — ставить arm32). Тяжёлый лаунчер удалён, стоит open-source лаунчер, лишнее вычищено.
- **Проектор Vidda C2S** (китайская версия): MediaTek MT9679, без сервисов Google. Тоже вычищен, сторонние APK ставятся.
- На обоих разблокирован загрузчик, есть ADB.

## Решения и почему
- **Движок: GeckoView** (Firefox), а не системный WebView. Причины: (1) в GeckoView можно встроить настоящий
  uBlock Origin — самый надёжный блокировщик; (2) не зависим от системного WebView, который на китайском Vidda
  без Google Play, скорее всего, не обновляется.
- **Блокировщик: uBlock Origin как обычное (не встроенное) расширение.** CI кладёт подписанный Mozilla
  `uBlock0_<ver>.firefox.signed.xpi` (gorhill/uBlock releases) в `assets/extensions/ublock.xpi` и версию в
  `assets/extensions/ublock.version`. `AdBlocker.java` при старте сверяет установленную версию с версией в APK и при
  расхождении ставит XPI через `WebExtensionController.install(file://…, INSTALLATION_METHOD_FROM_FILE)`;
  разрешения одобряет `PromptDelegate` только для id `uBlock0@raymondhill.net`. В git uBO не хранится.
  История: в 0.1.3–0.1.5 пробовали `ensureBuiltIn` (resource://) — GeckoView 162 отвергал с «Extension is invalid»
  даже после вычистки манифеста (commands, menus). Не возвращаться к built-in без логов, объясняющих причину.
  При ошибке приложение показывает диалог с текстом исключения и последними строками logcat — просить фото.
- **Язык: Java**, обычные View, без AndroidX/Compose — меньше зависимостей и проблем со сборкой.
  Если понадобится Compose for TV — переезжать на Kotlin (в AGP 9 Kotlin встроен, плагин не нужен).
- **targetSdk 34** (не 36): на 36 включается predictive back и KEYCODE_BACK не приходит в dispatchKeyEvent.
- **Управление — виртуальный курсор** (как мышь), а не прыжки по ссылкам: работает на любом сайте.
- Ссылки «в новом окне» пока открываются в той же вкладке (вкладок нет).
- Загрузка видна: полоса вверху + «Загрузка: сайт… N%» внизу слева (с onLoadRequest, т.е. сразу после клика).
  «Назад» во время загрузки = session.stop(). Ошибки сети показываются своей страницей (ErrorPage, data: URI),
  иначе GeckoView оставляет старую страницу и кажется, что всё зависло (жалоба на «Тест блокировщика» в 0.1.7–0.1.8).
- По умолчанию сайты в ПК-версии (UA + viewport desktop), переключается в меню.

## Управление (MainActivity.dispatchKeyEvent)
- Стрелки — курсор (плавно, разгон при удержании); у края экрана — прокрутка страницы.
- OK — клик мышью в точке курсора (MotionEvent SOURCE_MOUSE + BUTTON_PRIMARY → GeckoView.dispatchTouchEvent).
  В 0.1.7 был тап пальцем (SOURCE_TOUCHSCREEN): наведение работало, нажатия на ТВ — нет. Долгое OK (600 мс) — меню.
- «Назад» — назад по истории / выход из полноэкранного видео / двойное нажатие на корне — выход. Долгое «Назад» — меню.
- MENU/SETTINGS — меню, SEARCH — адресная строка, CH+/CH−, PgUp/PgDn — прокрутка на экран.
- Клавиши от экранной клавиатуры (FLAG_SOFT_KEYBOARD / VIRTUAL_KEYBOARD) не перехватываются.

## Сборка
- **Локально в облачной среде Claude собрать нельзя**: maven.google.com / maven.mozilla.org / gradle.org закрыты.
  Всё собирается в **GitHub Actions** (`.github/workflows/build.yml`). Ошибки смотреть: `gh run list`, `gh run view <id> --log-failed`.
- Gradle wrapper не используется: CI ставит Gradle 9.6.0 через `gradle/actions/setup-gradle`. AGP 9.5.3, JDK 17, compileSdk 37.2 (новый DSL `compileSdk { version = release(37) { minorApiLevel = 2 } }` — этого требует GeckoView 162+).
- Версия GeckoView: CI берёт последний стабильный релиз из maven-metadata и передаёт `-PgeckoviewVersion=...`.
- Каждый пуш в main → GitHub Release `v0.1.<run_number>` с `BekBrowser-arm64.apk` и `BekBrowser-arm32.apk`; хранятся 5 последних.
  Постоянные ссылки: https://github.com/logas33d-code/BekBrowser/releases/latest/download/BekBrowser-arm64.apk (и `-arm32.apk`)
- Подпись: секрет `SIGNING_KEYSTORE_B64` (добавлен Беком, действует с 0.1.5; копия ключа — у Бека) (base64 от JKS, alias `bek`, пароли `bekbrowser`). Без секрета — одноразовый
  debug-ключ, и обновление поверх старой версии не встанет.
- APK раздельные по ABI (splits.abi) + `useLegacyPackaging = true` (сжатые .so). Универсальный несжатый весил ~350 МБ.

## Автообновление (Updater.java, с 0.1.7)
- CI кладёт в релиз `version.json` {versionCode = run_number, versionName, notes = тема коммита, apks.arm64/arm32 {url, size}}.
- Браузер через 8 с после запуска читает `releases/latest/download/version.json`; если versionCode больше своего —
  диалог «Обновить / Позже». Меню → «Проверить обновления» — то же вручную.
- APK качается в cacheDir с докачкой (Range), статус «Обновление: N%» в углу; ставится через PackageInstaller-сессию,
  результат приходит в MainActivity.onNewIntent (ACTION_INSTALL_STATUS). Вариант APK = разрядность текущего процесса.
- Один раз нужно разрешение «Установка неизвестных приложений» для BekBrowser (диалог ведёт в настройки).
- Тема коммита показывается пользователю как «Что нового» — писать её по-русски и понятно.

## Отладка
- `adb logcat -s BekBrowser GeckoSession Gecko` — логи.
- В рантайме включён `remoteDebuggingEnabled`: страницы можно отлаживать из десктопного Firefox (about:debugging).

## Дальше (план)
1. Первая рабочая сборка, проверка на обоих устройствах (курсор, клики, видео, uBO на тест-странице).
2. ~~Постоянный ключ подписи~~ (0.1.5), ~~автообновление~~ (0.1.7, Updater.java).
3. Вкладки, закладки/плитки на домашней, история.
4. Режим «прыжков по ссылкам» как альтернатива курсору; прокрутка внутренних блоков под курсором.
5. Экран настроек uBO (вкл/выкл на сайте), DRM/Widevine при необходимости.
