package com.xdreamllc.oplus.hook;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Message;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import android.view.View;
import android.view.Window;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.service.XposedService;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import t3.c;

public final class ColorOs15Fix {
    private static final String TAG = "OplusAssistantHook";
    public static final String GSA_PKG = "com.google.android.googlequicksearchbox";
    public static final String GSA_VIS = "com.google.android.googlequicksearchbox/com.google.android.voiceinteraction.GsaVoiceInteractionService";
    public static final String GSA_VIS_CLASS = "com.google.android.voiceinteraction.GsaVoiceInteractionService";
    public static final String GSA_VRS = "com.google.android.googlequicksearchbox/com.google.android.voicesearch.serviceapi.GoogleRecognitionService";
    public static final String GSA_FLOATY = "com.google.android.apps.search.assistant.surfaces.voice.robin.ui.floaty.activity.FloatyActivity";
    public static final String GSA_C2S_CLASS = "com.google.android.apps.lens.ContextualSearchEntrypoint";
    public static final String OVMS_WAKEUP_PKG = "com.oplus.ovoicemanager.wakeup";
    public static final String BREENO_PKG = "com.heytap.speechassist";

    public static final String ACTION_CONFIG_CHANGED = "com.xdreamllc.oplus.ACTION_CONFIG_CHANGED";
    public static final String ACTION_VOICE_WAKEUP_GEMINI = "com.xdreamllc.oplus.ACTION_VOICE_WAKEUP_GEMINI";
    public static final String GLOBAL_KEY_POWER_MODE = "oplus_hook_power_mode";
    public static final String GLOBAL_KEY_GESTURE_BAR = "oplus_hook_gesture_bar";
    public static final String GLOBAL_KEY_VOICE_WAKEUP = "oplus_hook_voice_wakeup";
    private static final int UNSET_SENTINEL = -999;

    private static final int MSG_POWER_LONG_PRESS_FOR_SPEECH = 1011;
    // 900ms buffer prevents consecutive rapid presses from colliding inside GSA's :search process
    private static final long POWER_DEBOUNCE_MS = 900L;
    private static final long GESTURE_DEBOUNCE_MS = 500L;
    private static final long VOICE_WAKEUP_DEBOUNCE_MS = 1500L;

    private static volatile long lastPowerTriggerMs = 0L;
    private static volatile long lastGestureTriggerMs = 0L;
    private static volatile long lastVoiceWakeupMs = 0L;
    private static volatile long lastC2sServerMs = 0L;
    private static volatile Integer livePowerMode = null;
    private static volatile Boolean liveGestureBar = null;
    private static volatile Boolean liveVoiceWakeup = null;
    private static volatile Context sUiAppContext = null;
    private static volatile Context sProcessContext = null;
    private static final AtomicBoolean CONFIG_RECEIVER_REGISTERED = new AtomicBoolean(false);
    private static final AtomicBoolean SYS_SERVER_INIT_STARTED = new AtomicBoolean(false);
    private static final AtomicBoolean GEMINI_BUSY = new AtomicBoolean(false);
    private static final AtomicBoolean OVMS_HOOKED = new AtomicBoolean(false);
    private static volatile Field cachedRequestIntentField = null;

    private ColorOs15Fix() {
    }

    public static void logD(String msg) {
        XposedInterface api = XposedApi.INSTANCE.frameworkOrNull();
        if (api != null) {
            api.log(3, TAG, msg);
        } else {
            Log.d(TAG, msg);
        }
    }

    public static void logE(String msg, Throwable tr) {
        XposedInterface api = XposedApi.INSTANCE.frameworkOrNull();
        if (api != null) {
            if (tr != null) {
                api.log(6, TAG, msg, tr);
            } else {
                api.log(6, TAG, msg);
            }
        } else {
            if (tr != null) {
                Log.e(TAG, msg, tr);
            } else {
                Log.e(TAG, msg);
            }
        }
    }

    // ==================== UI Status & Settings Helper ====================

    public static boolean isAssistantProperlyConfigured(Context context) {
        if (context == null) {
            return false;
        }
        try {
            ContentResolver cr = context.getContentResolver();
            String assistant = Settings.Secure.getString(cr, "assistant");
            String vis = Settings.Secure.getString(cr, "voice_interaction_service");
            if (assistant == null || !assistant.startsWith(GSA_PKG)) {
                return false;
            }
            if (vis == null || !vis.startsWith(GSA_PKG)) {
                return false;
            }
            return true;
        } catch (Throwable tr) {
            return false;
        }
    }

    public static void applyGoogleVoiceSettings(Context context) {
        if (context == null) {
            return;
        }
        try {
            ContentResolver cr = context.getContentResolver();
            Settings.Secure.putString(cr, "assistant", GSA_VIS);
            Settings.Secure.putString(cr, "voice_recognition_service", GSA_VRS);
            Settings.Secure.putString(cr, "voice_interaction_service", GSA_VIS);
            logD("Applied Google assistant + voice_interaction_service + voice_recognition_service");
        } catch (Throwable tr) {
            logE("applyGoogleVoiceSettings failed: " + tr.getMessage(), null);
        }
    }

