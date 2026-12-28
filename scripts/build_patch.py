import io
import os
import shutil
import subprocess
import zipfile
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
BUNDLED_JDK = os.path.join(os.path.dirname(ROOT), "oplus-hook", "tools", "jdk-21.0.13.1+2", "bin")
JDK_BIN = BUNDLED_JDK if os.path.exists(os.path.join(BUNDLED_JDK, "javac.exe")) else os.path.join(os.environ.get("JAVA_HOME", ""), "bin")
JAVA = os.path.join(JDK_BIN, "java.exe") if os.path.exists(os.path.join(JDK_BIN, "java.exe")) else "java"
JAVAC = os.path.join(JDK_BIN, "javac.exe") if os.path.exists(os.path.join(JDK_BIN, "javac.exe")) else "javac"
TOOLS_DIR = os.path.join(ROOT, "tools") if os.path.exists(os.path.join(ROOT, "tools", "apktool.jar")) else os.path.join(os.path.dirname(ROOT), "oplus-hook", "tools")
APKTOOL = os.path.join(TOOLS_DIR, "apktool.jar")
R8 = os.path.join(TOOLS_DIR, "r8.jar")
SIGNER = os.path.join(TOOLS_DIR, "signer.jar")
ORIG_APK = os.path.join(ROOT, "orig", "Oplus_Assistant_Hook.apk") if os.path.exists(os.path.join(ROOT, "orig", "Oplus_Assistant_Hook.apk")) else os.path.join(os.path.dirname(ROOT), "oplus-hook", "orig", "Oplus_Assistant_Hook.apk")

PATCH_DIR = os.path.join(ROOT, "build_tmp")
STUBS_DIR = os.path.join(PATCH_DIR, "stubs")
SRC_DIR = os.path.join(ROOT, "src")
CLS_DIR = os.path.join(PATCH_DIR, "classes")
DEX_DIR = os.path.join(PATCH_DIR, "dex")
BAK_DIR = os.path.join(PATCH_DIR, "smali_gen")
SMALI_OUT = os.path.join(ROOT, "smali_build")
BUILD_DIR = os.path.join(ROOT, "dist")
ICON_MASTER = os.path.join(ROOT, "assets", "logo.png")
WATERMARK_SRC = os.path.join(ROOT, "assets", "zhouer_watermark_src.jpg")
LAUNCHER_ICON_SIZES = {
    "res/9w.png": 48,
    "res/yn.png": 72,
    "res/FS.png": 96,
    "res/RJ.png": 144,
    "res/o-.png": 192,
}

ZHOUER_THEME_COLORS = {
    # Active & accent colors -> Warm Caramel / Honey-Cream
    "0xff34a853L": "0xffde7b24L",
    "0xff4285f4L": "0xffde7b24L",
    "0xfff0faf0L": "0xe0fff2e0L",
    "0xffeffaefL": "0xe0fff2e0L",
    "0xfffff8e1L": "0xe0fff2e0L",
    "0xffff9500L": "0xffc96d1eL",
    "0xffffa000L": "0xffc96d1eL",
    # Card surfaces & borders -> Frosted Translucent Cream Glass
    "0xfffafafaL": "0xd4fffdf8L",
    "0xfff5f5f5L": "0xc6f6eadbL",
    "0xffe0e0e0L": "0xffe8d5beL",
    "0xffeeeeeeL": "0xffe9d8c4L",
    # Typography -> Warm Espresso / Cocoa / Taupe
    "0xff1a1a1aL": "0xff3b2618L",
    "0xff666666L": "0xff85674fL",
    "0xff888888L": "0xff85674fL",
    "0xff999999L": "0xffa88d75L",
    "0xffbbbbbbL": "0xffbfa68fL",
    "0xffccccccL": "0xffd6c2acL",
}


def render_zhouer_watermark_png(src_path, target_width=720):
    img = Image.open(src_path).convert("RGBA")
    w, h = img.size
    new_h = max(1, int(round(h * (target_width / float(w)))))
    img = img.resize((target_width, new_h), Image.Resampling.LANCZOS)
    px = img.load()
    for y in range(new_h):
        # Soft top edge fade (0..18% height) so the watermark dissolves gracefully upward
        v_fade = min(1.0, y / (new_h * 0.18)) if y < new_h * 0.18 else 1.0
        for x in range(target_width):
            r, g, b, _ = px[x, y]
            # Soft left edge fade (0..14% width)
            h_fade = min(1.0, x / (target_width * 0.14)) if x < target_width * 0.14 else 1.0
            # Knock out white paper background smoothly
            mx = max(r, g, b)
            mn = min(r, g, b)
            sat = mx - mn
            lum = (r * 299 + g * 587 + b * 114) / 1000.0
            if lum > 238 and sat < 26:
                bg_alpha = 0.0
            elif lum > 218 and sat < 32:
                bg_alpha = max(0.0, min(1.0, (238.0 - lum) / 20.0))
            else:
                bg_alpha = 1.0
            # Gentle ~18% opacity watermark matching the warm frosted glass reference
            final_a = int(round(255.0 * 0.19 * bg_alpha * v_fade * h_fade))
            px[x, y] = (r, g, b, final_a)
    buf = io.BytesIO()
    img.save(buf, format="PNG", optimize=True)
    return buf.getvalue()


def render_launcher_icon_png(master_path, size):
    img = Image.open(master_path).convert("RGBA").resize((size, size), Image.Resampling.LANCZOS)
    # 4x supersampled smooth rounded-squircle alpha mask (~18% radius) so both
    # ColorOS launcher masking and LSPosed Manager's unmasked icon list look crisp
    ss = size * 4
    mask = Image.new("L", (ss, ss), 0)
    mdraw = ImageDraw.Draw(mask)
    rad = max(8, int(ss * 0.18))
    mdraw.rounded_rectangle([0, 0, ss - 1, ss - 1], radius=rad, fill=255)
    mask = mask.resize((size, size), Image.Resampling.LANCZOS)
    img.putalpha(mask)
    buf = io.BytesIO()
    img.save(buf, format="PNG", optimize=True)
    return buf.getvalue()

