package org.telegram.ui;

import org.telegram.tlgen.*;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.OverScroller;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.palette.graphics.Palette;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.telegram.messenger.AndroidUtilities;
import org.telegram.messenger.ApplicationLoader;
import org.telegram.messenger.DialogObject;
import org.telegram.messenger.FileLoader;
import org.telegram.messenger.FileLog;
import org.telegram.messenger.ImageLocation;
import org.telegram.messenger.MediaController;
import org.telegram.messenger.MessageObject;
import org.telegram.messenger.MessagesController;
import org.telegram.messenger.R;
import org.telegram.messenger.SgramLyrics;
import org.telegram.messenger.SgramMusicEditor;
import org.telegram.messenger.SharedConfig;
import org.telegram.messenger.UserConfig;
import org.telegram.messenger.UserObject;
import org.telegram.messenger.Utilities;
import org.telegram.messenger.audioinfo.AudioInfo;
import org.telegram.tgnet.TLRPC;
import org.telegram.ui.ActionBar.AlertDialog;
import org.telegram.ui.ActionBar.BaseFragment;
import org.telegram.ui.Components.BackupImageView;
import org.telegram.ui.Components.CubicBezierInterpolator;
import org.telegram.ui.Components.LayoutHelper;
import org.telegram.ui.Components.PlayPauseDrawable;
import org.telegram.ui.Components.RecyclerListView;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * sGram: свой полноэкранный плеер — обложка / текст песни / очередь, волнистый прогресс,
 * цвета из обложки, фон в такт музыке. Текст и обложки ищет {@link SgramLyrics}.
 */
public class SgramPlayerSheet extends Dialog {

    // ------------------------------------------------------------------ настройки
    public static final String WAVY = "sp_wavy";
    public static final String COVER_COLORS = "sp_cover_colors", PULSE = "sp_pulse", PARTICLES = "sp_particles",
            ONLINE_LYRICS = "sp_online_lyrics", ONLINE_COVERS = "sp_online_covers", LINE_PROGRESS = "sp_line_progress";

