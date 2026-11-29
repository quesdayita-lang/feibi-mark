package com.filecamera.apk;

import android.content.ContentResolver;
import android.content.ContentUris;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 相机相册（内部 app_data）与手机相册（{@code DCIM/Camera} 下的 MediaStore 记录）之间的连线。
 *
 * <p>为什么需要它：拍照时一张照片会落两份——一份写进系统相册给别的 App 看，
 * 一份搬进 {@code app_data} 给本 App 的档案页看。这两份文件此前互不相干，
 * 于是在系统相册里删掉照片，档案页里那张还在；在档案页里删掉，系统相册里那张也还在。
 *
 * <p>这里只做一件事：记下「内部文件名 → MediaStore Uri」这条对应关系，
 * 之后两个方向的删除都能顺着它把对面那份一起处理干净。
 *
 * <p>内部文件名是 {@code <id>.<ext>}（时间戳 id，全局唯一），所以索引按名字存；
 * 用户在档案页里把照片挪进别的文件夹时名字不变，索引依然有效。
 */
public final class GallerySync {
    private static final String TAG = "GallerySync";
    private static final String INDEX_FILE = "gallery_mirror.json";
    /** 内部照片都在这个目录下（与 FileImporter.DATA_DIR_NAME 一致） */
    private static final String DATA_DIR = "app_data";

    private static final Object LOCK = new Object();

    private GallerySync() {
    }

    /** 一条对应关系：内部文件名 + 系统相册那条记录的 Uri + 显示名（显示名仅作二次核对用） */
    private static final class Entry {
        String name;      // 内部文件名，如 1763xxx.jpg
        String uri;       // content://media/external/images/media/1234
        String display;   // 系统相册里显示的原始文件名
    }

    /** 删除结果：已经删掉的条数 + 需要用户在系统弹窗里确认的 Uri */
    public static final class DeleteResult {
        public int deleted;
        public final List<Uri> needConfirm = new ArrayList<>();
    }

    // region --- 写入（拍照落盘时） ---

    /**
     * 记下一条连线。内部文件名取入库记录里的 {@code real_file_name}。
     *
     * @param internalName 内部文件名（app_data 下的实际名字）
     * @param uri          写进系统相册的那条记录的 Uri，允许为 null（写入失败就不记）
     */
    public static void remember(Context ctx, String internalName, Uri uri) {
        if (ctx == null || internalName == null || internalName.isEmpty() || uri == null) return;
        String display = queryDisplayName(ctx, uri);
        synchronized (LOCK) {
            List<Entry> list = load(ctx);
            // 同名旧记录直接顶掉，避免同一次拍摄被记两遍
            for (Entry e : list) {
                if (internalName.equals(e.name)) {
                    e.uri = uri.toString();
                    e.display = display;
                    save(ctx, list);
                    return;
                }
            }
            Entry e = new Entry();
            e.name = internalName;
            e.uri = uri.toString();
            e.display = display;
            list.add(e);
            save(ctx, list);
        }
    }

    /** 档案页里重命名：内部名字变了，跟着改索引（否则会误判成「已删除」） */
    public static void renameEntry(Context ctx, String oldName, String newName) {
        if (ctx == null || oldName == null || newName == null) return;
        synchronized (LOCK) {
            List<Entry> list = load(ctx);
            boolean changed = false;
            for (Entry e : list) {
                if (oldName.equals(e.name)) {
                    e.name = newName;
                    changed = true;
                }
            }
            if (changed) save(ctx, list);
        }
    }

    /** 只摘掉索引，不动系统相册（复制出来的副本走这里） */
    public static void forget(Context ctx, Collection<String> names) {
        if (ctx == null || names == null || names.isEmpty()) return;
        synchronized (LOCK) {
            List<Entry> list = load(ctx);
            Set<String> drop = new HashSet<>(names);
            if (list.removeIf(e -> drop.contains(e.name))) save(ctx, list);
        }
    }

    // endregion

    // region --- 应用内删掉时，同步删掉系统相册那份 ---

