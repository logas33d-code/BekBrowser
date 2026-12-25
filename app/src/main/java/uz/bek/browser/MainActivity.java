package uz.bek.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.UiModeManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.animation.ValueAnimator;
import android.os.Build;
import android.view.Display;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.view.animation.PathInterpolator;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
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
import org.mozilla.geckoview.BasicSelectionActionDelegate;
import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;
import org.mozilla.geckoview.WebRequestError;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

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
    /** Режим управления: "tv" (пульт, курсор) или "phone" (сенсор, нижняя панель). Запоминается по тому, чем реально управляют. */
    private static final String PREF_UI = "ui_mode";
    /** Высота панели телефона и зазор вокруг неё, dp (см. mobile_bar в разметке). */
    private static final int BAR_DP = 54;
    private static final int BAR_GAP_DP = 8;

    /** Один движок на весь процесс. */
    private static GeckoRuntime sRuntime;
    /** VPN (Cloudflare WARP через sing-box) — тоже один на процесс; включён ли он у движка в этом запуске. */
    private static VpnManager sVpn;
    /** VPN включён: движок ходит только через него. */
    private static boolean sVpnActive;
    /** VPN включён, но туннель ещё не готов. */
    private static boolean sVpnConnecting;
    /** Страница, которая не открылась: после переключения VPN открываем её заново. */
    private String failedUri;
    private boolean vpnChecking;

    private SharedPreferences prefs;
    private GeckoView geckoView;
    private GeckoSession session;
    private CursorController cursor;
    private PageScroller scroller;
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

    /** true — ТВ с пультом (курсор), false — телефон (касания, панель внизу). */
    private boolean tvMode;
    private View mobileBar;
    private EditText addressBar;
    private ImageButton reloadBtn;
    private TextView updateStatus;
    private View root;
    /** Системные полосы и вырез камеры, px. */
    private int insetLeft;
    private int insetTop;
    private int insetRight;
    private int insetBottom;
    /** Кто пишет: от этого зависит, что двигать вместе с клавиатурой. */
    private static final int IME_NONE = 0;
    private static final int IME_BAR = 1;  // адресная строка панели: едет панель, страница стоит
    private static final int IME_HOME = 2; // поиск на домашней: страница целиком сдвигается вверх
    private static final int IME_SITE = 3; // поле на сайте: страница кончается над клавиатурой
    private KeyboardMotion keyboard;
    private int imeOwner = IME_NONE;
    /** Высота открытой клавиатуры и её высота в текущем кадре, px. */
    private int imeFull;
    private int imeNow;
    /** На сколько сдвинуть домашнюю, чтобы строка поиска была над клавиатурой, px. */
    private float homeShift;
    /** Где на домашней строка поиска, в долях высоты (сообщает сама страница, см. onHomeTitle). */
    private float homeRowTop = 0.43f;
    private float homeRowBottom = 0.54f;
    private int homeFocusCount;
    private View scrim;
    /** Панель спрятана, потому что страницу листают вниз. */
    private boolean barAway;
    /** Сдвиг панели вниз: 0 — на месте, toolbarMax — спрятана. */
    private float barShift;
    private float barTarget;
    private ValueAnimator barAnim;
    private int toolbarMax = -1;
    private int engineClip = 1;
    private long barHiddenAt;
    /** Сколько снизу убрано у страницы под клавиатуру, px. */
    private int pageCovered;
    private final Runnable restorePage = () -> {
        if (pageCovered == 1) {
            pageCovered = 0;
            layoutUi();
        }
    };
    private boolean dragOnPage;
    private float dragX;
    private float dragY;
    /** Нажатие пульта, которое переключило режим: его «отпускание» не обрабатываем. */
    private int swallowKeyUp;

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
        mobileBar = findViewById(R.id.mobile_bar);
        addressBar = findViewById(R.id.address_bar);
        reloadBtn = findViewById(R.id.btn_reload);
        updateStatus = findViewById(R.id.update_status);
        root = findViewById(R.id.root);
        scrim = findViewById(R.id.scrim);
        scrim.setOnClickListener(v -> clearAddressFocus());
        scrim.forceHasOverlappingRendering(false); // просто заливка: прозрачность без отдельного слоя
        tvMode = detectTvMode();

        ensureRuntime();

        session = createSession();
        geckoView.setSession(session);
        geckoView.requestFocus();
        scroller = new PageScroller(geckoView, sRuntime);
        scroller.setSession(session);
        cursor = new CursorController(geckoView, cursorView, scroller);
        updater = new Updater(this, updateStatus);
        phoneInput = new PhoneInput(this, this::onPhoneText);
        setupMobileBar();
        setupInsets();
        applyUiMode();

        String start = urlFromIntent(getIntent());
        if (start == null) {
            // Всегда начинаем с домашней страницы (в 0.1.12 и раньше открывалась последняя — Бек попросил убрать)
            start = homeUrl();
        }
        load(start);

        updateVpnBadge(null);
        if (sVpnActive && sVpnConnecting) {
            connectVpn(false);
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
        // Был включён в прошлый раз — подключаем в фоне (см. onCreate), не задерживая запуск
        sVpnActive = sVpn.isEnabled() && sVpn.isAvailable();
        sVpnConnecting = sVpnActive;
        GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                .aboutConfigEnabled(true)
                // Русский язык для сайтов и для uBO (он по языку сам включает RU AdList)
                .locales(new String[]{"ru-RU", "en-US"})
                // Настройки движка под ТВ-приставку (кэш, анимации, память) — см. GeckoTuning
                .configFilePath(GeckoTuning.writeConfig(getApplicationContext(), sVpnActive))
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
                new Glass.Builder(MainActivity.this)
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
            public void onLocationChange(GeckoSession session, String url,
                                         List<GeckoSession.PermissionDelegate.ContentPermission> perms,
                                         Boolean hasUserGesture) {
                // Ловит и переходы внутри сайта без перезагрузки (YouTube и т.п.) — для адресной строки
                if (url != null && !url.startsWith("data:")) {
                    currentUrl = url;
                    updateAddressBar();
                }
            }

            @Override
            public GeckoResult<AllowOrDeny> onLoadRequest(GeckoSession session, LoadRequest request) {
                // Показываем, куда идём, сразу — даже если сайт долго не отвечает
                if (request.target == TARGET_WINDOW_CURRENT && !request.uri.startsWith("data:")) {
                    failedUri = null;
                    setLoading(true, hostOf(request.uri), 0);
                }
                return GeckoResult.fromValue(AllowOrDeny.ALLOW);
            }

            @Override
            public GeckoResult<String> onLoadError(GeckoSession session, String uri, WebRequestError error) {
                Log.w(TAG, "Load error " + uri + " category=" + (error != null ? error.category : -1)
                        + " code=" + (error != null ? error.code : -1));
                setLoading(false, null, 0);
                failedUri = uri;
                ErrorPage.vpnActive = sVpnActive;
                ErrorPage.vpnConnecting = sVpnConnecting;
                ErrorPage.phone = !tvMode;
                checkVpn();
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
                    updateAddressBar();
                }
                setBarAway(false);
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
        s.setScrollDelegate(new GeckoSession.ScrollDelegate() {
            @Override
            public void onScrollChanged(GeckoSession session, int scrollX, int scrollY) {
                onPageScrolled(scrollY);
            }
        });
        s.setContentDelegate(new GeckoSession.ContentDelegate() {
            @Override
            public void onTitleChange(GeckoSession session, String title) {
                onHomeTitle(title);
            }

            @Override
            public void onShowDynamicToolbar(GeckoSession session) {
                setBarAway(false);
            }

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
                if (!tvMode) {
                    applyPhoneFullscreen(fullScreen);
                }
            }

            @Override
            public void onContextMenu(GeckoSession session, int screenX, int screenY, ContextElement element) {
                // Долгое нажатие пальцем на ссылку или картинку (на ТВ долгое OK — меню браузера)
                if (!tvMode) {
                    showContextMenu(element);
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
        // Выделение текста пальцем: панель «Копировать / Вставить / Выделить всё»
        s.setSelectionActionDelegate(new BasicSelectionActionDelegate(this));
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
            scroller.setSession(session);
            toolbarMax = -1; // новой вкладке движка размеры панели нужно сообщить заново
            engineClip = 1;
            layoutUi();
            load(currentUrl);
        });
    }

    /**
     * ПК-версии сайтов по умолчанию только на ТВ от 3 ГБ памяти (проектор);
     * на приставках с 2 ГБ и на телефоне — мобильные. Выбор в меню запоминается и важнее этого.
     */
    private boolean desktopMode() {
        return prefs.getBoolean(PREF_DESKTOP, tvMode && !GeckoTuning.isLowRam(this));
    }

    /** Полоса вверху + подпись «Загрузка: сайт… N%» внизу слева. Всё появляется и исчезает плавно. */
    private void setLoading(boolean on, String host, int percent) {
        boolean wasLoading = loading;
        loading = on;
        if (reloadBtn != null && wasLoading != on) {
            reloadBtn.setImageResource(on ? R.drawable.ic_stop : R.drawable.ic_reload);
            reloadBtn.setContentDescription(on ? "Остановить" : "Обновить");
        }
        if (on) {
            loadingHost = host != null ? host : "";
        }
        updateAddressBar();
        if (!on) {
            if (progress.getVisibility() == View.VISIBLE) {
                progress.setProgress(100, true);
                fadeOut(progress, 250);
            }
            fadeOut(loadStatus, 200);
            return;
        }
        int value = Math.max(percent, 3);
        if (!wasLoading || value < loadPercent) {
            progress.setProgress(value, false);
        } else {
            progress.setProgress(value, true);
        }
        loadPercent = value;
        fadeIn(progress, 120, 0f);
        if (loadingHost.isEmpty() || !tvMode) {
            fadeOut(loadStatus, 200); // на телефоне сайт виден в адресной строке
        } else {
            loadStatus.setText(loadingHost + "  " + loadPercent + "%  ·  «Назад» — отменить");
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
        failedUri = null;
        updateAddressBar();
        session.loadUri(url);
    }

    /** Домашняя страница; на телефоне с меткой #phone — компактная вёрстка и свои подсказки. */
    private String homeUrl() {
        return tvMode ? HOME_URL : HOME_URL + "#phone";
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
        // Пока браузер был свёрнут, система могла выгрузить ядро VPN или смениться сеть
        checkVpn();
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

    // ---------------------------------------------------------------- телефон или ТВ

    /**
     * Один APK на всё: на ТВ — курсор под пульт, на телефоне — касания и панель внизу.
     * Если угадали неверно, режим сам переключится по первому нажатию пульта или касанию экрана.
     */
    private boolean detectTvMode() {
        String saved = prefs.getString(PREF_UI, null);
        if ("tv".equals(saved)) {
            return true;
        }
        if ("phone".equals(saved)) {
            return false;
        }
        PackageManager pm = getPackageManager();
        if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK)) {
            return true;
        }
        UiModeManager um = (UiModeManager) getSystemService(UI_MODE_SERVICE);
        if (um != null && um.getCurrentModeType() == Configuration.UI_MODE_TYPE_TELEVISION) {
            return true;
        }
        return !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN);
    }

    private void switchUiMode(boolean tv) {
        if (tv == tvMode) {
            return;
        }
        tvMode = tv;
        prefs.edit().putString(PREF_UI, tv ? "tv" : "phone").apply();
        if (fullscreen && !tv) {
            applyPhoneFullscreen(true);
        }
        applyUiMode();
        Toast.makeText(this, tv ? "Управление пультом" : "Сенсорное управление", Toast.LENGTH_SHORT).show();
    }

    private void applyUiMode() {
        Window w = getWindow();
        View cursorView = findViewById(R.id.cursor_view);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        // Окно во весь экран, отступы расставляем сами (layoutUi): страница видна под панелью и полосой жестов,
        // а клавиатура поджимает только то, что закрыла
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        if (Build.VERSION.SDK_INT >= 29) {
            w.setNavigationBarContrastEnforced(false);
        }
        if (Build.VERSION.SDK_INT >= 30) {
            w.setDecorFitsSystemWindows(false);
        }
        // STATE_UNCHANGED: с STATE_HIDDEN система закрывала клавиатуру при первом нажатии на поле после открытия ссылки
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                | WindowManager.LayoutParams.SOFT_INPUT_STATE_UNCHANGED);
        if (tvMode) {
            w.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
            clearAddressFocus();
            mobileBar.setVisibility(View.GONE);
            cursorView.setVisibility(View.VISIBLE);
            cursor.onUserActivity();
        } else {
            w.clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (!fullscreen) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
                mobileBar.setVisibility(View.VISIBLE);
            }
            cursor.releaseAll();
            cursorView.setVisibility(View.GONE);
            loadStatus.setVisibility(View.GONE);
        }
        useFastScreen(!tvMode && !fullscreen);
        updateVpnBadge(null);
        updateAddressBar();
        layoutUi();
    }

    // ---------------------------------------------------------------- отступы, клавиатура, панель

    private void setupInsets() {
        keyboard = new KeyboardMotion(root, geckoView, () -> tvMode, new KeyboardMotion.Host() {
            @Override
            public void onBars(int left, int top, int right, int bottom) {
                if (left != insetLeft || top != insetTop || right != insetRight || bottom != insetBottom) {
                    insetLeft = left;
                    insetTop = top;
                    insetRight = right;
                    insetBottom = bottom;
                    layoutUi();
                }
            }

            @Override
            public void onKeyboardTarget(int height) {
                keyboardTarget(height);
            }

            @Override
            public void onKeyboardFrame(int height) {
                keyboardFrame(height);
            }

            @Override
            public void onKeyboardSettled(int height) {
                keyboardSettled(height);
            }
        });
        root.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (r - l != or - ol || b - t != ob - ot) {
                root.post(() -> {
                    layoutUi();
                    cursor.recenterIfUnused();
                });
            }
        });
    }

    /** Клавиатура поехала: решаем, что двигать. Пока она едет, размер страницы не трогаем — это и есть рывки. */
    private void keyboardTarget(int height) {
        if (height > 0) {
            imeFull = height;
            if (imeOwner == IME_NONE) {
                imeOwner = whoTypes();
            }
            if (imeOwner == IME_HOME) {
                homeShift = homeShiftFor(height);
            } else if (imeOwner == IME_BAR) {
                scrim.setVisibility(View.VISIBLE);
            }
            if (tvMode) {
                cursor.hideNow(); // стрелки сейчас у клавиатуры
            }
        } else if (imeOwner == IME_SITE && pageCovered > 0) {
            // Закрывается: возвращаем странице высоту сразу, пока это место ещё закрыто клавиатурой. В два шага
            // (остаток 1 px уберёт restorePage): для движка размер страницы не менялся, и без второго шага
            // открывшаяся часть оставалась бы пустой до первой прокрутки
            keyboard.passToEngine(false);
            pageCovered = 1;
            layoutUi();
        }
    }

    private void keyboardFrame(int height) {
        imeNow = height;
        float part = imeFull > 0 ? Math.min(1f, height / (float) imeFull) : 0f;
        if (imeOwner == IME_HOME) {
            geckoView.setTranslationY(-homeShift * part);
        } else if (imeOwner == IME_BAR) {
            scrim.setAlpha(part);
            placeBar();
        }
        if (tvMode) {
            loadStatus.setTranslationY(-height);
            updateStatus.setTranslationY(-height);
        }
    }

    private void keyboardSettled(int height) {
        if (height > 0) {
            if (imeOwner == IME_SITE) {
                // Доехала — теперь страница кончается над ней, а движок сам показывает поле, в которое пишут
                pageCovered = height;
                keyboard.passToEngine(true);
                layoutUi();
            }
            return;
        }
        int was = imeOwner;
        imeOwner = IME_NONE;
        if (pageCovered > 0) {
            // Последний пиксель — с запасом: если движок увидит оба размера разом, он решит, что ничего не менялось
            pageCovered = 1;
            root.removeCallbacks(restorePage);
            root.postDelayed(restorePage, 250);
        }
        geckoView.setTranslationY(0f);
        scrim.setVisibility(View.GONE);
        placeBar();
        if (was == IME_BAR) {
            clearAddressFocus(); // клавиатуру убрали — правка адреса закончена
        }
        layoutUi();
    }

    private int whoTypes() {
        return addressBar.hasFocus() ? IME_BAR : isHome() ? IME_HOME : IME_SITE;
    }

    /** Клавиатура открыта, а писать стали в другом месте (из адресной строки — в поле на сайте). */
    private void recheckTyping() {
        root.postDelayed(() -> {
            if (imeOwner == IME_NONE || keyboard.target() == 0 || whoTypes() == imeOwner) {
                return;
            }
            geckoView.setTranslationY(0f);
            scrim.setVisibility(View.GONE);
            imeOwner = whoTypes();
            keyboardTarget(keyboard.target());
            placeBar();
            keyboardFrame(imeNow);
            keyboardSettled(keyboard.target());
        }, 150);
    }

    /** На ТВ строка поиска встаёт к верхнему краю, на телефоне двигаем, только если клавиатура её закроет. */
    private float homeShiftFor(int height) {
        float page = geckoView.getHeight();
        float gap = Glass.dp(this, 22);
        float top = homeRowTop * page;
        float bottom = homeRowBottom * page;
        float visible = root.getHeight() - height - geckoView.getTop();
        if (!tvMode && bottom + gap <= visible) {
            return 0f;
        }
        return Math.max(0f, Math.min(height, top - gap));
    }

    /**
     * Домашняя передаёт через свой заголовок, где у неё строка поиска: «BekBrowser#верх,низ,счётчик нажатий».
     * Другого пути из внутренней страницы в приложение нет.
     */
    private void onHomeTitle(String title) {
        if (title == null || !title.startsWith("BekBrowser#") || !isHome()) {
            return;
        }
        String[] p = title.substring(11).split(",");
        try {
            homeRowTop = Float.parseFloat(p[0]);
            homeRowBottom = Float.parseFloat(p[1]);
            int count = Integer.parseInt(p[2]);
            if (count != homeFocusCount && count > 0 && tvMode && Build.VERSION.SDK_INT < 30 && !keyboard.seen()) {
                root.postDelayed(() -> {
                    if (keyboard.target() == 0 && !keyboard.seen() && isHome()) {
                        keyboard.assume(true);
                    }
                }, 600);
            }
            homeFocusCount = count;
        } catch (RuntimeException e) {
            Log.w(TAG, "home title: " + title);
        }
    }

    /** Расставляет страницу, панель и подписи с учётом системных полос и клавиатуры. */
    private void layoutUi() {
        if (root == null || cursor == null) {
            return;
        }
        boolean phoneUi = !tvMode && !fullscreen;
        int left = phoneUi ? insetLeft : 0;
        int top = phoneUi ? insetTop : 0;
        int right = phoneUi ? insetRight : 0;
        int bottom = phoneUi ? insetBottom : 0;
        int gap = Glass.dp(this, BAR_GAP_DP);
        int bar = Glass.dp(this, BAR_DP);

        setMargins(geckoView, left, top, right, pageCovered);
        setMargins(progress, left, top, right, 0);

        int side = Glass.dp(this, tvMode ? 20 : 12);
        int above = phoneUi ? bottom + bar + 2 * gap : side;
        setMargins(loadStatus, left + side, 0, right + side, above);
        setMargins(updateStatus, left + side, 0, right + side, above);

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) mobileBar.getLayoutParams();
        int free = root.getWidth() - left - right;
        int width = free > 0 ? Math.min(free - 2 * gap, Glass.dp(this, 560)) : lp.width;
        if (lp.width != width || lp.bottomMargin != bottom + gap || lp.leftMargin != left || lp.rightMargin != right) {
            lp.width = width;
            lp.setMargins(left, 0, right, bottom + gap);
            mobileBar.setLayoutParams(lp);
        }

        // Движку: снизу до toolbarMax пикселей может закрывать панель — нижние блоки сайтов встанут над ней
        int max = phoneUi ? bar + 2 * gap + bottom : 0;
        if (max != toolbarMax) {
            toolbarMax = max;
            geckoView.setDynamicToolbarMaxHeight(max);
        }
        updateBar();
    }

    private static void setMargins(View v, int left, int top, int right, int bottom) {
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) v.getLayoutParams();
        if (lp.leftMargin != left || lp.topMargin != top || lp.rightMargin != right || lp.bottomMargin != bottom) {
            lp.setMargins(left, top, right, bottom);
            v.setLayoutParams(lp);
        }
    }

    /** Вернулись к началу страницы — панель возвращается. Прячет её только палец (trackDrag), а не сам сайт. */
    private void onPageScrolled(int y) {
        // Сразу после скрытия панели страница становится выше и сама чуть сдвигается — это не жест
        if (!tvMode && y <= 0 && SystemClock.uptimeMillis() - barHiddenAt > 600) {
            setBarAway(false);
        }
    }

    /**
     * Листают вниз — панель уезжает, вверх — возвращается. Смотрим на палец, а не на прокрутку: короткую страницу,
     * которой мешает только сама панель, движок не прокручивает, и её нижний край остался бы под панелью.
     */
    private void trackDrag(MotionEvent ev) {
        switch (ev.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                dragX = ev.getX();
                dragY = ev.getY();
                dragOnPage = !addressBar.hasFocus() && !fullscreen
                        && (barAway || ev.getY() < mobileBar.getY());
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                dragOnPage = false; // масштаб двумя пальцами
                break;
            case MotionEvent.ACTION_MOVE:
                float dx = ev.getX() - dragX;
                float dy = ev.getY() - dragY;
                if (!dragOnPage || Math.hypot(dx, dy) < Glass.dp(this, 28)) {
                    break;
                }
                if (Math.abs(dy) > Math.abs(dx) * 1.5f) {
                    setBarAway(dy < 0);
                }
                dragX = ev.getX();
                dragY = ev.getY();
                break;
            default:
                break;
        }
    }

    private boolean isHome() {
        return currentUrl != null && currentUrl.startsWith(HOME_URL);
    }

    private void setBarAway(boolean away) {
        if (away && isHome()) {
            return; // домашняя не прокручивается
        }
        if (barAway != away) {
            barAway = away;
            barHiddenAt = away ? SystemClock.uptimeMillis() : 0;
            updateBar();
        }
    }

    /** Плавно прячет панель за край экрана или возвращает. */
    private void updateBar() {
        float target = !tvMode && !fullscreen && barAway ? Math.max(0, toolbarMax) : 0;
        if (target == barTarget && barAnim != null && barAnim.isRunning()) {
            return;
        }
        if (barAnim != null) {
            barAnim.cancel();
        }
        barTarget = target;
        if (target == barShift || tvMode || fullscreen) {
            barShift = target;
            placeBar();
            return;
        }
        barAnim = ValueAnimator.ofFloat(barShift, target);
        barAnim.setDuration(220);
        barAnim.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
        barAnim.addUpdateListener(a -> {
            barShift = (float) a.getAnimatedValue();
            placeBar();
        });
        barAnim.start();
    }

    private void placeBar() {
        float lift = imeOwner == IME_BAR ? Math.max(0, imeNow - insetBottom) : 0;
        mobileBar.setTranslationY(barShift - lift);
        // 0 — панель видна целиком, −max — её нет: движок двигает прижатые к низу блоки сайта вслед за ней.
        // Полосу жестов оставляем свободной. Пока пишут на сайте, панель под клавиатурой — для движка её нет
        int max = Math.max(0, toolbarMax);
        int clip = imeOwner == IME_SITE && pageCovered > 1 ? -max
                : max == 0 ? 0 : -Math.round(Math.min(1f, barShift / max) * Math.max(0, max - insetBottom));
        if (clip != engineClip) { // каждый вызов — работа для движка, повторять то же самое незачем
            engineClip = clip;
            geckoView.setVerticalClipping(clip);
        }
    }

    /**
     * Телефон: просим самую высокую частоту экрана (120 Гц) — система часто держит незнакомые приложения на 60.
     * На видео и на ТВ выбор остаётся за системой: там смена частоты заметна миганием.
     */
    private void useFastScreen(boolean fast) {
        if (Build.VERSION.SDK_INT < 30 || getDisplay() == null) {
            return;
        }
        int id = 0;
        if (fast) {
            Display.Mode best = getDisplay().getMode();
            for (Display.Mode m : getDisplay().getSupportedModes()) {
                if (m.getPhysicalWidth() == best.getPhysicalWidth() && m.getPhysicalHeight() == best.getPhysicalHeight()
                        && m.getRefreshRate() > best.getRefreshRate()) {
                    best = m;
                }
            }
            id = best.getModeId();
        }
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        if (lp.preferredDisplayModeId != id) {
            lp.preferredDisplayModeId = id;
            getWindow().setAttributes(lp);
        }
    }

    /** Видео на весь экран: прячем панель и системные полосы, поворачиваем в альбомную. */
    private void applyPhoneFullscreen(boolean fs) {
        mobileBar.setVisibility(fs ? View.GONE : View.VISIBLE);
        if (fs) {
            clearAddressFocus();
        }
        barAway = false;
        setSystemBarsHidden(fs);
        useFastScreen(!fs);
        setRequestedOrientation(fs ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        layoutUi();
    }

    @SuppressWarnings("deprecation")
    private void setSystemBarsHidden(boolean hide) {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController c = w.getInsetsController();
            if (c == null) {
                return;
            }
            int types = WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars();
            if (hide) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(types);
            } else {
                c.show(types);
            }
        } else {
            w.getDecorView().setSystemUiVisibility(hide
                    ? View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    : 0);
        }
    }

    private void setupMobileBar() {
        findViewById(R.id.btn_home).setOnClickListener(v -> {
            clearAddressFocus();
            load(homeUrl());
        });
        reloadBtn.setOnClickListener(v -> {
            clearAddressFocus();
            if (loading) {
                session.stop();
                setLoading(false, null, 0);
            } else {
                session.reload();
            }
        });
        findViewById(R.id.btn_menu).setOnClickListener(v -> {
            clearAddressFocus();
            showMenu();
        });
        addressBar.setOnFocusChangeListener((v, hasFocus) -> {
            addressBar.setGravity(hasFocus ? Gravity.CENTER_VERTICAL | Gravity.START : Gravity.CENTER);
            findViewById(R.id.bar_vpn).setVisibility(!hasFocus && sVpnActive ? View.VISIBLE : View.GONE);
            recheckTyping();
            if (hasFocus) {
                // Для правки — полный адрес, сразу выделенный: можно просто начать печатать новый
                addressBar.setText(isWebUrl(currentUrl) ? currentUrl : "");
                addressBar.post(addressBar::selectAll);
            } else {
                updateAddressBar();
            }
        });
        addressBar.setOnEditorActionListener((v, actionId, event) -> {
            boolean enter = event != null
                    && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                    && event.getAction() == KeyEvent.ACTION_UP;
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE
                    || actionId == EditorInfo.IME_ACTION_SEARCH || enter) {
                String url = UrlUtils.toUrl(addressBar.getText().toString());
                clearAddressFocus();
                if (url != null) {
                    load(url);
                }
                return true;
            }
            return false;
        });
    }

    private void clearAddressFocus() {
        if (addressBar == null) {
            return;
        }
        if (addressBar.hasFocus()) {
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.hideSoftInputFromWindow(addressBar.getWindowToken(), 0);
            }
            addressBar.clearFocus();
            geckoView.requestFocus();
        }
    }

    /** В строке без фокуса — только сайт (как в Firefox); на домашней — пусто, видна подсказка. */
    private void updateAddressBar() {
        if (addressBar == null || addressBar.hasFocus()) {
            return;
        }
        String text = "";
        if (loading && !loadingHost.isEmpty()) {
            text = loadingHost.startsWith("www.") ? loadingHost.substring(4) : loadingHost;
        } else if (isWebUrl(currentUrl)) {
            String h = hostOf(currentUrl);
            text = h.startsWith("www.") ? h.substring(4) : h;
            if (text.isEmpty()) {
                text = currentUrl;
            }
        }
        if (!text.contentEquals(addressBar.getText())) {
            addressBar.setText(text);
        }
    }

    private static boolean isWebUrl(String url) {
        return url != null && (url.startsWith("http://") || url.startsWith("https://"));
    }

    /** Долгое нажатие на ссылку или картинку. */
    private void showContextMenu(GeckoSession.ContentDelegate.ContextElement el) {
        final String link = isWebUrl(el.linkUri) ? el.linkUri : null;
        final String img = el.type == GeckoSession.ContentDelegate.ContextElement.TYPE_IMAGE
                && isWebUrl(el.srcUri) ? el.srcUri : null;
        if (link == null && img == null) {
            return;
        }
        MenuPanel m = new MenuPanel(this, false);
        if (link != null) {
            m.row(R.drawable.ic_forward, "Открыть", null, false, () -> load(link));
            m.row(R.drawable.ic_copy, "Копировать ссылку", null, false, () -> copyText(link));
            m.row(R.drawable.ic_share, "Поделиться ссылкой", null, false, () -> shareText(link));
            if (el.linkText != null && !el.linkText.trim().isEmpty()) {
                final String t = el.linkText.trim();
                m.row(R.drawable.ic_text, "Копировать текст ссылки", null, false, () -> copyText(t));
            }
        }
        if (img != null) {
            m.row(R.drawable.ic_image, "Открыть картинку", null, false, () -> load(img));
            m.row(R.drawable.ic_copy, "Копировать адрес картинки", null, false, () -> copyText(img));
        }
        m.show(link != null ? link : img);
    }

    private void copyText(String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null) {
            return;
        }
        cm.setPrimaryClip(ClipData.newPlainText("BekBrowser", text));
        if (Build.VERSION.SDK_INT < 33) { // на Android 13+ система сама показывает «Скопировано»
            Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show();
        }
    }

    private void shareText(String text) {
        Intent i = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text);
        try {
            startActivity(Intent.createChooser(i, null));
        } catch (ActivityNotFoundException e) {
            copyText(text);
        }
    }

    // ---------------------------------------------------------------- пульт

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (swallowKeyUp != 0 && e.getKeyCode() == swallowKeyUp) {
            if (e.getAction() == KeyEvent.ACTION_UP) {
                swallowKeyUp = 0;
            }
            return true;
        }
        if (!tvMode) {
            // Телефон: «Назад» (жест или кнопка) — назад по сайту; остальное — как обычно
            if (e.getKeyCode() == KeyEvent.KEYCODE_BACK) {
                if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) {
                    if (addressBar.hasFocus()) {
                        clearAddressFocus();
                    } else {
                        onBackShort();
                    }
                }
                return true;
            }
            if (isRemoteKey(e) && !addressBar.hasFocus()) {
                // Нажали стрелку/OK на пульте — значит, это ТВ: включаем курсор
                switchUiMode(true);
                swallowKeyUp = e.getKeyCode();
                return true;
            }
            return super.dispatchKeyEvent(e);
        }
        // «Назад» с виртуального пульта (HDMI-CEC, приложение на телефоне) — такое же «Назад», а не выход
        if (e.getKeyCode() == KeyEvent.KEYCODE_BACK && e.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD) {
            if (e.getAction() == KeyEvent.ACTION_UP && !e.isCanceled()) {
                onBackShort();
            }
            return true;
        }
        // Клавиши от экранной клавиатуры (Enter, стрелки) отдаём странице как есть
        if ((e.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) != 0
                || e.getDeviceId() == KeyCharacterMap.VIRTUAL_KEYBOARD) {
            return super.dispatchKeyEvent(e);
        }

        if (keyboard.assumed()) {
            keyboard.assume(false); // стрелки снова у нас — значит, клавиатуру закрыли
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

    /** Стрелки или OK с настоящего пульта (не с экранной клавиатуры). */
    private static boolean isRemoteKey(KeyEvent e) {
        int c = e.getKeyCode();
        boolean dpad = c == KeyEvent.KEYCODE_DPAD_UP || c == KeyEvent.KEYCODE_DPAD_DOWN
                || c == KeyEvent.KEYCODE_DPAD_LEFT || c == KeyEvent.KEYCODE_DPAD_RIGHT
                || c == KeyEvent.KEYCODE_DPAD_CENTER;
        return dpad && e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0
                && e.getDeviceId() != KeyCharacterMap.VIRTUAL_KEYBOARD
                && (e.getFlags() & KeyEvent.FLAG_SOFT_KEYBOARD) == 0
                && e.isFromSource(InputDevice.SOURCE_DPAD);
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        // Коснулись экрана пальцем в режиме ТВ — значит, это телефон: включаем сенсорное управление
        if (tvMode && ev.getActionMasked() == MotionEvent.ACTION_DOWN
                && ev.isFromSource(InputDevice.SOURCE_TOUCHSCREEN)
                && ev.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER) {
            switchUiMode(false);
        }
        if (!tvMode) {
            trackDrag(ev);
        }
        return super.dispatchTouchEvent(ev);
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
        final MenuPanel m = new MenuPanel(this, tvMode);

        if (tvMode) {
            m.quick(R.drawable.ic_search, "Адрес", this::showAddressDialog);
            m.quick(R.drawable.ic_qr, "С телефона", this::showPhoneInput);
            m.quick(R.drawable.ic_mic, "Голос", this::startVoiceSearch);
            m.quick(R.drawable.ic_home, "Домой", () -> load(homeUrl()));
            m.quick(R.drawable.ic_reload, "Обновить", () -> session.reload());
        } else {
            if (isWebUrl(currentUrl)) {
                final String url = currentUrl;
                m.quick(R.drawable.ic_mic, "Голос", this::startVoiceSearch);
                m.quick(R.drawable.ic_share, "Поделиться", () -> shareText(url));
                m.quick(R.drawable.ic_copy, "Копировать", () -> copyText(url));
            }
        }
        if (canGoForward) {
            if (m.hasQuick()) {
                m.quick(R.drawable.ic_forward, "Вперёд", () -> session.goForward());
            } else {
                m.row(R.drawable.ic_forward, "Вперёд", null, false, () -> session.goForward());
            }
        }
        if (!m.hasQuick()) {
            m.row(R.drawable.ic_mic, "Голосовой поиск", null, false, this::startVoiceSearch);
        }

        m.row(R.drawable.ic_lock, "VPN", !sVpnActive ? "Выключен" : sVpnConnecting ? "Подключается…" : "Включён",
                sVpnActive, this::toggleVpn);
        m.row(desktop ? R.drawable.ic_screen : R.drawable.ic_phone, "Вид сайтов", desktop ? "Как на ПК" : "Мобильный",
                false, () -> setDesktopMode(!desktop));
        m.row(R.drawable.ic_shield, "Блокировка рекламы", null, false, this::openAdBlockerSettings);
        m.row(R.drawable.ic_update, "Проверить обновления", null, false, () -> updater.check(true));
        m.row(R.drawable.ic_power, "Выход", null, false, this::exitApp);
        m.show("BekBrowser " + Updater.currentVersionName(this));
    }

    // ---------------------------------------------------------------- VPN

    /** Включает и выключает VPN на месте: движок меняет прокси на ходу, страница обновляется сама. */
    private void toggleVpn() {
        if (!sVpn.isAvailable()) {
            Toast.makeText(this, "В этой сборке нет VPN-модуля", Toast.LENGTH_LONG).show();
            return;
        }
        if (sVpnActive) {
            disableVpn(() -> {
                Toast.makeText(this, "VPN выключен", Toast.LENGTH_SHORT).show();
                refreshAfterVpn(true);
            });
            return;
        }
        if (sVpn.hasAccount()) {
            enableVpn();
            return;
        }
        new Glass.Builder(this)
                .setTitle("Бесплатный VPN — Cloudflare WARP")
                .setMessage("Через VPN пойдёт только трафик браузера: другие приложения "
                        + (tvMode ? "на ТВ" : "на телефоне") + " не затронет. "
                        + "Узбекские сайты (.uz) и домашняя сеть — напрямую, чтобы не терять скорость.\n\n"
                        + "WARP обходит блокировки провайдера, но страну для сайтов почти не меняет. "
                        + "Подключение неофициальное — Cloudflare может его однажды отключить.")
                .setPositiveButton("Включить", (d, w) -> enableVpn())
                .setNegativeButton("Отмена", null)
                .show();
    }

    private void enableVpn() {
        sVpn.setEnabled(true);
        sVpnActive = true;
        // Сразу закрываем прямой путь: пока VPN подключается, сайты не должны открываться мимо него
        GeckoTuning.applyProxy(true, 0, () -> connectVpn(true));
        sVpnConnecting = true;
        updateVpnBadge(null);
    }

    private void disableVpn(Runnable done) {
        sVpn.setEnabled(false);
        sVpn.stop();
        sVpnActive = false;
        sVpnConnecting = false;
        updateVpnBadge(null);
        GeckoTuning.applyProxy(false, 0, done);
    }

    /**
     * Подбирает рабочий адрес WARP в фоне и отдаёт прокси движку.
     * @param reload обновить открытую страницу (да — при включении, нет — при тихом переподключении)
     */
    private void connectVpn(boolean reload) {
        if (!sVpnActive) {
            return; // успели выключить
        }
        sVpnConnecting = true;
        updateVpnBadge(null);
        new Thread(() -> {
            try {
                final int port = sVpn.connect((n, total) -> runOnUiThread(() -> {
                    if (sVpnConnecting) {
                        updateVpnBadge(n > 1 ? n + "/" + total : null);
                    }
                }));
                runOnUiThread(() -> {
                    if (!sVpnActive) {
                        return;
                    }
                    GeckoTuning.applyProxy(true, port, () -> {
                        if (!sVpnActive) {
                            return;
                        }
                        sVpnConnecting = false;
                        updateVpnBadge(null);
                        Toast.makeText(this, "VPN подключён", Toast.LENGTH_SHORT).show();
                        refreshAfterVpn(reload);
                    });
                });
            } catch (VpnManager.CancelledException e) {
                Log.i(TAG, "VPN connect cancelled");
            } catch (Exception e) {
                Log.e(TAG, "VPN connect failed", e);
                runOnUiThread(() -> onVpnFailed(String.valueOf(e.getMessage())));
            }
        }, "vpn-connect").start();
    }

    private void onVpnFailed(String message) {
        if (!sVpnActive) {
            return;
        }
        // Туннеля нет — выключаем и говорим об этом прямо, чтобы браузер не остался без интернета
        disableVpn(() -> {
        });
        if (isFinishing() || isDestroyed()) {
            return;
        }
        new Glass.Builder(this)
                .setTitle("VPN не подключился и выключен")
                .setMessage(message)
                .setPositiveButton("Ещё раз", (d, w) -> enableVpn())
                .setNegativeButton("Закрыть", null)
                .show();
    }

    /** Если VPN включён, но туннель пропал, подключает его заново. */
    private void checkVpn() {
        if (!sVpnActive || sVpnConnecting || vpnChecking) {
            return;
        }
        vpnChecking = true;
        new Thread(() -> {
            final boolean ok = sVpn.isHealthy();
            runOnUiThread(() -> {
                vpnChecking = false;
                if (!ok && sVpnActive && !sVpnConnecting) {
                    Log.w(TAG, "VPN tunnel is down, reconnecting");
                    connectVpn(false);
                }
            });
        }, "vpn-check").start();
    }

    /** После переключения: не открывшуюся страницу открыть снова, обычную — обновить. */
    private void refreshAfterVpn(boolean reload) {
        if (failedUri != null) {
            load(failedUri);
        } else if (reload && isWebUrl(currentUrl) && !fullscreen) {
            session.reload();
        }
    }

    /** Значок справа вверху: «VPN» — работает, «VPN…» — подключается. */
    private void updateVpnBadge(String detail) {
        TextView badge = findViewById(R.id.vpn_badge);
        badge.setVisibility(sVpnActive && tvMode ? View.VISIBLE : View.GONE);
        badge.setText(!sVpnConnecting ? "VPN" : detail != null ? "VPN… " + detail : "VPN…");
        // На телефоне — маленькая подпись в панели, чтобы не закрывать страницу
        TextView inBar = findViewById(R.id.bar_vpn);
        inBar.setVisibility(sVpnActive && !addressBar.hasFocus() ? View.VISIBLE : View.GONE);
        inBar.setText(sVpnConnecting ? "VPN…" : "VPN");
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
        if (!tvMode) {
            // На телефоне адресная строка всегда внизу
            addressBar.requestFocus();
            InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) {
                imm.showSoftInput(addressBar, InputMethodManager.SHOW_IMPLICIT);
            }
            return;
        }
        cursor.releaseAll();
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        // Без «полноэкранного» режима клавиатуры: он закрывает окно белым полем
        input.setImeOptions(EditorInfo.IME_ACTION_GO | EditorInfo.IME_FLAG_NO_EXTRACT_UI
                | EditorInfo.IME_FLAG_NO_FULLSCREEN);
        input.setHint("Адрес сайта или запрос");
        input.setBackgroundResource(R.drawable.input_bg);
        input.setTextSize(18);
        input.setPadding(Glass.dp(this, 20), 0, Glass.dp(this, 20), 0);
        if (currentUrl != null && !currentUrl.startsWith("resource:")) {
            input.setText(currentUrl);
            input.selectAll();
        }

        FrameLayout box = new FrameLayout(this);
        FrameLayout.LayoutParams inputLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, Glass.dp(this, 48));
        inputLp.setMargins(Glass.dp(this, 20), Glass.dp(this, 14), Glass.dp(this, 20), Glass.dp(this, 4));
        box.addView(input, inputLp);

        final AlertDialog dialog = new Glass.Builder(this)
                .setTitle("Адрес или поиск")
                .setView(box)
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
            // У верхнего края: внизу будет клавиатура
            WindowManager.LayoutParams lp = dialog.getWindow().getAttributes();
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.y = Glass.dp(this, 28);
            lp.width = Glass.width(this, 600, 20);
            dialog.getWindow().setAttributes(lp);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING);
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

        phoneDialog = new Glass.Builder(this)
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
