package org.telegram.messenger;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.HashMap;

/** sGram: старые имена классов схемы (TLRPC.TL_x) ↔ сгенерированные (TLGen_x, TLMethod_x) — для плагинов. */
public class SgramTlCompat {

    private static String text;
    private static volatile HashMap<String, String> oldNames;

    /** Строки «TLRPC.TL_x\tTLGen_y». */
    public static synchronized String mapText() {
        if (text == null) {
            try (InputStream in = ApplicationLoader.applicationContext.getAssets().open("sgram/tlmap.txt")) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[1 << 15];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                text = out.toString("UTF-8");
            } catch (Exception e) {
                FileLog.e(e);
                text = "";
            }
        }
        return text;
    }

    /** Имя, под которым класс знают плагины: TLMethod_messages_sendMessage → TL_messages_sendMessage. */
    public static String name(Object obj) {
        final String name = obj.getClass().getSimpleName();
        if (!name.startsWith("TLGen_") && !name.startsWith("TLMethod_")) return name;
        HashMap<String, String> m = oldNames;
        if (m == null) {
            m = new HashMap<>();
            for (String line : mapText().split("\n")) {
                final int t = line.indexOf('\t');
                if (t < 0) continue;
                final String old = line.substring(line.indexOf('.') + 1, t);
                if (!old.startsWith("TL_") || old.contains("_layer")) continue;
                final String now = line.substring(t + 1);
                if (!m.containsKey(now)) m.put(now, old);
            }
            oldNames = m;
        }
        final String old = m.get(name);
        return old != null ? old : name;
    }
}