    /**
     * 档案页删除前调用：把选中项对应的系统相册记录一起删掉。
     *
     * <p>删不掉的（系统相册里不是本 App 创建的，比如清过数据又装回来）收进
     * {@link DeleteResult#needConfirm}，由调用方弹系统「删除确认」。
     */
    public static DeleteResult deletePublic(Context ctx, Collection<File> files) {
        DeleteResult result = new DeleteResult();
        if (ctx == null || files == null || files.isEmpty()) return result;

        Set<String> names = new HashSet<>();
        for (File f : files) {
            if (f == null) continue;
            if (f.isDirectory()) collectNames(f, names);
            else names.add(f.getName());
        }

        List<Entry> hit = new ArrayList<>();
        synchronized (LOCK) {
            List<Entry> list = load(ctx);
            for (Entry e : list) if (names.contains(e.name)) hit.add(e);
        }
        if (hit.isEmpty()) return result;

        ContentResolver cr = ctx.getContentResolver();
        List<String> done = new ArrayList<>();
        for (Entry e : hit) {
            Uri uri = Uri.parse(e.uri);
            try {
                int n = cr.delete(uri, null, null);
                if (n > 0) {
                    result.deleted++;
                    done.add(e.name);
                }
                // n == 0：这条已经不在了，直接忘记
                if (n == 0) done.add(e.name);
            } catch (SecurityException se) {
                // 不是本 App 建的记录（重装过 / 系统重建过），只能请用户确认
                result.needConfirm.add(uri);
            } catch (Throwable t) {
                Log.w(TAG, "删除系统相册记录失败: " + uri, t);
            }
        }
        if (!done.isEmpty()) forget(ctx, done);
        return result;
    }

    // endregion

    // region --- 打开档案页时，按系统相册的状态回删内部副本 ---

    /**
     * 补齐历史照片的连线，再对一遍账。
     *
     * <p>连线是 v1.12 才开始记的，升级前拍的照片一条记录都没有——不补的话
     * 「手机相册删了这里还在」对老照片依旧成立。
     */
    public static int reconcile(Context ctx) {
        if (ctx == null) return 0;
        try {
            backfill(ctx);
        } catch (Throwable t) {
            Log.w(TAG, "补齐相册连线失败", t);
        }
        return prune(ctx);
    }

    /**
     * 用入库记录里的原始文件名，去系统相册里找同名同大小的那条，补上连线。
     *
     * <p>只认相机自己的命名（{@code <13位毫秒>-<序号>.jpg}）：导入进来的文件叫
     * {@code import_...}，既对不上也不会误伤；同名同大小两条都满足才认，
     * 避免把用户自己另有的一张图连上去，删档案时误删相册原图。
     */
    private static int backfill(Context ctx) {
        File root = new File(ctx.getFilesDir(), DATA_DIR);
        Map<String, File> onDisk = new HashMap<>();
        walk(root, onDisk);
        if (onDisk.isEmpty()) return 0;

        Set<String> known = new HashSet<>();
        synchronized (LOCK) {
            for (Entry e : load(ctx)) known.add(e.name);
        }

        JSONArray rows;
        try {
            rows = DatabaseHelper.getInstance(ctx)
                    .db_all("SELECT real_file_name,name,size FROM file", new JSONArray());
        } catch (Throwable t) {
            return 0;
        }

        List<Entry> add = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String internal = row.optString("real_file_name", "");
            String display = row.optString("name", "");
            long size = row.optLong("size", 0);
            if (internal.isEmpty() || !known.add(internal) || !onDisk.containsKey(internal)) continue;
            if (!CAMERA_NAME.matcher(display).matches()) continue;
            Uri uri = findPublic(ctx, display, size);
            if (uri == null) continue;
            Entry e = new Entry();
            e.name = internal;
            e.uri = uri.toString();
            e.display = display;
            add.add(e);
        }
        if (add.isEmpty()) return 0;

