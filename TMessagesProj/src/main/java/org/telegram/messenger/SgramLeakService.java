package org.telegram.messenger;

import android.app.Service;
import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;

import java.io.File;

/**
 * sGram: разбор снимка кучи (SgramLeakFinder) в отдельном процессе :leak — у него своя пустая куча,
 * поэтому разбор не валит приложение, даже когда его куча почти полная. Результат — файл leak- в Crash Reports.
 */
public class SgramLeakService extends Service {

    private static boolean running;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        start(intent);
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        start(intent);
        return new Binder();
    }

    private synchronized void start(Intent intent) {
        if (running || intent == null) return;
        String path = intent.getStringExtra("hprof");
        String head = intent.getStringExtra("head");
        if (path == null || !new File(path).exists()) {
            stopSelf();
            return;
        }
        running = true;
        Thread t = new Thread(() -> {
            File hprof = new File(path);
            try {
                String text = SgramLeakFinder.analyze(hprof);
                SgramCrashLog.save("leak-", (head != null ? head : "") + text);
                SgramCrashLog.leakDoneMark().createNewFile();
            } catch (Throwable e) {
                try {
                    SgramCrashLog.save("leak-", (head != null ? head : "") + "failed: " + android.util.Log.getStackTraceString(e));
                } catch (Throwable ignore) {
                }
            } finally {
                hprof.delete();
                stopSelf();
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        }, "sgram-leak-analyze");
        t.start();
    }
}