STUB_FILES = {
    "android/os/IBinder.java": "package android.os; public interface IBinder {}",
    "android/os/Binder.java": "package android.os; public class Binder implements IBinder { public static native long clearCallingIdentity(); public static native void restoreCallingIdentity(long token); }",
    "android/os/BaseBundle.java": "package android.os; public class BaseBundle { public void putInt(String k, int v) {} public void putLong(String k, long v) {} public void putBoolean(String k, boolean v) {} public void putString(String k, String v) {} }",
    "android/os/Bundle.java": "package android.os; public final class Bundle extends BaseBundle {}",
    "android/os/Message.java": "package android.os; public final class Message { public int what; public Object obj; }",
    "android/os/SystemClock.java": "package android.os; public final class SystemClock { public static native long uptimeMillis(); public static native long elapsedRealtime(); }",
    "android/os/Process.java": "package android.os; public class Process { public static final native int myUid(); public static final native void sendSignal(int pid, int signal); }",
    "android/os/PowerManager.java": """package android.os;
public final class PowerManager {
    public boolean isInteractive() { return true; }
    public WakeLock newWakeLock(int levelAndFlags, String tag) { return null; }
    public final class WakeLock {
        public void setReferenceCounted(boolean value) {}
        public void acquire(long timeout) {}
    }
}""",
    "android/app/TaskInfo.java": """package android.app;
import android.content.ComponentName;
public class TaskInfo {
    public int taskId;
    public ComponentName topActivity;
    public ComponentName baseActivity;
    public boolean isVisible;
}""",
    "android/app/ActivityManager.java": """package android.app;
import java.util.List;
public class ActivityManager {
    public static class RunningTaskInfo extends TaskInfo {}
    public static class RunningAppProcessInfo {
        public String processName;
        public int pid;
    }
    public List<RunningTaskInfo> getRunningTasks(int maxNum) { return null; }
    public List<RunningAppProcessInfo> getRunningAppProcesses() { return null; }
}""",
    "android/app/KeyguardManager.java": "package android.app; public class KeyguardManager { public boolean isKeyguardLocked() { return false; } }",
    "android/content/res/AssetManager.java": "package android.content.res; import java.io.InputStream; import java.io.IOException; public final class AssetManager { public InputStream open(String fileName) throws IOException { return null; } }",
    "android/graphics/Bitmap.java": "package android.graphics; public final class Bitmap { public int getWidth() { return 0; } public int getHeight() { return 0; } public boolean isRecycled() { return false; } }",
    "android/graphics/BitmapFactory.java": "package android.graphics; import java.io.InputStream; public class BitmapFactory { public static Bitmap decodeStream(InputStream is) { return null; } }",
    "android/graphics/ColorFilter.java": "package android.graphics; public class ColorFilter {}",
    "android/graphics/Paint.java": "package android.graphics; public class Paint { public static final int ANTI_ALIAS_FLAG = 1; public static final int FILTER_BITMAP_FLAG = 2; public Paint(int flags) {} public void setAlpha(int a) {} public ColorFilter setColorFilter(ColorFilter f) { return f; } }",
    "android/graphics/Rect.java": "package android.graphics; public final class Rect { public int left, top, right, bottom; public int width() { return right - left; } public int height() { return bottom - top; } }",
    "android/graphics/RectF.java": "package android.graphics; public class RectF { public RectF(float l, float t, float r, float b) {} }",
    "android/graphics/Canvas.java": "package android.graphics; public class Canvas { public void drawBitmap(Bitmap bitmap, Rect src, RectF dst, Paint paint) {} }",
    "android/graphics/drawable/Drawable.java": "package android.graphics.drawable; import android.graphics.*; public abstract class Drawable { public abstract void draw(Canvas canvas); public abstract void setAlpha(int alpha); public abstract void setColorFilter(ColorFilter cf); public abstract int getOpacity(); public final Rect getBounds() { return null; } public void setBounds(Rect bounds) {} }",
    "android/graphics/drawable/GradientDrawable.java": "package android.graphics.drawable; import android.graphics.*; public class GradientDrawable extends Drawable { public enum Orientation { TOP_BOTTOM } public GradientDrawable(Orientation o, int[] colors) {} public void draw(Canvas c) {} public void setAlpha(int a) {} public void setColorFilter(ColorFilter cf) {} public int getOpacity() { return -1; } }",
    "android/view/View.java": "package android.view; import android.graphics.drawable.Drawable; public class View { public void setBackground(Drawable bg) {} }",
    "android/view/Window.java": "package android.view; public abstract class Window { public abstract View getDecorView(); }",
    "android/app/Activity.java": "package android.app; import android.content.res.AssetManager; import android.view.Window; public class Activity { public Window getWindow() { return null; } public AssetManager getAssets() { return null; } }",
    "android/content/ComponentName.java": "package android.content; public final class ComponentName { public ComponentName(String pkg, String cls) {} public String getPackageName() { return null; } public String getClassName() { return null; } public String flattenToString() { return null; } }",
    "android/content/ContentResolver.java": "package android.content; public abstract class ContentResolver {}",
    "android/content/SharedPreferences.java": """package android.content;
import java.util.Map;
public interface SharedPreferences {
    Map<String, ?> getAll();
    int getInt(String key, int defValue);
    boolean getBoolean(String key, boolean defValue);
    boolean contains(String key);
    Editor edit();
    interface Editor {
        Editor putInt(String key, int value);
        Editor putBoolean(String key, boolean value);
        Editor clear();
        void apply();
        boolean commit();
    }
}""",
    "android/content/Intent.java": """package android.content;
public class Intent {
    public static final String ACTION_ASSIST = "android.intent.action.ASSIST";
    public static final String ACTION_VOICE_COMMAND = "android.intent.action.VOICE_COMMAND";
    public Intent() {}
    public Intent(String action) {}
    public String getAction() { return null; }
    public String getPackage() { return null; }
    public Intent setPackage(String pkg) { return this; }
    public Intent setComponent(ComponentName comp) { return this; }
    public ComponentName getComponent() { return null; }
    public Intent addFlags(int flags) { return this; }
    public Intent putExtra(String name, int value) { return this; }
    public Intent putExtra(String name, boolean value) { return this; }
    public int getIntExtra(String name, int defaultValue) { return defaultValue; }
    public boolean getBooleanExtra(String name, boolean defaultValue) { return defaultValue; }
    public boolean hasExtra(String name) { return false; }
}""",
    "android/content/BroadcastReceiver.java": "package android.content; public abstract class BroadcastReceiver { public abstract void onReceive(Context context, Intent intent); }",
    "android/content/IntentFilter.java": "package android.content; public class IntentFilter { public IntentFilter(String action) {} public void addAction(String action) {} }",
    "android/content/ServiceConnection.java": "package android.content; import android.os.IBinder; public interface ServiceConnection { void onServiceConnected(ComponentName name, IBinder service); void onServiceDisconnected(ComponentName name); }",
    "android/content/pm/PackageInfo.java": "package android.content.pm; public class PackageInfo {}",
    "android/content/pm/PackageManager.java": "package android.content.pm; public abstract class PackageManager { public abstract PackageInfo getPackageInfo(String pkg, int flags) throws Exception; }",
    "android/content/Context.java": """package android.content;
import android.content.pm.PackageManager;
public abstract class Context {
    public abstract ClassLoader getClassLoader();
    public abstract ContentResolver getContentResolver();
    public abstract PackageManager getPackageManager();
    public abstract Object getSystemService(String name);
    public abstract SharedPreferences getSharedPreferences(String name, int mode);
    public abstract boolean bindService(Intent service, ServiceConnection conn, int flags);
    public abstract void unbindService(ServiceConnection conn);
    public abstract void startActivity(Intent intent);
    public abstract void sendBroadcast(Intent intent);
    public abstract Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter);
    public abstract Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, int flags);
}""",
    "android/provider/Settings.java": """package android.provider;
import android.content.ContentResolver;
public final class Settings {
    public static final class Secure {
        public static String getString(ContentResolver cr, String name) { return null; }
        public static boolean putString(ContentResolver cr, String name, String value) { return true; }
    }
    public static final class Global {
        public static int getInt(ContentResolver cr, String name, int def) { return def; }
        public static boolean putInt(ContentResolver cr, String name, int value) { return true; }
    }
}""",
    "android/util/Log.java": "package android.util; public final class Log { public static int d(String t, String m) { return 0; } public static int e(String t, String m) { return 0; } public static int e(String t, String m, Throwable tr) { return 0; } }",
    "i3/c.java": "package i3; public interface c {}",
    "i3/l.java": "package i3; public final class l { public static final l a = new l(); }",
    "t3/a.java": "package t3; public interface a extends i3.c { Object b(); }",
    "t3/c.java": "package t3; public interface c extends i3.c { Object g(Object obj); }",
    "p0/m.java": "package p0; public interface m {}",
    "e0/o.java": "package e0; public final class o { public void S(int key) {} public Object H() { return null; } public void b0(Object val) {} public void p(boolean end) {} }",
    "e0/v0.java": "package e0; public final class v0 {}",
    "e0/j.java": "package e0; public final class j { public static final v0 a = new v0(); }",
    "e0/l2.java": "package e0; public interface l2 { Object getValue(); }",
    "e0/z0.java": "package e0; public interface z0 extends l2 { void setValue(Object v); }",
    "e0/h1.java": "package e0; public class h1 implements z0 { public Object getValue() { return null; } public void setValue(Object v) {} }",
    "e0/b.java": "package e0; public final class b { public static h1 k(Object v) { return null; } }",
    "androidx/compose/foundation/layout/c.java": "package androidx.compose.foundation.layout; public final class c { public static p0.m a(p0.m mod, float dp) { return mod; } }",
    "com/xdreamllc/oplus/ui/MainActivity.java": """package com.xdreamllc.oplus.ui;
public class MainActivity {
    public d.a v;
    public final void h(String info, e0.o composer, int changed) {}
    public final void l(String title, String subtitle, e0.o composer, int changed) {}
    public final void m(String title, String subtitle, boolean checked, t3.c onCheckedChange, e0.o composer, int changed) {}
}""",
    "d/a.java": "package d; public final class a { public volatile Object a; public final Object b = null; }",
    "io/github/libxposed/service/XposedService.java": "package io.github.libxposed.service; import android.content.SharedPreferences; public final class XposedService { public SharedPreferences getRemotePreferences(String group) { return null; } }",
    "io/github/libxposed/api/XposedInterface.java": """package io.github.libxposed.api;
import java.lang.reflect.Executable;
import java.lang.reflect.InvocationTargetException;
import java.util.List;
public interface XposedInterface {
    HookBuilder hook(Executable origin);
    void log(int priority, String tag, String msg);
    void log(int priority, String tag, String msg, Throwable tr);
    enum ExceptionMode {
        DEFAULT, PROTECTIVE, PASSTHROUGH
    }
    interface Hooker {
        Object intercept(Chain chain) throws Throwable;
    }
    interface HookHandle {
        Executable getExecutable();
        void unhook();
    }
    interface HookBuilder {
        HookBuilder setPriority(int priority);
        HookBuilder setExceptionMode(ExceptionMode mode);
        HookHandle intercept(Hooker hooker);
    }
    interface Invoker {
        Invoker setType(Type type);
        Object invoke(Object thisObject, Object... args) throws InvocationTargetException, IllegalArgumentException, IllegalAccessException;
        abstract class Type {
            public static final Origin ORIGIN = new Origin();
            public static final class Origin extends Type {}
        }
    }
    interface Chain {
        Object getArg(int index);
        List<Object> getArgs();
        Object getThisObject();
        Object proceed() throws Throwable;
    }
}""",
    "io/github/libxposed/api/XposedModule.java": """package io.github.libxposed.api;
import java.lang.reflect.Method;
public abstract class XposedModule implements XposedInterface {
    public final Invoker getInvoker(Method method) { return null; }
}""",
    "com/xdreamllc/oplus/hook/XposedApi.java": """package com.xdreamllc.oplus.hook;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import t3.c;
public final class XposedApi {
    public static final XposedApi INSTANCE = new XposedApi();
    public XposedInterface frameworkOrNull() { return null; }
    public void deoptimize(Executable e) {}
    public Class<?> findClass(String name, ClassLoader cl) { return null; }
    public Method getMethod(Class<?> owner, String name, Class<?>... params) throws NoSuchMethodException { return null; }
    public void hook(Method method, c intercept) {}
    public int hookAllMethods(Class<?> owner, String name, c intercept) { return 0; }
}""",
    "com/xdreamllc/oplus/hook/HookGuard.java": """package com.xdreamllc.oplus.hook;
public final class HookGuard {
    public static final HookGuard INSTANCE = new HookGuard();
    public int powerMode() { return -1; }
    public boolean shouldInterceptGestureBar() { return false; }
    public boolean shouldInterceptPowerButton() { return false; }
}""",
    "com/xdreamllc/oplus/hook/SystemContextHooker.java": """package com.xdreamllc.oplus.hook;
import android.content.Context;
public final class SystemContextHooker {
    public static final SystemContextHooker INSTANCE = new SystemContextHooker();
    public Context getContext() { return null; }
}""",
    "w3/a.java": """package w3;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
public abstract class a {
    public static SharedPreferences a;
    public static boolean D(Object obj, Bundle bundle) { return false; }
    public static void L(Context context) {}
    public static void W() {}
    public static void e(e0.o composer, p0.m mod) {}
    public static p0.m q(p0.m mod, t3.a onClick) { return mod; }
}""",
}