    public static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("sgram", Context.MODE_PRIVATE);
    }

    public static boolean getBool(String key) {
        boolean def = !PARTICLES.equals(key) && !WAVY.equals(key);
        return prefs().getBoolean(key, def);
    }

    public static void setBool(String key, boolean v) {
        prefs().edit().putBoolean(key, v).apply();
    }

    /** 0 — выкл, 1 — слева направо, 2 — сверху вниз. */
    public static int lineProgress() {
        return prefs().getInt(LINE_PROGRESS, 1);
    }

    // ------------------------------------------------------------------ экземпляр
    private static SgramPlayerSheet current;
    private static float amplitude;

    public static boolean isShowing(SgramPlayerSheet s) {
        return s != null && s.isShowing();
    }

    public static boolean isOpen() {
        return current != null && current.isShowing();
    }

    public static void dismissCurrent() {
        if (current != null) current.dismiss();
    }

    /** Из MediaController: амплитуда трека для «фона в такт». */
    public static void onVisualizer(boolean playing, float[] values) {
        amplitude = playing && values != null && values.length > 6 ? Math.min(1.5f, values[6]) : 0;
    }

    public static boolean open(BaseFragment fragment) {
        if (fragment == null || fragment.getParentActivity() == null) return false;
        if (MediaController.getInstance().getPlayingMessageObject() == null) return false;
        if (isOpen()) return true;
        try {
            new SgramPlayerSheet(fragment).show();
            return true;
        } catch (Throwable t) {
            FileLog.e(t);
            return false;
        }
    }

    private static final int PAGE_COVER = 0, PAGE_LYRICS = 1, PAGE_QUEUE = 2;

    private final BaseFragment fragment;
    private final Context ctx;
    private final Root root;
    private final LinearLayout content;
    private final TextView titleView, subtitleView, trackTitle, trackArtist, timeLeft, timeRight, speedButton;
    private final BackupImageView coverView, smallCover;
    private final FrameLayout coverFrame;
    private final LinearLayout infoRow;
    private final WaveSeekBar seekBar;
    private final IconButton shuffleButton, prevButton, nextButton, repeatButton, lyricsButton, queueButton, menuButton, closeButton;
    private final FrameLayout playButton;
    private final PlayPauseDrawable playPause;
    private final LyricsView lyricsView;
    private final LinearLayout queuePage;
    private final RecyclerListView queueList;
    private final QueueAdapter queueAdapter = new QueueAdapter();
    private final EditText searchField;

    private int page = PAGE_COVER;
    private MessageObject track;
    private Bitmap coverBitmap;
    private int bgTop = 0xff1f3a5f, bgBottom = 0xff151c27, accent = 0xff2f9cf0;
    private int targetTop = bgTop, targetBottom = bgBottom, targetAccent = accent;
    private ValueAnimator colorAnimator;
    private boolean dismissing;
    private float pulse;
    private int lastPlaylistSize = -1;
    private long durationMs;
    private int lyricsOffset;
    private String lyricsKey;
    private SgramLyrics.Result lyricsResult;
    private String filter = "";

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (!isShowing()) return;
            tick();
            root.postOnAnimation(this);
        }
    };

    private SgramPlayerSheet(BaseFragment fragment) {
        super(fragment.getParentActivity(), android.R.style.Theme_Translucent_NoTitleBar);
        this.fragment = fragment;
        this.ctx = fragment.getParentActivity();
        current = this;

        root = new Root(ctx);
        content = new LinearLayout(ctx);
        content.setOrientation(LinearLayout.VERTICAL);
        root.addView(content, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        // --- верхняя панель
        FrameLayout top = new FrameLayout(ctx);
        closeButton = new IconButton(ctx, IconButton.CHEVRON);
        closeButton.setOnClickListener(v -> dismiss());
        top.addView(closeButton, LayoutHelper.createFrame(48, 48, Gravity.LEFT | Gravity.CENTER_VERTICAL, 12, 0, 0, 0));
        menuButton = new IconButton(ctx, IconButton.MORE);
        menuButton.setOnClickListener(v -> showMenu());
        top.addView(menuButton, LayoutHelper.createFrame(48, 48, Gravity.RIGHT | Gravity.CENTER_VERTICAL, 0, 0, 12, 0));
        LinearLayout titles = new LinearLayout(ctx);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setGravity(Gravity.CENTER_HORIZONTAL);
        titleView = text(17, true, 0xffffffff);
        titleView.setGravity(Gravity.CENTER);
        subtitleView = text(14, false, 0x99ffffff);
        subtitleView.setGravity(Gravity.CENTER);
        titles.addView(titleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT));
        titles.addView(subtitleView, LayoutHelper.createLinear(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        top.addView(titles, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER, 72, 0, 72, 0));
        content.addView(top, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 64));

        // --- страницы
        FrameLayout pages = new FrameLayout(ctx);
        coverFrame = new FrameLayout(ctx) {
            @Override
            protected void onMeasure(int w, int h) {
                int size = Math.min(MeasureSpec.getSize(w), MeasureSpec.getSize(h)) - AndroidUtilities.dp(32);
                size = Math.max(size, 0);
                coverView.measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY));
                setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h));
            }

            @Override
            protected void onLayout(boolean changed, int l, int t, int r, int b) {
                int cw = coverView.getMeasuredWidth();
                int x = (r - l - cw) / 2, y = (b - t - cw) / 2;
                coverView.layout(x, y, x + cw, y + cw);
            }
        };
        coverView = new BackupImageView(ctx);
        coverView.setRoundRadius(AndroidUtilities.dp(26));
        coverView.getImageReceiver().setDelegate((receiver, set, thumb, memCache) -> {
            if (set && !thumb && receiver.getBitmap() != null) onCoverBitmap(receiver.getBitmap(), false);
        });
        coverFrame.addView(coverView);
        GestureDetector coverGestures = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                if (Math.abs(vx) > Math.abs(vy) * 1.5f && Math.abs(vx) > AndroidUtilities.dp(400)) {
                    if (vx < 0) MediaController.getInstance().playNextMessage();
                    else MediaController.getInstance().playPreviousMessage();
                    return true;
                }
                return false;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                togglePlay();
                return true;
            }
        });
        coverFrame.setOnTouchListener((v, e) -> coverGestures.onTouchEvent(e));
        pages.addView(coverFrame, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        lyricsView = new LyricsView(ctx);
        lyricsView.setVisibility(View.GONE);
        pages.addView(lyricsView, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));

        queuePage = new LinearLayout(ctx);
        queuePage.setOrientation(LinearLayout.VERTICAL);
        queuePage.setVisibility(View.GONE);
        LinearLayout searchRow = new LinearLayout(ctx);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout searchPill = new LinearLayout(ctx);
        searchPill.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setCornerRadius(AndroidUtilities.dp(26));
        pillBg.setColor(0x33000000);
        searchPill.setBackground(pillBg);
        ImageView searchIcon = new ImageView(ctx);
        searchIcon.setImageResource(R.drawable.msg_search);
        searchIcon.setColorFilter(0x99ffffff);
        searchPill.addView(searchIcon, LayoutHelper.createLinear(24, 24, 0, Gravity.CENTER_VERTICAL, 16, 0, 0, 0));
        searchField = new EditText(ctx);
        searchField.setBackground(null);
        searchField.setHint("Поиск по очереди");
        searchField.setHintTextColor(0x80ffffff);
        searchField.setTextColor(0xffffffff);
        searchField.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17);
        searchField.setSingleLine(true);
        searchField.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchField.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                filter = s.toString().trim().toLowerCase(Locale.ROOT);
                queueAdapter.reload();
            }
        });
        searchPill.addView(searchField, LayoutHelper.createLinear(0, LayoutHelper.MATCH_PARENT, 1f, 8, 0, 12, 0));
        searchRow.addView(searchPill, LayoutHelper.createLinear(0, 52, 1f));
        IconButton orderButton = new IconButton(ctx, IconButton.ORDER);
        orderButton.setOnClickListener(v -> {
            MediaController.getInstance().setPlaybackOrderType(SharedConfig.playOrderReversed ? 0 : 1);
            queueAdapter.reload();
            scrollQueueToCurrent();
            Toast.makeText(ctx, SharedConfig.playOrderReversed ? "Обратный порядок" : "Обычный порядок", Toast.LENGTH_SHORT).show();
        });
        searchRow.addView(orderButton, LayoutHelper.createLinear(48, 48, 0, Gravity.CENTER_VERTICAL, 8, 0, 0, 0));
        queuePage.addView(searchRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 56, 20, 0, 12, 8));
        queueList = new RecyclerListView(ctx);
        queueList.setLayoutManager(new LinearLayoutManager(ctx));
        queueList.setAdapter(queueAdapter);
        queueList.setVerticalScrollBarEnabled(false);
        queueList.setOnItemClickListener((view, position) -> {
            if (position < 0 || position >= queueAdapter.items.size()) return;
            MessageObject mo = queueAdapter.items.get(position);
            MediaController mc = MediaController.getInstance();
            if (mc.isPlayingMessage(mo)) togglePlay();
            else mc.sgramPlayFromQueue(mo);
        });
        queuePage.addView(queueList, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));
        pages.addView(queuePage, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        content.addView(pages, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 0, 1f));

        // --- название трека
        infoRow = new LinearLayout(ctx);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        smallCover = new BackupImageView(ctx);
        smallCover.setRoundRadius(AndroidUtilities.dp(14));
        smallCover.setVisibility(View.GONE);
        infoRow.addView(smallCover, LayoutHelper.createLinear(60, 60, 0, Gravity.CENTER_VERTICAL, 0, 0, 16, 0));
        LinearLayout names = new LinearLayout(ctx);
        names.setOrientation(LinearLayout.VERTICAL);
        trackTitle = text(26, true, 0xffffffff);
        trackTitle.setEllipsize(TextUtils.TruncateAt.MARQUEE);
        trackTitle.setMarqueeRepeatLimit(-1);
        trackTitle.setSelected(true);
        trackArtist = text(18, false, 0x99ffffff);
        names.addView(trackTitle, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
        names.addView(trackArtist, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
        infoRow.addView(names, LayoutHelper.createLinear(0, LayoutHelper.WRAP_CONTENT, 1f));
        content.addView(infoRow, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 12, 24, 0));

        // --- прогресс
        seekBar = new WaveSeekBar(ctx);
        content.addView(seekBar, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 44, 16, 16, 16, 0));
        FrameLayout times = new FrameLayout(ctx);
        timeLeft = text(14, false, 0x99ffffff);
        timeRight = text(14, false, 0x99ffffff);
        times.addView(timeLeft, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.LEFT));
        times.addView(timeRight, LayoutHelper.createFrame(LayoutHelper.WRAP_CONTENT, LayoutHelper.WRAP_CONTENT, Gravity.RIGHT));
        content.addView(times, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 24, 0, 24, 0));

        // --- управление
        LinearLayout controls = new LinearLayout(ctx);
        controls.setGravity(Gravity.CENTER);
        shuffleButton = new IconButton(ctx, IconButton.SHUFFLE);
        shuffleButton.setOnClickListener(v -> {
            MediaController.getInstance().setPlaybackOrderType(SharedConfig.shuffleMusic ? 0 : 2);
            updateModes();
            queueAdapter.reload();
        });
        prevButton = new IconButton(ctx, IconButton.PREV);
        prevButton.round = true;
        prevButton.setOnClickListener(v -> MediaController.getInstance().playPreviousMessage());
        nextButton = new IconButton(ctx, IconButton.NEXT);
        nextButton.round = true;
        nextButton.setOnClickListener(v -> MediaController.getInstance().playNextMessage());
        repeatButton = new IconButton(ctx, IconButton.REPEAT);
        repeatButton.setOnClickListener(v -> {
            // 0 — выкл → 1 — повтор списка → 2 — повтор трека → 0 (как в Telegram: SharedConfig.repeatMode 2 = один трек)
            int m = SharedConfig.repeatMode;
            SharedConfig.setRepeatMode(m == 0 ? 1 : m == 1 ? 2 : 0);
            updateModes();
        });
        playButton = new FrameLayout(ctx) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            final RectF r = new RectF();

            @Override
            protected void dispatchDraw(Canvas canvas) {
                p.setColor(accent);
                r.set(0, 0, getWidth(), getHeight());
                float rad = AndroidUtilities.dp(30) + (getHeight() / 2f - AndroidUtilities.dp(30)) * (MediaController.getInstance().isMessagePaused() ? 1f : 0f);
                canvas.drawRoundRect(r, rad, rad, p);
                super.dispatchDraw(canvas);
            }
        };
        playButton.setWillNotDraw(false);
        playPause = new PlayPauseDrawable(32);
        playPause.setParent(playButton);
        ImageView ppIcon = new ImageView(ctx);
        ppIcon.setImageDrawable(playPause);
        ppIcon.setScaleType(ImageView.ScaleType.CENTER);
        playButton.addView(ppIcon, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.MATCH_PARENT));
        playButton.setOnClickListener(v -> togglePlay());
        // ширины подобраны под экран от 360dp: 44+64+100+64+44 + отступы = 340dp
        controls.addView(shuffleButton, LayoutHelper.createLinear(44, 44, 0, Gravity.CENTER_VERTICAL));
        controls.addView(prevButton, LayoutHelper.createLinear(64, 64, 0, Gravity.CENTER_VERTICAL, 6, 0, 0, 0));
        controls.addView(playButton, LayoutHelper.createLinear(100, 80, 0, Gravity.CENTER_VERTICAL, 6, 0, 6, 0));
        controls.addView(nextButton, LayoutHelper.createLinear(64, 64, 0, Gravity.CENTER_VERTICAL, 0, 0, 6, 0));
        controls.addView(repeatButton, LayoutHelper.createLinear(44, 44, 0, Gravity.CENTER_VERTICAL));
        content.addView(controls, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 104, 10, 8, 10, 0));

        // --- нижняя панель
        LinearLayout bottom = new LinearLayout(ctx);
        bottom.setGravity(Gravity.CENTER_VERTICAL);
        speedButton = text(17, true, 0xffffffff);
        speedButton.setGravity(Gravity.CENTER);
        GradientDrawable speedBg = new GradientDrawable();
        speedBg.setCornerRadius(AndroidUtilities.dp(22));
        speedBg.setStroke(AndroidUtilities.dp(1.5f), 0x66ffffff);
        speedButton.setBackground(speedBg);
        speedButton.setOnClickListener(v -> cycleSpeed());
        speedButton.setOnLongClickListener(v -> {
            MediaController.getInstance().setPlaybackSpeed(true, 1f);
            updateSpeed();
            return true;
        });
        bottom.addView(speedButton, LayoutHelper.createLinear(76, 44));
        bottom.addView(new View(ctx), LayoutHelper.createLinear(0, 1, 1f));
        lyricsButton = new IconButton(ctx, IconButton.QUOTE);
        lyricsButton.pill = true;
        lyricsButton.setOnClickListener(v -> setPage(page == PAGE_LYRICS ? PAGE_COVER : PAGE_LYRICS));
        queueButton = new IconButton(ctx, IconButton.QUEUE);
        queueButton.pill = true;
        queueButton.setOnClickListener(v -> setPage(page == PAGE_QUEUE ? PAGE_COVER : PAGE_QUEUE));
        bottom.addView(lyricsButton, LayoutHelper.createLinear(76, 56, 0, Gravity.CENTER_VERTICAL, 0, 0, 8, 0));
        bottom.addView(queueButton, LayoutHelper.createLinear(76, 56));
        content.addView(bottom, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, 64, 24, 8, 24, 16));

        setContentView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setCanceledOnTouchOutside(false);
        updateSpeed();
        updateModes();
    }

    private TextView text(int sizeDp, boolean bold, int color) {
        TextView t = new TextView(ctx);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        if (bold) t.setTypeface(AndroidUtilities.bold());
        return t;
    }

    // ------------------------------------------------------------------ жизненный цикл

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Window w = getWindow();
        if (w == null) return;
        w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        w.setWindowAnimations(0);
        w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        w.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        w.setStatusBarColor(Color.TRANSPARENT);
        w.setNavigationBarColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 28) {
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            w.setAttributes(lp);
        }
        root.setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        root.setOnApplyWindowInsetsListener((v, insets) -> {
            int bottomInset = insets.getSystemWindowInsetBottom();
            content.setPadding(0, insets.getSystemWindowInsetTop(), 0, bottomInset);
            return insets.consumeSystemWindowInsets();
        });
    }

    @Override
    public void show() {
        super.show();
        onTrack(MediaController.getInstance().getPlayingMessageObject());
        root.setTranslationY(AndroidUtilities.displaySize.y);
        root.animate().translationY(0).setDuration(320).setInterpolator(CubicBezierInterpolator.EASE_OUT_QUINT).start();
        root.postOnAnimation(ticker);
    }

    @Override
    public void dismiss() {
        if (dismissing) return;
        dismissing = true;
        AndroidUtilities.hideKeyboard(searchField);
        root.animate().translationY(Math.max(root.getHeight(), AndroidUtilities.dp(400))).setDuration(240)
                .setInterpolator(CubicBezierInterpolator.EASE_IN).setListener(new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        finishDismiss();
                    }
                }).start();
    }

    private void finishDismiss() {
        root.removeCallbacks(ticker);
        if (colorAnimator != null) colorAnimator.cancel();
        if (current == this) current = null;
        try {
            super.dismiss();
        } catch (Throwable ignore) {
        }
    }

    // ------------------------------------------------------------------ обновление

    private void tick() {
        MediaController mc = MediaController.getInstance();
        MessageObject mo = mc.getPlayingMessageObject();
        if (mo == null) {
            dismiss();
            return;
        }
        if (track == null || track.getId() != mo.getId() || track.getDialogId() != mo.getDialogId()) {
            onTrack(mo);
        }
        boolean paused = mc.isMessagePaused();
        playPause.setPause(!paused);
        playButton.invalidate();

        // позиция прямо из ExoPlayer (она интерполирована), а не из audioProgress × длительность из атрибутов
        long durMs = mc.sgramDurationMs();
        if (durMs <= 0) durMs = (long) (mo.getDuration() * 1000);
        long pos = mc.sgramPositionMs();
        if (pos < 0) pos = (long) (mo.audioProgress * durMs);
        long smooth = Math.max(0, Math.min(durMs, pos));
        durationMs = durMs;
        if (!seekBar.dragging) {
            seekBar.setProgress(durMs > 0 ? smooth / (float) durMs : 0);
            timeLeft.setText(formatTime(smooth / 1000));
        }
        timeRight.setText(formatTime(durMs / 1000));
        seekBar.setPlaying(!paused);
        lyricsView.setTime(smooth, !paused);

        float target = getBool(PULSE) && !paused ? amplitude : 0;
        pulse += (target - pulse) * 0.18f;
        root.invalidate();

        List<MessageObject> pl = mc.getPlaylist();
        int size = pl == null ? 0 : pl.size();
        if (size != lastPlaylistSize) {
            lastPlaylistSize = size;
            queueAdapter.reload();
            updateSubtitle();
        }
    }

    private void onTrack(MessageObject mo) {
        if (mo == null) return;
        track = mo;
        durationMs = 0;
        String title = mo.getMusicTitle();
        String artist = mo.getMusicAuthor();
        trackTitle.setText(TextUtils.isEmpty(title) ? "Без названия" : title);
        trackArtist.setText(TextUtils.isEmpty(artist) ? "Неизвестный исполнитель" : artist);
        long did = mo.getDialogId();
        String name = null;
        if (did == UserConfig.getInstance(mo.currentAccount).getClientUserId()) {
            name = "Избранное";
        } else if (DialogObject.isUserDialog(did)) {
            TLGen_User u = MessagesController.getInstance(mo.currentAccount).getUser(did);
            if (u != null) name = UserObject.getUserName(u);
        } else {
            TLGen_Chat c = MessagesController.getInstance(mo.currentAccount).getChat(-did);
            if (c != null) name = c.title;
        }
        titleView.setText(name == null ? "Музыка" : name);
        updateSubtitle();
        loadCover(mo);
        loadLyrics(mo, false);
        queueAdapter.reload();
        if (page == PAGE_QUEUE) scrollQueueToCurrent();
    }

    private void updateSubtitle() {
        MediaController mc = MediaController.getInstance();
        List<MessageObject> pl = mc.getPlaylist();
        if (pl == null || pl.size() <= 1 || track == null) {
            subtitleView.setVisibility(View.GONE);
            return;
        }
        int idx = indexOf(pl, track);
        if (idx < 0) {
            subtitleView.setVisibility(View.GONE);
            return;
        }
        int n = forwardOrder() ? idx + 1 : pl.size() - idx;
        subtitleView.setVisibility(View.VISIBLE);
        subtitleView.setText(String.format(Locale.US, "Трек %d из %d", n, pl.size()));
    }

    private static boolean forwardOrder() {
        return MediaController.getInstance().currentSavedMusicList != null ? !SharedConfig.playOrderReversed : SharedConfig.playOrderReversed;
    }

    private static int indexOf(List<MessageObject> list, MessageObject mo) {
        for (int i = 0; i < list.size(); i++) {
            MessageObject o = list.get(i);
            if (o.getId() == mo.getId() && o.getDialogId() == mo.getDialogId()) return i;
        }
        return -1;
    }

    private void togglePlay() {
        MediaController mc = MediaController.getInstance();
        MessageObject mo = mc.getPlayingMessageObject();
        if (mo == null) return;
        if (mc.isMessagePaused()) mc.playMessage(mo);
        else mc.pauseMessage(mo);
    }

    private static final float[] SPEEDS = {1f, 1.25f, 1.5f, 2f, 0.5f, 0.75f};

    private void cycleSpeed() {
        float s = MediaController.getInstance().getPlaybackSpeed(true);
        int idx = 0;
        for (int i = 0; i < SPEEDS.length; i++) if (Math.abs(SPEEDS[i] - s) < 0.01f) idx = i;
        MediaController.getInstance().setPlaybackSpeed(true, SPEEDS[(idx + 1) % SPEEDS.length]);
        updateSpeed();
    }

    private void updateSpeed() {
        float s = MediaController.getInstance().getPlaybackSpeed(true);
        String t = Math.abs(s - Math.round(s)) < 0.01f ? String.valueOf(Math.round(s)) : String.valueOf(s).replaceAll("0+$", "");
        speedButton.setText(t + "x");
    }

    private void updateModes() {
        shuffleButton.active = SharedConfig.shuffleMusic;
        repeatButton.active = SharedConfig.repeatMode != 0;
        repeatButton.one = SharedConfig.repeatMode == 2;
        shuffleButton.invalidate();
        repeatButton.invalidate();
    }

    private void setPage(int p) {
        if (p == page) return;
        View from = pageView(page), to = pageView(p);
        page = p;
        from.animate().cancel();
        to.animate().cancel();
        from.animate().alpha(0).setDuration(150).withEndAction(() -> from.setVisibility(View.GONE)).start();
        to.setAlpha(0);
        to.setVisibility(View.VISIBLE);
        to.animate().alpha(1).setDuration(200).start();
        smallCover.setVisibility(p == PAGE_COVER ? View.GONE : View.VISIBLE);
        trackTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, p == PAGE_COVER ? 26 : 22);
        lyricsButton.active = p == PAGE_LYRICS;
        queueButton.active = p == PAGE_QUEUE;
        lyricsButton.invalidate();
        queueButton.invalidate();
        if (p == PAGE_QUEUE) scrollQueueToCurrent();
        else AndroidUtilities.hideKeyboard(searchField);
        if (p == PAGE_LYRICS) lyricsView.snapToCurrent();
    }

    private View pageView(int p) {
        return p == PAGE_LYRICS ? lyricsView : p == PAGE_QUEUE ? queuePage : coverFrame;
    }

    private void scrollQueueToCurrent() {
        int idx = track == null ? -1 : indexOf(queueAdapter.items, track);
        if (idx >= 0) {
            ((LinearLayoutManager) queueList.getLayoutManager()).scrollToPositionWithOffset(idx, AndroidUtilities.dp(120));
        }
    }

    // ------------------------------------------------------------------ обложка и цвета

    private void loadCover(MessageObject mo) {
        coverBitmap = null;
        AudioInfo info = MediaController.getInstance().getAudioInfo();
        ImageLocation thumb = thumbLocation(mo, 600);
        String artworkUrl = mo.getArtworkUrl(false);
        if (info != null && info.getCover() != null) {
            coverView.setImageBitmap(info.getCover());
            smallCover.setImageBitmap(info.getCover());
            onCoverBitmap(info.getCover(), true);
            return;
        }
        if (thumb != null) {
            coverView.setImage(thumb, null, thumbLocation(mo, 90), null, null, 0, 1, mo);
            smallCover.setImage(thumb, "120_120", null, null, null, 0, 1, mo);
            return;
        }
        coverView.setImageDrawable(placeholder());
        smallCover.setImageDrawable(placeholder());
        setColors(0xff1f3a5f, 0xff151c27, 0xff2f9cf0);
        final MessageObject forTrack = mo;
        if (getBool(ONLINE_COVERS)) {
            SgramLyrics.loadCover(mo.getMusicAuthor(), mo.getMusicTitle(), (int) mo.getDuration(), bmp -> {
                if (track != forTrack) return;
                if (bmp != null) {
                    coverView.setImageBitmap(bmp);
                    smallCover.setImageBitmap(bmp);
                    onCoverBitmap(bmp, true);
                } else if (!TextUtils.isEmpty(artworkUrl)) {
                    coverView.setImage(ImageLocation.getForPath(artworkUrl), null, null, null, null, 0, 1, forTrack);
                    smallCover.setImage(ImageLocation.getForPath(artworkUrl), "120_120", null, null, null, 0, 1, forTrack);
                }
            });
        } else if (!TextUtils.isEmpty(artworkUrl)) {
            coverView.setImage(ImageLocation.getForPath(artworkUrl), null, null, null, null, 0, 1, mo);
            smallCover.setImage(ImageLocation.getForPath(artworkUrl), "120_120", null, null, null, 0, 1, mo);
        }
    }

    private Drawable placeholder() {
        return new Drawable() {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);

            @Override
            public void draw(@NonNull Canvas c) {
                p.setColor(0x26ffffff);
                c.drawRect(getBounds(), p);
                tp.setColor(0x80ffffff);
                tp.setTextSize(getBounds().height() * 0.35f);
                tp.setTextAlign(Paint.Align.CENTER);
                c.drawText("♪", getBounds().centerX(), getBounds().centerY() - (tp.descent() + tp.ascent()) / 2, tp);
            }

            @Override
            public void setAlpha(int alpha) {
            }

            @Override
            public void setColorFilter(android.graphics.ColorFilter cf) {
            }

            @Override
            public int getOpacity() {
                return android.graphics.PixelFormat.TRANSLUCENT;
            }
        };
    }

    public static ImageLocation thumbLocation(MessageObject mo, int size) {
        TLRPC.Document document = mo.getDocument();
        TLRPC.PhotoSize thumb = document != null ? FileLoader.getClosestPhotoSizeWithSize(document.thumbs, size) : null;
        if (thumb instanceof TLRPC.TL_photoSize || thumb instanceof TLRPC.TL_photoSizeProgressive) {
            return ImageLocation.getForDocument(thumb, document);
        }
        String small = mo.getArtworkUrl(true);
        return small != null && size <= 120 ? ImageLocation.getForPath(small) : null;
    }

    private void onCoverBitmap(Bitmap bmp, boolean own) {
        if (bmp == null || bmp == coverBitmap) return;
        coverBitmap = bmp;
        if (!getBool(COVER_COLORS)) {
            setColors(0xff1f3a5f, 0xff151c27, 0xff2f9cf0);
            return;
        }
        final Bitmap src = bmp;
        Utilities.globalQueue.postRunnable(() -> {
            try {
                Palette p = Palette.from(src).maximumColorCount(16).generate();
                int dominant = p.getDominantColor(0xff1f3a5f);
                int base = p.getDarkMutedColor(p.getDarkVibrantColor(dominant));
                int top = blend(base, 0xff000000, 0.25f);
                int bottom = blend(base, 0xff000000, 0.65f);
                int acc = ensureLight(p.getLightVibrantColor(p.getVibrantColor(p.getLightMutedColor(0xff2f9cf0))));
                AndroidUtilities.runOnUIThread(() -> {
                    if (coverBitmap == src) setColors(top, bottom, acc);
                });
            } catch (Throwable e) {
                FileLog.e(e);
            }
        });
    }

    private static int ensureLight(int c) {
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        if (hsv[2] < 0.75f) hsv[2] = 0.75f;
        if (hsv[1] > 0.75f) hsv[1] = 0.75f;
        return Color.HSVToColor(hsv);
    }

    private static int blend(int a, int b, float t) {
        int r = (int) (Color.red(a) + (Color.red(b) - Color.red(a)) * t);
        int g = (int) (Color.green(a) + (Color.green(b) - Color.green(a)) * t);
        int bl = (int) (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t);
        return Color.rgb(r, g, bl);
    }

    private void setColors(int top, int bottom, int acc) {
        if (top == targetTop && bottom == targetBottom && acc == targetAccent) return;
        final int fTop = bgTop, fBottom = bgBottom, fAcc = accent;
        targetTop = top;
        targetBottom = bottom;
        targetAccent = acc;
        if (colorAnimator != null) colorAnimator.cancel();
        colorAnimator = ValueAnimator.ofFloat(0, 1);
        colorAnimator.setDuration(450);
        colorAnimator.addUpdateListener(a -> {
            float t = (float) a.getAnimatedValue();
            bgTop = blend(fTop, top, t);
            bgBottom = blend(fBottom, bottom, t);
            accent = blend(fAcc, acc, t);
            root.invalidate();
            seekBar.invalidate();
            playButton.invalidate();
            lyricsButton.invalidate();
            queueButton.invalidate();
            shuffleButton.invalidate();
            repeatButton.invalidate();
            lyricsView.invalidate();
            queueList.invalidateViews();
        });
        colorAnimator.start();
    }

    // ------------------------------------------------------------------ текст песни

    private void loadLyrics(MessageObject mo, boolean force) {
        String artist = mo.getMusicAuthor(), title = mo.getMusicTitle();
        int dur = (int) mo.getDuration();
        String key = artist + "\n" + title + "\n" + dur;
        if (!force && key.equals(lyricsKey)) return;
        lyricsKey = key;
        if (force) SgramLyrics.forget(artist, title, dur);
        lyricsOffset = prefs().getInt(offsetKey(), 0);
        lyricsResult = null;
        lyricsView.setState("Ищу текст…", null);
        String embedded = null;
        AudioInfo info = MediaController.getInstance().getAudioInfo();
        if (info != null) embedded = info.getLyrics();
        if (!getBool(ONLINE_LYRICS)) {
            // без сети: свой текст (окно «Текст песни») или теги файла
            String custom = SgramLyrics.getCustom(artist, title, dur);
            SgramLyrics.Result r = SgramLyrics.parse(custom != null ? custom : embedded);
            lyricsResult = r;
            lyricsView.setState(r.isEmpty() ? "Текст не найден" : null, r.isEmpty() ? null : r);
            return;
        }
        SgramLyrics.loadLyrics(artist, title, dur, embedded, r -> {
            if (!key.equals(lyricsKey)) return;
            lyricsResult = r;
            lyricsView.setState(r.isEmpty() ? "Текст не найден" : null, r.isEmpty() ? null : r);
        });
    }

    private String offsetKey() {
        return "lyr_off_" + (lyricsKey == null ? 0 : lyricsKey.hashCode());
    }

    /** Ручной сдвиг текста для этого трека (если синхронный текст от другой версии песни). */
    private void showOffset() {
        String[] items = {"Раньше на 1 с", "Раньше на 0.25 с", "Позже на 0.25 с", "Позже на 1 с", "Сбросить"};
        int[] deltas = {1000, 250, -250, -1000};
        new AlertDialog.Builder(ctx)
                .setTitle(String.format(Locale.US, "Сдвиг текста: %+.2f с", -lyricsOffset / 1000f))
                .setItems(items, (d, which) -> {
                    lyricsOffset = which == 4 ? 0 : lyricsOffset + deltas[which];
                    prefs().edit().putInt(offsetKey(), lyricsOffset).apply();
                    if (which != 4) AndroidUtilities.runOnUIThread(this::showOffset, 200);
                })
                .show();
    }

    // ------------------------------------------------------------------ меню

    private void showMenu() {
        MessageObject mo = track;
        if (mo == null) return;
        ArrayList<CharSequence> items = new ArrayList<>();
        ArrayList<Runnable> actions = new ArrayList<>();
        if (SgramMusicEditor.isEnabled()) {
            items.add("Редактор трека");
            actions.add(() -> {
                dismiss();
                AndroidUtilities.runOnUIThread(SgramMusicEditor::open, 350);
            });
        }
        items.add("Информация о треке");
        actions.add(this::showInfo);
        items.add("Изменить текст");
        actions.add(() -> {
            String text = SgramLyrics.getText(mo.getMusicAuthor(), mo.getMusicTitle(), (int) mo.getDuration());
            if (text == null) text = SgramLyrics.toText(lyricsResult);
            SgramLyricsEditor.show(ctx, mo, text, saved -> {
                lyricsKey = null;
                loadLyrics(mo, false);
                setPage(PAGE_LYRICS);
            });
        });
        items.add("Сдвиг текста");
        actions.add(this::showOffset);
        items.add("Найти текст заново");
        actions.add(() -> {
            loadLyrics(mo, true);
            setPage(PAGE_LYRICS);
        });
        if (!DialogObject.isEncryptedDialog(mo.getDialogId())) {
            items.add("Показать в чате");
            actions.add(() -> {
                dismiss();
                Bundle args = new Bundle();
                long did = mo.getDialogId();
                if (DialogObject.isUserDialog(did)) args.putLong("user_id", did);
                else args.putLong("chat_id", -did);
                args.putInt("message_id", mo.getId());
                BaseFragment last = LaunchActivity.getLastFragment();
                if (last != null) last.presentFragment(new ChatActivity(args));
            });
        }
        items.add("Настройки плеера");
        actions.add(() -> {
            dismiss();
            BaseFragment last = LaunchActivity.getLastFragment();
            if (last != null) last.presentFragment(new SgramMaterialPlayerActivity());
        });
        new AlertDialog.Builder(ctx)
                .setItems(items.toArray(new CharSequence[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void showInfo() {
        MessageObject mo = track;
        if (mo == null) return;
        TLRPC.Document doc = mo.getDocument();
        File f = FileLoader.getInstance(mo.currentAccount).getPathToMessage(mo.messageOwner);
        if (f == null || !f.exists()) f = FileLoader.getInstance(mo.currentAccount).getPathToAttach(doc, true);
        final File file = f;
        String mime = doc == null || doc.mime_type == null ? "" : doc.mime_type;
        String fileName = FileLoader.getDocumentFileName(doc);
        long size = doc == null ? 0 : doc.size;
        double dur = mo.getDuration();
        Utilities.globalQueue.postRunnable(() -> {
            int rate = 0, bitrate = 0;
            String codec = null;
            if (file != null && file.exists()) {
                MediaExtractor ex = new MediaExtractor();
                try {
                    ex.setDataSource(file.getAbsolutePath());
                    for (int i = 0; i < ex.getTrackCount(); i++) {
                        MediaFormat fmt = ex.getTrackFormat(i);
                        String m = fmt.getString(MediaFormat.KEY_MIME);
                        if (m != null && m.startsWith("audio/")) {
                            codec = m;
                            if (fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                            if (fmt.containsKey(MediaFormat.KEY_BIT_RATE)) bitrate = fmt.getInteger(MediaFormat.KEY_BIT_RATE);
                            break;
                        }
                    }
                } catch (Throwable ignore) {
                } finally {
                    ex.release();
                }
            }
            if (bitrate <= 0 && dur > 0 && size > 0) bitrate = (int) (size * 8 / dur);
            String format = formatName(codec != null ? codec : mime, fileName);
            ArrayList<String[]> rows = new ArrayList<>();
            rows.add(new String[]{"Формат", format});
            if (bitrate > 0) rows.add(new String[]{"Битрейт", Math.round(bitrate / 1000f) + " кбит/с"});
            if (rate > 0) rows.add(new String[]{"Частота дискретизации", String.format(Locale.US, "%.1f кГц", rate / 1000f).replace(".0 ", " ")});
            rows.add(new String[]{"Размер файла", AndroidUtilities.formatFileSize(size)});
            rows.add(new String[]{"Длительность", formatTime((long) dur)});
            if (!TextUtils.isEmpty(fileName)) rows.add(new String[]{"Имя файла", fileName});
            if (file != null && file.exists()) rows.add(new String[]{"Путь к файлу", file.getAbsolutePath()});
            AndroidUtilities.runOnUIThread(() -> {
                CharSequence[] items = new CharSequence[rows.size()];
                for (int i = 0; i < rows.size(); i++) items[i] = rows.get(i)[0] + "\n" + rows.get(i)[1];
                new AlertDialog.Builder(ctx)
                        .setTitle("Информация о треке")
                        .setItems(items, (d, which) -> {
                            AndroidUtilities.addToClipboard(rows.get(which)[1]);
                            Toast.makeText(ctx, "Скопировано", Toast.LENGTH_SHORT).show();
                        })
                        .setPositiveButton("ОК", null)
                        .show();
            });
        });
    }

    private static String formatName(String mime, String fileName) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT);
        if (m.contains("mp4a") || m.contains("aac") || m.contains("m4a") || m.equals("audio/mp4")) return "AAC";
        if (m.contains("mpeg") || m.contains("mp3")) return "MP3";
        if (m.contains("flac")) return "FLAC";
        if (m.contains("opus")) return "Opus";
        if (m.contains("vorbis") || m.contains("ogg")) return "Vorbis";
        if (m.contains("wav") || m.contains("raw")) return "WAV";
        if (fileName != null && fileName.contains(".")) return fileName.substring(fileName.lastIndexOf('.') + 1).toUpperCase(Locale.ROOT);
        return mime;
    }

    static String formatTime(long sec) {
        if (sec < 0) sec = 0;
        if (sec >= 3600) return String.format(Locale.US, "%d:%02d:%02d", sec / 3600, sec / 60 % 60, sec % 60);
        return String.format(Locale.US, "%d:%02d", sec / 60, sec % 60);
    }

    // ================================================================== views

    /** Корень: градиентный фон, свечение в такт, жест «смахнуть вниз». */
    private class Root extends FrameLayout {
        private final Paint bg = new Paint(), glow = new Paint(Paint.ANTI_ALIAS_FLAG), spark = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float[] px = new float[90], py = new float[90], pvx = new float[90], pvy = new float[90], plife = new float[90];
        private final java.util.Random rnd = new java.util.Random();
        private long lastParticles;
        private int shaderTop, shaderBottom, shaderH;
        private float startX, startY;
        private boolean dragging, maybeDrag;
        private VelocityTracker velocity;
        private final int slop = ViewConfiguration.get(getContext()).getScaledTouchSlop();

        Root(Context c) {
            super(c);
            setWillNotDraw(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int h = getHeight();
            if (shaderTop != bgTop || shaderBottom != bgBottom || shaderH != h) {
                shaderTop = bgTop;
                shaderBottom = bgBottom;
                shaderH = h;
                bg.setShader(new LinearGradient(0, 0, 0, h, new int[]{bgTop, blend(bgTop, bgBottom, 0.55f), bgBottom}, new float[]{0, 0.45f, 1}, Shader.TileMode.CLAMP));
            }
            canvas.drawRect(0, 0, getWidth(), h, bg);
            if (pulse > 0.02f) {
                float cx = getWidth() / 2f, cy = h * 0.32f;
                float r = getWidth() * (0.55f + 0.25f * pulse);
                int a = (int) Math.min(120, 140 * pulse);
                glow.setShader(new RadialGradient(cx, cy, r, new int[]{(accent & 0x00ffffff) | (a << 24), accent & 0x00ffffff}, null, Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, r, glow);
            }
            drawParticles(canvas);
        }

        /** Искры от краёв обложки: рождаются в такт (по амплитуде), летят наружу и гаснут. */
        private void drawParticles(Canvas canvas) {
            long now = SystemClock.elapsedRealtime();
            float dt = lastParticles == 0 ? 0.016f : Math.min(0.05f, (now - lastParticles) / 1000f);
            lastParticles = now;
            boolean on = getBool(PARTICLES) && page == PAGE_COVER && !MediaController.getInstance().isMessagePaused();
            float cw = coverView.getWidth();
            if (on && cw > 0) {
                int[] loc = new int[2], my = new int[2];
                coverView.getLocationInWindow(loc);
                getLocationInWindow(my);
                float l = loc[0] - my[0], t = loc[1] - my[1], ccx = l + cw / 2f, ccy = t + cw / 2f;
                int births = (int) (pulse * 6 + (rnd.nextFloat() < pulse * 3 ? 1 : 0));
                for (int i = 0; i < px.length && births > 0; i++) {
                    if (plife[i] > 0) continue;
                    births--;
                    double ang = rnd.nextDouble() * Math.PI * 2;
                    float ex = (float) Math.cos(ang), ey = (float) Math.sin(ang);
                    float k = 1f / Math.max(Math.abs(ex), Math.abs(ey)); // точка на краю квадрата
                    px[i] = ccx + ex * k * cw / 2f;
                    py[i] = ccy + ey * k * cw / 2f;
                    float speed = AndroidUtilities.dp(60 + rnd.nextInt(120)) * (0.6f + pulse);
                    pvx[i] = ex * speed;
                    pvy[i] = ey * speed;
                    plife[i] = 0.6f + rnd.nextFloat() * 0.7f;
                }
            }
            boolean any = false;
            for (int i = 0; i < px.length; i++) {
                if (plife[i] <= 0) continue;
                any = true;
                plife[i] -= dt;
                px[i] += pvx[i] * dt;
                py[i] += pvy[i] * dt;
                float a = Math.max(0, Math.min(1, plife[i]));
                spark.setColor((accent & 0x00ffffff) | ((int) (a * 230) << 24));
                canvas.drawCircle(px[i], py[i], AndroidUtilities.dp(1.2f + a * 1.6f), spark);
            }
            if (!any && !on) lastParticles = 0;
        }

        private boolean dragZone(MotionEvent e) {
            if (page != PAGE_COVER) {
                // в тексте/очереди тянуть можно только за верхнюю панель
                return e.getY() < content.getPaddingTop() + AndroidUtilities.dp(64);
            }
            int[] loc = new int[2];
            seekBar.getLocationInWindow(loc);
            int[] my = new int[2];
            getLocationInWindow(my);
            return e.getY() < loc[1] - my[1];
        }

        @Override
        public boolean onInterceptTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    startX = e.getX();
                    startY = e.getY();
                    maybeDrag = dragZone(e);
                    dragging = false;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (maybeDrag && !dragging) {
                        float dy = e.getY() - startY, dx = Math.abs(e.getX() - startX);
                        if (dy > slop * 2 && dy > dx * 1.5f) {
                            dragging = true;
                            startY = e.getY();
                            velocity = VelocityTracker.obtain();
                            return true;
                        }
                    }
                    break;
            }
            return false;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!dragging) return true;
            if (velocity != null) velocity.addMovement(e);
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_MOVE:
                    setTranslationY(Math.max(0, getTranslationY() + e.getY() - startY));
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    float vy = 0;
                    if (velocity != null) {
                        velocity.computeCurrentVelocity(1000);
                        vy = velocity.getYVelocity();
                        velocity.recycle();
                        velocity = null;
                    }
                    if (getTranslationY() > AndroidUtilities.dp(140) || vy > AndroidUtilities.dp(900)) {
                        dismiss();
                    } else {
                        animate().translationY(0).setDuration(200).setInterpolator(CubicBezierInterpolator.EASE_OUT).start();
                    }
                    break;
            }
            return true;
        }
    }

    /** Кнопки-иконки, нарисованные вручную (чтобы цвет брался из обложки). */
    private class IconButton extends View {
        static final int CHEVRON = 0, MORE = 1, SHUFFLE = 2, PREV = 3, NEXT = 4, REPEAT = 5, QUOTE = 6, QUEUE = 7, ORDER = 8;
        final int type;
        boolean active, one, round, pill;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        final RectF rect = new RectF();
        final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG);

        IconButton(Context c, int type) {
            super(c);
            this.type = type;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setStrokeWidth(AndroidUtilities.dp(2.4f));
            setClickable(true);
            setBackground(org.telegram.ui.ActionBar.Theme.createSelectorDrawable(0x22ffffff, 1));
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), cx = w / 2f, cy = h / 2f, d = AndroidUtilities.dp(1);
            int color = 0xffffffff;
            if (round) {
                fill.setColor(0x26ffffff);
                c.drawCircle(cx, cy, Math.min(w, h) / 2f, fill);
            }
            if (pill && active) {
                fill.setColor(accent);
                rect.set(0, 0, w, h);
                c.drawRoundRect(rect, h / 2f, h / 2f, fill);
                color = 0xffffffff;
            } else if ((type == SHUFFLE || type == REPEAT) && active) {
                color = accent;
            } else if (type == SHUFFLE || type == REPEAT) {
                color = 0xccffffff;
            }
            p.setColor(color);
            fill.setColor(color);
            path.reset();
            switch (type) {
                case CHEVRON:
                    path.moveTo(cx - 9 * d, cy - 4 * d);
                    path.lineTo(cx, cy + 5 * d);
                    path.lineTo(cx + 9 * d, cy - 4 * d);
                    c.drawPath(path, p);
                    break;
                case MORE:
                    for (int i = -1; i <= 1; i++) c.drawCircle(cx, cy + i * 7 * d, 2.6f * d, fill);
                    break;
                case PREV:
                case NEXT: {
                    float s = type == NEXT ? 1 : -1;
                    path.moveTo(cx - 9 * d * s, cy - 11 * d);
                    path.lineTo(cx + 6 * d * s, cy);
                    path.lineTo(cx - 9 * d * s, cy + 11 * d);
                    path.close();
                    fill.setPathEffect(new android.graphics.CornerPathEffect(3 * d));
                    c.drawPath(path, fill);
                    fill.setPathEffect(null);
                    rect.set(cx + 7 * d * s - 1.6f * d, cy - 11 * d, cx + 7 * d * s + 1.6f * d, cy + 11 * d);
                    c.drawRoundRect(rect, 1.6f * d, 1.6f * d, fill);
                    break;
                }
                case SHUFFLE:
                    path.moveTo(cx - 11 * d, cy - 7 * d);
                    path.cubicTo(cx - 2 * d, cy - 7 * d, cx + 2 * d, cy + 7 * d, cx + 10 * d, cy + 7 * d);
                    path.moveTo(cx - 11 * d, cy + 7 * d);
                    path.cubicTo(cx - 2 * d, cy + 7 * d, cx + 2 * d, cy - 7 * d, cx + 10 * d, cy - 7 * d);
                    path.moveTo(cx + 6 * d, cy - 11 * d);
                    path.lineTo(cx + 10 * d, cy - 7 * d);
                    path.lineTo(cx + 6 * d, cy - 3 * d);
                    path.moveTo(cx + 6 * d, cy + 3 * d);
                    path.lineTo(cx + 10 * d, cy + 7 * d);
                    path.lineTo(cx + 6 * d, cy + 11 * d);
                    c.drawPath(path, p);
                    break;
                case REPEAT:
                    rect.set(cx - 11 * d, cy - 7 * d, cx + 11 * d, cy + 7 * d);
                    path.addRoundRect(rect, 6 * d, 6 * d, Path.Direction.CW);
                    c.save();
                    c.clipRect(cx - 1 * d, cy - 11 * d, cx + 5 * d, cy - 3 * d, android.graphics.Region.Op.DIFFERENCE);
                    c.drawPath(path, p);
                    c.restore();
                    path.reset();
                    path.moveTo(cx - 1 * d, cy - 10.5f * d);
                    path.lineTo(cx + 3 * d, cy - 7 * d);
                    path.lineTo(cx - 1 * d, cy - 3.5f * d);
                    c.drawPath(path, p);
                    if (one) {
                        tp.setColor(color);
                        tp.setTypeface(AndroidUtilities.bold());
                        tp.setTextSize(9 * d);
                        tp.setTextAlign(Paint.Align.CENTER);
                        c.drawText("1", cx, cy + 3.2f * d, tp);
                    }
                    break;
                case QUOTE:
                    tp.setColor(color);
                    tp.setTypeface(AndroidUtilities.bold());
                    tp.setTextSize(34 * d);
                    tp.setTextAlign(Paint.Align.CENTER);
                    c.drawText("”", cx, cy + 17 * d, tp);
                    break;
                case QUEUE:
                    for (int i = 0; i < 3; i++) {
                        float y = cy - 7 * d + i * 6 * d;
                        c.drawLine(cx - 11 * d, y, cx + (i == 2 ? -1 : 3) * d, y, p);
                    }
                    c.drawLine(cx + 8 * d, cy - 9 * d, cx + 8 * d, cy + 6 * d, p);
                    c.drawCircle(cx + 5.5f * d, cy + 6.5f * d, 3 * d, fill);
                    c.drawLine(cx + 8 * d, cy - 9 * d, cx + 12 * d, cy - 7 * d, p);
                    break;
                case ORDER:
                    path.moveTo(cx - 5 * d, cy + 10 * d);
                    path.lineTo(cx - 5 * d, cy - 10 * d);
                    path.moveTo(cx - 10 * d, cy - 5 * d);
                    path.lineTo(cx - 5 * d, cy - 10 * d);
                    path.lineTo(cx, cy - 5 * d);
                    path.moveTo(cx + 5 * d, cy - 10 * d);
                    path.lineTo(cx + 5 * d, cy + 10 * d);
                    path.moveTo(cx, cy + 5 * d);
                    path.lineTo(cx + 5 * d, cy + 10 * d);
                    path.lineTo(cx + 10 * d, cy + 5 * d);
                    c.drawPath(path, p);
                    break;
            }
        }
    }

    /** Волнистый прогресс: пройденная часть — волна (гаснет на паузе), остаток — прямая. */
    private class WaveSeekBar extends View {
        final Paint played = new Paint(Paint.ANTI_ALIAS_FLAG), rest = new Paint(Paint.ANTI_ALIAS_FLAG), thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();
        float progress, phase, amp, dragProgress;
        boolean playing, dragging;
        long lastFrame;

        WaveSeekBar(Context c) {
            super(c);
            played.setStyle(Paint.Style.STROKE);
            played.setStrokeCap(Paint.Cap.ROUND);
            played.setStrokeWidth(AndroidUtilities.dp(5));
            rest.setStyle(Paint.Style.STROKE);
            rest.setStrokeCap(Paint.Cap.ROUND);
            rest.setStrokeWidth(AndroidUtilities.dp(5));
            thumb.setStrokeCap(Paint.Cap.ROUND);
            thumb.setStrokeWidth(AndroidUtilities.dp(5));
        }

        void setProgress(float p) {
            progress = Math.max(0, Math.min(1, p));
            invalidate();
        }

        void setPlaying(boolean p) {
            playing = p;
        }

        @Override
        protected void onDraw(Canvas c) {
            long now = SystemClock.elapsedRealtime();
            long dt = lastFrame == 0 ? 16 : Math.min(64, now - lastFrame);
            lastFrame = now;
            boolean wavy = getBool(WAVY);
            float targetAmp = wavy && playing && !dragging ? 1f : 0f;
            amp += (targetAmp - amp) * Math.min(1f, dt / 180f);
            phase += dt / 1000f * (float) Math.PI * 2f * 0.9f;

            float pad = AndroidUtilities.dp(8), w = getWidth() - pad * 2, cy = getHeight() / 2f;
            float p = dragging ? dragProgress : progress;
            float x = pad + w * p;
            float gap = AndroidUtilities.dp(7);
            played.setColor(accent);
            rest.setColor(blend(accent, bgBottom, 0.55f));
            thumb.setColor(accent);

            if (x + gap < pad + w) c.drawLine(Math.min(pad + w, x + gap), cy, pad + w, cy, rest);
            path.reset();
            float a = AndroidUtilities.dp(4) * amp, wl = AndroidUtilities.dp(26);
            float end = Math.max(pad, x - gap);
            path.moveTo(pad, cy + (float) Math.sin(-phase) * a);
            for (float xx = pad; xx <= end; xx += AndroidUtilities.dp(2)) {
                path.lineTo(xx, cy + (float) Math.sin((xx - pad) / wl * Math.PI * 2 - phase) * a);
            }
            if (end > pad) {
                if (amp < 0.01f) c.drawLine(pad, cy, end, cy, played);
                else c.drawPath(path, played);
            }
            if (amp > 0.01f) postInvalidateOnAnimation();
            c.drawLine(x, cy - AndroidUtilities.dp(14), x, cy + AndroidUtilities.dp(14), thumb);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            float pad = AndroidUtilities.dp(8), w = getWidth() - pad * 2;
            float p = Math.max(0, Math.min(1, (e.getX() - pad) / w));
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    dragProgress = p;
                    break;
                case MotionEvent.ACTION_MOVE:
                    dragProgress = p;
                    if (durationMs > 0) timeLeft.setText(formatTime((long) (p * durationMs / 1000)));
                    break;
                case MotionEvent.ACTION_UP:
                    MessageObject mo = MediaController.getInstance().getPlayingMessageObject();
                    if (mo != null) {
                        MediaController.getInstance().seekToProgress(mo, p);
                        progress = p;
                    }
                    dragging = false;
                    break;
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    break;
            }
            invalidate();
            return true;
        }
    }

    /** Текст песни: синхронные строки, автопрокрутка к текущей, заливка строки по мере исполнения. */
    private class LyricsView extends View {
        final TextPaint tp = new TextPaint(Paint.ANTI_ALIAS_FLAG), small = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final Paint fade = new Paint();
        SgramLyrics.Result result;
        String message;
        final ArrayList<StaticLayout> layouts = new ArrayList<>();
        final ArrayList<Integer> tops = new ArrayList<>();
        int layoutWidth, contentHeight, currentLine = -1;
        float scroll, targetScroll;
        long time;
        boolean playing;
        long userScrollUntil;
        final OverScroller scroller;
        final GestureDetector gestures;
        int fadeH = -1;

        LyricsView(Context c) {
            super(c);
            tp.setTypeface(AndroidUtilities.bold());
            tp.setTextSize(AndroidUtilities.dp(25));
            small.setTextSize(AndroidUtilities.dp(16));
            small.setTextAlign(Paint.Align.CENTER);
            scroller = new OverScroller(c);
            fade.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDown(MotionEvent e) {
                    scroller.forceFinished(true);
                    return true;
                }

                @Override
                public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                    scroll = clamp(scroll + dy);
                    targetScroll = scroll;
                    userScrollUntil = SystemClock.elapsedRealtime() + 3500;
                    invalidate();
                    return true;
                }

                @Override
                public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
                    scroller.fling(0, (int) scroll, 0, (int) -vy, 0, 0, 0, Math.max(0, maxScroll()));
                    userScrollUntil = SystemClock.elapsedRealtime() + 3500;
                    invalidate();
                    return true;
                }

                @Override
                public void onLongPress(MotionEvent e) {
                    if (result != null && result.synced) showOffset();
                }

                @Override
                public boolean onSingleTapUp(MotionEvent e) {
                    if (result == null || !result.synced) return false;
                    float y = e.getY() + scroll;
                    for (int i = 0; i < layouts.size(); i++) {
                        int t = tops.get(i);
                        if (y >= t && y <= t + layouts.get(i).getHeight() + AndroidUtilities.dp(18)) {
                            MessageObject mo = MediaController.getInstance().getPlayingMessageObject();
                            if (mo != null && durationMs > 0) {
                                float p = (result.lines.get(i).time - lyricsOffset) / (float) durationMs;
                                MediaController.getInstance().seekToProgress(mo, Math.max(0, Math.min(1, p)));
                                userScrollUntil = 0;
                            }
                            return true;
                        }
                    }
                    return false;
                }
            });
        }

        void setState(String msg, SgramLyrics.Result r) {
            message = msg;
            result = r;
            layoutWidth = 0;
            currentLine = -1;
            scroll = targetScroll = 0;
            userScrollUntil = 0;
            requestLayout();
            invalidate();
        }

        void setTime(long ms, boolean play) {
            time = ms + lyricsOffset;
            playing = play;
            if (getVisibility() == VISIBLE) invalidate();
        }

        void snapToCurrent() {
            userScrollUntil = 0;
            ensureLayouts();
            scroll = targetScroll = clamp(targetFor(findLine()));
            invalidate();
        }

        private float clamp(float s) {
            return Math.max(0, Math.min(maxScroll(), s));
        }

        private int maxScroll() {
            return Math.max(0, contentHeight - getHeight() + getHeight() / 2);
        }

        private void ensureLayouts() {
            int w = getWidth() - AndroidUtilities.dp(48);
            if (w <= 0 || result == null || w == layoutWidth) return;
            layoutWidth = w;
            layouts.clear();
            tops.clear();
            int y = AndroidUtilities.dp(24);
            for (SgramLyrics.Line l : result.lines) {
                String s = l.text.isEmpty() ? (result.synced ? "♪" : " ") : l.text;
                StaticLayout sl = new StaticLayout(s, tp, w, Layout.Alignment.ALIGN_NORMAL, 1.05f, 0, false);
                layouts.add(sl);
                tops.add(y);
                y += sl.getHeight() + AndroidUtilities.dp(18);
            }
            contentHeight = y;
        }

        private int findLine() {
            if (result == null || !result.synced) return -1;
            int idx = -1;
            for (int i = 0; i < result.lines.size(); i++) {
                if (result.lines.get(i).time <= time + 120) idx = i;
                else break;
            }
            return idx;
        }

        private float targetFor(int line) {
            if (line < 0 || line >= tops.size()) return 0;
            return tops.get(line) - getHeight() * 0.28f;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) getParent().requestDisallowInterceptTouchEvent(true);
            return gestures.onTouchEvent(e) || super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight();
            if (result == null) {
                small.setColor(0x99ffffff);
                c.drawText(message == null ? "" : message, w / 2f, h / 2f, small);
                return;
            }
            ensureLayouts();
            int line = findLine();
            if (line != currentLine) currentLine = line;
            long now = SystemClock.elapsedRealtime();
            if (scroller.computeScrollOffset()) {
                scroll = clamp(scroller.getCurrY());
                targetScroll = scroll;
                postInvalidateOnAnimation();
            } else if (result.synced && now > userScrollUntil) {
                targetScroll = clamp(targetFor(currentLine));
                if (Math.abs(targetScroll - scroll) > 0.5f) {
                    scroll += (targetScroll - scroll) * 0.14f;
                    postInvalidateOnAnimation();
                } else {
                    scroll = targetScroll;
                }
            }

            int save = c.saveLayer(0, 0, w, h, null);
            float x = AndroidUtilities.dp(24);
            int mode = lineProgress();
            for (int i = 0; i < layouts.size(); i++) {
                float top = tops.get(i) - scroll;
                StaticLayout sl = layouts.get(i);
                if (top > h || top + sl.getHeight() < 0) continue;
                boolean cur = result.synced && i == currentLine;
                boolean past = result.synced && i < currentLine;
                c.save();
                c.translate(x, top);
                if (!result.synced) {
                    sl.getPaint().setColor(0xeeffffff);
                    sl.draw(c);
                } else if (!cur) {
                    sl.getPaint().setColor(past ? 0x66ffffff : 0x59ffffff);
                    sl.draw(c);
                } else if (mode == 0) {
                    sl.getPaint().setColor(0xffffffff);
                    sl.draw(c);
                } else {
                    long start = result.lines.get(i).time;
                    long end = i + 1 < result.lines.size() ? result.lines.get(i + 1).time : start + 5000;
                    float prog = end > start ? Math.max(0, Math.min(1, (time - start) / (float) (end - start))) : 1;
                    sl.getPaint().setColor(0x73ffffff);
                    sl.draw(c);
                    drawFill(c, sl, prog, mode);
                    if (playing) postInvalidateOnAnimation();
                }
                c.restore();
            }
            // мягкое затухание сверху и снизу
            if (fadeH != h) {
                fadeH = h;
                fade.setShader(new LinearGradient(0, 0, 0, h, new int[]{0, 0xff000000, 0xff000000, 0},
                        new float[]{0, 0.08f, 0.88f, 1}, Shader.TileMode.CLAMP));
            }
            c.drawRect(0, 0, w, h, fade);
            c.restoreToCount(save);
        }

        private void drawFill(Canvas c, StaticLayout sl, float prog, int mode) {
            int lines = sl.getLineCount();
            if (mode == 2) {
                // сверху вниз: строки макета загораются по очереди
                float upto = prog * lines;
                for (int l = 0; l < lines; l++) {
                    float part = Math.max(0, Math.min(1, upto - l));
                    if (part <= 0) break;
                    int lt = sl.getLineTop(l), lb = sl.getLineBottom(l);
                    c.save();
                    c.clipRect(0, lt, sl.getWidth(), lt + (lb - lt) * part);
                    sl.getPaint().setColor(0xffffffff);
                    sl.draw(c);
                    c.restore();
                }
                return;
            }
            float total = 0;
            for (int l = 0; l < lines; l++) total += sl.getLineWidth(l);
            float left = total * prog;
            for (int l = 0; l < lines && left > 0; l++) {
                float lw = sl.getLineWidth(l), lx = sl.getLineLeft(l);
                float wpart = Math.min(lw, left);
                left -= lw;
                c.save();
                c.clipRect(lx, sl.getLineTop(l), lx + wpart, sl.getLineBottom(l));
                sl.getPaint().setColor(0xffffffff);
                sl.draw(c);
                c.restore();
            }
        }
    }

    /** Очередь треков с поиском. */
    private class QueueAdapter extends RecyclerListView.SelectionAdapter {
        final ArrayList<MessageObject> items = new ArrayList<>();

        void reload() {
            items.clear();
            List<MessageObject> pl = MediaController.getInstance().getPlaylist();
            if (pl != null) {
                // порядок как в стоковом AudioPlayerAlert
                boolean forward = forwardOrder();
                for (int i = 0; i < pl.size(); i++) {
                    MessageObject mo = forward ? pl.get(i) : pl.get(pl.size() - 1 - i);
                    if (filter.isEmpty() || matches(mo)) items.add(mo);
                }
            }
            notifyDataSetChanged();
        }

        private boolean matches(MessageObject mo) {
            String t = mo.getMusicTitle(), a = mo.getMusicAuthor();
            return t != null && t.toLowerCase(Locale.ROOT).contains(filter) || a != null && a.toLowerCase(Locale.ROOT).contains(filter);
        }

        @Override
        public boolean isEnabled(RecyclerView.ViewHolder holder) {
            return true;
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RecyclerListView.Holder(new QueueCell(parent.getContext()));
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            ((QueueCell) holder.itemView).bind(items.get(position));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }

    private class QueueCell extends FrameLayout {
        final BackupImageView image;
        final TextView title, artist;
        MessageObject mo;
        final Paint overlay = new Paint(Paint.ANTI_ALIAS_FLAG), icon = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path = new Path();

        QueueCell(Context c) {
            super(c);
            setWillNotDraw(false);
            image = new BackupImageView(c);
            image.setRoundRadius(AndroidUtilities.dp(26));
            addView(image, LayoutHelper.createFrame(52, 52, Gravity.LEFT | Gravity.CENTER_VERTICAL, 24, 0, 0, 0));
            LinearLayout col = new LinearLayout(c);
            col.setOrientation(LinearLayout.VERTICAL);
            title = text(17, true, 0xffffffff);
            artist = text(15, false, 0x99ffffff);
            col.addView(title, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT));
            col.addView(artist, LayoutHelper.createLinear(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, 0, 2, 0, 0));
            addView(col, LayoutHelper.createFrame(LayoutHelper.MATCH_PARENT, LayoutHelper.WRAP_CONTENT, Gravity.CENTER_VERTICAL, 92, 0, 20, 0));
            setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, AndroidUtilities.dp(68)));
        }

        void bind(MessageObject m) {
            mo = m;
            String t = m.getMusicTitle(), a = m.getMusicAuthor();
            title.setText(TextUtils.isEmpty(t) ? "Без названия" : t);
            artist.setText(TextUtils.isEmpty(a) ? "Неизвестный исполнитель" : a);
            ImageLocation loc = thumbLocation(m, 90);
            if (loc != null) image.setImage(loc, "52_52", null, null, null, 0, 1, m);
            else image.setImageDrawable(null);
            invalidate();
        }

        @Override
        protected void dispatchDraw(Canvas c) {
            float cx = AndroidUtilities.dp(24 + 26), cy = getHeight() / 2f, r = AndroidUtilities.dp(26);
            boolean hasImage = image.getImageReceiver().hasImageSet();
            if (!hasImage) {
                overlay.setColor(0x1fffffff);
                c.drawCircle(cx, cy, r, overlay);
            }
            super.dispatchDraw(c);
            boolean cur = mo != null && MediaController.getInstance().isPlayingMessage(mo);
            if (hasImage) {
                overlay.setColor(0x4d000000);
                c.drawCircle(cx, cy, r, overlay);
            }
            icon.setColor(cur ? accent : 0xffffffff);
            if (cur && !MediaController.getInstance().isMessagePaused()) {
                float bw = AndroidUtilities.dp(4.5f), bh = AndroidUtilities.dp(16);
                c.drawRoundRect(cx - bw * 1.6f, cy - bh / 2, cx - bw * 0.6f, cy + bh / 2, bw / 2, bw / 2, icon);
                c.drawRoundRect(cx + bw * 0.6f, cy - bh / 2, cx + bw * 1.6f, cy + bh / 2, bw / 2, bw / 2, icon);
            } else {
                path.reset();
                float s = AndroidUtilities.dp(9);
                path.moveTo(cx - s * 0.6f, cy - s);
                path.lineTo(cx + s, cy);
                path.lineTo(cx - s * 0.6f, cy + s);
                path.close();
                c.drawPath(path, icon);
            }
            int tc = cur ? accent : 0xffffffff;
            if (title.getCurrentTextColor() != tc) title.setTextColor(tc);
        }
    }
}
