package org.telegram.ui;

import android.view.View;

import org.telegram.messenger.SgramRoundCam;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.util.ArrayList;

/**
 * sGram: настройки Round Video Enhancer.
 */
public class SgramRoundCamActivity extends UniversalFragment {

    private static final int ID_ENABLED = 1, ID_RES = 2, ID_VBR = 3, ID_ABR = 4, ID_HEVC = 5, ID_FPS = 6, ID_WIDE = 7, ID_TAP = 8;

    @Override
    protected CharSequence getTitle() {
        return "Round Video Enhancer";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        boolean on = SgramRoundCam.isEnabled();
        items.add(UItem.asHeader("Качество кружков"));
        items.add(UItem.asCheck(ID_ENABLED, "Своё разрешение и битрейт").setChecked(on));
        if (on) {
            items.add(UItem.asButton(ID_RES, "Разрешение", res(SgramRoundCam.getValue(SgramRoundCam.RES_IDX, SgramRoundCam.RES))));
            items.add(UItem.asButton(ID_VBR, "Битрейт видео", SgramRoundCam.getValue(SgramRoundCam.VBR_IDX, SgramRoundCam.VBR) + " кбит/с"));
            items.add(UItem.asButton(ID_ABR, "Битрейт аудио", SgramRoundCam.getValue(SgramRoundCam.ABR_IDX, SgramRoundCam.ABR) + " кбит/с"));
        }
        items.add(UItem.asButton(ID_FPS, "FPS", fps(SgramRoundCam.fps())));
        items.add(UItem.asShadow("Битрейт — любой, через «Своё значение». Разрешение: 360, 384, 480, 512 или 640 (своё число округлится до ближайшего); больше 640 Telegram отправляет как обычное видео, а не кружок. FPS — 30 или 60: новая камера кружков Telegram другого не умеет, а если камера не тянет 60 — запишет 30."));
        items.add(UItem.asHeader("Камера"));
        items.add(UItem.asCheck(ID_WIDE, "Широкий угол на фронталке").setChecked(SgramRoundCam.getBool(SgramRoundCam.WIDE)));
        items.add(UItem.asCheck(ID_TAP, "Смена камеры двойным тапом").setChecked(SgramRoundCam.getBool(SgramRoundCam.DOUBLE_TAP)));
        items.add(UItem.asShadow("Широкий угол работает, если фронтальная камера его поддерживает (Android 11+). Двойной тап — по кружку во время записи."));
    }

    private static String fps(int f) {
        return f <= 0 ? "Как в Telegram" : String.valueOf(f >= 60 ? 60 : 30);
    }

    private static String res(int r) {
        return r + "×" + r;
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case ID_ENABLED: toggle(SgramRoundCam.ENABLED); break;
            case ID_HEVC: toggle(SgramRoundCam.HEVC); break;
            case ID_FPS: choose("FPS", SgramRoundCam.FPS_KEY, SgramRoundCam.FPS, "", false); return;
            case ID_WIDE: toggle(SgramRoundCam.WIDE); break;
            case ID_TAP: toggle(SgramRoundCam.DOUBLE_TAP); break;
            case ID_RES: choose("Разрешение", SgramRoundCam.RES_IDX, SgramRoundCam.RES, "", true); return;
            case ID_VBR: choose("Битрейт видео", SgramRoundCam.VBR_IDX, SgramRoundCam.VBR, " кбит/с", false); return;
            case ID_ABR: choose("Битрейт аудио", SgramRoundCam.ABR_IDX, SgramRoundCam.ABR, " кбит/с", false); return;
            default: return;
        }
        listView.adapter.update(true);
    }

    private void toggle(String key) {
        SgramRoundCam.setBool(key, !SgramRoundCam.getBool(key));
    }

    private void choose(String title, String key, int[] values, String suffix, boolean square) {
        if (getParentActivity() == null) return;
        String[] options = new String[values.length + 1];
        for (int i = 0; i < values.length; i++) {
            options[i] = (square ? res(values[i]) : key.equals(SgramRoundCam.FPS_KEY) ? fps(values[i]) : String.valueOf(values[i])) + suffix;
        }
        options[values.length] = "Своё значение…";
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle(title);
        b.setItems(options, (d, which) -> {
            if (which == values.length) {
                custom(title, key, values, suffix);
                return;
            }
            SgramRoundCam.setValue(key, values[which]);
            listView.adapter.update(true);
        });
        showDialog(b.create());
    }

    private void custom(String title, String key, int[] values, String suffix) {
        if (getParentActivity() == null) return;
        android.widget.EditText et = new android.widget.EditText(getParentActivity());
        et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        et.setText(String.valueOf(SgramRoundCam.getValue(key, values)));
        et.setTextColor(getThemedColor(org.telegram.ui.ActionBar.Theme.key_dialogTextBlack));
        et.setHint(suffix.trim().isEmpty() ? "число" : suffix.trim());
        android.widget.FrameLayout fl = new android.widget.FrameLayout(getParentActivity());
        fl.setPadding(org.telegram.messenger.AndroidUtilities.dp(22), 0, org.telegram.messenger.AndroidUtilities.dp(22), 0);
        fl.addView(et);
        AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
        b.setTitle(title);
        b.setView(fl);
        b.setPositiveButton("OK", (d, w) -> {
            try {
                int v = Integer.parseInt(et.getText().toString().trim());
                if (v >= 0) {
                    SgramRoundCam.setValue(key, v);
                    listView.adapter.update(true);
                }
            } catch (NumberFormatException ignore) {
            }
        });
        b.setNegativeButton("Отмена", null);
        showDialog(b.create());
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
