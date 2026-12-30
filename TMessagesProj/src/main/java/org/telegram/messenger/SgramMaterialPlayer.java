package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * sGram: точка входа плеера. Сам плеер — {@link org.telegram.ui.SgramPlayerSheet}
 * (старый Material Player на DEX md3_player удалён в 2.6.1).
 */
public class SgramMaterialPlayer {

    private static final String KEY = "material_player";

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("sgram", Context.MODE_PRIVATE);
    }

    public static boolean isEnabled() {
        return prefs().getBoolean(KEY, true);
    }

    public static void setEnabled(boolean enabled) {
        prefs().edit().putBoolean(KEY, enabled).apply();
    }

    public static void init() {
    }

    public static void dismissSheet() {
        org.telegram.ui.SgramPlayerSheet.dismissCurrent();
    }

    /** Открыть плеер sGram. false — показать стоковый. */
    public static boolean open(org.telegram.ui.ActionBar.BaseFragment fragment) {
        return fragment != null && isEnabled() && org.telegram.ui.SgramPlayerSheet.open(fragment);
    }
}
