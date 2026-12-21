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
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ProgressBar;
import android.widget.Toast;

import org.mozilla.geckoview.GeckoResult;
import org.mozilla.geckoview.GeckoRuntime;
import org.mozilla.geckoview.GeckoRuntimeSettings;
import org.mozilla.geckoview.GeckoSession;
import org.mozilla.geckoview.GeckoSessionSettings;
import org.mozilla.geckoview.GeckoView;

import java.util.ArrayList;

public class MainActivity extends Activity {

    private static final String TAG = "BekBrowser";

    static final String HOME_URL = "resource://android/assets/home/index.html";
    private static final String UBO_ID = "uBlock0@raymondhill.net";
    private static final String UBO_URI = "resource://android/assets/extensions/ublock/";

    private static final long LONG_PRESS_MS = 600;
    private static final long EXIT_CONFIRM_MS = 2000;
    private static final int REQ_VOICE = 1;

    private static final String PREF_DESKTOP = "desktop_mode";
    private static final String PREF_LAST_URL = "last_url";
    private static final String PREF_UBO_VERSION = "ubo_version";

    /** Один движок на весь процесс. */
    private static GeckoRuntime sRuntime;

    private SharedPreferences prefs;
    private GeckoView geckoView;
    private GeckoSession session;
    private CursorController cursor;
    private ProgressBar progress;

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
        geckoView = findViewById(R.id.gecko_view);
        progress = findViewById(R.id.progress);
        CursorView cursorView = findViewById(R.id.cursor_view);

        ensureRuntime();

        session = createSession();
        geckoView.setSession(session);
        geckoView.requestFocus();
        cursor = new CursorController(geckoView, cursorView, session);

        String start = urlFromIntent(getIntent());
        if (start == null) {
            start = prefs.getString(PREF_LAST_URL, HOME_URL);
        }
        load(start);
    }

    // ---------------------------------------------------------------- движок

    private void ensureRuntime() {
        if (sRuntime != null) {
            return;
        }
        GeckoRuntimeSettings settings = new GeckoRuntimeSettings.Builder()
                .aboutConfigEnabled(true)
                // Отладка страниц с ПК: Firefox → about:debugging → USB/ADB
                .remoteDebuggingEnabled(true)
                .consoleOutput(true)
                .build();
        sRuntime = GeckoRuntime.create(getApplicationContext(), settings);
        installAdBlocker();
    }

    /** uBlock Origin лежит внутри APK (assets/extensions/ublock) и ставится как встроенное расширение. */
    private void installAdBlocker() {
        sRuntime.getWebExtensionController()
                .ensureBuiltIn(UBO_URI, UBO_ID)
                .accept(
                        ext -> {
                            String version = ext != null && ext.metaData.version != null ? ext.metaData.version : "?";
                            Log.i(TAG, "uBlock Origin готов: " + version);
                            // Сообщаем один раз на каждую новую версию, чтобы не мешать при каждом запуске
                            if (!version.equals(prefs.getString(PREF_UBO_VERSION, ""))) {
                                prefs.edit().putString(PREF_UBO_VERSION, version).apply();
                                runOnUiThread(() -> Toast.makeText(this,
                                        "Блокировщик рекламы включён (uBlock Origin " + version + ")",
                                        Toast.LENGTH_LONG).show());
                            }
                        },
                        e -> {
                            Log.e(TAG, "uBlock Origin не загрузился", e);
                            prefs.edit().remove(PREF_UBO_VERSION).apply();
                            runOnUiThread(() -> new AlertDialog.Builder(this)
                                    .setTitle("Блокировщик рекламы не загрузился")
                                    .setMessage(describe(e))
                                    .setPositiveButton(android.R.string.ok, null)
                                    .show());
                        });
    }

    /** Текст ошибки вместе с причинами — чтобы по фото экрана было понятно, что сломалось. */
    private static String describe(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable t = e;
        for (int depth = 0; t != null && depth < 5; depth++, t = t.getCause()) {
            if (depth > 0) {
                sb.append("\n\nПричина: ");
            }
            sb.append(t.getClass().getSimpleName()).append(": ").append(t.getMessage());
        }
        return sb.toString();
    }

    private GeckoSession createSession() {
        boolean desktop = prefs.getBoolean(PREF_DESKTOP, true);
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
            public GeckoResult<GeckoSession> onNewSession(GeckoSession session, String uri) {
                // Вкладок пока нет: ссылки «в новом окне» открываем здесь же
                geckoView.post(() -> load(uri));
                return null;
            }
        });
        s.setProgressDelegate(new GeckoSession.ProgressDelegate() {
            @Override
            public void onPageStart(GeckoSession session, String url) {
                currentUrl = url;
                progress.setProgress(5);
                progress.setVisibility(View.VISIBLE);
            }

            @Override
            public void onProgressChange(GeckoSession session, int value) {
                progress.setProgress(value);
                progress.setVisibility(value >= 100 ? View.GONE : View.VISIBLE);
            }

            @Override
            public void onPageStop(GeckoSession session, boolean success) {
                progress.setVisibility(View.GONE);
            }
        });
        s.setContentDelegate(new GeckoSession.ContentDelegate() {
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
        String url = urlFromIntent(intent);
        if (url != null) {
            load(url);
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        cursor.releaseAll();
        if (currentUrl != null && !currentUrl.startsWith("about:")) {
            prefs.edit().putString(PREF_LAST_URL, currentUrl).apply();
        }
    }

    @Override
    protected void onDestroy() {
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
        if (fullscreen) {
            session.exitFullScreen();
        } else if (canGoBack) {
            session.goBack();
        } else {
            long now = System.currentTimeMillis();
            if (now - lastBackAtRoot < EXIT_CONFIRM_MS) {
                finish();
            } else {
                lastBackAtRoot = now;
                Toast.makeText(this, "Нажмите «Назад» ещё раз для выхода", Toast.LENGTH_SHORT).show();
            }
        }
    }

    // ---------------------------------------------------------------- меню

    private void showMenu() {
        cursor.releaseAll();
        final boolean desktop = prefs.getBoolean(PREF_DESKTOP, true);
        final ArrayList<String> items = new ArrayList<>();
        final ArrayList<Runnable> actions = new ArrayList<>();

        items.add("Адрес или поиск");
        actions.add(this::showAddressDialog);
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
        items.add("Выход");
        actions.add(this::finish);

        new AlertDialog.Builder(this)
                .setTitle("BekBrowser")
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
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

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Адрес или поиск")
                .setView(input)
                .setPositiveButton("Открыть", (d, w) -> load(UrlUtils.toUrl(input.getText().toString())))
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
