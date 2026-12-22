package uz.bek.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.util.Log;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.PointerIcon;
import android.view.View;
import android.view.WindowManager;
import android.view.ContextThemeWrapper;
import android.view.Gravity;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputConnection;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import org.mozilla.geckoview.AllowOrDeny;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;

import java.io.IOException;
import java.util.ArrayList;

public class MainActivity extends Activity {

    private static final String TAG = "BekBrowser";

    static final String HOME_URL = "resource://android/assets/home/index.html";

    private static final long LONG_PRESS_MS = 600;
    private static final long EXIT_CONFIRM_MS = 2000;
    private static final int REQ_VOICE = 1;

    private static final String PREF_DESKTOP = "desktop_mode";
    private static final String PREF_LAST_URL = "last_url";
    /** Номер «настройки с нуля» uBO: увеличить, если нужно ещё раз переставить его у всех. 1 — русские фильтры. */
    private static final String PREF_UBO_SETUP = "ubo_setup";
    private static final int UBO_SETUP_VERSION = 1;

    /** Один движок на весь процесс. */
    private static GeckoRuntime sRuntime;
    /** VPN (Cloudflare WARP через sing-box) — тоже один на процесс; включён ли он у движка в этом запуске. */
    private static VpnManager sVpn;
    private static boolean sVpnActive;
    private static String sVpnError;

    private SharedPreferences prefs;
    private GeckoView geckoView;
    private GeckoSession session;
    private CursorController cursor;
    private ProgressBar progress;
    private TextView loadStatus;
    private Updater updater;
    private PointerIcon handIcon;
    private PhoneInput phoneInput;
    private AlertDialog phoneDialog;
    private boolean loading;
    private int loadPercent;
    private String loadingHost = "";

    private String currentUrl = HOME_URL;
    private boolean canGoBack;
    private boolean canGoForward;
    private boolean fullscreen;

