package org.telegram.ui;

import android.view.View;

import org.telegram.messenger.SgramMaterialPlayer;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.Components.UItem;
import org.telegram.ui.Components.UniversalAdapter;
import org.telegram.ui.Components.UniversalFragment;

import java.util.ArrayList;

/**
 * sGram: настройки плеера sGram.
 */
public class SgramMaterialPlayerActivity extends UniversalFragment {

    private static final int ID_ENABLED = 1, ID_COLORS = 2, ID_PULSE = 3, ID_PARTICLES = 4, ID_WAVY = 5,
            ID_COVERS = 6, ID_LYRICS = 7, ID_PROGRESS = 8;
    private static final String[] MODES = {"Откл.", "Слева направо", "Сверху вниз"};

    @Override
    protected CharSequence getTitle() {
        return "Плеер";
    }

    @Override
    protected void fillItems(ArrayList<UItem> items, UniversalAdapter adapter) {
        items.add(UItem.asCheck(ID_ENABLED, "Плеер sGram").setChecked(SgramMaterialPlayer.isEnabled()));
        items.add(UItem.asShadow("Полноэкранный плеер с текстом песни и очередью. Если выключить — откроется стоковый плеер Telegram."));
        items.add(UItem.asHeader("Внешний вид"));
        items.add(UItem.asCheck(ID_COLORS, "Цвета обложки").setChecked(SgramPlayerSheet.getBool(SgramPlayerSheet.COVER_COLORS)));
        items.add(UItem.asCheck(ID_PULSE, "Фон в такт музыке").setChecked(SgramPlayerSheet.getBool(SgramPlayerSheet.PULSE)));
        items.add(UItem.asCheck(ID_PARTICLES, "Частицы").setChecked(SgramPlayerSheet.getBool(SgramPlayerSheet.PARTICLES)));
        items.add(UItem.asCheck(ID_WAVY, "Волнистый прогресс").setChecked(SgramPlayerSheet.getBool(SgramPlayerSheet.WAVY)));
        items.add(UItem.asCheck(ID_COVERS, "Обложки из сети").setChecked(SgramPlayerSheet.getBool(SgramPlayerSheet.ONLINE_COVERS)));
        items.add(UItem.asShadow("Частицы — искры разлетаются от обложки в такт музыке. Обложки из сети — если у трека её нет, ищется в Apple Music по названию и исполнителю."));
        items.add(UItem.asHeader("Текст песни"));
        items.add(UItem.asCheck(ID_LYRICS, "Тексты из сети").setChecked(SgramPlayerSheet.getBool(SgramPlayerSheet.ONLINE_LYRICS)));
        items.add(UItem.asButton(ID_PROGRESS, "Прогресс строки", MODES[SgramPlayerSheet.lineProgress()]));
        items.add(UItem.asShadow("Текст ищется в LRCLIB и NetEase (синхронный — в приоритете), затем в тегах файла. Если текст спешит или отстаёт — зажми его в плеере и подвинь."));
    }

    @Override
    protected void onClick(UItem item, View view, int position, float x, float y) {
        switch (item.id) {
            case ID_ENABLED: SgramMaterialPlayer.setEnabled(!SgramMaterialPlayer.isEnabled()); break;
            case ID_COLORS: toggle(SgramPlayerSheet.COVER_COLORS); break;
            case ID_PULSE: toggle(SgramPlayerSheet.PULSE); break;
            case ID_PARTICLES: toggle(SgramPlayerSheet.PARTICLES); break;
            case ID_WAVY: toggle(SgramPlayerSheet.WAVY); break;
            case ID_COVERS: toggle(SgramPlayerSheet.ONLINE_COVERS); break;
            case ID_LYRICS: toggle(SgramPlayerSheet.ONLINE_LYRICS); break;
            case ID_PROGRESS:
                if (getParentActivity() == null) return;
                AlertDialog.Builder b = new AlertDialog.Builder(getParentActivity());
                b.setTitle("Прогресс строки");
                b.setItems(MODES, (d, which) -> {
                    SgramPlayerSheet.prefs().edit().putInt(SgramPlayerSheet.LINE_PROGRESS, which).apply();
                    listView.adapter.update(true);
                });
                showDialog(b.create());
                return;
            default: return;
        }
        listView.adapter.update(true);
    }

    private void toggle(String key) {
        SgramPlayerSheet.setBool(key, !SgramPlayerSheet.getBool(key));
    }

    @Override
    protected boolean onLongClick(UItem item, View view, int position, float x, float y) {
        return false;
    }
}
