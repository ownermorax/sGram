package org.telegram.messenger;

import org.telegram.tgnet.TLRPC;
import org.telegram.tlgen.TLGen_TranscriptionModel;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;

/**
 * sGram: «Voice Recognition (AI)» — голосовые и кружки расшифровываются на телефоне (tinyasr), без Premium и облака.
 * Список моделей обычно даёт сервер Telegram; если для нашего api_id он пуст, модели берутся из репозитория tinyasr —
 * того же коммита, из которого собрана библиотека в prebuild (менять вместе с сабмодулем jni/tinyasr).
 */
public class SgramVoiceAi {

    public static final String PREF = "voice_ai";
    private static final String COMMIT = "e20edf8ddb7e5b29e5565ad5bbf35b15285e59f0";
    private static final String BASE = "https://raw.githubusercontent.com/dkaraush/tinyasr/" + COMMIT + "/models/";
    private static final long ID_BASE = -7300000L;

    // языки | файл | размер
    private static final String[][] FILES = {
        {"tinylid", "tinylid.bin.gz", "3878012"},
        {"silero-vad", "silero_vad.onnx.gz", "1936861"},
        {"tinypar", "tinypar.tpar.gz", "714848"},
        {"en,ru,uk", "en-ru-uk.tzf.gz", "33400935"},
        {"be", "be.tzf.gz", "36771925"},
        {"kk,ky", "kk-ky.tzf.gz", "37766871"},
        {"en,es,it,pt", "en-es-it-pt.tzf.gz", "32201841"},
        {"fr,de", "fr-de.tzf.gz", "32274593"},
        {"pl,cs,sk", "pl-cs-sk.tzf.gz", "31813790"},
        {"tr,az", "tr-az.tzf.gz", "31313514"},
        {"ar", "ar.tzf.gz", "31288207"},
    };

    private static volatile Boolean enabled;
    private static ArrayList<TLGen_TranscriptionModel> models;

    public interface Progress {
        void on(long read, long total);
    }

    public static boolean isEnabled() {
        Boolean e = enabled;
        if (e == null) {
            enabled = e = ApplicationLoader.applicationContext.getSharedPreferences("sgram_prefs", 0).getBoolean(PREF, false);
        }
        return e;
    }

    public static void setEnabled(boolean on) {
        ApplicationLoader.applicationContext.getSharedPreferences("sgram_prefs", 0).edit().putBoolean(PREF, on).apply();
        enabled = on;
        org.telegram.ui.Dictation.DictationAsr.sgramModelsChanged();
    }

    /** Свой список моделей, когда сервер своего не дал. */
    public static synchronized ArrayList<TLGen_TranscriptionModel> models() {
        if (models == null) {
            final ArrayList<TLGen_TranscriptionModel> l = new ArrayList<>();
            for (int i = 0; i < FILES.length; i++) {
                final TLGen_TranscriptionModel m = newModel();
                Collections.addAll(m.languages, FILES[i][0].split(","));
                final TLRPC.TL_document d = new TLRPC.TL_document();
                d.id = ID_BASE - i;
                d.size = Long.parseLong(FILES[i][2]);
                d.mime_type = "application/gzip";
                d.file_reference = new byte[0];
                m.document = d;
                l.add(m);
            }
            models = l;
        }
        return models;
    }

    private static TLGen_TranscriptionModel newModel() {
        return new TLGen_TranscriptionModel();
    }

    public static boolean isOurs(TLRPC.Document doc) {
        return doc != null && doc.id <= ID_BASE && doc.id > ID_BASE - FILES.length;
    }

    /** В фоновом потоке: gz-файл модели в кэше или null. */
    public static File download(TLRPC.Document doc, Progress progress) {
        final String[] f = FILES[(int) (ID_BASE - doc.id)];
        final File out = new File(ApplicationLoader.applicationContext.getCacheDir(), "sgram_" + f[1]);
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + f[1]).openConnection();
            c.setConnectTimeout(20000);
            c.setReadTimeout(30000);
            if (c.getResponseCode() != 200) throw new java.io.IOException("HTTP " + c.getResponseCode());
            long read = 0, shown = 0;
            try (InputStream in = c.getInputStream(); OutputStream os = new FileOutputStream(out)) {
                final byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) {
                    os.write(buf, 0, n);
                    read += n;
                    if (progress != null && read - shown > (1 << 18)) progress.on(shown = read, doc.size);
                }
            }
            if (read != doc.size) throw new java.io.IOException("size " + read + " != " + doc.size);
            if (progress != null) progress.on(read, doc.size);
            return out;
        } catch (Throwable e) {
            FileLog.e("SgramVoiceAi: " + f[1], e);
            out.delete();
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }
}
