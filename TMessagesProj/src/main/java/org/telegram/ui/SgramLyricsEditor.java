package org.telegram.ui;

import android.content.Context;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.SgramLyrics;
import org.telegram.messenger.Utilities;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.Components.LayoutHelper;

/**
 * sGram: окно «Текст песни» — правка вручную, поиск в сети и метки времени по ходу песни.
 * Открывается из меню плеера sGram и из Music Editor (python/sgram_music_editor.py).
 * Сохранённый текст кладётся в {@link SgramLyrics#setCustom} — плеер показывает его сразу.
 */
public class SgramLyricsEditor {

    private static final java.util.regex.Pattern LEADING_TAGS = java.util.regex.Pattern.compile("^(\\s*\\[\\d{1,3}:\\d{1,2}(?:[.:]\\d{1,3})?])+\\s*");

    /** text — что показать в поле (null — свой/найденный раньше); onSave получает итоговый текст ("" — удалить). */
    public static void show(Context ctx, MessageObject mo, String text, SgramLyrics.Callback<String> onSave) {
        String artist = mo.getMusicAuthor(), title = mo.getMusicTitle();
        int dur = (int) mo.getDuration();
        if (text == null) text = SgramLyrics.getText(artist, title, dur);

        LinearLayout layout = new LinearLayout(ctx);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(AndroidUtilities.dp(20), AndroidUtilities.dp(4), AndroidUtilities.dp(20), 0);

        LinearLayout buttons = new LinearLayout(ctx);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        TextView stamp = button(ctx, "⏱ Метка времени");
        TextView search = button(ctx, "Найти в сети");
        buttons.addView(stamp, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        buttons.addView(search, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        layout.addView(buttons, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        EditText et = new EditText(ctx);
        et.setText(text == null ? "" : text);
        et.setHint("Текст песни. Для синхронного — строки вида [01:23.45] текст");
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        et.setSingleLine(false);
        et.setMinLines(6);
        et.setMaxLines(13);
        et.setGravity(Gravity.TOP | Gravity.START);
        et.setVerticalScrollBarEnabled(true);
        et.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15);
        et.setTextColor(Theme.getColor(Theme.key_dialogTextBlack));
        et.setHintTextColor(Theme.getColor(Theme.key_dialogTextHint));
        layout.addView(et, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));

        // метка по текущей позиции в начало строки с курсором, курсор — на следующую строку:
        // включаешь песню и жмёшь на каждой строке
        stamp.setOnClickListener(v -> {
            MediaController mc = MediaController.getInstance();
            if (!mc.isPlayingMessage(mo)) {
                stamp.setText("Включите этот трек");
                return;
            }
            String s = et.getText().toString();
            int cur = Math.max(0, Math.min(et.getSelectionStart(), s.length()));
            int a = s.lastIndexOf('\n', cur - 1) + 1;
            int b = s.indexOf('\n', cur);
            if (b < 0) b = s.length();
            String line = SgramLyrics.formatTag(mc.sgramPositionMs()) + LEADING_TAGS.matcher(s.substring(a, b)).replaceFirst("");
            s = s.substring(0, a) + line + s.substring(b);
            et.setText(s);
            et.setSelection(Math.min(a + line.length() + 1, s.length()));
            stamp.setText("⏱ Метка времени");
        });

        search.setOnClickListener(v -> {
            search.setText("Ищу…");
            search.setEnabled(false);
            Utilities.globalQueue.postRunnable(() -> {
                String found = SgramLyrics.searchOnline(artist, title, dur);
                AndroidUtilities.runOnUIThread(() -> {
                    search.setEnabled(true);
                    if (found == null || found.trim().isEmpty()) {
                        search.setText("Не найдено");
                    } else {
                        search.setText("Найти в сети");
                        et.setText(found.trim());
                    }
                });
            });
        });

        new AlertDialog.Builder(ctx)
                .setTitle("Текст песни")
                .setView(layout)
                .setPositiveButton("Сохранить", (d, w) -> {
                    String result = et.getText().toString().replace("\r\n", "\n").trim();
                    SgramLyrics.setCustom(artist, title, dur, result);
                    if (onSave != null) onSave.onResult(result);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    private static TextView button(Context ctx, String text) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        tv.setTextColor(Theme.getColor(Theme.key_dialogTextBlue2));
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(0, AndroidUtilities.dp(10), 0, AndroidUtilities.dp(10));
        tv.setBackground(Theme.getSelectorDrawable(false));
        return tv;
    }
}
