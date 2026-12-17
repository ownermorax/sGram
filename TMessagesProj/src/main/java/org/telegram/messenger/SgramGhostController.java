package org.telegram.messenger;

import android.content.Context;

public class SgramGhostController {

    public static boolean isGhostNoOnline() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences("sgram_prefs", Context.MODE_PRIVATE)
                .getBoolean("ghost_no_online", false);
    }

    /**
     * Ghost «Block Online»: любой account.updateStatus(offline=false) (из клиента или плагина) превращается в offline=true,
     * а после отправки сообщений/реакций и т.п. — сервер считает это активностью — следом уходит «офлайн».
     */
    public static void onRequest(int account, org.telegram.tgnet.TLObject object) {
        if (object == null || !isGhostNoOnline()) return;
        if (object instanceof org.telegram.tgnet.tl.TL_account.updateStatus) {
            ((org.telegram.tgnet.tl.TL_account.updateStatus) object).offline = true;
            return;
        }
        final String name = object.getClass().getSimpleName();
        if (name.startsWith("TL_messages_send") || name.startsWith("TL_messages_forward") || name.startsWith("TL_messages_editMessage")
                || name.startsWith("TL_messages_startBot") || name.startsWith("TL_stories_send") || name.startsWith("TL_phone_")) {
            MessagesController.getInstance(account).sgramGhostOfflineSoon();
        }
    }

    public static boolean isGhostNoRead() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences("sgram_prefs", Context.MODE_PRIVATE)
                .getBoolean("ghost_no_read", false);
    }

    public static boolean isGhostNoStories() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences("sgram_prefs", Context.MODE_PRIVATE)
                .getBoolean("ghost_no_stories", false);
    }

    public static boolean isGhostNoTyping() {
        return ApplicationLoader.applicationContext
                .getSharedPreferences("sgram_prefs", Context.MODE_PRIVATE)
                .getBoolean("ghost_no_typing", false);
    }

    // Ghost: прочитанное у себя, но не отправленное на сервер. Сервер при синхронизации
    // возвращает старые read_inbox_max_id/unread_count — накладываем свои, чтобы чат не становился снова непрочитанным.
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> localRead = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean localReadLoaded;

    private static android.content.SharedPreferences readPrefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("sgram_ghost_read", Context.MODE_PRIVATE);
    }

    private static void loadLocalRead() {
        if (localReadLoaded) return;
        synchronized (localRead) {
            if (localReadLoaded) return;
            for (java.util.Map.Entry<String, ?> e : readPrefs().getAll().entrySet()) {
                if (e.getValue() instanceof Integer) localRead.put(e.getKey(), (Integer) e.getValue());
            }
            localReadLoaded = true;
        }
    }

    public static void rememberRead(int account, long dialogId, int maxId) {
        if (maxId <= 0) return;
        loadLocalRead();
        String key = account + "_" + dialogId;
        Integer old = localRead.get(key);
        if (old != null && old >= maxId) return;
        localRead.put(key, maxId);
        readPrefs().edit().putInt(key, maxId).apply();
    }

    public static void applyRead(int account, java.util.ArrayList<org.telegram.tgnet.TLRPC.Dialog> dialogs) {
        if (dialogs == null || dialogs.isEmpty()) return;
        loadLocalRead();
        if (localRead.isEmpty()) return;
        for (int i = 0; i < dialogs.size(); i++) {
            org.telegram.tgnet.TLRPC.Dialog d = dialogs.get(i);
            if (d == null) continue;
            String key = account + "_" + d.id;
            Integer local = localRead.get(key);
            if (local == null) continue;
            if (d.read_inbox_max_id >= local) {
                // сервер уже знает (прочитал где-то ещё или без Ghost) — запись не нужна
                localRead.remove(key);
                readPrefs().edit().remove(key).apply();
                continue;
            }
            d.read_inbox_max_id = local;
            if (d.top_message <= local) {
                d.unread_count = 0;
            }
        }
    }
}
