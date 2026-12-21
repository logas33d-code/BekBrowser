# BekBrowser

Браузер для Android TV: управление пультом через виртуальный курсор и встроенный **uBlock Origin**.
Движок — GeckoView (Firefox).

## Установка
Последняя сборка всегда по ссылкам (APK отдельный под 64- и 32-битную систему):

- 64 бита: https://github.com/logas33d-code/BekBrowser/releases/latest/download/BekBrowser-arm64.apk
- 32 бита (запускается и на 64-битных): https://github.com/logas33d-code/BekBrowser/releases/latest/download/BekBrowser-arm32.apk

Какая система на устройстве: `adb shell getprop ro.product.cpu.abilist` — если в списке есть `arm64-v8a`, берите arm64.

Можно скачать прямо на ТВ (например, приложением Downloader) или поставить с телефона/ПК по ADB:

```
adb install -r BekBrowser-arm64.apk
```

## Пульт
| Кнопка | Действие |
|---|---|
| Стрелки | двигать курсор (держать — быстрее); у края экрана — прокрутка |
| OK | нажать |
| Долгое OK / долгое «Назад» / Menu | меню: адрес, голосовой поиск, домой, обновить, ПК/мобильная версия |
| Назад | назад по истории, выход из полноэкранного видео |
| CH+ / CH− | страница вверх / вниз |

## Сборка
Собирается автоматически в GitHub Actions при каждом пуше в `main`. Подробности — в `CLAUDE.md`.
