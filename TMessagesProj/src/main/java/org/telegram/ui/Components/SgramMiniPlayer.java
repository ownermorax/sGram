package org.telegram.ui.Components;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.audioinfo.AudioInfo;
import org.telegram.ui.ActionBar.Theme;
import org.telegram.ui.SgramPlayerSheet;

/**
 * sGram: мини-плеер «пилюлей» поверх стокового FragmentContextView (стиль аудио):
 * круглая обложка, название/исполнитель, «назад», play с круговым прогрессом, «дальше» (на паузе — закрыть).
 */
public class SgramMiniPlayer extends FrameLayout {

    public static final int HEIGHT = 56;

    private final Theme.ResourcesProvider resourcesProvider;
    private final BackupImageView cover;
    private final TextView title, artist;
    private final Button prev, play, next;
    private final Runnable onOpen, onClose, onToggle;
    private boolean watching, lastEnabled = true;
    private MessageObject bound;
    private AudioInfo boundInfo;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (!isAttachedToWindow()) return;
            update();
            postDelayed(this, 120);
        }
    };

    public SgramMiniPlayer(Context context, Theme.ResourcesProvider resourcesProvider, Runnable onOpen, Runnable onClose, Runnable onToggle) {
        super(context);
        this.onToggle = onToggle;
        this.resourcesProvider = resourcesProvider;
        this.onOpen = onOpen;
        this.onClose = onClose;
        setOnClickListener(v -> onOpen.run());
        setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector), 2));

        cover = new BackupImageView(context);
        cover.setRoundRadius(AndroidUtilities.dp(20));
        addView(cover, LayoutHelper.createFrame(40, 40, Gravity.LEFT | Gravity.CENTER_VERTICAL, 10, 0, 0, 0));

        LinearLayout col = new LinearLayout(context);
        col.setOrientation(LinearLayout.VERTICAL);
        title = new TextView(context);
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16);
        title.setTypeface(AndroidUtilities.bold());
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        artist = new TextView(context);
        artist.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14);
        artist.setSingleLine(true);
        artist.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        col.addView(artist, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        addView(col, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT | Gravity.CENTER_VERTICAL, 60, 0, 140, 0));

        prev = new Button(context, Button.PREV);
        prev.setOnClickListener(v -> MediaController.getInstance().playPreviousMessage());
        play = new Button(context, Button.PLAY);
        play.setOnClickListener(v -> {
            MediaController mc = MediaController.getInstance();
            MessageObject mo = mc.getPlayingMessageObject();
            if (mo == null) return;
            if (mc.isMessagePaused()) mc.playMessage(mo);
            else mc.pauseMessage(mo);
        });
        next = new Button(context, Button.NEXT);
        next.setOnClickListener(v -> {
            if (MediaController.getInstance().isMessagePaused()) onClose.run();
            else MediaController.getInstance().playNextMessage();
        });
        addView(prev, LayoutHelper.createFrame(40, 40, Gravity.RIGHT | Gravity.CENTER_VERTICAL, 0, 0, 92, 0));
        addView(play, LayoutHelper.createFrame(46, 46, Gravity.RIGHT | Gravity.CENTER_VERTICAL, 0, 0, 46, 0));
        addView(next, LayoutHelper.createFrame(40, 40, Gravity.RIGHT | Gravity.CENTER_VERTICAL, 0, 0, 6, 0));
        applyColors();
    }

    private int color(int key) {
        return Theme.getColor(key, resourcesProvider);
    }

    private int accent() {
        return color(Theme.key_featuredStickers_addButton);
    }

    private void applyColors() {
        title.setTextColor(color(Theme.key_windowBackgroundWhiteBlackText));
        artist.setTextColor(color(Theme.key_windowBackgroundWhiteGrayText));
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        bound = null;
        removeCallbacks(poll);
        post(poll);
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        removeCallbacks(poll);
    }

    /** Пока панель в стиле аудио — следим за тумблером «Плеер sGram», даже когда пилюля скрыта. */
    public void setWatching(boolean w) {
        watching = w;
        lastEnabled = org.telegram.messenger.SgramMaterialPlayer.isEnabled();
    }

    private void update() {
        boolean enabled = org.telegram.messenger.SgramMaterialPlayer.isEnabled();
        if (watching && enabled != lastEnabled) {
            lastEnabled = enabled;
            onToggle.run();
        }
        if (getVisibility() != VISIBLE) return;
        MediaController mc = MediaController.getInstance();
        MessageObject mo = mc.getPlayingMessageObject();
        if (mo == null) return;
        AudioInfo info = mc.getAudioInfo();
        if (bound == null || bound.getId() != mo.getId() || bound.getDialogId() != mo.getDialogId() || info != boundInfo) {
            bind(mo, info);
        }
        play.invalidate();
        next.invalidate();
    }

    private void bind(MessageObject mo, AudioInfo info) {
        bound = mo;
        boundInfo = info;
        String t = mo.getMusicTitle(), a = mo.getMusicAuthor();
        if (mo.isVoice() || mo.isRoundVideo()) {
            t = mo.isVoice() ? "Голосовое сообщение" : "Видеосообщение";
            a = "";
        }
        title.setText(TextUtils.isEmpty(t) ? "Без названия" : t);
        artist.setText(a == null ? "" : a);
        artist.setVisibility(TextUtils.isEmpty(a) ? GONE : VISIBLE);
        applyColors();
        if (info != null && info.getCover() != null) {
            cover.setImageBitmap(info.getCover());
        } else {
            ImageLocation loc = SgramPlayerSheet.thumbLocation(mo, 90);
            if (loc != null) cover.setImage(loc, "40_40", null, null, null, 0, 1, mo);
            else cover.setImageDrawable(null);
        }
        cover.invalidate();
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        if (!cover.getImageReceiver().hasImageSet() && !cover.getImageReceiver().hasBitmapImage()) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setColor(accent() & 0x00ffffff | 0x26000000);
            canvas.drawCircle(cover.getLeft() + cover.getWidth() / 2f, cover.getTop() + cover.getHeight() / 2f, cover.getWidth() / 2f, p);
            p.setColor(accent());
            p.setTextSize(AndroidUtilities.dp(18));
            p.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("♪", cover.getLeft() + cover.getWidth() / 2f, cover.getTop() + cover.getHeight() / 2f + AndroidUtilities.dp(6), p);
        }
        super.dispatchDraw(canvas);
    }

    private class Button extends View {
        static final int PREV = 0, PLAY = 1, NEXT = 2;
        final int type;
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG), ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final RectF rect = new RectF();

        Button(Context c, int type) {
            super(c);
            this.type = type;
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeCap(Paint.Cap.ROUND);
            ring.setStrokeWidth(AndroidUtilities.dp(2.6f));
            fill.setPathEffect(new android.graphics.CornerPathEffect(AndroidUtilities.dp(1.5f)));
            setBackground(Theme.createSelectorDrawable(color(Theme.key_listSelector), 1, AndroidUtilities.dp(20)));
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, d = AndroidUtilities.dp(1);
            int acc = accent();
            MediaController mc = MediaController.getInstance();
            boolean paused = mc.isMessagePaused();
            fill.setColor(acc);
            path.reset();
            if (type == PLAY) {
                float r = Math.min(cx, cy) - AndroidUtilities.dp(3);
                rect.set(cx - r, cy - r, cx + r, cy + r);
                ring.setColor(acc & 0x00ffffff | 0x40000000);
                c.drawCircle(cx, cy, r, ring);
                MessageObject mo = mc.getPlayingMessageObject();
                float p = mo == null ? 0 : Math.max(0, Math.min(1, mo.audioProgress));
                ring.setColor(acc);
                if (p > 0) c.drawArc(rect, -90, 360 * p, false, ring);
                if (paused) {
                    path.moveTo(cx - 4.5f * d, cy - 7 * d);
                    path.lineTo(cx + 7 * d, cy);
                    path.lineTo(cx - 4.5f * d, cy + 7 * d);
                    path.close();
                    c.drawPath(path, fill);
                } else {
                    c.drawRoundRect(cx - 6 * d, cy - 6.5f * d, cx - 2 * d, cy + 6.5f * d, 1.5f * d, 1.5f * d, fill);
                    c.drawRoundRect(cx + 2 * d, cy - 6.5f * d, cx + 6 * d, cy + 6.5f * d, 1.5f * d, 1.5f * d, fill);
                }
            } else if (type == NEXT && paused) {
                ring.setColor(color(Theme.key_windowBackgroundWhiteGrayText));
                c.drawLine(cx - 6 * d, cy - 6 * d, cx + 6 * d, cy + 6 * d, ring);
                c.drawLine(cx + 6 * d, cy - 6 * d, cx - 6 * d, cy + 6 * d, ring);
            } else {
                float s = type == NEXT ? 1 : -1;
                path.moveTo(cx - 6 * d * s, cy - 7.5f * d);
                path.lineTo(cx + 4 * d * s, cy);
                path.lineTo(cx - 6 * d * s, cy + 7.5f * d);
                path.close();
                c.drawPath(path, fill);
                c.drawRoundRect(Math.min(cx + 5 * d * s, cx + 7.4f * d * s), cy - 7.5f * d, Math.max(cx + 5 * d * s, cx + 7.4f * d * s), cy + 7.5f * d, 1.2f * d, 1.2f * d, fill);
            }
        }
    }
}