    private boolean okLongHandled;
    private boolean backLongHandled;
    private long lastBackAtRoot;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_main);

        prefs = getSharedPreferences("bekbrowser", MODE_PRIVATE);
        prefs.edit().remove(PREF_LAST_URL).apply(); // старое «последняя страница» больше не используется
        geckoView = findViewById(R.id.gecko_view);
        progress = findViewById(R.id.progress);
        loadStatus = findViewById(R.id.load_status);
        handIcon = PointerIcon.getSystemIcon(this, PointerIcon.TYPE_HAND);
        CursorView cursorView = findViewById(R.id.cursor_view);

        ensureRuntime();

        session = createSession();
        geckoView.setSession(session);
        geckoView.requestFocus();
        cursor = new CursorController(geckoView, cursorView, session);
        updater = new Updater(this, findViewById(R.id.update_status));
        phoneInput = new PhoneInput(this, this::onPhoneText);

        String start = urlFromIntent(getIntent());
        if (start == null) {
            // Всегда начинаем с домашней страницы (в 0.1.12 и раньше открывалась последняя — Бек попросил убрать)
            start = HOME_URL;
        }
        load(start);

        View badge = findViewById(R.id.vpn_badge);
        badge.setVisibility(sVpnActive ? View.VISIBLE : View.GONE);
        if (sVpnError != null) {
            final String err = sVpnError;
            sVpnError = null;
            geckoView.postDelayed(() -> new AlertDialog.Builder(this, R.style.BekDialog)
                    .setTitle("VPN не запустился и выключен")
                    .setMessage(err)
                    .setPositiveButton(android.R.string.ok, null)
                    .show(), 600);
        }

        // Тихая проверка обновлений через несколько секунд после запуска
        geckoView.postDelayed(() -> updater.check(false), 8000);
    }

    @Override
    protected void onResume() {
        super.onResume();
        updater.onResume();
    }

    // ---------------------------------------------------------------- движок

    private void ensureRuntime() {
        if (sVpn == null) {
            sVpn = new VpnManager(this);
        }
        if (sRuntime != null) {
            return;
        }
        // VPN поднимаем до движка: Gecko получает прокси один раз при старте
        int socksPort = 0;
        if (sVpn.isEnabled()) {
            try {
                socksPort = sVpn.start();
                sVpnActive = true;
            } catch (IOException e) {
                Log.e(TAG, "VPN start failed", e);
                sVpn.setEnabled(false); // иначе браузер останется без интернета
                sVpnError = e.getMessage();
            }
        }
        ErrorPage.vpnActive = sVpnActive;
        GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                .aboutConfigEnabled(true)
                // Русский язык для сайтов и для uBO (он по языку сам включает RU AdList)
                .locales(new String[]{"ru-RU", "en-US"})
                // Настройки движка под ТВ-приставку (кэш, анимации, память) — см. GeckoTuning
                .configFilePath(GeckoTuning.writeConfig(getApplicationContext(), socksPort))
                // Отладка выключена: вывод консоли сайтов в лог и отладочный порт тратят ресурсы
                .remoteDebuggingEnabled(false)
                .consoleOutput(false)
                .build();
        sRuntime = GeckoRuntime.create(getApplicationContext(), settings);
        installAdBlocker();
    }

    /** uBlock Origin: ставится из APK при первом запуске и обновляется вместе с браузером (см. AdBlocker). */
    private void installAdBlocker() {
        final boolean reinstall = prefs.getInt(PREF_UBO_SETUP, 0) < UBO_SETUP_VERSION;
        AdBlocker.install(getApplicationContext(), sRuntime, reinstall, new AdBlocker.Callback() {
            @Override
            public void onReady(String version, boolean freshInstall) {
                prefs.edit().putInt(PREF_UBO_SETUP, UBO_SETUP_VERSION).apply();
                if (freshInstall) {
                    Toast.makeText(MainActivity.this,
                            "Блокировщик рекламы включён (uBlock Origin " + version + ", русские фильтры)",
                            Toast.LENGTH_LONG).show();
                }
            }

            @Override
            public void onError(String details) {
                if (isFinishing()) {
                    return;
                }
                new AlertDialog.Builder(MainActivity.this, R.style.BekDialog)
                        .setTitle("Блокировщик рекламы не загрузился")
                        .setMessage(details)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            }
        });
    }

    private GeckoSession createSession() {
        boolean desktop = desktopMode();
        GeckoSessionSettings settings = new GeckoSessionSettings.Builder()
                .usePrivateMode(false)
                .userAgentMode(desktop
                        ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                        : GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .viewportMode(desktop
                        ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                        : GeckoSessionSettings.VIEWPORT_MODE_MOBILE)
                .build();

        GeckoSession s = new GeckoSession(settings);
        s.setNavigationDelegate(new GeckoSession.NavigationDelegate() {
            @Override
            public void onCanGoBack(GeckoSession session, boolean value) {
                canGoBack = value;
            }

            @Override
            public void onCanGoForward(GeckoSession session, boolean value) {
                canGoForward = value;
            }

            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession session, LoadRequest request) {
                // Показываем, куда идём, сразу — даже если сайт долго не отвечает
                if (request.target == TARGET_WINDOW_CURRENT && !request.uri.startsWith("data:")) {
                    setLoading(true, hostOf(request.uri), 0);
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW);
            }

            @Override
            public GeckoResult<String> onLoadError(GeckoSession session, String uri, WebRequestError error) {
                Log.w(TAG, "Load error " + uri + " category=" + (error != null ? error.category : -1)
                        + " code=" + (error != null ? error.code : -1));
                setLoading(false, null, 0);
                return GeckoResult.fromValue(ErrorPage.dataUri(uri, error));
            }

            @Override
            public GeckoResult<GeckoSession> onNewSession(GeckoSession session, String uri) {
                // Вкладок пока нет: ссылки «в новом окне» открываем здесь же
                geckoView.post(() -> load(uri));
                return null;
            }
        });
        s.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStart(GeckoSession session, String url) {
                if (!url.startsWith("data:")) {
                    currentUrl = url;
                }
                setLoading(true, hostOf(url), 5);
            }

            @Override
            public void onProgressChange(GeckoSession session, int value) {
                if (value >= 100) {
                    setLoading(false, null, 100);
                } else if (loading) {
                    setLoading(true, loadingHost, value);
                }
            }

            @Override
            public void onPageStop(GeckoSession session, boolean success) {
                setLoading(false, null, 100);
            }
        });
        s.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onPointerIconChange(GeckoSession session, PointerIcon icon) {
                // Страница показывает «руку» над ссылками и кнопками — подсвечиваем наш курсор
                if (cursor != null) {
                    cursor.setHot(icon != null && icon.equals(handIcon));
                }
            }

            @Override
            public void onFullScreen(GeckoSession session, boolean fullScreen) {
                fullscreen = fullScreen;
                if (cursor != null) {
                    cursor.setFullscreen(fullScreen);
                }
            }

            @Override
            public void onCrash(GeckoSession session) {
                Log.e(TAG, "Content process crashed, reopening");
                reopenSession();
            }

            @Override
            public void onKill(GeckoSession session) {
                Log.w(TAG, "Content process killed, reopening");
                reopenSession();
            }
        });
        s.setPromptDelegate(new BrowserPrompts(this));
        s.open(sRuntime);
        return s;
    }

    private void reopenSession() {
        runOnUiThread(() -> {
            if (session != null && session.isOpen()) {
                session.close();
            }
            session = createSession();
            geckoView.setSession(session);
            cursor.setSession(session);
            load(currentUrl);
        });
    }

    /**
     * ПК-версии сайтов по умолчанию только на устройствах от 3 ГБ памяти (проектор);
     * на приставках с 2 ГБ — мобильные, они в разы легче. Выбор в меню запоминается и важнее этого.
     */
    private boolean desktopMode() {
        return prefs.getBoolean(PREF_DESKTOP, !GeckoTuning.isLowRam(this));
    }

    /** Полоса вверху + подпись «Загрузка: сайт… N%» внизу слева. Всё появляется и исчезает плавно. */
    private void setLoading(boolean on, String host, int percent) {
        boolean wasLoading = loading;
        loading = on;
        if (!on) {
            if (progress.getVisibility() == View.VISIBLE) {
                progress.setProgress(100, true);
                fadeOut(progress, 250);
            }
            fadeOut(loadStatus, 200);
            return;
        }
        loadingHost = host != null ? host : "";
        int value = Math.max(percent, 3);
        if (!wasLoading || value < loadPercent) {
            progress.setProgress(value, false);
        } else {
            progress.setProgress(value, true);
        }
        loadPercent = value;
        fadeIn(progress, 120, 0f);
        if (loadingHost.isEmpty()) {
            fadeOut(loadStatus, 200);
        } else {
            loadStatus.setText("Загрузка: " + loadingHost + "… " + loadPercent + "%  ·  «Назад» — отменить");
            fadeIn(loadStatus, 180, 12f);
        }
    }

    /** Плавное появление: из прозрачности и чуть снизу (slideDp). */
    static void fadeIn(View v, long ms, float slideDp) {
        if (v.getVisibility() == View.VISIBLE && v.getAlpha() == 1f) {
            return;
        }
        v.animate().cancel();
        if (v.getVisibility() != View.VISIBLE) {
            v.setAlpha(0f);
            v.setTranslationY(slideDp * v.getResources().getDisplayMetrics().density);
            v.setVisibility(View.VISIBLE);
        }
        v.animate().alpha(1f).translationY(0f).setDuration(ms)
                .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
    }

    static void fadeOut(View v, long ms) {
        if (v.getVisibility() != View.VISIBLE) {
            return;
        }
        v.animate().cancel();
        v.animate().alpha(0f).setDuration(ms).withEndAction(() -> {
            v.setVisibility(View.GONE);
            v.setAlpha(1f);
        }).start();
    }

    private static String hostOf(String url) {
        if (url == null || url.startsWith("resource:") || url.startsWith("about:")
                || url.startsWith("moz-extension:")) {
            return "";
        }
        String h = Uri.parse(url).getHost();
        return h != null ? h : "";
    }

    private void load(String url) {
        if (url == null || url.isEmpty()) {
            return;
        }
        currentUrl = url;
        session.loadUri(url);
    }

    private String urlFromIntent(Intent intent) {
        if (intent == null) {
            return null;
        }
        Uri data = intent.getData();
        return data != null ? data.toString() : null;
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (Updater.ACTION_INSTALL_STATUS.equals(intent.getAction())) {
            updater.onInstallStatus(intent);
            return;
        }
        String url = urlFromIntent(intent);
        if (url != null) {
            load(url);
        }
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (session != null) {
            session.setActive(true);
        }
        // Ядро VPN — отдельный процесс, система могла его выгрузить, пока браузер был свёрнут:
        // поднимаем снова на том же порту, который уже знает Gecko
        if (sVpnActive && sVpn != null) {
            new Thread(() -> {
                try {
                    sVpn.start();
                } catch (IOException e) {
                    Log.e(TAG, "VPN restart failed", e);
                }
            }, "vpn-ensure").start();
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        // Свёрнутый браузер не тратит процессор на страницу (таймеры, анимации, видео)
        if (session != null) {
            session.setActive(false);
        }
        // Сервер «Ввода с телефона» работает, только пока браузер на экране
        phoneInput.stop();
        if (phoneDialog != null) {
            phoneDialog.dismiss();
        }
        cursor.releaseAll();
    }

    @Override
    protected void onDestroy() {
        phoneInput.stop();
        if (isFinishing() && session != null) {
            geckoView.releaseSession();
            session.close();
        }
        super.onDestroy();
    }

    // ---------------------------------------------------------------- пульт

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        // Клавиши от экранной клавиатуры (Enter, стрелки) отдаём странице как есть
        if ((e.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0
                || e.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD) {
            return super.dispatchKeyEvent(e);
        }

        final int code = e.getKeyCode();
        final boolean down = e.getAction() == KeyEvent.ACTION_DOWN;
        final boolean up = e.getAction() == KeyEvent.ACTION_UP;
        final boolean first = down && e.getRepeatCount() == 0;
        final boolean held = down && e.getEventTime() - e.getDownTime() >= LONG_PRESS_MS;

        switch (code) {
            case KeyEvent.KEYCODE_DPAD_UP:
                return direction(CursorController.UP, e);
            case KeyEvent.KEYCODE_DPAD_DOWN:
                return direction(CursorController.DOWN, e);
            case KeyEvent.KEYCODE_DPAD_LEFT:
                return direction(CursorController.LEFT, e);
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                return direction(CursorController.RIGHT, e);

            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                // Короткое нажатие — клик, долгое — меню браузера
                if (first) {
                    okLongHandled = false;
                } else if (held && !okLongHandled) {
                    okLongHandled = true;
                    showMenu();
                } else if (up) {
                    if (!okLongHandled) {
                        cursor.click();
                    }
                    okLongHandled = false;
                }
                return true;

            case KeyEvent.KEYCODE_BACK:
                // Короткое — назад, долгое — меню браузера
                if (first) {
                    backLongHandled = false;
                } else if (held && !backLongHandled) {
                    backLongHandled = true;
                    showMenu();
                } else if (up) {
                    if (!backLongHandled) {
                        onBackShort();
                    }
                    backLongHandled = false;
                }
                return true;

            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SETTINGS:
                if (up) {
                    showMenu();
                }
                return true;

            case KeyEvent.KEYCODE_SEARCH:
                if (up) {
                    showAddressDialog();
                }
                return true;

            case KeyEvent.KEYCODE_CHANNEL_UP:
            case KeyEvent.KEYCODE_PAGE_UP:
                if (down) {
                    cursor.scrollPage(-1);
                }
                return true;

            case KeyEvent.KEYCODE_CHANNEL_DOWN:
            case KeyEvent.KEYCODE_PAGE_DOWN:
                if (down) {
                    cursor.scrollPage(1);
                }
                return true;

            default:
                return super.dispatchKeyEvent(e);
        }
    }

    private boolean direction(int dir, KeyEvent e) {
        if (e.getAction() == KeyEvent.ACTION_DOWN) {
            if (e.getRepeatCount() == 0) {
                cursor.setPressed(dir, true);
            }
        } else if (e.getAction() == KeyEvent.ACTION_UP) {
            cursor.setPressed(dir, false);
        }
        return true;
    }

    private void onBackShort() {
        if (loading) {
            // Сайт долго не открывается — «Назад» отменяет загрузку, текущая страница снова отвечает
            session.stop();
            setLoading(false, null, 0);
            Toast.makeText(this, "Загрузка отменена", Toast.LENGTH_SHORT).show();
        } else if (fullscreen) {
            session.exitFullScreen();
        } else if (canGoBack) {
            session.goBack();
        } else {
            long now = System.currentTimeMillis();
            if (now - lastBackAtRoot < EXIT_CONFIRM_MS) {
                exitApp();
            } else {
                lastBackAtRoot = now;
                Toast.makeText(this, "Нажмите «Назад» ещё раз для выхода", Toast.LENGTH_SHORT).show();
            }
        }
    }

    // ---------------------------------------------------------------- меню

    private void showMenu() {
        cursor.releaseAll();
        final boolean desktop = desktopMode();
        final ArrayList<String> items = new ArrayList<>();
        final ArrayList<Runnable> actions = new ArrayList<>();

        items.add("Адрес или поиск");
        actions.add(this::showAddressDialog);
        items.add("Ввод с телефона (QR-код)");
        actions.add(this::showPhoneInput);
        items.add("Голосовой поиск");
        actions.add(this::startVoiceSearch);
        items.add("Домой");
        actions.add(() -> load(HOME_URL));
        items.add("Обновить");
        actions.add(() -> session.reload());
        if (canGoForward) {
            items.add("Вперёд");
            actions.add(() -> session.goForward());
        }
        items.add(desktop ? "Версия сайтов: ПК (переключить на мобильную)"
                : "Версия сайтов: мобильная (переключить на ПК)");
        actions.add(() -> setDesktopMode(!desktop));
        items.add(sVpnActive ? "VPN (Cloudflare WARP): включён — выключить"
                : "VPN (Cloudflare WARP): выключен — включить");
        actions.add(this::toggleVpn);
        items.add("Настройки блокировщика рекламы");
        actions.add(this::openAdBlockerSettings);
        items.add("Проверить обновления");
        actions.add(() -> updater.check(true));
        items.add("Выход");
        actions.add(this::exitApp);

        new AlertDialog.Builder(this, R.style.BekDialog)
                .setTitle("BekBrowser " + Updater.currentVersionName(this))
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    // ---------------------------------------------------------------- VPN

    private void toggleVpn() {
        if (!sVpn.isAvailable()) {
            Toast.makeText(this, "В этой сборке нет VPN-модуля", Toast.LENGTH_LONG).show();
            return;
        }
        if (sVpnActive || sVpn.isEnabled()) {
            new AlertDialog.Builder(this, R.style.BekDialog)
                    .setTitle("Выключить VPN?")
                    .setMessage("Браузер перезапустится и будет открывать сайты напрямую.")
                    .setPositiveButton("Выключить", (d, w) -> {
                        sVpn.setEnabled(false);
                        restartApp();
                    })
                    .setNegativeButton("Отмена", null)
                    .show();
            return;
        }
        new AlertDialog.Builder(this, R.style.BekDialog)
                .setTitle("Бесплатный VPN — Cloudflare WARP")
                .setMessage("Через VPN пойдёт только трафик браузера: другие приложения на ТВ не затронет. "
                        + "Узбекские сайты (.uz) и домашняя сеть — напрямую, чтобы не терять скорость.\n\n"
                        + "WARP обходит блокировки провайдера, но страну для сайтов почти не меняет. "
                        + "Подключение неофициальное — Cloudflare может его однажды отключить.\n\n"
                        + "Браузер перезапустится.")
                .setPositiveButton("Включить", (d, w) -> enableVpn())
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void enableVpn() {
        if (sVpn.hasAccount()) {
            sVpn.setEnabled(true);
            restartApp();
            return;
        }
        Toast.makeText(this, "Подключаюсь к Cloudflare WARP…", Toast.LENGTH_LONG).show();
        new Thread(() -> {
            try {
                sVpn.register();
                runOnUiThread(() -> {
                    sVpn.setEnabled(true);
                    restartApp();
                });
            } catch (Exception e) {
                Log.e(TAG, "WARP registration failed", e);
                runOnUiThread(() -> new AlertDialog.Builder(this, R.style.BekDialog)
                        .setTitle("Не удалось подключить WARP")
                        .setMessage(String.valueOf(e.getMessage()))
                        .setPositiveButton(android.R.string.ok, null)
                        .show());
            }
        }, "warp-register").start();
    }

    /**
     * Полный перезапуск процесса: прокси Gecko задаётся только при старте движка.
     * Новое окно запрашиваем, пока мы на экране (так Android разрешает), потом завершаем процесс.
     */
    private void restartApp() {
        Toast.makeText(this, "Перезапуск браузера…", Toast.LENGTH_SHORT).show();
        if (sVpn != null) {
            sVpn.stop();
        }
        Intent i = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(i);
        geckoView.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 300);
    }

    /** «Выход»: закрыть браузер и остановить всё, включая ядро VPN. */
    private void exitApp() {
        if (sVpn != null) {
            sVpn.stop();
        }
        finishAndRemoveTask();
        geckoView.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 400);
    }

    private void openAdBlockerSettings() {
        AdBlocker.settingsUrl(sRuntime).accept(url -> {
            if (url != null) {
                load(url);
            } else {
                Toast.makeText(this, "Блокировщик ещё запускается, попробуйте через пару секунд",
                        Toast.LENGTH_LONG).show();
            }
        }, e -> Toast.makeText(this, "Не удалось открыть настройки блокировщика", Toast.LENGTH_LONG).show());
    }

    private void setDesktopMode(boolean desktop) {
        prefs.edit().putBoolean(PREF_DESKTOP, desktop).apply();
        session.getSettings().setUserAgentMode(desktop
                ? GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
                : GeckoSessionSettings.USER_AGENT_MODE_MOBILE);
        session.getSettings().setViewportMode(desktop
                ? GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
                : GeckoSessionSettings.VIEWPORT_MODE_MOBILE);
        session.reload();
    }

    private void showAddressDialog() {
        cursor.releaseAll();
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setHint("Адрес сайта или запрос");
        if (currentUrl != null && !currentUrl.startsWith("resource:")) {
            input.setText(currentUrl);
            input.selectAll();
        }

        final AlertDialog dialog = new AlertDialog.Builder(this, R.style.BekDialog)
                .setTitle("Адрес или поиск")
                .setView(input)
                .setPositiveButton("Открыть", (d, w) -> load(UrlUtils.toUrl(input.getText().toString())))
                .setNeutralButton("С телефона", (d, w) -> showPhoneInput())
                .setNegativeButton("Отмена", null)
                .create();

        input.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_UP;
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE || enter) {
                load(UrlUtils.toUrl(input.getText().toString()));
                dialog.dismiss();
                return true;
            }
            return false;
        });

        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        }
        dialog.setOnShowListener(d -> input.requestFocus());
        dialog.show();
    }

    // ---------------------------------------------------------------- ввод с телефона

    /** QR-код со ссылкой на страницу ввода; телефон должен быть в той же сети. */
    private void showPhoneInput() {
        cursor.releaseAll();
        String url;
        try {
            url = phoneInput.start();
        } catch (IOException e) {
            Toast.makeText(this, "Не удалось запустить ввод с телефона: " + e.getMessage(), Toast.LENGTH_LONG).show();
            return;
        }
        if (url == null) {
            Toast.makeText(this, "Приставка не подключена к сети (Wi-Fi или кабель)", Toast.LENGTH_LONG).show();
            return;
        }

        ContextThemeWrapper ctx = new ContextThemeWrapper(this, R.style.BekDialog);
        float dp = getResources().getDisplayMetrics().density;
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding((int) (24 * dp), (int) (8 * dp), (int) (24 * dp), 0);

        ImageView qr = new ImageView(ctx);
        try {
            qr.setImageBitmap(PhoneInput.qrBitmap(url, (int) (210 * dp)));
        } catch (Exception e) {
            Toast.makeText(this, "Не удалось нарисовать QR-код", Toast.LENGTH_LONG).show();
            return;
        }
        qr.setBackgroundResource(R.drawable.qr_frame);
        int framePad = (int) (8 * dp);
        qr.setPadding(framePad, framePad, framePad, framePad);
        box.addView(qr, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView how = new TextView(ctx);
        how.setText("Наведите камеру телефона на код — откроется страница, где можно напечатать адрес, "
                + "запрос или текст для поля на сайте.");
        how.setTextSize(16);
        how.setGravity(Gravity.CENTER);
        how.setPadding(0, (int) (16 * dp), 0, (int) (6 * dp));
        box.addView(how);

        TextView note = new TextView(ctx);
        note.setText("Телефон должен быть в той же Wi-Fi сети, что и приставка.\n" + url);
        note.setTextSize(13);
        note.setAlpha(0.7f);
        note.setGravity(Gravity.CENTER);
        box.addView(note);

        phoneDialog = new AlertDialog.Builder(this, R.style.BekDialog)
                .setTitle("Ввод с телефона")
                .setView(box)
                .setPositiveButton("Закрыть", null)
                .create();
        phoneDialog.setOnDismissListener(d -> phoneDialog = null);
        phoneDialog.show();
    }

    /**
     * Текст пришёл с телефона (UI-поток). mode: go — открыть адрес/поиск; type / typeEnter — вписать в поле,
     * выбранное на странице (и нажать Enter). Возвращает ответ для телефона, ошибка начинается с «!».
     */
    private String onPhoneText(String text, String mode) {
        cursor.onUserActivity();
        if (phoneDialog != null) {
            phoneDialog.dismiss();
        }
        String preview = text.length() > 40 ? text.substring(0, 40) + "…" : text;

        if (!mode.startsWith("type")) {
            String url = UrlUtils.toUrl(text);
            if (url == null) {
                return "!Пустой текст";
            }
            load(url);
            Toast.makeText(this, "С телефона: " + preview, Toast.LENGTH_SHORT).show();
            return "Открываю на ТВ";
        }

        // Вписываем в поле, где сейчас стоит фокус на странице (как это делает экранная клавиатура)
        final InputConnection ic = geckoView.onCreateInputConnection(new EditorInfo());
        if (ic == null) {
            return "!На ТВ не выбрано поле ввода. Нажмите курсором в поле на странице и отправьте снова "
                    + "— или нажмите «Открыть / найти».";
        }
        final boolean enter = "typeEnter".equals(mode);
        Runnable typeIt = () -> {
            ic.commitText(text, 1);
            if (enter) {
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
                ic.sendKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
            }
        };
        // Gecko принимает ввод в своём потоке ввода — тот же Handler, что использует экранная клавиатура
        android.os.Handler h = geckoView.getHandler();
        if (h != null) {
            h.post(typeIt);
        } else {
            typeIt.run();
        }
        Toast.makeText(this, "С телефона вставлено: " + preview, Toast.LENGTH_SHORT).show();
        return enter ? "Вставлено в поле и отправлено" : "Вставлено в поле на ТВ";
    }

    @SuppressWarnings("deprecation")
    private void startVoiceSearch() {
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH);
        intent.putExtra(RecognizerIntent.EXTRA_PROMPT, "Скажите адрес или запрос");
        try {
            startActivityForResult(intent, REQ_VOICE);
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, "Голосовой ввод на этом устройстве недоступен", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_VOICE && resultCode == RESULT_OK && data != null) {
            ArrayList<String> results = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
            if (results != null && !results.isEmpty()) {
                load(UrlUtils.toUrl(results.get(0)));
            }
        }
    }
}
