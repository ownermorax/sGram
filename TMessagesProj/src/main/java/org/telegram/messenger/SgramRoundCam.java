package org.telegram.messenger;

import android.content.SharedPreferences;
import android.media.MediaCodecInfo;
import android.media.MediaCodecList;

import org.telegram.utils.recorder.round.RoundVideoSession;

/**
 * sGram: Round Video Enhancer — качество и управление камерой для кружков (порт идеи плагина RVCE, без DEX).
 */
public class SgramRoundCam {

    public static final int[] RES = {384, 480, 512, 640};
    // больше 640 сервер Telegram превращает кружок в обычное видео
    public static final int MAX_RES = 640;
    public static final int[] VBR = {1000, 1400, 1600, 1800, 2000, 2300, 4000, 8000, 16000, 30000, 50000};
    public static final int[] ABR = {64, 96, 128, 160, 192, 256, 320};
    // 0 — авто (30–60, как в Telegram)
    // новая камера кружков Telegram (RoundVideoSession, 13.4) умеет только 30 и 60
    public static final int[] FPS = {0, 30, 60};

    public static final String ENABLED = "rc_enabled", RES_IDX = "rc_res", VBR_IDX = "rc_vbr", ABR_IDX = "rc_abr",
            HEVC = "rc_hevc", FPS_KEY = "rc_fps", LOCK_FPS = "rc_lock_fps", WIDE = "rc_wide", DOUBLE_TAP = "rc_double_tap";

    private static Boolean hevcSupported;

    private static SharedPreferences prefs() {
        return ApplicationLoader.applicationContext.getSharedPreferences("sgram_prefs", android.content.Context.MODE_PRIVATE);
    }

    public static boolean getBool(String key) {
        return prefs().getBoolean(key, !HEVC.equals(key));
    }

    public static void setBool(String key, boolean value) {
        prefs().edit().putBoolean(key, value).apply();
    }

    public static int getIdx(String key, int[] values) {
        int def = key.equals(RES_IDX) ? 3 : key.equals(VBR_IDX) ? 3 : 4;
        int i = prefs().getInt(key, def);
        return i < 0 || i >= values.length ? def : i;
    }

    public static void setIdx(String key, int i) {
        prefs().edit().putInt(key, i).apply();
    }

    // своё значение (любое число) или выбранное из списка
    public static int getValue(String key, int[] values) {
        SharedPreferences p = prefs();
        if (p.contains(key + "_v")) return RES_IDX.equals(key) ? Math.min(p.getInt(key + "_v", 0), MAX_RES) : p.getInt(key + "_v", 0);
        if (FPS_KEY.equals(key)) return getBool(LOCK_FPS) ? 30 : 0;
        return values[getIdx(key, values)];
    }

    public static void setValue(String key, int v) {
        if (RES_IDX.equals(key)) v = Math.min(v, MAX_RES);
        prefs().edit().putInt(key + "_v", v).apply();
    }

    public static int fps() {
        return getValue(FPS_KEY, FPS);
    }

    public static boolean isEnabled() {
        return getBool(ENABLED);
    }

    public static int size(int def) {
        return isEnabled() ? Math.min(getValue(RES_IDX, RES), MAX_RES) : def;
    }

    public static int videoBitrate(int def) {
        return isEnabled() ? getValue(VBR_IDX, VBR) * 1024 : def;
    }

    public static int audioBitrate(int def) {
        return isEnabled() ? getValue(ABR_IDX, ABR) * 1000 : def;
    }

    public static String videoMime() {
        return getBool(HEVC) && isHevcSupported() ? "video/hevc" : "video/avc";
    }

    public static boolean isHevcSupported() {
        if (hevcSupported == null) {
            boolean found = false;
            try {
                for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                    if (!info.isEncoder()) continue;
                    for (String type : info.getSupportedTypes()) {
                        if ("video/hevc".equalsIgnoreCase(type)) {
                            found = true;
                            break;
                        }
                    }
                    if (found) break;
                }
            } catch (Exception e) {
                FileLog.e(e);
            }
            hevcSupported = found;
        }
        return hevcSupported;
    }

    /** Разрешение для RoundVideoSession: выбранное (ближайшее из поддержанных) или стоковое. */
    public static RoundVideoSession.OutputResolution outputResolution(RoundVideoSession.OutputResolution def) {
        if (!isEnabled()) return def;
        int want = size(def.getSize());
        RoundVideoSession.OutputResolution best = def;
        for (RoundVideoSession.OutputResolution r : RoundVideoSession.OutputResolution.values()) {
            if (Math.abs(r.getSize() - want) < Math.abs(best.getSize() - want)) best = r;
        }
        return best;
    }

    /** FPS для RoundVideoSession: 0 = как в настройках Telegram, иначе 30 или 60. */
    public static RoundVideoSession.FrameRate frameRate(RoundVideoSession.FrameRate def) {
        int f = fps();
        if (f <= 0) return def;
        return f >= 60 ? RoundVideoSession.FrameRate.FPS_60 : RoundVideoSession.FrameRate.FPS_30;
    }

    public static boolean isWide() {
        return getBool(WIDE);
    }

    public static boolean backCameraFirst() {
        return prefs().getBoolean("round_back_camera", false);
    }
}
