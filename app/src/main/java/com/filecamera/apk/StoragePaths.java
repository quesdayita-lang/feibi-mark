package com.filecamera.apk;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;

/**
 * 配置与备份文件的根目录。
 *
 * <p>旧版把 {@code /sdcard/Download/DSH-Go/filecamera} 写死在代码里，等于强制要求
 * 「所有文件访问权限」(MANAGE_EXTERNAL_STORAGE)。这里改成两种模式：</p>
 *
 * <ul>
 *     <li>{@link #MODE_APP}（默认）：应用专属外部目录，不需要任何存储权限；</li>
 *     <li>{@link #MODE_SHARED}：老的共享目录，方便用电脑/文件管理器直接改配置。</li>
 * </ul>
 *
 * <p>升级兼容：偏好里没有显式选择时，如果老的共享目录已经存在，继续用老目录，
 * 这样已经部署过的机器不会突然读不到自己的 punch.json / gaode.txt。</p>
 */
public final class StoragePaths {

    private static final String TAG = "StoragePaths";

    public static final String PREFS = AppConfig.PREFS_NAME;
    public static final String KEY_MODE = "storage_root_mode";
    public static final String MODE_APP = "app";
    public static final String MODE_SHARED = "shared";

    /** 旧版固定路径，仅用于兼容已部署设备与迁移。 */
    public static final String LEGACY_SHARED = "/sdcard/Download/DSH-Go/filecamera";
    private static final String DIR_NAME = "filecamera";

    private static volatile File root;
    private static volatile boolean usingShared = false;

    private StoragePaths() {
    }

    /** 在 Application 启动时调用一次；重复调用是幂等的。 */
    public static synchronized void init(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        File target = resolve(app);
        target.mkdirs();
        root = target;
        usingShared = target.equals(sharedRoot(app));
        HotDev.setRoot(target.getAbsolutePath());
        Log.i(TAG, "配置根目录: " + target.getAbsolutePath() + " shared=" + usingShared);
    }

    /** 当前配置根目录（可能未初始化，首次调用时会懒加载）。 */
    public static File root() {
        File r = root;
        if (r != null) return r;
        // 没有 Application 上下文时退回旧路径语义，保证不会 NPE
        return new File(LEGACY_SHARED);
    }

    public static boolean usingShared() {
        return usingShared;
    }

    public static String currentMode(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String mode = sp.getString(KEY_MODE, null);
        if (mode != null) return mode;
        return sharedRoot(context).isDirectory() ? MODE_SHARED : MODE_APP;
    }

    /**
     * 切换根目录模式；会把老目录里已有的配置/院徽复制到新目录（只补缺失文件，不覆盖）。
     */
    public static synchronized void setMode(Context context, String mode) {
        Context app = context.getApplicationContext();
        File from = resolve(app);
        SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        sp.edit().putString(KEY_MODE, mode).apply();

        File to = MODE_SHARED.equals(mode) ? sharedRoot(app) : appRoot(app);
        to.mkdirs();
        copyIfMissing(from, to, "punch.json");
        copyIfMissing(from, to, "config.json");
        copyIfMissing(from, to, "logo.png");

        root = to;
        usingShared = to.equals(sharedRoot(app));
        HotDev.setRoot(to.getAbsolutePath());
        Log.i(TAG, "已切换配置目录: " + to.getAbsolutePath());
    }

    /** 应用专属目录：不需要任何存储权限。 */
    public static File appRoot(Context context) {
        File base = context.getExternalFilesDir(null);
        if (base == null) base = context.getFilesDir();
        return new File(base, DIR_NAME);
    }

    /** 老的共享目录：需要 MANAGE_EXTERNAL_STORAGE 才能自由读写。 */
    public static File sharedRoot(Context context) {
        File ext = Environment.getExternalStorageDirectory();
        return new File(ext, "Download/DSH-Go/" + DIR_NAME);
    }

    /** 共享目录当前是否真的可写（避免把配置写到读不了的地方）。 */
    public static boolean sharedWritable(Context context) {
        File dir = sharedRoot(context);
        if (!dir.isDirectory() && !dir.mkdirs()) return false;
        File probe = new File(dir, ".probe");
        try {
            if (!probe.exists() && !probe.createNewFile()) return false;
            //noinspection ResultOfMethodCallIgnored
            probe.delete();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static File resolve(Context app) {
        SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String mode = sp.getString(KEY_MODE, null);
        if (mode == null) {
            // 升级兼容：老目录存在就继续用
            mode = sharedRoot(app).isDirectory() ? MODE_SHARED : MODE_APP;
        }
        if (MODE_SHARED.equals(mode)) {
            File shared = sharedRoot(app);
            if (sharedWritable(app)) return shared;
            Log.w(TAG, "共享目录不可写，回退到应用专属目录");
        }
        return appRoot(app);
    }

    private static void copyIfMissing(File from, File to, String name) {
        try {
            File src = new File(from, name);
            File dst = new File(to, name);
            if (!src.isFile() || dst.isFile()) return;
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            Log.i(TAG, "已迁移 " + name + " → " + to.getAbsolutePath());
        } catch (Throwable t) {
            Log.w(TAG, "迁移 " + name + " 失败: " + t);
        }
    }
}