def run(cmd, cwd=ROOT):
    masked = []
    skip_next = False
    for tok in cmd:
        if skip_next:
            masked.append("***")
            skip_next = False
        else:
            masked.append(tok)
            if tok in ("--ksPass", "--ksKeyPass"):
                skip_next = True
    print(">>", " ".join(masked))
    res = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if res.stdout.strip():
        print(res.stdout.strip())
    if res.returncode != 0:
        print("STDERR:", res.stderr)
        raise RuntimeError(f"Command failed with exit code {res.returncode}")


def load_signing_args():
    candidates = []
    env_p = os.environ.get("OPLUS_SIGNING_PROPS")
    if env_p:
        candidates.append(env_p)
    # Set OPLUS_SIGNING_PROPS env var to sign with a release keystore
    for p in candidates:
        if p and os.path.exists(p):
            props = {}
            with open(p, "r", encoding="utf-8", errors="replace") as f:
                for line in f:
                    line = line.strip()
                    if line and not line.startswith("#") and "=" in line:
                        k, v = line.split("=", 1)
                        props[k.strip()] = v.strip()
            ks = props.get("storeFile") or os.path.join(os.path.dirname(p), "Androidkey1")
            alias = props.get("keyAlias")
            sp = props.get("storePassword")
            kp = props.get("keyPassword", sp)
            if ks and os.path.exists(ks) and alias and sp:
                return ["--ks", ks, "--ksAlias", alias, "--ksPass", sp, "--ksKeyPass", kp], True
    return [], False