    public static boolean ensureGoogleVoiceSettings(Context context, boolean forceToggleVis) {
        if (context == null || !isPackageInstalled(context, GSA_PKG)) {
            return false;
        }
        boolean repaired = false;
        try {
            ContentResolver cr = context.getContentResolver();
            String assistant = Settings.Secure.getString(cr, "assistant");
            String vrs = Settings.Secure.getString(cr, "voice_recognition_service");
            String vis = Settings.Secure.getString(cr, "voice_interaction_service");

            if (assistant == null || !assistant.startsWith(GSA_PKG)) {
                Settings.Secure.putString(cr, "assistant", GSA_VIS);
                repaired = true;
            }
            if (vrs == null || !vrs.startsWith(GSA_PKG)) {
                Settings.Secure.putString(cr, "voice_recognition_service", GSA_VRS);
            }
            if (forceToggleVis) {
                Settings.Secure.putString(cr, "voice_interaction_service", "");
                try {
                    Thread.sleep(40L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                Settings.Secure.putString(cr, "voice_interaction_service", GSA_VIS);
                repaired = true;
                logD("Force-toggled voice_interaction_service to rebind VIMS");
            } else if (vis == null || !vis.startsWith(GSA_PKG)) {
                Settings.Secure.putString(cr, "voice_interaction_service", GSA_VIS);
                repaired = true;
                logD("Self-healed empty/non-GSA voice_interaction_service -> " + GSA_VIS);
            }
        } catch (Throwable tr) {
            logE("ensureGoogleVoiceSettings error: " + tr.getMessage(), null);
        }
        return repaired;
    }

    private static boolean isPackageInstalled(Context context, String pkg) {
        try {
            PackageManager pm = context.getPackageManager();
            // 0x000C0000 = MATCH_DIRECT_BOOT_AWARE | MATCH_DIRECT_BOOT_UNAWARE
            return pm != null && pm.getPackageInfo(pkg, 0x000C0000) != null;
        } catch (Throwable tr) {
            return false;
        }
    }

    // ==================== Real-Time Cross-Process Config Sync (UI <-> system_server <-> SystemUI) ====================

    public static void onUiAppCreate(Context appCtx) {
        if (appCtx != null) {
            sUiAppContext = appCtx;
            sProcessContext = appCtx;
        }
    }

    public static p0.m makeToggleCardClickable(p0.m mod, final boolean currentChecked, final c onCheckedChange) {
        if (mod == null || onCheckedChange == null) {
            return mod;
        }
        return w3.a.q(mod, new t3.a() {
            @Override
            public Object b() {
                onCheckedChange.g(Boolean.valueOf(!currentChecked));
                return i3.l.a;
            }
        });
    }

    public static int uiGetPowerMode(d.a settings) {
        Context ctx = sUiAppContext;
        if (ctx != null) {
            try {
                int globalVal = Settings.Global.getInt(ctx.getContentResolver(), GLOBAL_KEY_POWER_MODE, UNSET_SENTINEL);
                if (globalVal == -1 || globalVal == 0 || globalVal == 1) {
                    return globalVal;
                }
            } catch (Throwable ignored) {
            }
        }
        if (settings != null) {
            SharedPreferences remote = (SharedPreferences) settings.a;
            if (remote != null && remote.contains("power_mode")) {
                return remote.getInt("power_mode", -1);
            }
            SharedPreferences local = (SharedPreferences) settings.b;
            if (local != null && local.contains("power_mode")) {
                return local.getInt("power_mode", -1);
            }
            if (remote != null) {
                return remote.getInt("power_mode", -1);
            }
        }
        return -1;
    }

    public static boolean uiGetGestureEnabled(d.a settings) {
        Context ctx = sUiAppContext;
        if (ctx != null) {
            try {
                int globalVal = Settings.Global.getInt(ctx.getContentResolver(), GLOBAL_KEY_GESTURE_BAR, UNSET_SENTINEL);
                if (globalVal == 0 || globalVal == 1) {
                    return globalVal == 1;
                }
            } catch (Throwable ignored) {
            }
        }
        if (settings != null) {
            SharedPreferences remote = (SharedPreferences) settings.a;
            if (remote != null && remote.contains("gesture_bar_enabled")) {
                return remote.getBoolean("gesture_bar_enabled", false);
            }
            SharedPreferences local = (SharedPreferences) settings.b;
            if (local != null && local.contains("gesture_bar_enabled")) {
                return local.getBoolean("gesture_bar_enabled", false);
            }
            if (remote != null) {
                return remote.getBoolean("gesture_bar_enabled", false);
            }
        }
        return false;
    }

    public static boolean uiGetVoiceWakeupEnabled(d.a settings) {
        Context ctx = sUiAppContext;
        if (ctx != null) {
            try {
                int globalVal = Settings.Global.getInt(ctx.getContentResolver(), GLOBAL_KEY_VOICE_WAKEUP, UNSET_SENTINEL);
                if (globalVal == 0 || globalVal == 1) {
                    return globalVal == 1;
                }
            } catch (Throwable ignored) {
            }
        }
        if (settings != null) {
            SharedPreferences remote = (SharedPreferences) settings.a;
            if (remote != null && remote.contains("voice_wakeup_enabled")) {
                return remote.getBoolean("voice_wakeup_enabled", false);
            }
            SharedPreferences local = (SharedPreferences) settings.b;
            if (local != null && local.contains("voice_wakeup_enabled")) {
                return local.getBoolean("voice_wakeup_enabled", false);
            }
            if (remote != null) {
                return remote.getBoolean("voice_wakeup_enabled", false);
            }
        }
        return false;
    }

    public static void uiOnServiceBind(d.a settings, XposedService service) {
        if (settings == null) {
            return;
        }
        SharedPreferences remote = null;
        if (service != null) {
            try {
                remote = service.getRemotePreferences("oplus_hook_config");
            } catch (Throwable ignored) {
            }
        }
        settings.a = remote;
        // Resolve authoritative state without letting stale local prefs overwrite newer remote/global state!
        int mode = uiGetPowerMode(settings);
        boolean gesture = uiGetGestureEnabled(settings);
        boolean voiceWakeup = uiGetVoiceWakeupEnabled(settings);
        SharedPreferences local = (SharedPreferences) settings.b;
        if (local != null) {
            try {
                local.edit()
                        .putInt("power_mode", mode)
                        .putBoolean("gesture_bar_enabled", gesture)
                        .putBoolean("voice_wakeup_enabled", voiceWakeup)
                        .apply();
            } catch (Throwable ignored) {
            }
        }
        if (remote != null) {
            try {
                remote.edit()
                        .putInt("power_mode", mode)
                        .putBoolean("gesture_bar_enabled", gesture)
                        .putBoolean("voice_wakeup_enabled", voiceWakeup)
                        .apply();
            } catch (Throwable ignored) {
            }
        }
        broadcastConfigChange(mode, gesture, voiceWakeup);
    }

    public static void uiSetPowerMode(d.a settings, int mode) {
        livePowerMode = Integer.valueOf(mode);
        boolean gesture = uiGetGestureEnabled(settings);
        boolean voiceWakeup = uiGetVoiceWakeupEnabled(settings);
        if (settings != null) {
            SharedPreferences remote = (SharedPreferences) settings.a;
            if (remote != null) {
                try {
                    remote.edit().putInt("power_mode", mode).apply();
                } catch (Throwable ignored) {
                }
            }
            SharedPreferences local = (SharedPreferences) settings.b;
            if (local != null) {
                try {
                    local.edit().putInt("power_mode", mode).apply();
                } catch (Throwable ignored) {
                }
            }
        }
        broadcastConfigChange(mode, gesture, voiceWakeup);
    }

    public static void uiSetGestureEnabled(d.a settings, boolean enabled) {
        liveGestureBar = Boolean.valueOf(enabled);
        int mode = uiGetPowerMode(settings);
        boolean voiceWakeup = uiGetVoiceWakeupEnabled(settings);
        if (settings != null) {
            SharedPreferences remote = (SharedPreferences) settings.a;
            if (remote != null) {
                try {
                    remote.edit().putBoolean("gesture_bar_enabled", enabled).apply();
                } catch (Throwable ignored) {
                }
            }
            SharedPreferences local = (SharedPreferences) settings.b;
            if (local != null) {
                try {
                    local.edit().putBoolean("gesture_bar_enabled", enabled).apply();
                } catch (Throwable ignored) {
                }
            }
        }
        broadcastConfigChange(mode, enabled, voiceWakeup);
    }

    public static void uiSetVoiceWakeupEnabled(d.a settings, boolean enabled) {
        liveVoiceWakeup = Boolean.valueOf(enabled);
        int mode = uiGetPowerMode(settings);
        boolean gesture = uiGetGestureEnabled(settings);
        if (settings != null) {
            SharedPreferences remote = (SharedPreferences) settings.a;
            if (remote != null) {
                try {
                    remote.edit().putBoolean("voice_wakeup_enabled", enabled).apply();
                } catch (Throwable ignored) {
                }
            }
            SharedPreferences local = (SharedPreferences) settings.b;
            if (local != null) {
                try {
                    local.edit().putBoolean("voice_wakeup_enabled", enabled).apply();
                } catch (Throwable ignored) {
                }
            }
        }
        broadcastConfigChange(mode, gesture, enabled);
    }

    public static void renderVoiceWakeupSection(final com.xdreamllc.oplus.ui.MainActivity activity, p0.m modifier, e0.o composer) {
        if (activity == null || composer == null) {
            return;
        }
        w3.a.e(composer, androidx.compose.foundation.layout.c.a(modifier, 24.0f));
        activity.l("小布语音唤醒替换", "借壳 ColorOS 硬件 DSP，零耗电语音唤醒 Gemini", composer, 0);
        w3.a.e(composer, androidx.compose.foundation.layout.c.a(modifier, 12.0f));

        composer.S(-0x3a4b5c6d);
        Object remembered = composer.H();
        if (remembered == e0.j.a) {
            remembered = e0.b.k(Boolean.valueOf(uiGetVoiceWakeupEnabled(activity.v)));
            composer.b0(remembered);
        }
        final e0.z0 state = (e0.z0) remembered;
        composer.p(false);

        boolean checked = ((Boolean) state.getValue()).booleanValue();
        activity.m(
                "启用语音唤醒替换",
                "喊「小布小布」直呼 Gemini 语音模式",
                checked,
                new c() {
                    @Override
                    public Object g(Object obj) {
                        boolean next = (obj instanceof Boolean) && ((Boolean) obj).booleanValue();
                        state.setValue(Boolean.valueOf(next));
                        uiSetVoiceWakeupEnabled(activity.v, next);
                        return i3.l.a;
                    }
                },
                composer,
                0);
        w3.a.e(composer, androidx.compose.foundation.layout.c.a(modifier, 12.0f));
        activity.h(
                "开启后需在系统设置开启「小布语音唤醒」并在 LSPosed 勾选「语音唤醒」(com.oplus.ovoicemanager.wakeup)。喊「小布小布」只唤醒 Gemini，关闭即恢复小布助手。",
                composer,
                0);
    }

    public static void applyZhouErWindowTheme(Activity activity) {
        if (activity == null) {
            return;
        }
        try {
            Window window = activity.getWindow();
            if (window == null) {
                return;
            }
            View decor = window.getDecorView();
            if (decor == null) {
                return;
            }
            Bitmap bmp = null;
            InputStream is = null;
            try {
                is = activity.getAssets().open("zhouer_watermark.png");
                bmp = BitmapFactory.decodeStream(is);
            } catch (Throwable ignored) {
            } finally {
                if (is != null) {
                    try {
                        is.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
            final Bitmap watermark = bmp;
            final GradientDrawable bgGrad = new GradientDrawable(
                    GradientDrawable.Orientation.TOP_BOTTOM,
                    new int[]{0xFFFFFDF8, 0xFFFDF5E8, 0xFFFAF0DE});
            final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);

            Drawable themedBg = new Drawable() {
                @Override
                public void draw(Canvas canvas) {
                    Rect bounds = getBounds();
                    if (bounds == null || bounds.width() <= 0 || bounds.height() <= 0) {
                        return;
                    }
                    bgGrad.setBounds(bounds);
                    bgGrad.draw(canvas);
                    if (watermark != null && !watermark.isRecycled()) {
                        float bw = (float) watermark.getWidth();
                        float bh = (float) watermark.getHeight();
                        if (bw > 0f && bh > 0f) {
                            float targetW = bounds.width() * 0.70f;
                            float targetH = targetW * (bh / bw);
                            float left = bounds.right - targetW + (bounds.width() * 0.04f);
                            float top = bounds.bottom - targetH - (bounds.height() * 0.02f);
                            canvas.drawBitmap(watermark, null, new RectF(left, top, left + targetW, top + targetH), bmpPaint);
                        }
                    }
                }

                @Override
                public void setAlpha(int alpha) {
                    bmpPaint.setAlpha(alpha);
                }

                @Override
                public void setColorFilter(ColorFilter colorFilter) {
                    bmpPaint.setColorFilter(colorFilter);
                }

                @Override
                public int getOpacity() {
                    return -1;
                }
            };
            decor.setBackground(themedBg);
        } catch (Throwable tr) {
            logE("applyZhouErWindowTheme failed: " + tr.getMessage(), null);
        }
    }

    private static void broadcastConfigChange(int mode, boolean gestureEnabled, boolean voiceWakeupEnabled) {
        Context ctx = sUiAppContext;
        if (ctx == null) {
            return;
        }
        try {
            Intent intent = new Intent(ACTION_CONFIG_CHANGED);
            intent.putExtra("power_mode", mode);
            intent.putExtra("gesture_bar_enabled", gestureEnabled);
            intent.putExtra("voice_wakeup_enabled", voiceWakeupEnabled);
            // FLAG_RECEIVER_REGISTERED_ONLY (0x40000000) | FLAG_RECEIVER_FOREGROUND (0x10000000)
            intent.addFlags(0x50000000);
            ctx.sendBroadcast(intent);
        } catch (Throwable tr) {
            logE("broadcastConfigChange failed: " + tr.getMessage(), null);
        }
    }

    public static int getEffectivePowerMode() {
        Integer cached = livePowerMode;
        if (cached != null) {
            return cached.intValue();
        }
        Context ctx = getAnyContext();
        if (ctx != null) {
            try {
                int globalVal = Settings.Global.getInt(ctx.getContentResolver(), GLOBAL_KEY_POWER_MODE, UNSET_SENTINEL);
                if (globalVal == -1 || globalVal == 0 || globalVal == 1) {
                    return globalVal;
                }
            } catch (Throwable ignored) {
            }
        }
        SharedPreferences remote = w3.a.a;
        if (remote != null) {
            try {
                return remote.getInt("power_mode", -1);
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    public static boolean isEffectiveGestureBarEnabled() {
        Boolean cached = liveGestureBar;
        if (cached != null) {
            return cached.booleanValue();
        }
        Context ctx = getAnyContext();
        if (ctx != null) {
            try {
                int globalVal = Settings.Global.getInt(ctx.getContentResolver(), GLOBAL_KEY_GESTURE_BAR, UNSET_SENTINEL);
                if (globalVal == 0 || globalVal == 1) {
                    return globalVal == 1;
                }
            } catch (Throwable ignored) {
            }
        }
        SharedPreferences remote = w3.a.a;
        if (remote != null) {
            try {
                return remote.getBoolean("gesture_bar_enabled", false);
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    public static boolean isEffectiveVoiceWakeupEnabled() {
        Boolean cached = liveVoiceWakeup;
        if (cached != null) {
            return cached.booleanValue();
        }
        Context ctx = getAnyContext();
        if (ctx != null) {
            try {
                int globalVal = Settings.Global.getInt(ctx.getContentResolver(), GLOBAL_KEY_VOICE_WAKEUP, UNSET_SENTINEL);
                if (globalVal == 0 || globalVal == 1) {
                    return globalVal == 1;
                }
            } catch (Throwable ignored) {
            }
        }
        SharedPreferences remote = w3.a.a;
        if (remote != null) {
            try {
                return remote.getBoolean("voice_wakeup_enabled", false);
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    private static Context getAnyContext() {
        Context ctx = SystemContextHooker.INSTANCE.getContext();
        if (ctx != null) {
            return ctx;
        }
        ctx = sProcessContext;
        if (ctx != null) {
            return ctx;
        }
        ctx = resolveContext(null);
        if (ctx != null) {
            sProcessContext = ctx;
        }
        return ctx;
    }

    private static void registerLiveConfigReceiverIfNeeded(final Context ctx, final boolean isSystemServer) {
        if (ctx == null || !CONFIG_RECEIVER_REGISTERED.compareAndSet(false, true)) {
            return;
        }
        sProcessContext = ctx;
        try {
            IntentFilter filter = new IntentFilter(ACTION_CONFIG_CHANGED);
            if (isSystemServer) {
                filter.addAction(ACTION_VOICE_WAKEUP_GEMINI);
            }
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    if (intent == null) {
                        return;
                    }
                    String action = intent.getAction();
                    if (isSystemServer && ACTION_VOICE_WAKEUP_GEMINI.equals(action)) {
                        logD("Received hardware-DSP voice wakeup broadcast -> triggering Gemini in voice mode");
                        triggerGeminiVoiceAsync();
                        return;
                    }
                    boolean hasMode = intent.hasExtra("power_mode");
                    boolean hasGesture = intent.hasExtra("gesture_bar_enabled");
                    boolean hasVoice = intent.hasExtra("voice_wakeup_enabled");
                    if (hasMode) {
                        int pm = intent.getIntExtra("power_mode", -1);
                        livePowerMode = Integer.valueOf(pm);
                        if (isSystemServer) {
                            long token = Binder.clearCallingIdentity();
                            try {
                                Settings.Global.putInt(ctx.getContentResolver(), GLOBAL_KEY_POWER_MODE, pm);
                            } catch (Throwable ignored) {
                            } finally {
                                Binder.restoreCallingIdentity(token);
                            }
                            if (pm == 0) {
                                healAndBindAsync("uiSwitchToGemini");
                            }
                        }
                    }
                    if (hasGesture) {
                        boolean gb = intent.getBooleanExtra("gesture_bar_enabled", false);
                        liveGestureBar = Boolean.valueOf(gb);
                        if (isSystemServer) {
                            long token = Binder.clearCallingIdentity();
                            try {
                                Settings.Global.putInt(ctx.getContentResolver(), GLOBAL_KEY_GESTURE_BAR, gb ? 1 : 0);
                            } catch (Throwable ignored) {
                            } finally {
                                Binder.restoreCallingIdentity(token);
                            }
                        }
                    }
                    if (hasVoice) {
                        boolean vw = intent.getBooleanExtra("voice_wakeup_enabled", false);
                        liveVoiceWakeup = Boolean.valueOf(vw);
                        if (isSystemServer) {
                            long token = Binder.clearCallingIdentity();
                            try {
                                Settings.Global.putInt(ctx.getContentResolver(), GLOBAL_KEY_VOICE_WAKEUP, vw ? 1 : 0);
                            } catch (Throwable ignored) {
                            } finally {
                                Binder.restoreCallingIdentity(token);
                            }
                            if (vw) {
                                healAndBindAsync("uiEnableVoiceWakeup");
                            }
                        }
                    }
                    logD("Live config updated (" + (isSystemServer ? "system_server" : "client") + "): powerMode=" + livePowerMode + ", gestureBar=" + liveGestureBar + ", voiceWakeup=" + liveVoiceWakeup);
                }
            };
            try {
                // 2 = Context.RECEIVER_EXPORTED (required on Android 14 / 15 for cross-app broadcasts)
                ctx.registerReceiver(receiver, filter, 2);
            } catch (Throwable tr) {
                ctx.registerReceiver(receiver, filter);
            }
            logD("Registered live config receiver in " + (isSystemServer ? "system_server" : "SystemUI"));
        } catch (Throwable tr) {
            CONFIG_RECEIVER_REGISTERED.set(false);
            logE("registerLiveConfigReceiver failed: " + tr.getMessage(), null);
        }
    }

    // ==================== Boot & User-Unlock Self-Heal ====================

    public static void startSystemServerInitThread() {
        if (!SYS_SERVER_INIT_STARTED.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                // Poll until ActivityManagerService is up and registerReceiver succeeds in system_server
                for (int attempt = 1; attempt <= 40; attempt++) {
                    try {
                        Thread.sleep(attempt <= 5 ? 1000L : 1500L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                    try {
                        Context ctx = SystemContextHooker.INSTANCE.getContext();
                        if (ctx == null) {
                            ctx = resolveContext(null);
                        }
                        if (ctx == null) {
                            continue;
                        }
                        if (!CONFIG_RECEIVER_REGISTERED.get()) {
                            registerLiveConfigReceiverIfNeeded(ctx, true);
                        }
                        if (CONFIG_RECEIVER_REGISTERED.get()) {
                            // Seed Settings.Global from RemotePreferences if unset
                            long token = Binder.clearCallingIdentity();
                            try {
                                ContentResolver cr = ctx.getContentResolver();
                                SharedPreferences remote = w3.a.a;
                                if (remote != null) {
                                    int curPm = Settings.Global.getInt(cr, GLOBAL_KEY_POWER_MODE, UNSET_SENTINEL);
                                    if (curPm == UNSET_SENTINEL && remote.contains("power_mode")) {
                                        int seedPm = remote.getInt("power_mode", -1);
                                        Settings.Global.putInt(cr, GLOBAL_KEY_POWER_MODE, seedPm);
                                        livePowerMode = Integer.valueOf(seedPm);
                                    }
                                    int curGb = Settings.Global.getInt(cr, GLOBAL_KEY_GESTURE_BAR, UNSET_SENTINEL);
                                    if (curGb == UNSET_SENTINEL && remote.contains("gesture_bar_enabled")) {
                                        boolean seedGb = remote.getBoolean("gesture_bar_enabled", false);
                                        Settings.Global.putInt(cr, GLOBAL_KEY_GESTURE_BAR, seedGb ? 1 : 0);
                                        liveGestureBar = Boolean.valueOf(seedGb);
                                    }
                                    int curVw = Settings.Global.getInt(cr, GLOBAL_KEY_VOICE_WAKEUP, UNSET_SENTINEL);
                                    if (curVw == UNSET_SENTINEL && remote.contains("voice_wakeup_enabled")) {
                                        boolean seedVw = remote.getBoolean("voice_wakeup_enabled", false);
                                        Settings.Global.putInt(cr, GLOBAL_KEY_VOICE_WAKEUP, seedVw ? 1 : 0);
                                        liveVoiceWakeup = Boolean.valueOf(seedVw);
                                    }
                                }
                            } catch (Throwable ignored) {
                            } finally {
                                Binder.restoreCallingIdentity(token);
                            }
                            try {
                                IntentFilter filter = new IntentFilter("android.intent.action.USER_UNLOCKED");
                                ctx.registerReceiver(new BroadcastReceiver() {
                                    @Override
                                    public void onReceive(Context c, Intent intent) {
                                        healAndBindAsync("USER_UNLOCKED");
                                    }
                                }, filter);
                            } catch (Throwable ignored) {
                            }
                            healAndBindAsync("sysServerInit#" + attempt);
                            return;
                        }
                    } catch (Throwable tr) {
                        logE("SysServerInit attempt " + attempt + " error: " + tr.getMessage(), null);
                    }
                }
            }
        }, "OplusHook-SysServerInit");
        t.setDaemon(true);
        t.start();
    }

    public static void onSystemReady() {
        startSystemServerInitThread();
    }

    static void healAndBindAsync(final String reason) {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    if (HookGuard.INSTANCE.powerMode() != 0) {
                        return;
                    }
                    Context ctx = SystemContextHooker.INSTANCE.getContext();
                    if (ctx == null) {
                        return;
                    }
                    long token = Binder.clearCallingIdentity();
                    try {
                        ensureGoogleVoiceSettings(ctx, false);
                        Object vims = getVimsInterface();
                        if (vims != null && !isGsaActiveInVims(vims)) {
                            logD("VIMS inactive on " + reason + "; toggling VIS to trigger bind");
                            ensureGoogleVoiceSettings(ctx, true);
                        } else {
                            logD("VIMS verified active on " + reason);
                        }
                    } finally {
                        Binder.restoreCallingIdentity(token);
                    }
                } catch (Throwable tr) {
                    logE("healAndBindAsync(" + reason + ") error: " + tr.getMessage(), null);
                }
            }
        }, "OplusHook-HealBind");
        t.setDaemon(true);
        t.start();
    }

    // ==================== VIMS Protection + Lockscreen Whitelist + Anti-Zombie Shield ====================

    public static void hookVimsProtection(ClassLoader cl) {
        startSystemServerInitThread();
        XposedApi api = XposedApi.INSTANCE;
        try {
            Class<?> stubCls = api.findClass("com.android.server.voiceinteraction.VoiceInteractionManagerService$VoiceInteractionManagerServiceStub", cl);
            if (stubCls != null) {
                int c1 = api.hookAllMethods(stubCls, "setCurInteractor", new HookCallback(10));
                int c2 = api.hookAllMethods(stubCls, "handleUserStop", new HookCallback(11));
                logD("Hooked VIMS protection: setCurInteractor=" + c1 + ", handleUserStop=" + c2);
            } else {
                logE("VimsProtection: VoiceInteractionManagerServiceStub not found", null);
            }
        } catch (Throwable tr) {
            logE("hookVimsProtection failed: " + tr.getMessage(), tr);
        }

        // Unblock ColorOS 15 OplusInterceptLockScreenWindow so Gemini FloatyActivity can render on lockscreen!
        try {
            Class<?> lockWinCls = api.findClass("com.android.server.wm.OplusInterceptLockScreenWindow", cl);
            if (lockWinCls != null) {
                int c3 = api.hookAllMethods(lockWinCls, "preCheckInterceptCondition", new HookCallback(12));
                logD("Hooked OplusInterceptLockScreenWindow.preCheckInterceptCondition=" + c3);
            }
        } catch (Throwable tr) {
            logE("Hook OplusInterceptLockScreenWindow failed: " + tr.getMessage(), null);
        }

        // Anti-Zombie Shield: prevent delayed/queued GSA FloatyActivity from stealing screen after Circle to Search!
        try {
            Class<?> starterCls = api.findClass("com.android.server.wm.ActivityStarter", cl);
            if (starterCls != null) {
                int c4 = api.hookAllMethods(starterCls, "executeRequest", new HookCallback(13));
                logD("Hooked ActivityStarter.executeRequest anti-zombie shield=" + c4);
            }
        } catch (Throwable tr) {
            logE("Hook ActivityStarter.executeRequest failed: " + tr.getMessage(), null);
        }
    }

    static Object onSetCurInteractor(XposedInterface.Chain chain) throws Throwable {
        try {
            Object arg0 = chain.getArg(0);
            if (arg0 == null && (HookGuard.INSTANCE.powerMode() == 0 || isEffectiveVoiceWakeupEnabled())) {
                Context ctx = SystemContextHooker.INSTANCE.getContext();
                if (ctx != null && isPackageInstalled(ctx, GSA_PKG)) {
                    // If the user is actively inside System Settings / Default App Picker manually switching
                    // default assistant (e.g. back to Breeno/小布 or None), respect their explicit choice!
                    if (isUserInAssistantSettings(ctx)) {
                        logD("Allowing user-initiated default assistant change in Settings");
                        return chain.proceed();
                    }
                    logD("VIMS tried to clear voice_interaction_service (setCurInteractor null); preserving Google");
                    long token = Binder.clearCallingIdentity();
                    try {
                        ensureGoogleVoiceSettings(ctx, false);
                    } finally {
                        Binder.restoreCallingIdentity(token);
                    }
                    return null;
                }
            }
        } catch (Throwable tr) {
            logE("onSetCurInteractor error: " + tr.getMessage(), null);
        }
        return chain.proceed();
    }

    private static boolean isUserInAssistantSettings(Context ctx) {
        if (ctx == null) {
            return false;
        }
        long token = Binder.clearCallingIdentity();
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService("activity");
            if (am == null) {
                return false;
            }
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(2);
            if (tasks == null || tasks.isEmpty()) {
                return false;
            }
            ActivityManager.RunningTaskInfo top = tasks.get(0);
            if (top != null && top.topActivity != null) {
                String pkg = top.topActivity.getPackageName();
                return "com.android.settings".equals(pkg)
                        || "com.android.permissioncontroller".equals(pkg)
                        || "com.google.android.permissioncontroller".equals(pkg)
                        || "com.oplus.uxdesign".equals(pkg);
            }
        } catch (Throwable ignored) {
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        return false;
    }

    static Object onHandleUserStop(XposedInterface.Chain chain) throws Throwable {
        Object res = chain.proceed();
        try {
            Object arg0 = chain.getArg(0);
            if (GSA_PKG.equals(arg0) && HookGuard.INSTANCE.powerMode() == 0) {
                final Object stubObj = chain.getThisObject();
                Thread t = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            Thread.sleep(350L);
                            Context ctx = SystemContextHooker.INSTANCE.getContext();
                            long token = Binder.clearCallingIdentity();
                            try {
                                if (ctx != null) {
                                    ensureGoogleVoiceSettings(ctx, false);
                                }
                                if (stubObj != null) {
                                    Method m = findMethod(stubObj.getClass(), "switchImplementationIfNeeded", Boolean.TYPE);
                                    if (m != null) {
                                        m.invoke(stubObj, Boolean.TRUE);
                                        logD("Rebound VIMS Google service after background cleanup");
                                    }
                                }
                            } finally {
                                Binder.restoreCallingIdentity(token);
                            }
                        } catch (Throwable tr) {
                            logE("handleUserStop recovery error: " + tr.getMessage(), null);
                        }
                    }
                }, "OplusHook-VimsRebind");
                t.setDaemon(true);
                t.start();
            }
        } catch (Throwable tr) {
            logE("onHandleUserStop error: " + tr.getMessage(), null);
        }
        return res;
    }

    static Object onPreCheckLockscreenIntercept(XposedInterface.Chain chain) throws Throwable {
        try {
            Object pkgObj = chain.getArg(1);
            if (GSA_PKG.equals(pkgObj)) {
                HookGuard guard = HookGuard.INSTANCE;
                if (guard.shouldInterceptPowerButton() || guard.shouldInterceptGestureBar()) {
                    // Return false => treat GSA like a trusted system assistant on lockscreen (never hide FloatyActivity!)
                    return Boolean.FALSE;
                }
            }
        } catch (Throwable ignored) {
        }
        return chain.proceed();
    }

    static Object onActivityStarterExecuteRequest(XposedInterface.Chain chain) throws Throwable {
        long c2sMs = lastC2sServerMs;
        if (c2sMs != 0L && c2sMs > lastPowerTriggerMs) {
            long age = SystemClock.uptimeMillis() - c2sMs;
            if (age < 25000L) {
                try {
                    Object req = chain.getArg(0);
                    if (req != null) {
                        Intent intent = extractRequestIntent(req);
                        if (intent != null) {
                            ComponentName cn = intent.getComponent();
                            if (cn != null && GSA_FLOATY.equals(cn.getClassName())) {
                                Context ctx = SystemContextHooker.INSTANCE.getContext();
                                if (age < 4500L || isTopTaskMatching(ctx, GSA_C2S_CLASS)) {
                                    logD("Blocked zombie FloatyActivity from stealing screen from Circle to Search (age=" + age + "ms)");
                                    hideCurrentVimsSessionAsync();
                                    return Integer.valueOf(0);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        return chain.proceed();
    }

    private static Intent extractRequestIntent(Object req) {
        try {
            Field f = cachedRequestIntentField;
            if (f == null) {
                f = req.getClass().getDeclaredField("intent");
                f.setAccessible(true);
                cachedRequestIntentField = f;
            }
            Object val = f.get(req);
            return (val instanceof Intent) ? (Intent) val : null;
        } catch (Throwable tr) {
            return null;
        }
    }

    // Called inside system_server right when ContextualSearchManagerStub.startContextualSearch begins
    public static void onServerStartContextualSearch() {
        lastC2sServerMs = SystemClock.uptimeMillis();
        long token = Binder.clearCallingIdentity();
        try {
            Context ctx = SystemContextHooker.INSTANCE.getContext();
            Object vims = getVimsInterface();
            hideCurrentVimsSession(vims);
            int removed = removeTasksMatching(ctx, GSA_FLOATY);
            if (removed > 0) {
                logD("Purged " + removed + " active/zombie Gemini FloatyActivity task(s) before Circle to Search");
            }
        } catch (Throwable tr) {
            logE("onServerStartContextualSearch cleanup error: " + tr.getMessage(), null);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
    }

    // ==================== SystemUI Gesture Bar (ColorOS 15 + 14) ====================

    public static void hookGestureBar(ClassLoader cl) {
        XposedApi api = XposedApi.INSTANCE;
        int totalHooked = 0;

        Class<?> controllerCls = api.findClass("com.oplus.systemui.navigationbar.gesture.otherbusiness.GestureHomeHandleEventController", cl);
        if (controllerCls != null) {
            int n1 = api.hookAllMethods(controllerCls, "hasListeners", new HookCallback(20));
            int n2 = api.hookAllMethods(controllerCls, "onLongClick", new HookCallback(21));
            totalHooked += (n1 + n2);
            logD("GestureBarHooker(COS15): hooked GestureHomeHandleEventController hasListeners=" + n1 + ", onLongClick=" + n2);
        }

        Class<?> speedCls = api.findClass("com.oplus.systemui.navigationbar.gesture.otherbusiness.SpeedChassistMainBusiness", cl);
        if (speedCls != null) {
            int n3 = api.hookAllMethods(speedCls, "onHomeHandlerLongPress", new HookCallback(22));
            totalHooked += n3;
            logD("GestureBarHooker(COS15): hooked SpeedChassistMainBusiness.onHomeHandlerLongPress=" + n3);
        }

        Class<?> ocrCls = api.findClass("com.oplus.systemui.navigationbar.ocrscreen.OplusOcrScreenBusiness", cl);
        if (ocrCls != null) {
            int n4 = api.hookAllMethods(ocrCls, "onLongPressed", new HookCallback(22));
            totalHooked += n4;
            logD("GestureBarHooker(COS14): hooked OplusOcrScreenBusiness.onLongPressed=" + n4);
        }

        if (totalHooked == 0) {
            logE("GestureBarHooker: no gesture bar target classes found in SystemUI", null);
        }

        // Proactively attach live config receiver in SystemUI as soon as Application context is ready
        Thread regThread = new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 15; i++) {
                    Context sysUiCtx = resolveContext(null);
                    if (sysUiCtx != null) {
                        registerLiveConfigReceiverIfNeeded(sysUiCtx, false);
                        return;
                    }
                    try {
                        Thread.sleep(400L);
                    } catch (InterruptedException ie) {
                        return;
                    }
                }
            }
        }, "OplusHook-SysUiCfg");
        regThread.setDaemon(true);
        regThread.start();
    }

    static Object onGestureHasListeners(XposedInterface.Chain chain) throws Throwable {
        if (HookGuard.INSTANCE.shouldInterceptGestureBar()) {
            return Boolean.TRUE;
        }
        return chain.proceed();
    }

    static Object onGestureLongPress(XposedInterface.Chain chain, int entryPoint, boolean notifyLauncher) throws Throwable {
        if (!HookGuard.INSTANCE.shouldInterceptGestureBar()) {
            return chain.proceed();
        }
        Object thisObj = chain.getThisObject();
        if (notifyLauncher && thisObj != null) {
            notifyOverviewProxyLongPress(thisObj.getClass().getClassLoader());
        }
        handleCircleToSearchTrigger(thisObj, entryPoint);
        return null;
    }

    private static void notifyOverviewProxyLongPress(ClassLoader cl) {
        if (cl == null) {
            return;
        }
        try {
            Class<?> depCls = XposedApi.INSTANCE.findClass("com.android.systemui.Dependency", cl);
            Class<?> proxyCls = XposedApi.INSTANCE.findClass("com.android.systemui.recents.OverviewProxyService", cl);
            if (depCls != null && proxyCls != null) {
                Method getMethod = depCls.getMethod("get", Class.class);
                Object proxy = getMethod.invoke(null, proxyCls);
                if (proxy != null) {
                    Method notify = proxyCls.getMethod("notifyHomeHandleTriggerLongPress");
                    notify.invoke(proxy);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void handleCircleToSearchTrigger(Object thisObj, final int entryPoint) {
        long now = SystemClock.uptimeMillis();
        long prev = lastGestureTriggerMs;
        if (prev != 0L && (now - prev) < GESTURE_DEBOUNCE_MS) {
            logD("CircleToSearch debounced (" + (now - prev) + "ms)");
            return;
        }
        lastGestureTriggerMs = now;

        Context ctx = resolveContext(thisObj);
        if (ctx != null) {
            registerLiveConfigReceiverIfNeeded(ctx, false);
            w3.a.L(ctx);
        }
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                triggerCircleToSearch(entryPoint);
            }
        }, "OplusHook-C2S");
        t.setDaemon(true);
        t.start();
    }

    // ==================== Power Button & Virtual Home Key (system_server) ====================

    public static void hookButtons(ClassLoader cl) {
        XposedApi api = XposedApi.INSTANCE;

        try {
            Class<?> speechCls = api.findClass("com.android.server.policy.PhoneWindowManagerExtImpl$OplusSpeechHandler", cl);
            if (speechCls != null) {
                Method m = api.getMethod(speechCls, "handleMessage", Message.class);
                api.hook(m, new HookCallback(30));
                logD("Hooked OplusSpeechHandler.handleMessage");
            } else {
                logE("OplusSpeechHandler class not found", null);
            }
        } catch (Throwable tr) {
            logE("Hook OplusSpeechHandler failed: " + tr.getMessage(), null);
        }

        try {
            Class<?> homeCls = api.findClass("com.android.server.policy.PhoneWindowManagerExtImpl$HomeKeyLongPressRunnable", cl);
            if (homeCls != null) {
                Method m = api.getMethod(homeCls, "run");
                api.hook(m, new HookCallback(31));
                logD("Hooked HomeKeyLongPressRunnable.run (3-button Home key)");
            }
        } catch (Throwable tr) {
            logE("Hook HomeKeyLongPressRunnable failed: " + tr.getMessage(), null);
        }

        try {
            Class<?> pwmCls = api.findClass("com.android.server.policy.PhoneWindowManager", cl);
            if (pwmCls != null) {
                Method m = findMethod(pwmCls, "powerLongPress", Long.TYPE);
                if (m != null) {
                    api.deoptimize(m);
                    api.hook(m, new HookCallback(32));
                    logD("Hooked PhoneWindowManager.powerLongPress(long) [assist-only filter]");
                }
            }
        } catch (Throwable tr) {
            logD("Optional PhoneWindowManager.powerLongPress(long) hook skipped: " + tr.getMessage());
        }
    }

    static Object onOplusSpeechMessage(XposedInterface.Chain chain) throws Throwable {
        try {
            Object arg0 = chain.getArg(0);
            Message msg = (arg0 instanceof Message) ? (Message) arg0 : null;
            if (msg != null && msg.what == MSG_POWER_LONG_PRESS_FOR_SPEECH && HookGuard.INSTANCE.shouldInterceptPowerButton()) {
                Object handlerObj = chain.getThisObject();
                Object extImpl = getOuterInstance(handlerObj);
                if (extImpl != null) {
                    setBooleanField(extImpl, "mClearPowerKeyDownRecord", true);
                    setBooleanField(extImpl, "mSpeechLongPressHandled", true);
                }
                handlePowerLongPress();
                return null;
            }
        } catch (Throwable tr) {
            logE("onOplusSpeechMessage error: " + tr.getMessage(), null);
        }
        return chain.proceed();
    }

    static Object onHomeKeyLongPress(XposedInterface.Chain chain) throws Throwable {
        try {
            if (HookGuard.INSTANCE.shouldInterceptGestureBar()) {
                Object runnableObj = chain.getThisObject();
                Object extImpl = getOuterInstance(runnableObj);
                if (extImpl != null) {
                    setBooleanField(extImpl, "mHomeConsumed", true);
                }
                logD("3-button Home long-press intercepted -> Circle to Search");
                handleCircleToSearchTrigger(extImpl, 2);
                return null;
            }
        } catch (Throwable tr) {
            logE("onHomeKeyLongPress error: " + tr.getMessage(), null);
        }
        return chain.proceed();
    }

    static Object onAospPowerLongPress(XposedInterface.Chain chain) throws Throwable {
        try {
            if (HookGuard.INSTANCE.shouldInterceptPowerButton()) {
                Object pwm = chain.getThisObject();
                if (pwm != null) {
                    Method m = findMethod(pwm.getClass(), "getResolvedLongPressOnPowerBehavior");
                    if (m != null) {
                        Object res = m.invoke(pwm);
                        int behavior = (res instanceof Integer) ? ((Integer) res).intValue() : -1;
                        if (behavior == 4 || behavior == 5) {
                            setBooleanField(pwm, "mPowerKeyHandled", true);
                            handlePowerLongPress();
                            return null;
                        }
                    }
                }
            }
        } catch (Throwable tr) {
            logE("onAospPowerLongPress error: " + tr.getMessage(), null);
        }
        return chain.proceed();
    }

    // ==================== Gemini & Circle to Search Core Execution ====================

    private static void handlePowerLongPress() {
        final int mode = HookGuard.INSTANCE.powerMode();
        if (mode == -1) {
            return;
        }
        long now = SystemClock.uptimeMillis();
        long prev = lastPowerTriggerMs;
        if (prev != 0L && (now - prev) < POWER_DEBOUNCE_MS) {
            logD("Power long-press buffered/debounced: " + (now - prev) + "ms");
            return;
        }
        if (mode == 0 && GEMINI_BUSY.get()) {
            logD("Gemini invocation already in progress; skipping overlapping press");
            return;
        }
        lastPowerTriggerMs = now;

        final Context ctx = SystemContextHooker.INSTANCE.getContext();
        if (ctx != null) {
            w3.a.L(ctx);
        }

        if (mode == 1) {
            onServerStartContextualSearch();
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    triggerCircleToSearch(2);
                }
            }, "OplusHook-PowerC2S");
            t.setDaemon(true);
            t.start();
            return;
        }

        if (mode == 0) {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    triggerGeminiWorker(ctx, false);
                }
            }, "OplusHook-Gemini");
            t.setDaemon(true);
            t.start();
        }
    }

    public static void triggerGeminiVoiceAsync() {
        long now = SystemClock.uptimeMillis();
        if (now - lastVoiceWakeupMs < VOICE_WAKEUP_DEBOUNCE_MS) {
            logD("Ignoring duplicate voice wakeup within debounce window");
            return;
        }
        lastVoiceWakeupMs = now;
        lastPowerTriggerMs = now;
        final Context ctx = SystemContextHooker.INSTANCE.getContext();
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                triggerGeminiWorker(ctx, true);
            }
        }, "OplusHook-VoiceGemini");
        t.setDaemon(true);
        t.start();
    }

    public static void triggerCircleToSearch(int entryPoint) {
        try {
            IBinder binder = getServiceBinder("contextual_search");
            if (binder == null) {
                logE("ContextualSearchService binder is null", null);
                return;
            }
            Class<?> stubCls = Class.forName("android.app.contextualsearch.IContextualSearchManager$Stub");
            Object service = stubCls.getMethod("asInterface", IBinder.class).invoke(null, binder);
            Class<?> ifaceCls = Class.forName("android.app.contextualsearch.IContextualSearchManager");
            logD("triggerCircleToSearch(entryPoint=" + entryPoint + ") UID=" + Process.myUid());
            ifaceCls.getDeclaredMethod("startContextualSearch", Integer.TYPE).invoke(service, Integer.valueOf(entryPoint));
            logD("Triggered Circle to Search successfully");
        } catch (Throwable tr) {
            logE("triggerCircleToSearch failed, falling back to w3.a.W()", tr);
            w3.a.W();
        }
    }

    private static void triggerGeminiWorker(Context ctx, boolean voiceMode) {
        if (!GEMINI_BUSY.compareAndSet(false, true)) {
            return;
        }
        if (ctx == null) {
            ctx = resolveContext(null);
        }
        if (ctx == null) {
            GEMINI_BUSY.set(false);
            logE("No Context available for Gemini trigger", null);
            return;
        }

        if (voiceMode) {
            // Give OVoiceManagerService ~140ms to finish releasing AudioRecord / DSP secondary verifier
            // so Gemini acquires the microphone cleanly without AUDIO_SOURCE_BUSY fallback to text mode
            try {
                Thread.sleep(140L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        long token = Binder.clearCallingIdentity();
        ServiceConnection holdConn = null;
        boolean holdBound = false;
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService("power");
            KeyguardManager km = (KeyguardManager) ctx.getSystemService("keyguard");
            boolean interactive = (pm == null) || pm.isInteractive();
            boolean keyguardLocked = (km != null) && km.isKeyguardLocked();

            // 1. Always wake display & keep bright when invoked from screen-off / Dozing / Lockscreen
            if ((!interactive || keyguardLocked) && pm != null) {
                try {
                    // FULL_WAKE_LOCK (0x1a) | ACQUIRE_CAUSES_WAKEUP (0x10000000) | ON_AFTER_RELEASE (0x20000000)
                    PowerManager.WakeLock wl = pm.newWakeLock(0x3000001a, "OplusAssistantHook:GeminiWake");
                    wl.setReferenceCounted(false);
                    wl.acquire(4500L);
                } catch (Throwable ignored) {
                }
                try {
                    Method wakeUp = findMethod(pm.getClass(), "wakeUp", Long.TYPE, Integer.TYPE, String.class);
                    if (wakeUp != null) {
                        wakeUp.invoke(pm, Long.valueOf(SystemClock.uptimeMillis()), Integer.valueOf(2), "android.policy:POWER");
                    }
                } catch (Throwable ignored) {
                }
                if (!interactive) {
                    try {
                        Thread.sleep(50L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                    }
                }
            }

            boolean settingsRepaired = ensureGoogleVoiceSettings(ctx, false);
            Object vims = getVimsInterface();

            // 2. Mutual Exclusion & Zombie Cleanup before invocation
            int removedC2s = removeTasksMatching(ctx, GSA_C2S_CLASS);
            if (removedC2s > 0) {
                logD("Closed " + removedC2s + " Circle to Search task(s) before Gemini");
            }

            int existingFloaty = removeTasksMatching(ctx, GSA_FLOATY);
            boolean sessionWasRunning = isVimsSessionRunning(vims);
            boolean fastPathWedged = false;
            if (existingFloaty > 0 || sessionWasRunning) {
                hideCurrentVimsSession(vims);
                logD("Cleaned stale Gemini state before fresh launch (tasks=" + existingFloaty + ", sessionRunning=" + sessionWasRunning + ")");
                try {
                    Thread.sleep(55L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
                if (existingFloaty == 0 && isVimsSessionRunning(vims)) {
                    logD("VIMS session stayed wedged after hide (Hans frozen/zombie); recycling VIMS binding");
                    ensureGoogleVoiceSettings(ctx, true);
                    settingsRepaired = true;
                }
            }

            // Refresh keyguard state after wake
            keyguardLocked = (km != null) && km.isKeyguardLocked();

            // 3. Fast-Path VIMS.showSession + Tight 45ms Polling Verification (<100ms lockscreen pass-through)
            if (vims != null && !settingsRepaired && isGsaActiveInVims(vims)) {
                if (dispatchVimsAssist(vims, keyguardLocked, voiceMode)) {
                    logD("Dispatched fast-path VIMS.showSession (locked=" + keyguardLocked + ", voiceMode=" + voiceMode + ")");
                    int maxPolls = keyguardLocked ? 5 : 10; // 225ms on lockscreen, 450ms unlocked
                    for (int poll = 0; poll < maxPolls; poll++) {
                        try {
                            Thread.sleep(45L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                        if (lastC2sServerMs > lastPowerTriggerMs) {
                            return;
                        }
                        if (isTopTaskMatching(ctx, GSA_FLOATY)) {
                            logD("Verified FloatyActivity reached foreground in ~" + ((poll + 1) * 45) + "ms");
                            return;
                        }
                    }
                    if (lastC2sServerMs > lastPowerTriggerMs) {
                        return;
                    }
                    if (keyguardLocked) {
                        // Lockscreen instant fallback: skip slow cold-bind retry loop and pop FloatyActivity directly (~13ms)
                        logD("Lockscreen fast-path exceeded 225ms (cold GSA); jumping straight to direct FloatyActivity launch");
                        hideCurrentVimsSession(vims);
                        if (launchGeminiFallbackActivity(ctx, voiceMode, true)) {
                            return;
                        }
                    } else {
                        fastPathWedged = true;
                        logD("FloatyActivity did not reach top within 450ms (session wedged/frozen); recycling VIMS & resetting session");
                        hideCurrentVimsSession(vims);
                        removeTasksMatching(ctx, GSA_FLOATY);
                        try {
                            Thread.sleep(60L);
                        } catch (InterruptedException ie) {
                            Thread.currentThread().interrupt();
                        }
                    }
                }
            }

            // 4. Cold-Bind / Session Reset Recovery Path (unfreezes Hans & heals zombie :interactor!)
            final CountDownLatch latch = new CountDownLatch(1);
            holdConn = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    latch.countDown();
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                }
            };

            try {
                Intent bindIntent = new Intent("android.service.voice.VoiceInteractionService");
                bindIntent.setComponent(new ComponentName(GSA_PKG, GSA_VIS_CLASS));
                // 0x41 = BIND_AUTO_CREATE (1) | BIND_IMPORTANT (64) -> forces ColorOS Hans to unfreeze :interactor
                holdBound = ctx.bindService(bindIntent, holdConn, 65);
            } catch (Throwable tr) {
                logE("Cold-bind GsaVoiceInteractionService error: " + tr.getMessage(), null);
            }

            if (holdBound) {
                latch.await(550L, TimeUnit.MILLISECONDS);
            }

            if (vims == null) {
                vims = getVimsInterface();
            }
            if (vims != null && (fastPathWedged || !isGsaActiveInVims(vims))) {
                ensureGoogleVoiceSettings(ctx, true);
            }

            if (vims != null) {
                for (int attempt = 1; attempt <= 2; attempt++) {
                    if (lastC2sServerMs > lastPowerTriggerMs) {
                        return;
                    }
                    try {
                        Thread.sleep(attempt == 1 ? 140L : 260L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                    if (dispatchVimsAssist(vims, keyguardLocked, voiceMode)) {
                        logD("Dispatched recovery VIMS.showSession (attempt=" + attempt + ", locked=" + keyguardLocked + ", voiceMode=" + voiceMode + ")");
                        for (int p = 0; p < 10; p++) {
                            try {
                                Thread.sleep(50L);
                            } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                            if (isTopTaskMatching(ctx, GSA_FLOATY) || lastC2sServerMs > lastPowerTriggerMs) {
                                logD("Recovery VIMS.showSession succeeded on attempt=" + attempt + " in ~" + ((p + 1) * 50) + "ms");
                                return;
                            }
                        }
                    }
                    // Attempt 1 failed even after VIMS toggle -> :interactor itself is deadlocked/frozen!
                    // Surgically restart ONLY :interactor (never touches user's Google :search tabs!)
                    if (attempt == 1) {
                        if (killStuckInteractorProcess(ctx)) {
                            ensureGoogleVoiceSettings(ctx, true);
                        } else {
                            break;
                        }
                    }
                }
            }

            // 5. Direct UID-1000 Activity Fallback (bypasses GSA session wedge & Hans background freeze)
            if (lastC2sServerMs <= lastPowerTriggerMs && launchGeminiFallbackActivity(ctx, voiceMode, keyguardLocked)) {
                return;
            }
            logE("All Gemini launch paths exhausted", null);
        } catch (Throwable tr) {
            logE("triggerGeminiWorker error: " + tr.getMessage(), tr);
        } finally {
            if (holdBound && holdConn != null) {
                try {
                    ctx.unbindService(holdConn);
                } catch (Throwable ignored) {
                }
            }
            Binder.restoreCallingIdentity(token);
            GEMINI_BUSY.set(false);
        }
    }

    private static boolean dispatchVimsAssist(Object vims, boolean keyguardLocked, boolean voiceMode) {
        Bundle b = buildAssistBundle(keyguardLocked, voiceMode);
        if (voiceMode) {
            // SHOW_SOURCE_PUSH_TO_TALK (32) | SHOW_WITH_ASSIST (1) signals immediate voice listening to GSA Robin
            if (showVimsSessionWithFlags(vims, b, 32)) {
                return true;
            }
            // Fallback to standard SHOW_SOURCE_ASSIST_GESTURE (4) with voice Bundle
            return w3.a.D(vims, b);
        }
        return w3.a.D(vims, b);
    }

    private static boolean showVimsSessionWithFlags(Object vims, Bundle bundle, int sourceFlags) {
        if (vims == null) {
            return false;
        }
        try {
            Method[] methods = vims.getClass().getMethods();
            for (int i = 0; i < methods.length; i++) {
                Method m = methods[i];
                if (!"showSessionForActiveService".equals(m.getName())) {
                    continue;
                }
                m.setAccessible(true);
                Class<?>[] pts = m.getParameterTypes();
                Object[] args = new Object[pts.length];
                for (int j = 0; j < pts.length; j++) {
                    if (pts[j] == Bundle.class) {
                        args[j] = bundle;
                    } else if (pts[j] == Integer.TYPE) {
                        args[j] = Integer.valueOf(sourceFlags);
                    } else if (pts[j] == Boolean.TYPE) {
                        args[j] = Boolean.TRUE;
                    } else {
                        args[j] = null;
                    }
                }
                Object res = m.invoke(vims, args);
                if (res instanceof Boolean) {
                    return ((Boolean) res).booleanValue();
                }
                return true;
            }
        } catch (Throwable tr) {
            logE("showVimsSessionWithFlags(" + sourceFlags + ") error: " + tr.getMessage(), null);
        }
        return false;
    }

    private static Bundle buildAssistBundle(boolean keyguardLocked, boolean voiceMode) {
        // Lockscreen pass-through ("锁屏直通"):
        // On ColorOS 15 CN, GSA RobinInvokerImpl silently ignores phone_state=2 even when lockscreen toggle is on,
        // whereas phone_state=0 triggers RobinInvokerImpl#startRobin -> FloatyActivity in ~36ms over lockscreen!
        Bundle b = new Bundle();
        // 3 = INVOCATION_TYPE_VOICE_ACTIVITY_STATUS (voice/hotword listening), 6 = POWER_BUTTON_LONG_PRESS
        b.putInt("invocation_type", voiceMode ? 3 : 6);
        b.putLong("invocation_time_ms", SystemClock.elapsedRealtime());
        b.putInt("invocation_phone_state", keyguardLocked ? 0 : 5);
        b.putLong("android.intent.extra.TIME", SystemClock.uptimeMillis());
        b.putInt("android.intent.extra.ASSIST_INPUT_DEVICE_ID", -1);
        b.putBoolean("android.intent.extra.ASSIST_INPUT_HINT_KEYBOARD", false);
        b.putBoolean("xiaobu_trigger", true);
        if (voiceMode) {
            b.putBoolean("voice_wakeup_trigger", true);
        }
        return b;
    }

    // ==================== VIMS & ActivityTaskManager Cleanup Helpers ====================

    private static Object getVimsInterface() {
        try {
            IBinder b = getServiceBinder("voiceinteraction");
            if (b == null) {
                return null;
            }
            Class<?> stub = Class.forName("com.android.internal.app.IVoiceInteractionManagerService$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, b);
        } catch (Throwable tr) {
            return null;
        }
    }

    private static boolean isGsaActiveInVims(Object vims) {
        if (vims == null) {
            return false;
        }
        try {
            Method m = vims.getClass().getMethod("getActiveServiceComponentName");
            Object comp = m.invoke(vims);
            if (comp instanceof ComponentName) {
                return GSA_PKG.equals(((ComponentName) comp).getPackageName());
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static boolean isVimsSessionRunning(Object vims) {
        if (vims == null) {
            return false;
        }
        try {
            Method m = vims.getClass().getMethod("isSessionRunning");
            Object res = m.invoke(vims);
            return (res instanceof Boolean) && ((Boolean) res).booleanValue();
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void hideCurrentVimsSession(Object vims) {
        if (vims == null) {
            return;
        }
        try {
            Method m = vims.getClass().getMethod("hideCurrentSession");
            m.invoke(vims);
        } catch (Throwable ignored) {
        }
    }

    private static void hideCurrentVimsSessionAsync() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                long token = Binder.clearCallingIdentity();
                try {
                    hideCurrentVimsSession(getVimsInterface());
                } finally {
                    Binder.restoreCallingIdentity(token);
                }
            }
        }, "OplusHook-HideVims");
        t.setDaemon(true);
        t.start();
    }

    private static Object getAtmInterface() {
        try {
            IBinder b = getServiceBinder("activity_task");
            if (b == null) {
                return null;
            }
            Class<?> stub = Class.forName("android.app.IActivityTaskManager$Stub");
            return stub.getMethod("asInterface", IBinder.class).invoke(null, b);
        } catch (Throwable tr) {
            return null;
        }
    }

    private static boolean isTopTaskMatching(Context ctx, String targetClassName) {
        if (ctx == null) {
            return false;
        }
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService("activity");
            if (am == null) {
                return false;
            }
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(3);
            if (tasks == null || tasks.isEmpty()) {
                return false;
            }
            ActivityManager.RunningTaskInfo top = tasks.get(0);
            if (top != null) {
                if (top.topActivity != null && targetClassName.equals(top.topActivity.getClassName())) {
                    return true;
                }
                if (top.baseActivity != null && targetClassName.equals(top.baseActivity.getClassName())) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static int removeTasksMatching(Context ctx, String targetClassName) {
        if (ctx == null) {
            return 0;
        }
        int removed = 0;
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService("activity");
            if (am == null) {
                return 0;
            }
            List<ActivityManager.RunningTaskInfo> tasks = am.getRunningTasks(12);
            if (tasks == null || tasks.isEmpty()) {
                return 0;
            }
            Object atm = null;
            Method removeTaskMethod = null;
            for (int i = 0; i < tasks.size(); i++) {
                ActivityManager.RunningTaskInfo ti = tasks.get(i);
                if (ti == null) {
                    continue;
                }
                boolean match = (ti.topActivity != null && targetClassName.equals(ti.topActivity.getClassName()))
                        || (ti.baseActivity != null && targetClassName.equals(ti.baseActivity.getClassName()));
                if (match) {
                    if (atm == null) {
                        atm = getAtmInterface();
                        if (atm != null) {
                            removeTaskMethod = atm.getClass().getMethod("removeTask", Integer.TYPE);
                        }
                    }
                    if (atm != null && removeTaskMethod != null) {
                        removeTaskMethod.invoke(atm, Integer.valueOf(ti.taskId));
                        removed++;
                    }
                }
            }
        } catch (Throwable tr) {
            logE("removeTasksMatching error: " + tr.getMessage(), null);
        }
        return removed;
    }

    private static boolean killStuckInteractorProcess(Context ctx) {
        if (ctx == null) {
            return false;
        }
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService("activity");
            if (am == null) {
                return false;
            }
            List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
            if (procs == null) {
                return false;
            }
            String targetProc = GSA_PKG + ":interactor";
            for (int i = 0; i < procs.size(); i++) {
                ActivityManager.RunningAppProcessInfo info = procs.get(i);
                if (info != null && targetProc.equals(info.processName) && info.pid > 0) {
                    Process.sendSignal(info.pid, 9);
                    logD("Surgically recycled frozen/wedged " + targetProc + " (pid=" + info.pid + ")");
                    return true;
                }
            }
        } catch (Throwable tr) {
            logE("killStuckInteractorProcess error: " + tr.getMessage(), null);
        }
        return false;
    }

    private static boolean launchGeminiFallbackActivity(Context ctx, boolean voiceMode, boolean keyguardLocked) {
        try {
            // Directly launch FloatyActivity (never ACTION_VOICE_COMMAND -> legacy HandsFreeActivity dead-end!)
            Intent floaty = new Intent(Intent.ACTION_ASSIST);
            floaty.setComponent(new ComponentName(GSA_PKG, GSA_FLOATY));
            // FLAG_ACTIVITY_NEW_TASK | FLAG_ACTIVITY_CLEAR_TOP | FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            floaty.addFlags(0x14200000);
            ctx.startActivity(floaty);
            logD("Triggered Gemini via direct FloatyActivity fallback (voiceMode=" + voiceMode + ")");
            return true;
        } catch (Throwable ignored) {
        }
        try {
            Intent assist = new Intent(Intent.ACTION_ASSIST);
            assist.setPackage(GSA_PKG);
            assist.addFlags(0x10000000);
            ctx.startActivity(assist);
            logD("Triggered Gemini via ACTION_ASSIST fallback");
            return true;
        } catch (Throwable tr) {
            logE("ACTION_ASSIST fallback failed: " + tr.getMessage(), null);
            return false;
        }
    }

    // ==================== Reflection Utilities ====================

    private static IBinder getServiceBinder(String name) {
        try {
            Object b = Class.forName("android.os.ServiceManager").getMethod("getService", String.class).invoke(null, name);
            return (b instanceof IBinder) ? (IBinder) b : null;
        } catch (Throwable tr) {
            return null;
        }
    }

    private static Context resolveContext(Object obj) {
        try {
            Object app = Class.forName("android.app.ActivityThread").getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                return (Context) app;
            }
        } catch (Throwable ignored) {
        }
        if (obj != null) {
            String[] getters = {"getContext", "getMContext"};
            for (int i = 0; i < getters.length; i++) {
                try {
                    Object res = obj.getClass().getMethod(getters[i]).invoke(obj);
                    if (res instanceof Context) {
                        return (Context) res;
                    }
                } catch (Throwable ignored) {
                }
            }
            for (Class<?> c = obj.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                Field[] fields = c.getDeclaredFields();
                for (int i = 0; i < fields.length; i++) {
                    Field f = fields[i];
                    if (Context.class.isAssignableFrom(f.getType())) {
                        try {
                            f.setAccessible(true);
                            Object v = f.get(obj);
                            if (v instanceof Context) {
                                return (Context) v;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
        }
        return SystemContextHooker.INSTANCE.getContext();
    }

    private static Object getOuterInstance(Object inner) {
        if (inner == null) {
            return null;
        }
        try {
            Field f = inner.getClass().getDeclaredField("this$0");
            f.setAccessible(true);
            return f.get(inner);
        } catch (Throwable tr) {
            return null;
        }
    }

    private static void setBooleanField(Object target, String fieldName, boolean value) {
        if (target == null) {
            return;
        }
        for (Class<?> c = target.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                f.setBoolean(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
            } catch (Throwable tr) {
                return;
            }
        }
    }

    static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, params);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    public static final class HookCallback implements c {
        private final int id;

        public HookCallback(int id) {
            this.id = id;
        }

        @Override
        public Object g(Object arg) {
            XposedInterface.Chain chain = (XposedInterface.Chain) arg;
            try {
                switch (this.id) {
                    case 10:
                        return onSetCurInteractor(chain);
                    case 11:
                        return onHandleUserStop(chain);
                    case 12:
                        return onPreCheckLockscreenIntercept(chain);
                    case 13:
                        return onActivityStarterExecuteRequest(chain);
                    case 20:
                        return onGestureHasListeners(chain);
                    case 21:
                        return onGestureLongPress(chain, 1, true);
                    case 22:
                        return onGestureLongPress(chain, 1, false);
                    case 30:
                        return onOplusSpeechMessage(chain);
                    case 31:
                        return onHomeKeyLongPress(chain);
                    case 32:
                        return onAospPowerLongPress(chain);
                    case 50:
                        return onOvmsStartSpeechAssist(chain);
                    case 51:
                        return onOvmsContextLaunchIntent(chain);
                    default:
                        return chain.proceed();
                }
            } catch (Throwable tr) {
                logE("HookCallback(" + this.id + ") error: " + tr.getMessage(), tr);
                try {
                    return chain.proceed();
                } catch (Throwable inner) {
                    return null;
                }
            }
        }
    }

    // ==================== Hardware-DSP Voice Wakeup Routing (OVoiceManagerService) ====================

    public static void onPackageReady(String packageName, ClassLoader cl) {
        if (cl == null) {
            return;
        }
        if (OVMS_WAKEUP_PKG.equals(packageName)) {
            hookOvoiceManagerWakeup(cl);
            return;
        }
    }

    private static void hookOvoiceManagerWakeup(ClassLoader cl) {
        if (!OVMS_HOOKED.compareAndSet(false, true)) {
            return;
        }
        XposedApi api = XposedApi.INSTANCE;
        int hookedPrimary = 0;
        try {
            // ColorOS 15 OVoiceManagerService unified Breeno launcher: r3.z.{c,d,e}(Context, int, j, String)
            Class<?> zCls = api.findClass("r3.z", cl);
            if (zCls != null) {
                hookedPrimary += api.hookAllMethods(zCls, "c", new HookCallback(50));
                hookedPrimary += api.hookAllMethods(zCls, "d", new HookCallback(50));
                hookedPrimary += api.hookAllMethods(zCls, "e", new HookCallback(50));
            }
        } catch (Throwable tr) {
            logE("hookOvoiceManagerWakeup(r3.z) error: " + tr.getMessage(), null);
        }
        int hookedFallback = 0;
        try {
            // Obfuscation-proof fallback: intercept Breeno Intent dispatch directly at ContextWrapper
            Class<?> cwCls = api.findClass("android.content.ContextWrapper", cl);
            if (cwCls != null) {
                Method sa = findMethod(cwCls, "startActivity", Intent.class);
                if (sa != null) {
                    api.hook(sa, new HookCallback(51));
                    hookedFallback++;
                }
                Method sfs = findMethod(cwCls, "startForegroundService", Intent.class);
                if (sfs != null) {
                    api.hook(sfs, new HookCallback(51));
                    hookedFallback++;
                }
            }
        } catch (Throwable tr) {
            logE("hookOvoiceManagerWakeup(ContextWrapper) error: " + tr.getMessage(), null);
        }
        logD("Hooked OVoiceManagerService DSP wakeup: r3.z=" + hookedPrimary + ", fallback=" + hookedFallback);
    }

    static Object onOvmsStartSpeechAssist(XposedInterface.Chain chain) throws Throwable {
        Context ctx = null;
        try {
            Object arg0 = chain.getArg(0);
            if (arg0 instanceof Context) {
                ctx = (Context) arg0;
                registerLiveConfigReceiverIfNeeded(ctx, false);
            }
        } catch (Throwable ignored) {
        }
        if (!isEffectiveVoiceWakeupEnabled()) {
            return chain.proceed();
        }
        dispatchVoiceWakeupToSystemServer(ctx, "r3.z");
        return null;
    }

    static Object onOvmsContextLaunchIntent(XposedInterface.Chain chain) throws Throwable {
        try {
            Object arg0 = chain.getArg(0);
            if (arg0 instanceof Intent) {
                Intent intent = (Intent) arg0;
                String action = intent.getAction();
                ComponentName comp = intent.getComponent();
                String pkg = comp != null ? comp.getPackageName() : intent.getPackage();
                boolean isBreenoWake = BREENO_PKG.equals(pkg)
                        || "heytap.speechassist.action.LOCK_SCREEN_UI".equals(action)
                        || "heytap.intent.action.ACTIVATE_SPEECH_ASSIST".equals(action);
                if (isBreenoWake) {
                    Context ctx = (chain.getThisObject() instanceof Context) ? (Context) chain.getThisObject() : null;
                    if (ctx != null) {
                        registerLiveConfigReceiverIfNeeded(ctx, false);
                    }
                    if (isEffectiveVoiceWakeupEnabled()) {
                        dispatchVoiceWakeupToSystemServer(ctx, "ContextWrapper");
                        return null;
                    }
                }
            }
        } catch (Throwable tr) {
            logE("onOvmsContextLaunchIntent error: " + tr.getMessage(), null);
        }
        return chain.proceed();
    }

    private static void dispatchVoiceWakeupToSystemServer(Context ctx, String source) {
        long now = SystemClock.uptimeMillis();
        if (now - lastVoiceWakeupMs < VOICE_WAKEUP_DEBOUNCE_MS) {
            return;
        }
        lastVoiceWakeupMs = now;
        if (ctx == null) {
            ctx = getAnyContext();
        }
        if (ctx == null) {
            logE("OVMS voice wakeup intercepted (" + source + ") but Context is null", null);
            return;
        }
        try {
            Intent wakeIntent = new Intent(ACTION_VOICE_WAKEUP_GEMINI);
            // FLAG_RECEIVER_REGISTERED_ONLY (0x40000000) | FLAG_RECEIVER_FOREGROUND (0x10000000)
            wakeIntent.addFlags(0x50000000);
            ctx.sendBroadcast(wakeIntent);
            logD("OVMS hardware-DSP wakeup intercepted (" + source + ") -> blocked Breeno & broadcasted Gemini voice trigger");
        } catch (Throwable tr) {
            logE("dispatchVoiceWakeupToSystemServer failed: " + tr.getMessage(), null);
        }
    }

}
