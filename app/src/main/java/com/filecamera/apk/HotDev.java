package com.filecamera.apk;

import android.content.Context;
import android.util.Log;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 本地配置与诊断工具：
 * - 打卡水印文字（App 偏好为主，存储卡 json 作备份/回填）
 * - 高德 Key 备份与恢复
 * - 诊断日志
 */
public final class HotDev {
    private static final String TAG = "HotDev";

    /**
     * 配置/备份文件根目录。不再是编译期常量：由 {@link StoragePaths} 在进程启动时
     * 根据「应用专属目录 / 共享目录」的设置决定，避免写死 /sdcard 路径强制要所有文件权限。
     */
    public static volatile String ROOT = StoragePaths.LEGACY_SHARED;

    /**
     * 诊断日志专用写线程：日志走串行队列 + 追加写，不再「读全文件→拼接→重写」。
     */
    private static final java.util.concurrent.ExecutorService LOG_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "hotdev-log");
                t.setDaemon(true);
                return t;
            });
    private static final java.util.concurrent.atomic.AtomicBoolean LOG_PENDING =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** 日志上限；超过后整份截断一次，避免无限增长。 */
    private static final long LOG_MAX_BYTES = 64 * 1024;

    /** 诊断用：相机最后一次读到的样式与来源 */
    public static volatile int lastStyle = -1;
    public static volatile String lastSource = "?";

    private HotDev() {
    }

    /** 由 StoragePaths 在启动/切换目录时调用。 */
    public static void setRoot(String path) {
        if (path != null && !path.trim().isEmpty()) {
            ROOT = path;
        }
    }

    /** 供 UI 展示当前根目录。 */
    public static java.io.File rootDir() {
        return new java.io.File(ROOT);
    }

    /* ---------- 打卡配置 ---------- */

    public static void savePunchPrefs(Context ctx, String chip, String footer) {
        savePunchPrefs(ctx, chip, footer, 1, "", "", "");
    }

    public static void savePunchPrefs(Context ctx, String chip, String footer, int style,
                                      String title, String content, String dept) {
        try {
            ctx.getSharedPreferences("dsh_punch", Context.MODE_PRIVATE).edit()
                    .putString("chip", chip == null ? "打卡" : chip)
                    .putString("footer", footer == null ? "" : footer)
                    .putInt("style", style)
                    .putString("title", title == null ? "" : title)
                    .putString("content", content == null ? "" : content)
                    .putString("dept", dept == null ? "" : dept)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    public static JSONObject punchPrefs(Context ctx) {
        try {
            android.content.SharedPreferences sp =
                    ctx.getSharedPreferences("dsh_punch", Context.MODE_PRIVATE);
            String chip = sp.getString("chip", null);
            String footer = sp.getString("footer", null);
            if (chip == null && footer == null) return null;
            JSONObject o = new JSONObject();
            o.put("style", "punch");
            o.put("styleId", sp.getInt("style", 1));
            o.put("chip", chip == null ? "打卡" : chip);
            o.put("footer", footer == null ? "" : footer);
            o.put("title", sp.getString("title", ""));
            o.put("content", sp.getString("content", ""));
            o.put("dept", sp.getString("dept", ""));
            return o;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 只写存储卡备份，失败不影响使用 */
    public static void savePunch(String chip, String footer, String logo) {
        savePunch(chip, footer, logo, 1, "", "", "");
    }

    public static void savePunch(String chip, String footer, String logo, int style,
                                 String title, String content, String dept) {
        try {
            File f = new File(ROOT, "punch.json");
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            JSONObject o = new JSONObject();
            o.put("style", "punch");
            o.put("styleId", style);
            o.put("chip", chip == null ? "打卡" : chip);
            o.put("footer", footer == null ? "" : footer);
            o.put("title", title == null ? "" : title);
            o.put("content", content == null ? "" : content);
            o.put("dept", dept == null ? "" : dept);
            if (logo != null && !logo.isEmpty()) o.put("logo", logo);
            write(f, o.toString(2));
        } catch (Throwable t) {
            Log.w(TAG, "写 punch.json 失败: " + t);
        }
    }

    public static JSONObject punch() {
        try {
            File f = new File(ROOT, "punch.json");
            if (!f.isFile()) return null;
            String s = readAll(new FileInputStream(f));
            if (s == null || s.trim().isEmpty()) return null;
            return new JSONObject(s);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 重装后内部为空时，从存储卡回填一次 */
    public static void restorePunchPrefs(Context ctx) {
        try {
            if (punchPrefs(ctx) != null) return;
            JSONObject ext = punch();
            if (ext == null) return;
            savePunchPrefs(ctx, ext.optString("chip", "打卡"), ext.optString("footer", ""));
        } catch (Throwable ignored) {
        }
    }

    /* ---------- 高德 Key ---------- */

    /**
     * 清掉历史版本留在公共目录里的 Key 备份。
     *
     * <p>旧版本把 Key 备份到 {@code ROOT/gaode.txt}（公共目录，卸载/清数据都不会删），
     * 启动时再回填进偏好，于是出现"重装了、清了缓存，Key 还自己跑回来"。
     * 现在 Key 只存在于应用私有 SharedPreferences 里，这份备份不再读写，
     * 顺手删掉，避免残留文件被旧包再次回填。</p>
     */
    public static void purgeGaodeBackup(Context ctx) {
        deleteQuietly(new File(ROOT, "gaode.txt"));
        if (ctx != null) {
            deleteQuietly(new File(ctx.getFilesDir(), "gaode.txt"));
        }
    }

    private static void deleteQuietly(File f) {
        try {
            if (f != null && f.isFile()) f.delete();
        } catch (Throwable ignored) {
        }
    }

    /* ---------- 配置回填 ---------- */

    /** 首次运行（偏好为空）时读存储卡 config.json */
    public static String readConfigFile() {
        try {
            File f = new File(ROOT, "config.json");
            if (!f.isFile()) return null;
            String s = readAll(new FileInputStream(f));
            if (s == null || s.trim().isEmpty()) return null;
            new JSONObject(s);
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    /* ---------- 诊断 ---------- */

    /**
     * 诊断日志：异步 + 追加写。
     *
     * <p>旧实现每次调用都要把整个文件读出来再重写一遍，而且是在主线程；
     * 水印配置保存、相机刷新都会调到这里，等于用最贵的方式维护一个 2KB 的日志。
     * 现在改成一个后台线程串行追加，调用方零等待。</p>
     */
    public static void appendDebug(final String line) {
        if (line == null) return;
        // 上一个任务还没写完就合并掉，避免高频调用堆积
        if (!LOG_PENDING.compareAndSet(false, true)) return;
        LOG_EXECUTOR.execute(() -> {
            LOG_PENDING.set(false);
            try {
                File f = new File(ROOT, "settings_debug.txt");
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                if (f.isFile() && f.length() > LOG_MAX_BYTES) {
                    // 超限时只保留尾部，重写一次（低频操作）
                    String old = readAll(new FileInputStream(f));
                    if (old != null && old.length() > 2000) {
                        old = old.substring(old.length() - 2000);
                    }
                    write(f, old == null ? "" : old);
                }
                String stamp = new java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                        .format(new java.util.Date());
                try (FileOutputStream out = new FileOutputStream(f, true)) {
                    out.write((stamp + " " + line + "\n").getBytes("UTF-8"));
                }
            } catch (Throwable ignored) {
            }
        });
    }

    /* ---------- 文件工具 ---------- */

    private static String readAll(InputStream in) throws Exception {
        try (InputStream i = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) out.write(buf, 0, n);
            return new String(out.toByteArray(), "UTF-8");
        }
    }

    private static void write(File f, String s) throws Exception {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes("UTF-8"));
        }
    }
}
