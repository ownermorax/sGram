package org.telegram.messenger;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.content.Context;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.lang.reflect.Method;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Журнал падений sGram без включения логов Telegram:
 * - стек Java-исключений пишется в files/sgram_crashes;
 * - причины завершения процесса от Android 11+ (нативные краши, ANR, убийство системой) с трейсами.
 */
public class SgramCrashLog {

    private static final int KEEP = 10;
    private static final SimpleDateFormat FORMAT = new SimpleDateFormat("dd.MM.yy HH:mm:ss", Locale.US);

    private static File dir() {
        File d = new File(ApplicationLoader.applicationContext.getFilesDir(), "sgram_crashes");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    public static void install() {
        final Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, exception) -> {
            SgramPlugins.onCrash(exception);
            try {
                reserve = null;
                StringWriter sw = new StringWriter();
                PrintWriter pw = new PrintWriter(sw);
                pw.println(FORMAT.format(new Date()) + "  thread: " + thread.getName());
                pw.println("sGram " + version() + ", Android " + Build.VERSION.RELEASE + ", " + Build.MANUFACTURER + " " + Build.MODEL);
                exception.printStackTrace(pw);
                if (isOom(exception)) memoryReport(pw);
                pw.flush();
                save("java-", sw.toString());
            } catch (Throwable ignore) {
            }
            if (previous != null) previous.uncaughtException(thread, exception);
        });
    }

    /** Кружок не записался или не отправился: причина попадает в Crash Reports (раньше ошибка проглатывалась). */
    public static void roundError(Throwable error, String details) {
        try {
            StringWriter sw = new StringWriter();
            PrintWriter pw = new PrintWriter(sw);
            pw.println(FORMAT.format(new Date()) + "  ROUND VIDEO ERROR");
            pw.println("sGram " + version() + ", Android " + Build.VERSION.RELEASE + ", " + Build.MANUFACTURER + " " + Build.MODEL);
            pw.println(details);
            pw.println("Enhancer " + SgramRoundCam.isEnabled() + ", size " + SgramRoundCam.size(480) + ", video " + SgramRoundCam.videoBitrate(0) / 1024 + " kbit, audio "
                    + SgramRoundCam.audioBitrate(0) / 1000 + " kbit, fps " + SgramRoundCam.fps() + ", wide " + SgramRoundCam.isWide() + ", back " + SgramRoundCam.backCameraFirst());
            pw.println("Native " + android.os.Debug.getNativeHeapAllocatedSize() / 1048576 + " MB, threads " + Thread.activeCount());
            error.printStackTrace(pw);
            pw.flush();
            save("round-", sw.toString());
        } catch (Throwable ignore) {
        }
    }

    static void save(String prefix, String text) throws java.io.IOException {
        File f = new File(dir(), prefix + System.currentTimeMillis() + ".txt");
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
        }
        // отчёт об утечке (leak-) один и не вытесняется остальными
        File[] files = dir().listFiles((d, name) -> !name.startsWith("leak-") || prefix.startsWith("leak-") && !name.equals(f.getName()));
        if (prefix.startsWith("leak-")) {
            if (files != null) for (File old : files) if (old.getName().startsWith("leak-")) old.delete();
            return;
        }
        if (files != null && files.length > KEEP) {
            Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
            for (int i = 0; i < files.length - KEEP; i++) files[i].delete();
        }
    }

    // Поиск утечки чатов: когда закрытых, но живых ChatActivity набралось LEAK_MIN, а приложение свёрнуто
    // (или по кнопке в Crash Reports) — снимок кучи; разбор (SgramLeakFinder) идёт в отдельном процессе :leak
    // (SgramLeakService), чтобы не упираться в почти полную кучу приложения. В отчёт — цепочки ссылок от корня GC до чата
    private static final int LEAK_MIN = 12, LEAK_TRIES = 3;
    private static boolean leakStarted;

    private static int deadChats() {
        return org.telegram.ui.ChatActivity.sgramDestroyed.size();
    }

    // отметка «leak-отчёт этой версии уже есть» — файл, его видит и процесс :leak
    static File leakDoneMark() {
        return new File(dir(), ".leak_done_" + org.telegram.ui.SgramMenuActivity.SGRAM_VERSION);
    }

    private static void maybeFindLeak() throws InterruptedException {
        if (leakStarted || !ApplicationLoader.mainInterfacePaused || deadChats() < LEAK_MIN || leakDoneMark().exists()) return;
        System.gc();
        Thread.sleep(3000);
        if (!ApplicationLoader.mainInterfacePaused || deadChats() < LEAK_MIN) return;
        leakStarted = true;
        android.content.SharedPreferences prefs = ApplicationLoader.applicationContext.getSharedPreferences("sgram_crashlog", Context.MODE_PRIVATE);
        final String key = "leak_tries_" + org.telegram.ui.SgramMenuActivity.SGRAM_VERSION;
        int tries = prefs.getInt(key, 0);
        if (tries >= LEAK_TRIES) return;
        prefs.edit().putInt(key, tries + 1).commit();
        startLeakTrace();
    }

    // Кнопка «Take leak trace now»: null — снимок пошёл, иначе причина, почему нет
    public static String takeLeakTraceNow() {
        if (leakDump().exists()) return "already running";
        int dead = deadChats();
        if (dead == 0) return "no closed chats in memory";
        startLeakTrace();
        return null;
    }

    private static void startLeakTrace() {
        final int dead = deadChats();
        Thread t = new Thread(() -> {
            File hprof = leakDump();
            String head = FORMAT.format(new Date()) + "  LEAK TRACE (closed chats alive: " + dead + ")\n"
                    + "sGram " + org.telegram.ui.SgramMenuActivity.SGRAM_VERSION + ", Android " + Build.VERSION.RELEASE + ", " + Build.MANUFACTURER + " " + Build.MODEL + "\n";
            try {
                // Shark видит ссылки из Python только как «Global variable in native code» — поэтому сначала
                // сам Python ищет, какой плагин и в какой переменной держит закрытые чаты
                try {
                    if (com.chaquo.python.Python.isStarted()) {
                        com.chaquo.python.PyObject py = SgramPlugins.call("find_java_holders");
                        head += "\n=== Python ===\n" + (py != null ? py.toString() : "(plugin engine is off or the search failed)") + "\n\n=== Java (Shark) ===\n";
                    } else {
                        head += "\n=== Python: not started ===\n\n";
                    }
                } catch (Throwable e) {
                    head += "\n=== Python: failed " + e + " ===\n\n";
                }
                hprof.delete();
                System.gc();
                android.os.Debug.dumpHprofData(hprof.getAbsolutePath());
                Context ctx = ApplicationLoader.applicationContext;
                android.content.Intent intent = new android.content.Intent(ctx, SgramLeakService.class)
                        .putExtra("hprof", hprof.getAbsolutePath()).putExtra("head", head);
                try {
                    ctx.startService(intent);
                } catch (Throwable e) {
                    // из фона без foreground-сервиса startService запрещён — привязка разрешена
                    ctx.bindService(intent, new android.content.ServiceConnection() {
                        @Override
                        public void onServiceConnected(android.content.ComponentName name, android.os.IBinder service) {
                        }

                        @Override
                        public void onServiceDisconnected(android.content.ComponentName name) {
                            try {
                                ctx.unbindService(this);
                            } catch (Throwable ignore) {
                            }
                        }
                    }, Context.BIND_AUTO_CREATE);
                }
            } catch (Throwable e) {
                hprof.delete();
                try {
                    save("leak-", head + "failed: " + android.util.Log.getStackTraceString(e));
                } catch (Throwable ignore) {
                }
            }
        }, "sgram-leak");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    static File leakDump() {
        return new File(ApplicationLoader.applicationContext.getCacheDir(), "sgram_leak.hprof");
    }

    // Сторож памяти: до OOM/ANR сбрасывает кэши картинок и пишет отчёт, что держит память
    private static final long NATIVE_LIMIT = 1536L * 1048576;
    private static long lastTrim, lastMemReport;
    // Запас памяти: при полной куче отдаём его, чтобы отчёт успел записаться
    private static byte[] reserve;

    public static void startMemoryWatch() {
        reserve = new byte[8 * 1048576];
        try {
            leakDump().delete(); // снимок от прерванного разбора
        } catch (Throwable ignore) {
        }
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(15000);
                    Runtime rt = Runtime.getRuntime();
                    long used = rt.totalMemory() - rt.freeMemory();
                    maybeFindLeak();
                    boolean heapHigh = used > rt.maxMemory() * 0.75;
                    boolean nativeHigh = android.os.Debug.getNativeHeapAllocatedSize() > NATIVE_LIMIT;
                    if (!heapHigh && !nativeHigh) continue;
                    long now = System.currentTimeMillis();
                    if (now - lastMemReport > 30 * 60_000L) {
                        reserve = null;
                        StringWriter sw = new StringWriter();
                        PrintWriter pw = new PrintWriter(sw);
                        pw.println(FORMAT.format(new Date()) + "  MEMORY WARNING (no crash, " + (heapHigh ? "heap" : "native") + " high)");
                        pw.println("sGram " + version() + ", Android " + Build.VERSION.RELEASE + ", " + Build.MANUFACTURER + " " + Build.MODEL);
                        memoryReport(pw);
                        pw.flush();
                        save("mem-", sw.toString());
                        lastMemReport = now;
                        if (!heapHigh) reserve = new byte[8 * 1048576];
                    }
                    if (now - lastTrim > 60_000L) {
                        lastTrim = now;
                        AndroidUtilities.runOnUIThread(() -> {
                            try {
                                ImageLoader.getInstance().clearMemory();
                                SgramCardSkin.trim();
                            } catch (Throwable ignore) {
                            }
                        });
                        if (heapHigh) {
                            try {
                                // sGram: Python cycles (tracebacks, closures) hold JNI refs to Java objects until gc runs
                                if (com.chaquo.python.Python.isStarted()) {
                                    com.chaquo.python.Python.getInstance().getModule("gc").callAttr("collect");
                                }
                            } catch (Throwable ignore) {
                            }
                            System.gc();
                        }
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable ignore) {
                }
            }
        }, "sgram-memwatch");
        t.setDaemon(true);
        t.setPriority(Thread.MIN_PRIORITY);
        t.start();
    }

    private static boolean isOom(Throwable e) {
        for (int i = 0; e != null && i < 10; e = e.getCause(), i++) {
            if (e instanceof OutOfMemoryError) return true;
        }
        return false;
    }

    // Что занимало память в момент OOM — чтобы найти утечку по следующему отчёту
    private static void memoryReport(PrintWriter pw) {
        try {
            Runtime rt = Runtime.getRuntime();
            pw.println();
            pw.println("Memory: heap " + (rt.totalMemory() - rt.freeMemory()) / 1048576 + "/" + rt.maxMemory() / 1048576
                    + " MB, native " + android.os.Debug.getNativeHeapAllocatedSize() / 1048576 + " MB, threads " + Thread.activeCount());
            pw.println("Hidden Folder " + SgramHiddenFolder.isEnabled() + ", Material Player " + SgramMaterialPlayer.isEnabled()
                    + ", Speed Boost " + SgramSpeedController.isSpeedBoost());
            try {
                pw.println("Plugins: " + SgramPlugins.enabledList());
            } catch (Throwable t) {
                pw.println("Plugins: " + t);
            }
            try {
                org.telegram.ui.LaunchActivity la = org.telegram.ui.LaunchActivity.instance;
                if (la != null && la.getActionBarLayout() != null) {
                    java.util.List<org.telegram.ui.ActionBar.BaseFragment> st = la.getActionBarLayout().getFragmentStack();
                    StringBuilder sb = new StringBuilder();
                    int n = st.size();
                    for (int i = Math.max(0, n - 15); i < n; i++) sb.append(' ').append(st.get(i).getClass().getSimpleName());
                    pw.println("Fragments " + n + ":" + sb);
                }
            } catch (Throwable t) {
                pw.println("Fragments: " + t);
            }
            try {
                java.util.TreeMap<String, Integer> names = new java.util.TreeMap<>();
                for (Thread th : Thread.getAllStackTraces().keySet()) {
                    String n = th.getName().replaceAll("[0-9]+", "#");
                    Integer c = names.get(n);
                    names.put(n, c == null ? 1 : c + 1);
                }
                StringBuilder sb = new StringBuilder();
                for (java.util.Map.Entry<String, Integer> e : names.entrySet()) {
                    if (e.getValue() > 1) sb.append(' ').append(e.getKey()).append('=').append(e.getValue());
                }
                pw.println("Threads:" + sb);
            } catch (Throwable t) {
                pw.println("Threads: " + t);
            }
            try {
                // живые объекты по классам: что именно не отпускается
                Method count = Class.forName("dalvik.system.VMDebug").getDeclaredMethod("countInstancesOfClass", Class.class, boolean.class);
                String[] classes = {"org.telegram.ui.ChatActivity", "org.telegram.ui.PhotoViewer", "org.telegram.ui.Components.VideoPlayer",
                        "androidx.media3.exoplayer.ExoPlayerImpl", "com.google.android.exoplayer2.ExoPlayerImpl", "android.media.MediaCodec",
                        "android.view.TextureView", "android.graphics.SurfaceTexture", "android.graphics.Bitmap", "org.telegram.messenger.MessageObject",
                        "org.telegram.messenger.ImageReceiver", "org.telegram.ui.Cells.ChatMessageCell", "org.telegram.ui.Components.AnimatedFileDrawable",
                        "org.telegram.ui.ActionBar.BaseFragment", "de.robv.android.xposed.XC_MethodHook$MethodHookParam",
                        "com.aniv.hiddenfolder.FolderScreen", "com.aniv.hiddenfolder.PrivacyHooks$Frame", "com.chaquo.python.PyObject"};
                ClassLoader hf = SgramHiddenFolder.classLoader();
                StringBuilder sb = new StringBuilder();
                for (String name : classes) {
                    Class<?> c;
                    try {
                        c = Class.forName(name, false, name.startsWith("com.aniv") && hf != null ? hf : SgramCrashLog.class.getClassLoader());
                    } catch (Throwable e) {
                        continue;
                    }
                    long n = (Long) count.invoke(null, c, !c.getName().equals("android.graphics.Bitmap") && !c.getName().endsWith("BaseFragment"));
                    sb.append(' ').append(c.getSimpleName()).append('=').append(n);
                }
                pw.println("Instances:" + sb);
                // какие закрытые чаты ещё живы (кто-то держит ссылку)
                java.util.HashMap<Long, Integer> leaked = new java.util.HashMap<>();
                synchronized (org.telegram.ui.ChatActivity.sgramDestroyed) {
                    for (Long did : org.telegram.ui.ChatActivity.sgramDestroyed.values()) {
                        if (did != null) leaked.merge(did, 1, Integer::sum);
                    }
                }
                java.util.List<java.util.Map.Entry<Long, Integer>> top = new java.util.ArrayList<>(leaked.entrySet());
                top.sort((x, y) -> y.getValue() - x.getValue());
                StringBuilder lb = new StringBuilder();
                int total = 0;
                for (java.util.Map.Entry<Long, Integer> e : top) total += e.getValue();
                for (int k = 0; k < Math.min(10, top.size()); k++) lb.append(' ').append(top.get(k).getKey()).append('×').append(top.get(k).getValue());
                pw.println("Closed ChatActivity alive: " + total + " in " + top.size() + " chats:" + lb);
            } catch (Throwable t) {
                pw.println("Instances: " + t);
            }
            for (int a = 0; a < UserConfig.MAX_ACCOUNT_COUNT; a++) {
                if (!UserConfig.isValidAccount(a) || !UserConfig.getInstance(a).isClientActivated()) continue;
                MessagesController mc = MessagesController.getInstance(a);
                int msgs = 0;
                for (int i = 0; i < mc.dialogMessage.size(); i++) {
                    java.util.ArrayList<MessageObject> l = mc.dialogMessage.valueAt(i);
                    if (l != null) msgs += l.size();
                }
                pw.println("acc " + a + ": dialogs " + mc.getAllDialogs().size() + ", dialogMessage " + msgs
                        + ", users " + mc.getUsers().size() + ", chats " + mc.getChats().size());
            }
        } catch (Throwable t) {
            pw.println("memoryReport: " + t);
        }
    }

    public static String buildReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("sGram ").append(version())
                .append(", Android ").append(Build.VERSION.RELEASE).append(" (SDK ").append(Build.VERSION.SDK_INT).append("), ")
                .append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\n\n");

        sb.append("=== Process exits (Android) ===\n");
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                ActivityManager am = (ActivityManager) ApplicationLoader.applicationContext.getSystemService(Context.ACTIVITY_SERVICE);
                List<ApplicationExitInfo> exits = new java.util.ArrayList<>(am.getHistoricalProcessExitReasons(null, 0, 15));
                long clearedAt = ApplicationLoader.applicationContext.getSharedPreferences("sgram_crashlog", Context.MODE_PRIVATE).getLong("cleared_at", 0);
                exits.removeIf(x -> x.getTimestamp() <= clearedAt);
                if (exits.isEmpty()) sb.append("(none)\n");
                for (ApplicationExitInfo e : exits) {
                    sb.append('\n').append(FORMAT.format(new Date(e.getTimestamp()))).append("  ").append(reasonName(e.getReason()));
                    sb.append("  process: ").append(e.getProcessName());
                    sb.append("\n  importance: ").append(importanceName(e.getImportance()));
                    sb.append(", status: ").append(e.getStatus());
                    sb.append(", pss: ").append(e.getPss() / 1024).append(" MB, rss: ").append(e.getRss() / 1024).append(" MB");
                    if (e.getDescription() != null) sb.append("\n  ").append(e.getDescription());
                    sb.append('\n');
                    int reason = e.getReason();
                    if (reason == ApplicationExitInfo.REASON_CRASH_NATIVE || reason == ApplicationExitInfo.REASON_ANR) {
                        String trace = readTrace(e);
                        if (trace != null) sb.append(trace).append('\n');
                    }
                }
            } catch (Throwable t) {
                sb.append("error: ").append(t).append('\n');
            }
        } else {
            sb.append("needs Android 11+\n");
        }

        sb.append("\n=== Java crashes ===\n");
        File[] files = dir().listFiles();
        if (files == null || files.length == 0) {
            sb.append("(none)\n");
        } else {
            Arrays.sort(files, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : files) {
                sb.append('\n').append(readFile(f, f.getName().startsWith("leak-") ? 64000 : 12000)).append('\n');
            }
        }
        return sb.toString();
    }

    // версия sGram, а не базы Telegram (раньше в шапке было только 13.x)
    private static String version() {
        return org.telegram.ui.SgramMenuActivity.SGRAM_VERSION + " (TG " + BuildVars.BUILD_VERSION_STRING + ")";
    }

    private static final String SEND_URL = "https://xpowl.xyz/sgram-api/crash";

    /** Кнопка «Send to developer»: отчёт уходит на сервер sGram. Возвращает null или текст ошибки. */
    public static String send(String report) {
        java.net.HttpURLConnection c = null;
        try {
            byte[] body = report.getBytes(StandardCharsets.UTF_8);
            if (body.length > 500 * 1024) body = Arrays.copyOf(body, 500 * 1024);
            c = (java.net.HttpURLConnection) new java.net.URL(SEND_URL).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setRequestMethod("POST");
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "text/plain; charset=utf-8");
            c.setFixedLengthStreamingMode(body.length);
            try (java.io.OutputStream out = c.getOutputStream()) {
                out.write(body);
            }
            int code = c.getResponseCode();
            if (code == 200) return null;
            return code == 429 ? "too many reports, try later" : "HTTP " + code;
        } catch (Throwable t) {
            return String.valueOf(t.getMessage() != null ? t.getMessage() : t);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    public static void clear() {
        ApplicationLoader.applicationContext.getSharedPreferences("sgram_crashlog", Context.MODE_PRIVATE).edit().putLong("cleared_at", System.currentTimeMillis()).apply();
        File[] files = dir().listFiles();
        if (files != null) for (File f : files) f.delete();
    }

    private static String readTrace(ApplicationExitInfo e) {
        if (Build.VERSION.SDK_INT < 30) return null;
        try (InputStream in = e.getTraceInputStream()) {
            if (in == null) return null;
            // Нативный трейс — бинарный tombstone (protobuf), читаем только печатные строки
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            int lines = 0;
            while ((line = reader.readLine()) != null && lines < 120 && sb.length() < 16000) {
                String clean = line.replaceAll("[^\\x20-\\x7E\\t]", " ").trim();
                if (clean.length() < 4) continue;
                sb.append("  ").append(clean).append('\n');
                lines++;
            }
            return sb.toString();
        } catch (Throwable t) {
            return "  trace error: " + t;
        }
    }

    private static String readFile(File f, int max) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new FileReader(f))) {
            String line;
            while ((line = r.readLine()) != null && sb.length() < max) sb.append(line).append('\n');
        } catch (Throwable t) {
            sb.append("read error: ").append(t);
        }
        return sb.toString();
    }

    private static String reasonName(int reason) {
        switch (reason) {
            case 1: return "EXIT_SELF";
            case 2: return "SIGNALED";
            case 3: return "LOW_MEMORY";
            case 4: return "CRASH (Java)";
            case 5: return "CRASH_NATIVE";
            case 6: return "ANR";
            case 7: return "INITIALIZATION_FAILURE";
            case 8: return "PERMISSION_CHANGE";
            case 9: return "EXCESSIVE_RESOURCE_USAGE";
            case 10: return "USER_REQUESTED";
            case 11: return "USER_STOPPED";
            case 12: return "DEPENDENCY_DIED";
            case 13: return "OTHER";
            case 14: return "FREEZER";
            case 15: return "PACKAGE_STATE_CHANGE";
            case 16: return "PACKAGE_UPDATED";
            default: return "UNKNOWN(" + reason + ")";
        }
    }

    private static String importanceName(int importance) {
        if (importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND) return "foreground";
        if (importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE) return "foreground service";
        if (importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE) return "visible";
        if (importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_SERVICE) return "service";
        if (importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED) return "cached";
        return String.valueOf(importance);
    }
}