def main():
    for d in [STUBS_DIR, CLS_DIR, DEX_DIR, BAK_DIR, SMALI_OUT, BUILD_DIR]:
        if os.path.exists(d):
            shutil.rmtree(d)
        os.makedirs(d, exist_ok=True)

    java_files = []
    for rel, content in STUB_FILES.items():
        full = os.path.join(STUBS_DIR, rel.replace("/", os.sep))
        os.makedirs(os.path.dirname(full), exist_ok=True)
        with open(full, "w", encoding="utf-8") as f:
            f.write(content)
        java_files.append(full)

    fix_java = os.path.join(SRC_DIR, "com", "xdreamllc", "oplus", "hook", "ColorOs15Fix.java")
    java_files.append(fix_java)

    # 1. Compile Java -> .class
    run([JAVAC, "--release", "11", "-encoding", "UTF-8", "-d", CLS_DIR] + java_files)

    # 2. D8 ONLY ColorOs15Fix*.class -> patch.dex
    hook_cls_dir = os.path.join(CLS_DIR, "com", "xdreamllc", "oplus", "hook")
    fix_classes = [
        os.path.join(hook_cls_dir, f)
        for f in os.listdir(hook_cls_dir)
        if f.startswith("ColorOs15Fix") and f.endswith(".class")
    ]
    print("Compiled ColorOs15Fix classes:", [os.path.basename(x) for x in fix_classes])
    run([JAVA, "-cp", R8, "com.android.tools.r8.D8", "--min-api", "33", "--output", DEX_DIR] + fix_classes)

    # 3. Clean decode original APK smali
    run([JAVA, "-jar", APKTOOL, "d", "-f", "-r", "-o", SMALI_OUT, ORIG_APK])
    dst_hook_smali = os.path.join(SMALI_OUT, "smali", "com", "xdreamllc", "oplus", "hook")

    # 5. Patch 6 surgical hook points
    # 5a. ButtonInterceptorHooker.hook(ClassLoader)
    btn_path = os.path.join(dst_hook_smali, "ButtonInterceptorHooker.smali")
    txt = open(btn_path, "r", encoding="utf-8").read()
    old_btn = """    invoke-direct {p0, p1}, Lcom/xdreamllc/oplus/hook/ButtonInterceptorHooker;->hookOplusSpeechHandler(Ljava/lang/ClassLoader;)V

    .line 7
    .line 8
    .line 9
    invoke-direct {p0, p1}, Lcom/xdreamllc/oplus/hook/ButtonInterceptorHooker;->hookPhoneWindowManager(Ljava/lang/ClassLoader;)V"""
    new_btn = """    invoke-static {p1}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->hookButtons(Ljava/lang/ClassLoader;)V"""
    assert old_btn in txt, "ButtonInterceptorHooker target not found"
    open(btn_path, "w", encoding="utf-8").write(txt.replace(old_btn, new_btn, 1))

    # 5b. GestureBarHooker.hook(ClassLoader)
    gbar_path = os.path.join(dst_hook_smali, "GestureBarHooker.smali")
    txt = open(gbar_path, "r", encoding="utf-8").read()
    idx = txt.index(".method public final hook(Ljava/lang/ClassLoader;)V")
    new_gbar_method = """.method public final hook(Ljava/lang/ClassLoader;)V
    .locals 1

    const-string v0, "classLoader"
    invoke-static {p1, v0}, Lu3/j;->e(Ljava/lang/Object;Ljava/lang/String;)V
    invoke-static {p1}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->hookGestureBar(Ljava/lang/ClassLoader;)V
    return-void
.end method
"""
    open(gbar_path, "w", encoding="utf-8").write(txt[:idx] + new_gbar_method)

    # 5c. VimsHooker.hook(ClassLoader) -> add ColorOs15Fix.hookVimsProtection(p1) right after null-check
    vims_path = os.path.join(dst_hook_smali, "VimsHooker.smali")
    txt = open(vims_path, "r", encoding="utf-8").read()
    target_vims = """.method public final hook(Ljava/lang/ClassLoader;)V
    .locals 6

    .line 1
    const-string p0, "OplusAssistantHook"

    .line 2
    .line 3
    const-string v0, "classLoader"

    .line 4
    .line 5
    invoke-static {p1, v0}, Lu3/j;->e(Ljava/lang/Object;Ljava/lang/String;)V"""
    repl_vims = target_vims + "\n\n    invoke-static {p1}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->hookVimsProtection(Ljava/lang/ClassLoader;)V"
    assert target_vims in txt, "VimsHooker target not found"
    open(vims_path, "w", encoding="utf-8").write(txt.replace(target_vims, repl_vims, 1))

    # 5d. SystemContextHooker.hookActivityManagerSystemReady$lambda$1 -> call ColorOs15Fix.onSystemReady()
    sysctx_path = os.path.join(dst_hook_smali, "SystemContextHooker.smali")
    txt = open(sysctx_path, "r", encoding="utf-8").read()
    target_sysctx = """    invoke-interface {p0}, Lio/github/libxposed/api/XposedInterface$Chain;->proceed()Ljava/lang/Object;

    .line 7
    .line 8
    .line 9
    move-result-object p0"""
    repl_sysctx = target_sysctx + "\n\n    invoke-static {}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->onSystemReady()V"
    assert target_sysctx in txt, "SystemContextHooker target not found"
    open(sysctx_path, "w", encoding="utf-8").write(txt.replace(target_sysctx, repl_sysctx, 1))

    # 5e. MainActivity.o() -> verify both assistant and voice_interaction_service are valid if GSA is selected
    main_path = os.path.join(SMALI_OUT, "smali", "com", "xdreamllc", "oplus", "ui", "MainActivity.smali")
    txt = open(main_path, "r", encoding="utf-8").read()
    target_main = """.method public final o()Lg3/i;
    .locals 5

    .line 1
    :try_start_0"""
    repl_main = """.method public final o()Lg3/i;
    .locals 5

    invoke-static {p0}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->isAssistantProperlyConfigured(Landroid/content/Context;)Z
    move-result v0
    if-nez v0, :cond_cos15_ok
    const/4 v0, 0x0
    return-object v0
    :cond_cos15_ok

    .line 1
    :try_start_0"""
    assert target_main in txt, "MainActivity.o() target not found"
    open(main_path, "w", encoding="utf-8").write(txt.replace(target_main, repl_main, 1))

    # 5f. g3/h.smali -> also write voice_recognition_service via applyGoogleVoiceSettings
    g3h_path = os.path.join(SMALI_OUT, "smali", "g3", "h.smali")
    txt = open(g3h_path, "r", encoding="utf-8").read()
    target_g3h = """    const-string v3, "voice_interaction_service"

    .line 148
    .line 149
    invoke-static {v2, v3, v0}, Landroid/provider/Settings$Secure;->putString(Landroid/content/ContentResolver;Ljava/lang/String;Ljava/lang/String;)Z"""
    repl_g3h = target_g3h + "\n\n    invoke-static {v1}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->applyGoogleVoiceSettings(Landroid/content/Context;)V"
    assert target_g3h in txt, "g3/h.smali target not found"
    open(g3h_path, "w", encoding="utf-8").write(txt.replace(target_g3h, repl_g3h, 1))

    # 5g. ContextualSearchHooker.createIdentityClearingHook$lambda$3 -> call onServerStartContextualSearch()
    csearch_path = os.path.join(dst_hook_smali, "ContextualSearchHooker.smali")
    txt = open(csearch_path, "r", encoding="utf-8").read()
    target_cs = """.method private static final createIdentityClearingHook$lambda$3(Ljava/lang/String;Lio/github/libxposed/api/XposedInterface$Chain;)Ljava/lang/Object;
    .locals 8

    .line 1
    const-string v0, "startContextualSearch threw exception ("

    .line 2
    .line 3
    const-string v1, "chain"

    .line 4
    .line 5
    invoke-static {p1, v1}, Lu3/j;->e(Ljava/lang/Object;Ljava/lang/String;)V"""
    repl_cs = target_cs + "\n\n    invoke-static {}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->onServerStartContextualSearch()V"
    assert target_cs in txt, "ContextualSearchHooker target not found"
    open(csearch_path, "w", encoding="utf-8").write(txt.replace(target_cs, repl_cs, 1))

    # 5i. HookGuard.smali -> delegate powerMode() & shouldInterceptGestureBar() to ColorOs15Fix live engine
    hguard_path = os.path.join(dst_hook_smali, "HookGuard.smali")
    txt = open(hguard_path, "r", encoding="utf-8").read()
    old_pm = """.method public final powerMode()I
    .locals 2

    .line 1
    sget-object p0, Lw3/a;->a:Landroid/content/SharedPreferences;

    .line 2
    .line 3
    const/4 v0, -0x1

    .line 4
    if-eqz p0, :cond_0

    .line 5
    .line 6
    const-string v1, "power_mode"

    .line 7
    .line 8
    invoke-interface {p0, v1, v0}, Landroid/content/SharedPreferences;->getInt(Ljava/lang/String;I)I

    .line 9
    .line 10
    .line 11
    move-result p0

    .line 12
    return p0

    .line 13
    :cond_0
    return v0
.end method"""
    new_pm = """.method public final powerMode()I
    .locals 1

    invoke-static {}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->getEffectivePowerMode()I
    move-result v0
    return v0
.end method"""
    assert old_pm in txt, "HookGuard.powerMode target not found"
    txt = txt.replace(old_pm, new_pm, 1)

    old_gb = """.method public final shouldInterceptGestureBar()Z
    .locals 2

    .line 1
    sget-object p0, Lw3/a;->a:Landroid/content/SharedPreferences;

    .line 2
    .line 3
    const/4 v0, 0x0

    .line 4
    if-eqz p0, :cond_0

    .line 5
    .line 6
    const-string v1, "gesture_bar_enabled"

    .line 7
    .line 8
    invoke-interface {p0, v1, v0}, Landroid/content/SharedPreferences;->getBoolean(Ljava/lang/String;Z)Z

    .line 9
    .line 10
    .line 11
    move-result p0

    .line 12
    return p0

    .line 13
    :cond_0
    return v0
.end method"""
    new_gb = """.method public final shouldInterceptGestureBar()Z
    .locals 1

    invoke-static {}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->isEffectiveGestureBarEnabled()Z
    move-result v0
    return v0
.end method"""
    assert old_gb in txt, "HookGuard.shouldInterceptGestureBar target not found"
    open(hguard_path, "w", encoding="utf-8").write(txt.replace(old_gb, new_gb, 1))

    # 5j. App.smali -> capture UI app Context & attach RemotePreferences BEFORE triggering Compose recomposition
    app_path = os.path.join(SMALI_OUT, "smali", "com", "xdreamllc", "oplus", "ui", "App.smali")
    txt = open(app_path, "r", encoding="utf-8").read()
    old_app_create = """    invoke-super {p0}, Landroid/app/Application;->onCreate()V"""
    new_app_create = old_app_create + "\n\n    invoke-static {p0}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->onUiAppCreate(Landroid/content/Context;)V"
    assert old_app_create in txt, "App.onCreate target not found"
    txt = txt.replace(old_app_create, new_app_create, 1)

    old_app_bind = """    iget-object v1, v0, Lg3/j;->b:Le0/z0;

    .line 32
    .line 33
    sget v2, Lcom/xdreamllc/oplus/ui/MainActivity;->w:I

    .line 34
    .line 35
    invoke-interface {v1, p1}, Le0/z0;->setValue(Ljava/lang/Object;)V

    .line 36
    .line 37
    .line 38
    iget-object v0, v0, Lg3/j;->a:Lcom/xdreamllc/oplus/ui/MainActivity;

    .line 39
    .line 40
    iget-object v0, v0, Lcom/xdreamllc/oplus/ui/MainActivity;->v:Ld/a;

    .line 41
    .line 42
    if-eqz v0, :cond_0

    .line 43
    .line 44
    invoke-virtual {v0, p1}, Ld/a;->a(Lio/github/libxposed/service/XposedService;)V"""
    new_app_bind = """    iget-object v1, v0, Lg3/j;->b:Le0/z0;

    iget-object v0, v0, Lg3/j;->a:Lcom/xdreamllc/oplus/ui/MainActivity;

    iget-object v0, v0, Lcom/xdreamllc/oplus/ui/MainActivity;->v:Ld/a;

    if-eqz v0, :cond_0

    invoke-virtual {v0, p1}, Ld/a;->a(Lio/github/libxposed/service/XposedService;)V

    sget v2, Lcom/xdreamllc/oplus/ui/MainActivity;->w:I

    invoke-interface {v1, p1}, Le0/z0;->setValue(Ljava/lang/Object;)V"""
    assert old_app_bind in txt, "App.onServiceBind target not found"
    open(app_path, "w", encoding="utf-8").write(txt.replace(old_app_bind, new_app_bind, 1))

    # 5k. d/a.smali -> dual-write + live broadcast without stale local overwrite
    da_path = os.path.join(SMALI_OUT, "smali", "d", "a.smali")
    txt = open(da_path, "r", encoding="utf-8").read()
    idx_da_a = txt.index(".method public a(Lio/github/libxposed/service/XposedService;)V")
    new_da_tail = """.method public a(Lio/github/libxposed/service/XposedService;)V
    .locals 0

    invoke-static {p0, p1}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->uiOnServiceBind(Ld/a;Lio/github/libxposed/service/XposedService;)V
    return-void
.end method

.method public b(I)V
    .locals 0

    invoke-static {p0, p1}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->uiSetPowerMode(Ld/a;I)V
    return-void
.end method
"""
    open(da_path, "w", encoding="utf-8").write(txt[:idx_da_a] + new_da_tail)

    # 5l. g3/a.smali -> route gesture_bar_enabled toggle through ColorOs15Fix.uiSetGestureEnabled
    g3a_path = os.path.join(SMALI_OUT, "smali", "g3", "a.smali")
    txt = open(g3a_path, "r", encoding="utf-8").read()
    old_g3a = """    if-eqz p0, :cond_1

    .line 46
    .line 47
    iget-object p1, p0, Ld/a;->a:Ljava/lang/Object;

    .line 48
    .line 49
    check-cast p1, Landroid/content/SharedPreferences;

    .line 50
    .line 51
    if-nez p1, :cond_0

    .line 52
    .line 53
    iget-object p0, p0, Ld/a;->b:Ljava/lang/Object;

    .line 54
    .line 55
    move-object p1, p0

    .line 56
    check-cast p1, Landroid/content/SharedPreferences;

    .line 57
    .line 58
    :cond_0
    invoke-interface {p1}, Landroid/content/SharedPreferences;->edit()Landroid/content/SharedPreferences$Editor;

    .line 59
    .line 60
    .line 61
    move-result-object p0

    .line 62
    const-string p1, "gesture_bar_enabled"

    .line 63
    .line 64
    invoke-interface {p0, p1, v3}, Landroid/content/SharedPreferences$Editor;->putBoolean(Ljava/lang/String;Z)Landroid/content/SharedPreferences$Editor;

    .line 65
    .line 66
    .line 67
    move-result-object p0

    .line 68
    invoke-interface {p0}, Landroid/content/SharedPreferences$Editor;->apply()V"""
    new_g3a = """    if-eqz p0, :cond_1

    invoke-static {p0, v3}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->uiSetGestureEnabled(Ld/a;Z)V"""
    assert old_g3a in txt, "g3/a.smali target not found"
    open(g3a_path, "w", encoding="utf-8").write(txt.replace(old_g3a, new_g3a, 1))

    # 5m. MainActivity.smali -> read authoritative initial values + make entire gesture toggle card clickable
    txt = open(main_path, "r", encoding="utf-8").read()
    old_main_pm = """    const-string v3, "power_mode"

    .line 160
    .line 161
    const/4 v12, -0x1

    .line 162
    invoke-interface {v6, v3, v12}, Landroid/content/SharedPreferences;->getInt(Ljava/lang/String;I)I

    .line 163
    .line 164
    .line 165
    move-result v3"""
    new_main_pm = """    iget-object v3, v2, Lcom/xdreamllc/oplus/ui/MainActivity;->v:Ld/a;
    invoke-static {v3}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->uiGetPowerMode(Ld/a;)I
    move-result v3"""
    assert old_main_pm in txt, "MainActivity power_mode init target not found"
    txt = txt.replace(old_main_pm, new_main_pm, 1)

    old_main_gb = """    const-string v6, "gesture_bar_enabled"

    .line 220
    .line 221
    invoke-interface {v11, v6, v9}, Landroid/content/SharedPreferences;->getBoolean(Ljava/lang/String;Z)Z

    .line 222
    .line 223
    .line 224
    move-result v6"""
    new_main_gb = """    iget-object v6, v2, Lcom/xdreamllc/oplus/ui/MainActivity;->v:Ld/a;
    invoke-static {v6}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->uiGetGestureEnabled(Ld/a;)Z
    move-result v6"""
    assert old_main_gb in txt, "MainActivity gesture_bar_enabled init target not found"
    txt = txt.replace(old_main_gb, new_main_gb, 1)

    old_toggle_card = """    invoke-static {v5, v9, v11, v12, v4}, Lw3/a;->k(Lp0/m;FJLw0/y;)Lp0/m;

    .line 204
    .line 205
    .line 206
    move-result-object v4

    .line 207
    const/16 v5, 0xe"""
    new_toggle_card = """    invoke-static {v5, v9, v11, v12, v4}, Lw3/a;->k(Lp0/m;FJLw0/y;)Lp0/m;

    move-result-object v4

    invoke-static {v4, v2, v3}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->makeToggleCardClickable(Lp0/m;ZLt3/c;)Lp0/m;

    move-result-object v4

    const/16 v5, 0xe"""
    assert old_toggle_card in txt, "MainActivity.m toggle card target not found"
    txt = txt.replace(old_toggle_card, new_toggle_card, 1)

    # 5m2. Zhou-er Warm Frosted Glass Theme on MainActivity:
    #   - Make Scaffold containerColor transparent (0x0L) so the Window background + Zhou-er watermark shines through
    #   - Apply warm cream + caramel palette to cards, switches, borders, and typography
    #   - Attach Window background gradient + Zhou-er watermark in MainActivity.onCreate
    old_scaffold_bg = "    sget-wide v14, Lw0/l;->c:J"
    new_scaffold_bg = "    const-wide/16 v14, 0x0"
    assert old_scaffold_bg in txt, "MainActivity Scaffold containerColor target not found"
    txt = txt.replace(old_scaffold_bg, new_scaffold_bg, 1)

    old_oncreate = "    invoke-super {p0, p1}, Lb/k;->onCreate(Landroid/os/Bundle;)V"
    new_oncreate = old_oncreate + "\n\n    invoke-static {p0}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->applyZhouErWindowTheme(Landroid/app/Activity;)V"
    assert old_oncreate in txt, "MainActivity.onCreate target not found"
    txt = txt.replace(old_oncreate, new_oncreate, 1)

    for src_hex, dst_hex in ZHOUER_THEME_COLORS.items():
        txt = txt.replace(src_hex, dst_hex)

    open(main_path, "w", encoding="utf-8").write(txt)

    # 5n. g3/l.smali -> render native Compose Voice Wakeup Replacement section + apply warm palette
    g3l_path = os.path.join(SMALI_OUT, "smali", "g3", "l.smali")
    txt = open(g3l_path, "r", encoding="utf-8").read()
    old_g3l = """    invoke-virtual {v2, v3, v10, v13}, Lcom/xdreamllc/oplus/ui/MainActivity;->h(Ljava/lang/String;Le0/o;I)V"""
    new_g3l = old_g3l + "\n\n    invoke-static {v2, v1, v10}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->renderVoiceWakeupSection(Lcom/xdreamllc/oplus/ui/MainActivity;Lp0/m;Le0/o;)V"
    assert old_g3l in txt, "g3/l.smali voice wakeup injection target not found"
    txt = txt.replace(old_g3l, new_g3l, 1)
    for src_hex, dst_hex in ZHOUER_THEME_COLORS.items():
        txt = txt.replace(src_hex, dst_hex)
    open(g3l_path, "w", encoding="utf-8").write(txt)

    # 5h. HookEntry.onPackageReady -> dispatch ColorOs15Fix.onPackageReady(pkg, cl) for OVoiceManagerService DSP wakeup
    entry_path = os.path.join(dst_hook_smali, "HookEntry.smali")
    txt = open(entry_path, "r", encoding="utf-8").read()
    target_entry = """    invoke-interface {p1}, Lio/github/libxposed/api/XposedModuleInterface$PackageReadyParam;->getPackageName()Ljava/lang/String;

    .line 7
    .line 8
    .line 9
    move-result-object v0"""
    repl_entry = target_entry + """

    invoke-interface {p1}, Lio/github/libxposed/api/XposedModuleInterface$PackageReadyParam;->getClassLoader()Ljava/lang/ClassLoader;
    move-result-object v1
    invoke-static {v0, v1}, Lcom/xdreamllc/oplus/hook/ColorOs15Fix;->onPackageReady(Ljava/lang/String;Ljava/lang/ClassLoader;)V"""
    assert target_entry in txt, "HookEntry.onPackageReady target not found"
    open(entry_path, "w", encoding="utf-8").write(txt.replace(target_entry, repl_entry, 1))

    # 6. Assemble patched smali via apktool b, then merge with ColorOs15Fix dex via D8
    tmp_apk = os.path.join(BUILD_DIR, "tmp_apktool.apk")
    run([JAVA, "-jar", APKTOOL, "b", "-o", tmp_apk, SMALI_OUT])
    tmp_orig_dex = os.path.join(BUILD_DIR, "orig_patched.dex")
    with zipfile.ZipFile(tmp_apk, "r") as ztmp:
        with open(tmp_orig_dex, "wb") as f:
            f.write(ztmp.read("classes.dex"))

    merged_dir = os.path.join(BUILD_DIR, "merged_dex")
    os.makedirs(merged_dir, exist_ok=True)
    run([JAVA, "-cp", R8, "com.android.tools.r8.D8", "--min-api", "33", "--output", merged_dir, tmp_orig_dex, os.path.join(DEX_DIR, "classes.dex")])
    new_dex = os.path.join(merged_dir, "classes.dex")
    assert os.path.exists(new_dex), "Merged classes.dex missing"
    assert not os.path.exists(os.path.join(merged_dir, "classes2.dex")), "Unexpected multidex split"

    # Pre-render 5 launcher icon densities from Option A master icon + Zhou-er UI watermark
    assert os.path.exists(ICON_MASTER), f"Master icon missing: {ICON_MASTER}"
    assert os.path.exists(WATERMARK_SRC), f"Watermark source missing: {WATERMARK_SRC}"
    rendered_icons = {
        res_path: render_launcher_icon_png(ICON_MASTER, px_size)
        for res_path, px_size in LAUNCHER_ICON_SIZES.items()
    }
    watermark_png = render_zhouer_watermark_png(WATERMARK_SRC, 720)

    # 7. Repackage byte-preserving original APK entries (including META-INF/xposed/* and uncompressed resources.arsc!)
    unsigned_apk = os.path.join(BUILD_DIR, "unsigned.apk")
    sig_exts = (".SF", ".RSA", ".DSA", ".EC")
    with zipfile.ZipFile(ORIG_APK, "r") as zin, zipfile.ZipFile(unsigned_apk, "w") as zout:
        for info in zin.infolist():
            fn = info.filename
            if fn == "META-INF/MANIFEST.MF" or (fn.startswith("META-INF/") and fn.upper().endswith(sig_exts)):
                continue
            if fn == "classes.dex":
                zi = zipfile.ZipInfo("classes.dex")
                zi.compress_type = zipfile.ZIP_DEFLATED
                zi.external_attr = info.external_attr
                zout.writestr(zi, open(new_dex, "rb").read())
            elif fn in rendered_icons:
                zi = zipfile.ZipInfo(fn)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                zout.writestr(zi, rendered_icons[fn])
            elif fn == "META-INF/xposed/scope.list":
                zi = zipfile.ZipInfo(fn)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                scope_txt = (
                    "system\n"
                    "com.android.systemui\n"
                    "com.google.android.googlequicksearchbox\n"
                    "com.oplus.ovoicemanager.wakeup\n"
                )
                zout.writestr(zi, scope_txt.encode("utf-8"))
            else:
                # Preserve exact compression type (ZIP_STORED for resources.arsc & lib/*.so!)
                data = zin.read(fn)
                zi = zipfile.ZipInfo(fn)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                zout.writestr(zi, data)
        # Embed Zhou-er frosted watermark asset
        zi_wm = zipfile.ZipInfo("assets/zhouer_watermark.png")
        zi_wm.compress_type = zipfile.ZIP_STORED
        zout.writestr(zi_wm, watermark_png)

    # 8. Zipalign + V1/V2/V3 Sign via uber-apk-signer (uses release keystore if configured)
    sign_extra, is_custom_ks = load_signing_args()
    run([JAVA, "-jar", SIGNER, "-a", unsigned_apk, "-o", BUILD_DIR] + sign_extra)
    signed_name = "unsigned-aligned-signed.apk" if is_custom_ks else "unsigned-aligned-debugSigned.apk"
    signed_src = os.path.join(BUILD_DIR, signed_name)
    final_apk = os.path.join(ROOT, "Oplus_Assistant_Hook_ColorOS15.apk")
    shutil.copy2(signed_src, final_apk)
    print("SUCCESS! Built signed APK:", final_apk, "size=", os.path.getsize(final_apk))

    # Verify META-INF/xposed/* is present in final_apk
    with zipfile.ZipFile(final_apk, "r") as zf:
        xp = [n for n in zf.namelist() if "xposed" in n.lower()]
        print("Verified Xposed metadata entries in final APK:", xp)
        assert "META-INF/xposed/java_init.list" in xp and "META-INF/xposed/scope.list" in xp


if __name__ == "__main__":
    main()
