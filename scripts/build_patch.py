import io
import os
import shutil
import subprocess
import zipfile
from PIL import Image, ImageDraw

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
TOOLS_DIR = os.environ.get("OPLUS_HOOK_TOOLS", os.path.join(ROOT, "tools"))
BUNDLED_JDK = os.path.join(TOOLS_DIR, "jdk-21.0.13.1+2")
JAVA_HOME = BUNDLED_JDK if os.path.exists(BUNDLED_JDK) else os.environ.get("JAVA_HOME", BUNDLED_JDK)
JDK = os.path.join(JAVA_HOME, "bin")
EXE_EXT = ".exe" if os.name == "nt" else ""
JAVA = os.path.join(JDK, "java" + EXE_EXT) if os.path.exists(os.path.join(JDK, "java" + EXE_EXT)) else "java"
JAVAC = os.path.join(JDK, "javac" + EXE_EXT) if os.path.exists(os.path.join(JDK, "javac" + EXE_EXT)) else "javac"
APKTOOL = os.path.join(TOOLS_DIR, "apktool.jar")
R8 = os.path.join(TOOLS_DIR, "r8.jar")
SIGNER = os.path.join(TOOLS_DIR, "signer.jar")
ORIG_APK = os.path.join(ROOT, "orig", "Oplus_Assistant_Hook.apk")

WORK_DIR = os.path.join(ROOT, "build")
STUBS_DIR = os.path.join(WORK_DIR, "stubs")
SRC_DIR = os.path.join(ROOT, "src")
CLS_DIR = os.path.join(WORK_DIR, "classes")
DEX_DIR = os.path.join(WORK_DIR, "dex")
BAK_DIR = os.path.join(WORK_DIR, "smali_gen")
SMALI_OUT = os.path.join(WORK_DIR, "smali_build")
BUILD_DIR = os.path.join(ROOT, "dist")
ICON_MASTER = os.path.join(ROOT, "assets", "icon_master.png")
LAUNCHER_ICON_SIZES = {
    "res/9w.png": 48,
    "res/yn.png": 72,
    "res/FS.png": 96,
    "res/RJ.png": 144,
    "res/o-.png": 192,
}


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
    "android/os/Process.java": "package android.os; public class Process { public static final native int myUid(); }",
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
    public List<RunningTaskInfo> getRunningTasks(int maxNum) { return null; }
}""",
    "android/app/KeyguardManager.java": "package android.app; public class KeyguardManager { public boolean isKeyguardLocked() { return false; } }",
    "android/content/ComponentName.java": "package android.content; public final class ComponentName { public ComponentName(String pkg, String cls) {} public String getPackageName() { return null; } public String getClassName() { return null; } public String flattenToString() { return null; } }",
    "android/content/ContentResolver.java": "package android.content; public abstract class ContentResolver {}",
    "android/content/Intent.java": """package android.content;
public class Intent {
    public static final String ACTION_ASSIST = "android.intent.action.ASSIST";
    public Intent() {}
    public Intent(String action) {}
    public Intent setPackage(String pkg) { return this; }
    public Intent setComponent(ComponentName comp) { return this; }
    public ComponentName getComponent() { return null; }
    public Intent addFlags(int flags) { return this; }
}""",
    "android/content/BroadcastReceiver.java": "package android.content; public abstract class BroadcastReceiver { public abstract void onReceive(Context context, Intent intent); }",
    "android/content/IntentFilter.java": "package android.content; public class IntentFilter { public IntentFilter(String action) {} }",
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
    public abstract boolean bindService(Intent service, ServiceConnection conn, int flags);
    public abstract void unbindService(ServiceConnection conn);
    public abstract void startActivity(Intent intent);
    public abstract Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter);
}""",
    "android/provider/Settings.java": """package android.provider;
import android.content.ContentResolver;
public final class Settings {
    public static final class Secure {
        public static String getString(ContentResolver cr, String name) { return null; }
        public static boolean putString(ContentResolver cr, String name, String value) { return true; }
    }
}""",
    "android/util/Log.java": "package android.util; public final class Log { public static int d(String t, String m) { return 0; } public static int e(String t, String m) { return 0; } public static int e(String t, String m, Throwable tr) { return 0; } }",
    "i3/c.java": "package i3; public interface c {}",
    "t3/c.java": "package t3; public interface c extends i3.c { Object g(Object obj); }",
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
import android.os.Bundle;
public abstract class a {
    public static boolean D(Object obj, Bundle bundle) { return false; }
    public static void L(Context context) {}
    public static void W() {}
}""",
}


def run(cmd, cwd=ROOT):
    print(">>", " ".join(cmd))
    res = subprocess.run(cmd, cwd=cwd, capture_output=True, text=True, encoding="utf-8", errors="replace")
    if res.stdout.strip():
        print(res.stdout.strip())
    if res.returncode != 0:
        print("STDERR:", res.stderr)
        raise RuntimeError(f"Command failed with exit code {res.returncode}")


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

    # Pre-render 5 launcher icon densities from Option A master icon
    assert os.path.exists(ICON_MASTER), f"Master icon missing: {ICON_MASTER}"
    rendered_icons = {
        res_path: render_launcher_icon_png(ICON_MASTER, px_size)
        for res_path, px_size in LAUNCHER_ICON_SIZES.items()
    }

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
                )
                zout.writestr(zi, scope_txt.encode("utf-8"))
            else:
                # Preserve exact compression type (ZIP_STORED for resources.arsc & lib/*.so!)
                data = zin.read(fn)
                zi = zipfile.ZipInfo(fn)
                zi.compress_type = info.compress_type
                zi.external_attr = info.external_attr
                zout.writestr(zi, data)

    # 8. Zipalign + V1/V2/V3 Sign via uber-apk-signer
    run([JAVA, "-jar", SIGNER, "-a", unsigned_apk, "-o", BUILD_DIR])
    signed_src = os.path.join(BUILD_DIR, "unsigned-aligned-debugSigned.apk")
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
