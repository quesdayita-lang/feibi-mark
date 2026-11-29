package com.filecamera.apk;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 相机行为相关的偏好开关（与水印 JSON 配置分开存）。
 *
 * <p>放这里的原因：水印 JSON 是「整份配置」，改一个字段要重写整份；
 * 而低配模式、录像画质、照片/录像水印开关这类是纯开关，单独存更简单、也不会互相覆盖。</p>
 */
public final class CameraPrefs {

    private static final String PREFS = AppConfig.PREFS_NAME;

    /** 低配机模式：降低刷新频率、JPEG 质量、默认 720p 录像。 */
    public static final String KEY_LOW_SPEC = "low_spec_mode";
    /** 照片是否叠加水印。 */
    public static final String KEY_PHOTO_WM = "photo_watermark_enabled";
    /** 录像是否烧水印。 */
    public static final String KEY_VIDEO_WM = "video_watermark_enabled";
    /** 录像画质：1080p / 720p。 */
    public static final String KEY_VIDEO_QUALITY = "video_quality";
    /** 相册里是否按日期建子文件夹。 */
    public static final String KEY_DATE_FOLDER = "date_folder_enabled";
    /** 打卡水印的记录人 / 工号。 */
    public static final String KEY_STAFF_NAME = "punch_staff_name";
    public static final String KEY_STAFF_ID = "punch_staff_id";
    /** 曝光补偿（1/3 EV 步进索引）。 */
    public static final String KEY_EXPOSURE = "exposure_index";
    /** 色彩风格：standard / vivid / soft。 */
    public static final String KEY_COLOR_STYLE = "color_style";
    /** 手动指定的水印位置；非空时优先于自动定位解析出来的地址。 */
    public static final String KEY_CUSTOM_LOCATION = "punch_custom_location";

    private CameraPrefs() {
    }

    private static SharedPreferences sp(Context c) {
        return c.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean lowSpec(Context c) {
        return sp(c).getBoolean(KEY_LOW_SPEC, false);
    }

    public static void setLowSpec(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_LOW_SPEC, v).apply();
    }

    public static boolean photoWatermark(Context c) {
        return sp(c).getBoolean(KEY_PHOTO_WM, true);
    }

    public static void setPhotoWatermark(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_PHOTO_WM, v).apply();
    }

    public static boolean videoWatermark(Context c) {
        return sp(c).getBoolean(KEY_VIDEO_WM, true);
    }

    public static void setVideoWatermark(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_VIDEO_WM, v).apply();
    }

    public static String videoQuality(Context c) {
        String def = lowSpec(c) ? "720p" : "1080p";
        String v = sp(c).getString(KEY_VIDEO_QUALITY, def);
        return ("720p".equals(v) || "1080p".equals(v)) ? v : def;
    }

    public static void setVideoQuality(Context c, String v) {
        sp(c).edit().putString(KEY_VIDEO_QUALITY, "720p".equals(v) ? "720p" : "1080p").apply();
    }

    /** 录像短边上限：1080p → 1080，720p → 720。 */
    public static int videoShortSideLimit(Context c) {
        return "720p".equals(videoQuality(c)) ? 720 : 1080;
    }

    public static boolean dateFolder(Context c) {
        return sp(c).getBoolean(KEY_DATE_FOLDER, true);
    }

    public static void setDateFolder(Context c, boolean v) {
        sp(c).edit().putBoolean(KEY_DATE_FOLDER, v).apply();
    }

    /** 照片 JPEG 质量：低配机降一档，成片体积小、编码更快（95→92 肉眼几乎无差，编码快约 15%）。 */
    public static int jpegQuality(Context c) {
        return lowSpec(c) ? 85 : 92;
    }

    /** 水印 UI 刷新间隔：低配机 2 秒一次，减少主线程压力。 */
    public static long uiRefreshMs(Context c) {
        return lowSpec(c) ? 2000L : 1000L;
    }

    /**
     * 曝光补偿，单位 1/3 EV 的步进索引（+3 = +1.0 EV）。
     *
     * <p>存的是索引而不是浮点 EV：相机 HAL 的补偿量就是按步进取的，
     * 存浮点还要反算，容易差一步。
     */
    public static int exposureIndex(Context c) {
        return sp(c).getInt(KEY_EXPOSURE, 0);
    }

    public static void setExposureIndex(Context c, int index) {
        sp(c).edit().putInt(KEY_EXPOSURE, Math.max(-12, Math.min(12, index))).apply();
    }

    /** 色彩风格：standard / vivid / soft。 */
    public static String colorStyle(Context c) {
        String v = sp(c).getString(KEY_COLOR_STYLE, "standard");
        if ("vivid".equals(v) || "soft".equals(v)) return v;
        return "standard";
    }

    public static void setColorStyle(Context c, String v) {
        String s = ("vivid".equals(v) || "soft".equals(v)) ? v : "standard";
        sp(c).edit().putString(KEY_COLOR_STYLE, s).apply();
    }

    public static String staffName(Context c) {
        return sp(c).getString(KEY_STAFF_NAME, "");
    }

    public static String staffId(Context c) {
        return sp(c).getString(KEY_STAFF_ID, "");
    }

    public static void setStaff(Context c, String name, String id) {
        sp(c).edit()
                .putString(KEY_STAFF_NAME, name == null ? "" : name.trim())
                .putString(KEY_STAFF_ID, id == null ? "" : id.trim())
                .apply();
    }

    /** 手动填写的水印位置；空串表示跟随自动定位。 */
    public static String customLocation(Context c) {
        String v = sp(c).getString(KEY_CUSTOM_LOCATION, "");
        return v == null ? "" : v.trim();
    }

    public static void setCustomLocation(Context c, String v) {
        sp(c).edit().putString(KEY_CUSTOM_LOCATION, v == null ? "" : v.trim()).apply();
    }

    /** 是否使用了手动位置。 */
    public static boolean hasCustomLocation(Context c) {
        return !customLocation(c).isEmpty();
    }

    /** 「记录人：张三（工号 001）」；都没填时返回空串，水印不显示这一行。 */
    public static String staffLine(Context c) {
        String name = staffName(c).trim();
        String id = staffId(c).trim();
        if (name.isEmpty() && id.isEmpty()) return "";
        if (name.isEmpty()) return "工号：" + id;
        if (id.isEmpty()) return "记录人：" + name;
        return "记录人：" + name + "  工号：" + id;
    }
}