        synchronized (LOCK) {
            List<Entry> list = load(ctx);
            Set<String> have = new HashSet<>();
            for (Entry e : list) have.add(e.name);
            for (Entry e : add) if (have.add(e.name)) list.add(e);
            save(ctx, list);
        }
        Log.i(TAG, "补齐相册连线 " + add.size() + " 条");
        return add.size();
    }

    /**
     * 找出「手机相册里已经没有、但档案里还躺着」的老照片。
     *
     * <p>这些是 v1.12 之前拍的：连线没记过，只能靠名字 + 大小去相册里找。
     * 找不到就说明相册那份被删了；<b>但不能直接删</b>——万一是当年关着「同步到相册」
     * 拍的，删了就真没了。所以交给界面问一次，由用户决定。
     */
    public static List<File> findOrphans(Context ctx) {
        List<File> out = new ArrayList<>();
        if (ctx == null) return out;
        File root = new File(ctx.getFilesDir(), DATA_DIR);
        Map<String, File> onDisk = new HashMap<>();
        walk(root, onDisk);
        if (onDisk.isEmpty()) return out;

        Set<String> linked = new HashSet<>();
        synchronized (LOCK) {
            for (Entry e : load(ctx)) linked.add(e.name);
        }

        JSONArray rows;
        try {
            rows = DatabaseHelper.getInstance(ctx)
                    .db_all("SELECT real_file_name,name,size FROM file", new JSONArray());
        } catch (Throwable t) {
            return out;
        }
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.optJSONObject(i);
            if (row == null) continue;
            String internal = row.optString("real_file_name", "");
            String display = row.optString("name", "");
            long size = row.optLong("size", 0);
            if (internal.isEmpty() || linked.contains(internal)) continue;
            File f = onDisk.get(internal);
            if (f == null) continue;
            if (!CAMERA_NAME.matcher(display).matches()) continue;
            if (findPublic(ctx, display, size) == null) out.add(f);
        }
        return out;
    }

    /** 相机命名的照片：13 位毫秒时间戳 + 序号，例如 1795085789818-0.jpg */
    private static final java.util.regex.Pattern CAMERA_NAME =
            java.util.regex.Pattern.compile("^\\d{13}-\\d+\\.(jpg|jpeg)$",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    /** 按名字 + 大小去系统相册找，唯一命中才算数 */
    private static Uri findPublic(Context ctx, String display, long size) {
        String sel = MediaStore.MediaColumns.DISPLAY_NAME + "=?";
        String[] args = size > 0
                ? new String[]{display, String.valueOf(size)}
                : new String[]{display};
        if (size > 0) sel += " AND " + MediaStore.MediaColumns.SIZE + "=?";
        try (Cursor c = ctx.getContentResolver().query(
                MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.MediaColumns._ID}, sel, args, null)) {
            if (c == null || c.getCount() != 1) return null;
            c.moveToFirst();
            long id = c.getLong(0);
            return ContentUris.withAppendedId(
                    MediaStore.Files.getContentUri("external"), id);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 对一遍账，两个方向都清：
     * <ul>
     *   <li>系统相册里没了（用户在图库删的）→ 删掉内部那份，档案页不再留尸</li>
     *   <li>内部那份没了（用户在档案页删的）→ 顺手把系统相册里剩下的也删掉</li>
     * </ul>
     *
     * @return 本次因「系统相册已删」而清掉的内部照片数量
     */
    public static int prune(Context ctx) {
        if (ctx == null) return 0;
        File root = new File(ctx.getFilesDir(), DATA_DIR);
        Map<String, File> onDisk = new HashMap<>();
        walk(root, onDisk);

        int removed = 0;
        synchronized (LOCK) {
            List<Entry> list = load(ctx);
            if (list.isEmpty()) return 0;
            List<Entry> keep = new ArrayList<>(list.size());
            List<String> dropPublic = new ArrayList<>();

            for (Entry e : list) {
                File internal = onDisk.get(e.name);
                boolean alive = publicAlive(ctx, e);

                if (internal == null) {
                    // 内部已经没有了：如果系统相册那份还在，说明是旧版本删的，顺手清掉
                    if (alive) dropPublic.add(e.uri);
                    continue;
                }
                if (!alive) {
                    // 系统相册里被删了 → 内部这份同步删掉
                    if (deleteQuietly(internal)) removed++;
                    else keep.add(e);   // 删不掉就留着记录，下次再试
                    continue;
                }
                keep.add(e);
            }

            if (keep.size() != list.size()) save(ctx, keep);
            if (!dropPublic.isEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                // 这些是「内部早删了、相册还留着」的旧账，尽力而为
                ContentResolver cr = ctx.getContentResolver();
                for (String u : dropPublic) {
                    try {
                        cr.delete(Uri.parse(u), null, null);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        if (removed > 0) Log.i(TAG, "已同步删除 " + removed + " 张（手机相册里已不存在）");
        return removed;
    }

    // endregion

    // region --- 内部工具 ---

    /** 系统相册那份还在不在：先查 Uri 本身，再按显示名兜底（防媒体库重建把 id 换了） */
    private static boolean publicAlive(Context ctx, Entry e) {
        ContentResolver cr = ctx.getContentResolver();
        if (e.uri != null && !e.uri.isEmpty()) {
            String[] proj = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
                    ? new String[]{MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_TRASHED}
                    : new String[]{MediaStore.MediaColumns._ID};
            try (Cursor c = cr.query(Uri.parse(e.uri), proj, null, null, null)) {
                if (c != null && c.moveToFirst()) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        int idx = c.getColumnIndex(MediaStore.MediaColumns.IS_TRASHED);
                        // 进回收站也算删了——用户在图库里已经看不见它
                        if (idx >= 0 && c.getInt(idx) == 1) return false;
                    }
                    return true;
                }
            } catch (Throwable t) {
                // 查不动就当还在，宁可少删
                return true;
            }
        }
        if (e.display == null || e.display.isEmpty()) return false;
        try (Cursor c = cr.query(MediaStore.Files.getContentUri("external"),
                new String[]{MediaStore.MediaColumns._ID},
                MediaStore.MediaColumns.DISPLAY_NAME + "=?", new String[]{e.display}, null)) {
            return c != null && c.getCount() > 0;
        } catch (Throwable t) {
            return true;
        }
    }

    private static String queryDisplayName(Context ctx, Uri uri) {
        try (Cursor c = ctx.getContentResolver().query(uri,
                new String[]{MediaStore.MediaColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                return n == null ? "" : n;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static void collectNames(File dir, Set<String> out) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) collectNames(k, out);
            else out.add(k.getName());
        }
    }

    private static void walk(File dir, Map<String, File> out) {        File[] kids = dir == null ? null : dir.listFiles();
        if (kids == null) return;
        for (File k : kids) {
            if (k.isDirectory()) walk(k, out);
            else out.put(k.getName(), k);
        }
    }

    private static boolean deleteQuietly(File f) {
        try {
            return f.delete();
        } catch (Throwable t) {
            return false;
        }
    }

    private static File indexFile(Context ctx) {
        return new File(ctx.getFilesDir(), INDEX_FILE);
    }

    private static List<Entry> load(Context ctx) {
        List<Entry> list = new ArrayList<>();
        File f = indexFile(ctx);
        if (!f.isFile()) return list;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            JSONArray arr = new JSONArray(bos.toString("UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Entry e = new Entry();
                e.name = o.optString("n", "");
                e.uri = o.optString("u", "");
                e.display = o.optString("d", "");
                if (!e.name.isEmpty()) list.add(e);
            }
        } catch (Throwable t) {
            Log.w(TAG, "读取相册连线失败", t);
        }
        return list;
    }

    /** 先写临时文件再改名，避免写一半断电把索引写成空文件 */
    private static void save(Context ctx, List<Entry> list) {
        JSONArray arr = new JSONArray();
        for (Entry e : list) {
            JSONObject o = new JSONObject();
            try {
                o.put("n", e.name);
                o.put("u", e.uri);
                o.put("d", e.display);
                arr.put(o);
            } catch (Throwable ignored) {
            }
        }
        File dst = indexFile(ctx);
        File tmp = new File(dst.getParentFile(), INDEX_FILE + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(arr.toString().getBytes("UTF-8"));
            out.flush();
            out.getFD().sync();
        } catch (Throwable t) {
            Log.w(TAG, "写入相册连线失败", t);
            return;
        }
        if (!tmp.renameTo(dst)) {
            // 极少数情况下 rename 失败，退回覆盖写
            try (FileOutputStream out = new FileOutputStream(dst)) {
                out.write(arr.toString().getBytes("UTF-8"));
            } catch (Throwable ignored) {
            }
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
    }

    // endregion
}
