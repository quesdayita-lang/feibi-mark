package com.filecamera.apk;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 原生相册：文件夹 / 照片浏览、多选、删除、移动、复制、重命名、导入、导出、排序 */
public class AlbumActivity extends Activity {
    private static final int BG = Color.parseColor("#101013");
    private static final int CARD = Color.parseColor("#1A1A1F");
    private static final int TEXT = Color.parseColor("#F3EDE1");
    private static final int SUB = Color.parseColor("#9A968B");
    private static final int ACCENT = Color.parseColor("#D99B3C");
    private static final int RED = Color.parseColor("#A8352A");

    private static final int REQ_IMPORT = 2001;
    /** 系统相册那边不是本 App 建的记录时，只能请用户在系统弹窗里确认一次 */
    private static final int REQ_GALLERY_DELETE = 2002;

    private File root;
    private File current;
    private final List<File> items = new ArrayList<>();
    /** 扁平行结构：日期头 + 每行最多 3 张。ListView 逐行回收，比整页铺满省内存 */
    private final List<Row> rows = new ArrayList<>();
    private final Set<File> selected = new HashSet<>();
    private boolean selecting;
    /** 默认「时间新→旧」：一天巡检拍完，最新的一张永远在最上面 */
    private int sortMode = 2; // 0 名称升 1 名称降 2 时间新 3 时间旧

    private ListView list;
    private TextView title, countView;
    private LinearLayout actionsRow, selectRow;
    /** 多选行左侧的「已选 N 项」与右上角的「全选 / 取消全选」 */
    private TextView selInfo, selectAllChip;
    private AlbumAdapter adapter;

    // region --- 长按后滑动多选 ---
    /** 正在滑动选：整个手势都归当前格子，列表不许抢去滚动 */
    private boolean dragging;
    /** 这次滑动是「选中」还是「取消选中」，由起手那格的初始状态决定 */
    private boolean dragAdding;
    /** 上一个处理过的格子，滑动时同一格只处理一次 */
    private File dragLastFile;
    // endregion

    /** 缩略图缓存：按「路径+修改时间」作 key，约 12MB，够铺满一屏还有余量 */
    private final LruCache<String, Bitmap> thumbCache =
            new LruCache<String, Bitmap>(12 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };
    /** 视频时长单独缓存，省掉重复解封装 */
    private final ConcurrentHashMap<String, Long> videoDurations = new ConcurrentHashMap<>();
    /** 后台解码，2 线程足够；优先级压低，别跟滑动抢主线程 */
    private final ExecutorService thumbExecutor = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "album-thumb");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        return t;
    });
    private final Handler ui = new Handler(Looper.getMainLooper());

    private static boolean isVideoName(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.endsWith(".mp4") || n.endsWith(".mov") || n.endsWith(".3gp")
                || n.endsWith(".mkv") || n.endsWith(".avi") || n.endsWith(".m4v");
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        root = new File(getFilesDir(), "app_data");
        current = root;
        if (!root.exists()) root.mkdirs();
        setContentView(build());
        reloadTop();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 每次回到档案页都对一遍账：用户可能刚在图库里删过东西
        syncGalleryMirror();
    }

    /**
     * 按手机相册的实际状态回删内部副本。
     *
     * <p>拍照时一张会落两份（系统相册一份、app_data 一份），用户在系统图库里删掉之后，
     * app_data 那份就成了没人管的孤儿——以前的表现就是「手机相册删了，这里还在」。
     * 这里开页面对一次账，把对不上的清掉。
     */
    private void syncGalleryMirror() {
        if (root == null) return;
        // 老照片只能问一次，答过就不再打扰
        final boolean askOrphans = !getSharedPreferences("album", MODE_PRIVATE)
                .getBoolean("orphan_sync_asked", false);
        thumbExecutor.execute(() -> {
            final int removed;
            final List<File> orphans;
            try {
                removed = GallerySync.reconcile(getApplicationContext());
                orphans = askOrphans ? GallerySync.findOrphans(getApplicationContext()) : null;
            } catch (Throwable t) {
                return;
            }
            ui.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (removed > 0) {
                    reload();
                    Toast.makeText(this, "手机相册里已删除的 " + removed + " 张，这里也同步删掉了",
                            Toast.LENGTH_SHORT).show();
                }
                if (orphans != null && !orphans.isEmpty()) askOrphanCleanup(orphans);
            });
        });
    }

    /** 用户表过态了就不再问；下拉/点外面关掉不算表态，下次再问 */
    private void markOrphanAsked() {
        getSharedPreferences("album", MODE_PRIVATE).edit()
                .putBoolean("orphan_sync_asked", true).apply();
    }

    /**
     * 一次性问：升级前拍的照片，手机相册里已经没了，档案里还留着。
     *
     * <p>不敢自动删——那个年代如果关着「同步到相册」，相册里本来就不会有这份，
     * 自动删等于把用户唯一的照片删掉了。所以只问一次，由人决定。
     */
    private void askOrphanCleanup(final List<File> orphans) {
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle("同步手机相册")
                .setMessage("有 " + orphans.size() + " 张照片在手机相册里已经没有了，档案里还留着。"
                        + "\n要从档案里一起删掉吗？（只问这一次）")
                // 破坏性的那个放左边：右侧是平台弹窗最容易被顺手点到的位置
                .setPositiveButton("先留着", (d, w) -> markOrphanAsked())
                .setNegativeButton("一起删掉", (d, w) -> {
                    markOrphanAsked();
                    thumbExecutor.execute(() -> {
                        int n = 0;
                        for (File f : orphans) {
                            if (deleteTree(f)) n++;
                        }
                        final int done = n;
                        ui.post(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            reload();
                            Toast.makeText(this, "已清理 " + done + " 张", Toast.LENGTH_SHORT).show();
                        });
                    });
                })
                .show();
    }

    private View build() {
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setBackgroundColor(BG);

        // 顶栏
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        int p = dp(12);
        bar.setPadding(p, p, p, p);

        TextView back = new TextView(this);
        back.setText("‹");
        back.setTextSize(28);
        back.setTextColor(TEXT);
        back.setPadding(dp(8), 0, dp(12), 0);
        back.setOnClickListener(v -> onBackPressed());
        bar.addView(back);

        title = new TextView(this);
        title.setText("相册");
        title.setTextSize(18);
        title.setTextColor(TEXT);
        title.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                android.graphics.Typeface.BOLD));
        title.setLetterSpacing(0.1f);
        TextView kicker = new TextView(this);
        kicker.setText("ARCHIVE");
        kicker.setTextSize(7);
        kicker.setTextColor(ACCENT);
        kicker.setTypeface(android.graphics.Typeface.MONOSPACE);
        kicker.setLetterSpacing(0.24f);
        LinearLayout titleBox = new LinearLayout(this);
        titleBox.setOrientation(LinearLayout.VERTICAL);
        titleBox.addView(title);
        titleBox.addView(kicker);
        bar.addView(titleBox, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        countView = new TextView(this);
        countView.setTextSize(11);
        countView.setTextColor(ACCENT);
        countView.setTypeface(android.graphics.Typeface.MONOSPACE);
        bar.addView(countView);
        col.addView(bar);

        // 操作行
        actionsRow = new LinearLayout(this);
        actionsRow.setOrientation(LinearLayout.HORIZONTAL);
        actionsRow.setPadding(dp(12), 0, dp(12), dp(8));
        actionsRow.addView(action("分享", v -> shareCurrent()));
        actionsRow.addView(action("排序", v -> showSort()));
        actionsRow.addView(action("新建文件夹", v -> newFolder()));
        actionsRow.addView(action("导入", v -> importFiles()));
        col.addView(actionsRow);

        // 多选行：上排「已选 N 项 + 全选 + 取消」，下排五个操作。
        // 挤成一排会溢出一屏（七个章子 ≈ 400dp），拆两排正好，也不用横向滚动条
        selectRow = new LinearLayout(this);
        selectRow.setOrientation(LinearLayout.VERTICAL);
        selectRow.setPadding(dp(12), 0, dp(12), dp(2));
        selectRow.setVisibility(View.GONE);

        LinearLayout selHead = new LinearLayout(this);
        selHead.setOrientation(LinearLayout.HORIZONTAL);
        selHead.setGravity(Gravity.CENTER_VERTICAL);

        selInfo = new TextView(this);
        selInfo.setText("已选 0 项");
        selInfo.setTextColor(ACCENT);
        selInfo.setTextSize(13);
        selInfo.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                android.graphics.Typeface.BOLD));
        selHead.addView(selInfo, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        selectAllChip = action("全选", v -> toggleSelectAll());
        selectAllChip.setTextColor(ACCENT);
        selHead.addView(selectAllChip);
        selHead.addView(action("取消", v -> exitSelect()));
        selectRow.addView(selHead);

        LinearLayout selOps = new LinearLayout(this);
        selOps.setOrientation(LinearLayout.HORIZONTAL);
        selOps.setPadding(0, dp(2), 0, 0);
        selOps.addView(action("删除", v -> deleteSelected()));
        selOps.addView(action("移动", v -> moveSelected(false)));
        selOps.addView(action("复制", v -> moveSelected(true)));
        selOps.addView(action("分享", v -> shareSelected()));
        selOps.addView(action("导出", v -> exportSelected()));
        selectRow.addView(selOps);
        col.addView(selectRow);

        // 工具行与网格之间一条 1dp 细线，和相机页刊头下的那条呼应
        View hairline = new View(this);
        hairline.setBackgroundColor(0x26F3EDE1);
        col.addView(hairline, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1))));

        list = new SelectableListView(this);
        list.setBackgroundColor(BG);
        list.setPadding(dp(6), dp(6), dp(6), dp(6));
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setVerticalScrollBarEnabled(false);
        list.setCacheColorHint(0);
        adapter = new AlbumAdapter();
        list.setAdapter(adapter);
        col.addView(list, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return col;
    }

    private TextView action(String label, View.OnClickListener l) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(TEXT);
        // 与相机页的「档案 / 印」方章同一套语言：compress 粗体 + 空心描边
        tv.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                android.graphics.Typeface.BOLD));
        tv.setLetterSpacing(0.06f);
        tv.setBackgroundResource(R.drawable.bg_album_chip);
        tv.setMinHeight(dp(34));
        tv.setPadding(dp(13), dp(7), dp(13), dp(7));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(l);
        return tv;
    }

    /**
     * 拖选期间由列表自己在分发入口接手，不再往下发给格子。
     *
     * <p>试过两条路都不行：`requestDisallowInterceptTouchEvent` 会被后续重排清掉；
     * 覆写 `onInterceptTouchEvent` 返回 false 也没用——手指越过阈值后列表虽然没拦，
     * 但按着的格子照样收到 CANCEL（Android 在 ViewGroup 分发里另有取消路径）。
     * 干脆在 dispatchTouchEvent 里把 MOVE 全吃掉，一步到底。
     */
    private class SelectableListView extends ListView {
        SelectableListView(android.content.Context ctx) {
            super(ctx);
        }

        @Override
        public boolean dispatchTouchEvent(MotionEvent ev) {
            if (dragging && ev.getActionMasked() == MotionEvent.ACTION_DOWN) {
                // 上一轮没收到 UP（窗口失焦之类），新的一按就把状态收干净
                endDrag();
            }
            if (dragging) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_MOVE:
                        // 事件进到这里已经是列表自己的坐标系，不用再拿屏幕位置换算
                        dragTo(ev.getX(), ev.getY());
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        // 先让按着的那格收尾：长按已经消费过，这次 UP 不会误触发点击
                        super.dispatchTouchEvent(ev);
                        endDrag();
                        return true;
                    default:
                        break;
                }
            }
            return super.dispatchTouchEvent(ev);
        }
    }

    /** 一行：日期头（header=true）或最多 3 张照片 */
    private static class Row {
        boolean header;
        String dayKey;
        String title;
        String meta;
        List<File> files;
    }

    private void reload() {
        items.clear();
        selected.clear();
        File[] files = current.listFiles();
        if (files != null) {
            List<File> list = new ArrayList<>(Arrays.asList(files));
            list.sort(new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                    switch (sortMode) {
                        case 1:
                            return b.getName().compareToIgnoreCase(a.getName());
                        case 2:
                            return Long.compare(b.lastModified(), a.lastModified());
                        case 3:
                            return Long.compare(a.lastModified(), b.lastModified());
                        default:
                            return a.getName().compareToIgnoreCase(b.getName());
                    }
                }
            });
            items.addAll(list);
        }
        rebuildRows();
        title.setText(current.equals(root) ? "相册" : current.getName());
        countView.setText(items.size() + " 项");
        adapter.notifyDataSetChanged();
    }

    /** 换目录 / 换排序时回到顶部（默认新→旧，顶部就是最新的一张） */
    private void reloadTop() {
        reload();
        if (!rows.isEmpty()) list.setSelection(0);
    }

    /**
     * 把平铺的文件列表编成「日期头 + 三列行」。
     * 只有按时间排序时才分段：按名称排序本来就和日期无关，硬塞日期头反而乱。
     */
    private void rebuildRows() {
        rows.clear();
        List<File> dirs = new ArrayList<>();
        List<File> files = new ArrayList<>();
        for (File f : items) {
            if (f.isDirectory()) dirs.add(f);
            else files.add(f);
        }
        addFileRows(dirs);
        if (sortMode == 2 || sortMode == 3) {
            List<File> bucket = new ArrayList<>();
            String lastKey = null;
            for (File f : files) {
                String key = dayKey(f);
                if (lastKey != null && !key.equals(lastKey)) {
                    addDayGroup(lastKey, bucket);
                    bucket.clear();
                }
                lastKey = key;
                bucket.add(f);
            }
            if (!bucket.isEmpty()) addDayGroup(lastKey, bucket);
        } else {
            addFileRows(files);
        }
    }

    private void addDayGroup(String key, List<File> group) {
        Row h = new Row();
        h.header = true;
        h.dayKey = key;
        h.title = dayTitle(key);
        h.meta = dayMeta(key, group.size());
        h.files = new ArrayList<>(group);
        rows.add(h);
        addFileRows(group);
    }

    private void addFileRows(List<File> files) {
        for (int i = 0; i < files.size(); i += 3) {
            Row r = new Row();
            r.files = new ArrayList<>(files.subList(i, Math.min(i + 3, files.size())));
            rows.add(r);
        }
    }

    private static String dayKey(File f) {
        return new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date(f.lastModified()));
    }

    private static Calendar dayFromKey(String key) {
        Calendar c = Calendar.getInstance();
        try {
            SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
            f.setLenient(false);
            c.setTime(f.parse(key));
        } catch (Throwable ignored) {
        }
        return c;
    }

    /** 今天 / 昨天 / 11.13（跨年带年份） */
    private static String dayTitle(String key) {
        SimpleDateFormat f = new SimpleDateFormat("yyyyMMdd", Locale.US);
        Calendar c = Calendar.getInstance();
        if (key.equals(f.format(c.getTime()))) return "今天";
        c.add(Calendar.DAY_OF_YEAR, -1);
        if (key.equals(f.format(c.getTime()))) return "昨天";
        Calendar d = dayFromKey(key);
        String y = key.substring(0, 4);
        String curY = String.valueOf(Calendar.getInstance().get(Calendar.YEAR));
        return (y.equals(curY) ? "" : y + ".") + key.substring(4, 6) + "." + key.substring(6, 8);
    }

    /** 周四 · 5 张 */
    private static String dayMeta(String key, int count) {
        String[] week = {"周日", "周一", "周二", "周三", "周四", "周五", "周六"};
        Calendar c = dayFromKey(key);
        return week[c.get(Calendar.DAY_OF_WEEK) - 1] + " · " + count + " 张";
    }

    private void onFileClick(File f) {
        if (selecting) {
            toggleSelect(f);
            return;
        }
        if (f.isDirectory()) {
            current = f;
            reloadTop();
            return;
        }
        if (isVideoName(f.getName())) {
            play(f);
            return;
        }
        showFullImage(f);
    }

    /**
     * 长按：进入多选、把这一格按下去，并把这条手势交给「滑动多选」。
     *
     * <p>已经选中的格子再长按还是走单项菜单（重命名 / 分享 / 删除）——
     * 这条是老行为，别的地方没有入口。
     */
    private void beginDragSelect(File f, View cellView) {
        if (selecting && selected.contains(f) && !dragging) {
            showItemMenu(f);
            return;
        }
        if (!selecting) {
            selecting = true;
            selectRow.setVisibility(View.VISIBLE);
            actionsRow.setVisibility(View.GONE);
        }
        // 起手那格本来是没选的 → 这次整体是「选」；本来选着的 → 这次整体是「取消」
        dragAdding = !selected.contains(f);
        if (dragAdding) selected.add(f);
        else selected.remove(f);

        dragging = true;
        dragLastFile = null;
        if (cellView != null) {
            if (cellView.getTag() instanceof Cell) applyCellLook((Cell) cellView.getTag());
        }
        updateSelectCount();
    }

    /** 滑动选：把手指当前压着的那一格按起手状态选中 / 取消（不是整行，一行有三格） */
    private void dragTo(float rawX, float rawY) {
        int x = (int) rawX;
        int y = (int) rawY;
        int h = list.getHeight();
        // 贴到上下边缘就自己滚一点，长列表也能一口气刷到底
        if (y < dp(56)) list.scrollListBy(-dp(18));
        else if (y > h - dp(56)) list.scrollListBy(dp(18));

        int pos = list.pointToPosition(x, y);
        if (pos < 0 || pos >= rows.size()) return;
        Row r = rows.get(pos);
        // 日期头不参与：拖过一整天的分界线不应该顺手把那天全选上
        if (r == null || r.header || r.files == null) return;

        File hit = fileAt(pos, x, y);
        if (hit == null || hit.equals(dragLastFile)) return;
        dragLastFile = hit;

        boolean has = selected.contains(hit);
        if (dragAdding == has) return;      // 要选却已选 / 要取消却没选，跳过
        if (dragAdding) selected.add(hit);
        else selected.remove(hit);
        repaintRow(pos);
        updateSelectCount();
    }

    /**
     * 手指落在这行的第几格上。行宽是列表宽度，三格等分且之间有 6dp 缝，
     * 落在缝里就取横向最近的一格——不然贴着格边滑会时断时续。
     */
    private File fileAt(int pos, int listX, int listY) {
        Row r = rows.get(pos);
        View child = list.getChildAt(pos - list.getFirstVisiblePosition());
        if (r == null || r.files == null || !(child instanceof ViewGroup)) return null;
        ViewGroup row = (ViewGroup) child;
        File nearest = null;
        int bestDx = Integer.MAX_VALUE;
        for (int i = 0; i < row.getChildCount() && i < r.files.size(); i++) {
            View cell = row.getChildAt(i);
            if (cell.getVisibility() != View.VISIBLE) continue;
            int left = row.getLeft() + cell.getLeft();
            int top = row.getTop() + cell.getTop();
            if (listX >= left && listX < left + cell.getWidth()
                    && listY >= top && listY < top + cell.getHeight()) {
                return r.files.get(i);
            }
            int dx = Math.abs(listX - (left + cell.getWidth() / 2));
            if (dx < bestDx) {
                bestDx = dx;
                nearest = r.files.get(i);
            }
        }
        return nearest;
    }

    /**
     * 只重画这一行的选中框，<b>不能</b>调 notifyDataSetChanged：
     * 滑动过程中重建视图会把手指正按着的那格从窗口上摘掉，手势当场 CANCEL，选到一半就断。
     */
    private void repaintRow(int pos) {
        View child = list.getChildAt(pos - list.getFirstVisiblePosition());
        if (child == null) return;
        Object tag = child.getTag();
        if (!(tag instanceof RowCell)) return;
        RowCell rc = (RowCell) tag;
        for (Cell c : rc.cells) if (c.file != null) applyCellLook(c);
    }

    private void endDrag() {
        if (!dragging) return;
        dragging = false;
        dragLastFile = null;
        if (selected.isEmpty()) {
            exitSelect();
        } else {
            updateSelectCount();
            adapter.notifyDataSetChanged();
        }
    }

    /** 全选 / 取消全选：只挑文件，文件夹要选得自己点——免得一按全选把整天的文件夹也一起删了 */
    private void toggleSelectAll() {
        List<File> all = new ArrayList<>();
        for (File f : items) if (!f.isDirectory()) all.add(f);
        if (all.isEmpty()) return;
        if (selected.containsAll(all)) {
            selected.removeAll(all);
            if (selected.isEmpty()) {
                exitSelect();
                return;
            }
        } else {
            selected.addAll(all);
        }
        adapter.notifyDataSetChanged();
        updateSelectCount();
    }

    private void updateSelectCount() {
        int n = selected.size();
        if (selInfo != null) selInfo.setText("已选 " + n + " 项");
        if (countView != null) countView.setText("已选 " + n);
        if (selectAllChip != null) {
            int total = 0;
            boolean all = true;
            for (File f : items) {
                if (f.isDirectory()) continue;
                total++;
                if (!selected.contains(f)) all = false;
            }
            boolean fully = total > 0 && all;
            selectAllChip.setText(fully ? "取消全选" : "全选");
        }
    }

    private void toggleSelect(File f) {
        if (selected.contains(f)) selected.remove(f);
        else selected.add(f);
        adapter.notifyDataSetChanged();
        if (selected.isEmpty()) exitSelect();
        else updateSelectCount();
    }

    private void exitSelect() {
        selecting = false;
        dragging = false;
        dragLastFile = null;
        selected.clear();
        selectRow.setVisibility(View.GONE);
        actionsRow.setVisibility(View.VISIBLE);
        reload();
    }

    private void showSort() {
        String[] opts = {"名称升序", "名称降序", "时间新→旧", "时间旧→新"};
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle("排序")
                .setSingleChoiceItems(opts, sortMode, (d, which) -> {
                    sortMode = which;
                    reloadTop();
                    d.dismiss();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void newFolder() {
        final EditText et = new EditText(this);
        et.setHint("文件夹名称");
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle("新建文件夹")
                .setView(et)
                .setPositiveButton("创建", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty()) return;
                    File f = new File(current, n);
                    if (f.mkdirs()) {
                        Toast.makeText(this, "已创建", Toast.LENGTH_SHORT).show();
                        reload();
                    } else {
                        Toast.makeText(this, "创建失败（可能重名）", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void importFiles() {
        try {
            Intent it = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            it.addCategory(Intent.CATEGORY_OPENABLE);
            it.setType("*/*");
            it.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            startActivityForResult(it, REQ_IMPORT);
        } catch (Throwable t) {
            Toast.makeText(this, "无法打开文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_GALLERY_DELETE) {
            // 系统那张「删除确认」点没点允许都不影响本地删除，这里只是刷一下列表
            reload();
            return;
        }
        if (requestCode != REQ_IMPORT || resultCode != RESULT_OK || data == null) return;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                uris.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        int ok = 0;
        for (Uri u : uris) {
            try (InputStream in = getContentResolver().openInputStream(u)) {
                if (in == null) continue;
                String name = "import_" + System.currentTimeMillis() + "_" + ok + ".jpg";
                File dst = new File(current, name);
                try (OutputStream out = new FileOutputStream(dst)) {
                    byte[] buf = new byte[16384];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                ok++;
            } catch (Throwable ignored) {
            }
        }
        Toast.makeText(this, "导入 " + ok + " 个文件", Toast.LENGTH_SHORT).show();
        reload();
    }

    private void play(File f) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f);
            Intent it = new Intent(Intent.ACTION_VIEW);
            it.setDataAndType(uri, "video/*");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(it);
        } catch (Throwable t) {
            Toast.makeText(this, "没有可用的播放器", Toast.LENGTH_SHORT).show();
        }
    }

    private void showFullImage(final File f) {
        final FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(0xFF000000);
        // 支持双指捏合放大 / 双击缩放 / 放大后单指拖动
        final ZoomImageView iv = new ZoomImageView(this);
        overlay.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部操作提示：进来看图时出现两秒半，之后自己淡掉，不挡画面
        final TextView hint = new TextView(this);
        hint.setText("双指放大 · 双击缩放 · 单击关闭");
        hint.setTextSize(12);
        hint.setTextColor(0xB3F3EDE1);
        hint.setLetterSpacing(0.06f);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = dp(30);
        overlay.addView(hint, hlp);

        // 底部条：左手边「分享」直接丢给微信/QQ 等，右手边关闭
        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.HORIZONTAL);
        bottom.setGravity(Gravity.CENTER_VERTICAL);

        TextView share = new TextView(this);
        share.setText("分享");
        share.setTextSize(14);
        share.setTextColor(TEXT);
        share.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                android.graphics.Typeface.BOLD));
        share.setLetterSpacing(0.08f);
        share.setBackgroundResource(R.drawable.bg_album_chip);
        share.setMinHeight(dp(38));
        share.setPadding(dp(20), dp(8), dp(20), dp(8));
        share.setOnClickListener(v -> shareFiles(new ArrayList<>(java.util.Collections.singletonList(f)), "分享"));

        TextView close = new TextView(this);
        close.setText("关闭");
        close.setTextSize(14);
        close.setTextColor(TEXT);
        close.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                android.graphics.Typeface.BOLD));
        close.setLetterSpacing(0.08f);
        close.setBackgroundResource(R.drawable.bg_album_chip);
        close.setMinHeight(dp(38));
        close.setPadding(dp(20), dp(8), dp(20), dp(8));

        View spacer = new View(this);
        bottom.addView(share);
        bottom.addView(spacer, new LinearLayout.LayoutParams(0, dp(1), 1f));
        bottom.addView(close);

        FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.gravity = Gravity.BOTTOM;
        blp.leftMargin = dp(16);
        blp.rightMargin = dp(16);
        blp.bottomMargin = dp(26);
        overlay.addView(bottom, blp);

        final ViewGroup contentRoot = findViewById(android.R.id.content);
        contentRoot.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        close.setOnClickListener(v -> contentRoot.removeView(overlay));
        // 放大状态下单击先退出放大；没放大才是关闭（双击放大优先，这里等判定窗口过去才触发）
        iv.setSingleTapAction(() -> {
            if (iv.isZoomed()) {
                iv.resetZoom();
            } else {
                contentRoot.removeView(overlay);
            }
        });
        hint.animate().alpha(0f).setStartDelay(2400).setDuration(600).start();

        // 全尺寸 JPEG 解码别压在主线程，先出黑底再补图。
        // 解码上限给到 2048：看图时能放大，1440 撑不住 2 倍以上。
        thumbExecutor.execute(() -> {
            final Bitmap bm = decode(f, 2048);
            if (bm == null) return;
            ui.post(() -> {
                if (overlay.getParent() != null) iv.setImageBitmap(bm);
            });
        });
    }

    private void deleteSelected() {
        if (selected.isEmpty()) return;
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setMessage("删除选中的 " + selected.size() + " 项？\n手机相册里的同一张也会一起删掉。")
                .setPositiveButton("删除", (d, w) -> {
                    List<File> targets = new ArrayList<>(selected);
                    // 先甩掉系统相册那份，再删本地：本地文件一删就拿不到文件名对账了
                    GallerySync.DeleteResult mirror = GallerySync.deletePublic(this, targets);
                    int n = 0;
                    for (File f : targets) {
                        if (deleteTree(f)) n++;
                    }
                    Toast.makeText(this, "已删除 " + n + " 项", Toast.LENGTH_SHORT).show();
                    exitSelect();
                    askGalleryDelete(mirror);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * 系统相册里那条不是本 App 建的（清过数据又装回、系统重扫过），
     * 只能走系统弹窗让用户按一下同意。API 30 以下没有这个接口，直接提示。
     */
    private void askGalleryDelete(GallerySync.DeleteResult r) {
        if (r == null || r.needConfirm.isEmpty()) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            Toast.makeText(this, "有 " + r.needConfirm.size() + " 张请在手机相册里手动删除",
                    Toast.LENGTH_LONG).show();
            return;
        }
        try {
            PendingIntent pi = MediaStore.createDeleteRequest(getContentResolver(), r.needConfirm);
            startIntentSenderForResult(pi.getIntentSender(), REQ_GALLERY_DELETE, null, 0, 0, 0, null);
        } catch (Throwable t) {
            Toast.makeText(this, "有 " + r.needConfirm.size() + " 张请在手机相册里手动删除",
                    Toast.LENGTH_LONG).show();
        }
    }

    private boolean deleteTree(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteTree(k);
        }
        return f.delete();
    }

    /** copy=true 复制，否则移动 */
    private void moveSelected(final boolean copy) {
        if (selected.isEmpty()) return;
        final List<File> dirs = new ArrayList<>();
        collectDirs(root, dirs);
        String[] names = new String[dirs.size()];
        for (int i = 0; i < dirs.size(); i++) {
            names[i] = dirs.get(i).getAbsolutePath().replace(root.getAbsolutePath(), "相册");
        }
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle(copy ? "复制到" : "移动到")
                .setItems(names, (d, which) -> {
                    File target = dirs.get(which);
                    int n = 0;
                    for (File f : new ArrayList<>(selected)) {
                        if (copyOne(f, target, copy)) n++;
                    }
                    Toast.makeText(this, (copy ? "已复制 " : "已移动 ") + n + " 项",
                            Toast.LENGTH_SHORT).show();
                    exitSelect();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void collectDirs(File dir, List<File> out) {
        out.add(dir);
        File[] kids = dir.listFiles();
        if (kids == null) return;
        for (File k : kids) if (k.isDirectory()) collectDirs(k, out);
    }

    private boolean copyOne(File src, File targetDir, boolean copy) {
        try {
            File dst = new File(targetDir, src.getName());
            int i = 1;
            while (dst.exists()) {
                dst = new File(targetDir, stripExt(src.getName()) + "_" + (i++) + ext(src.getName()));
            }
            if (copy) {
                if (src.isDirectory()) return copyTree(src, dst);
                try (InputStream in = new FileInputStream(src);
                     OutputStream out = new FileOutputStream(dst)) {
                    byte[] buf = new byte[32768];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                return true;
            }
            return src.renameTo(dst);
        } catch (Throwable t) {
            return false;
        }
    }

    private boolean copyTree(File src, File dst) {
        try {
            if (src.isDirectory()) {
                if (!dst.mkdirs() && !dst.exists()) return false;
                File[] kids = src.listFiles();
                if (kids != null) for (File k : kids) copyTree(k, new File(dst, k.getName()));
                return true;
            }
            try (InputStream in = new FileInputStream(src);
                 OutputStream out = new FileOutputStream(dst)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private String stripExt(String n) {
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(0, i) : n;
    }

    private String ext(String n) {
        int i = n.lastIndexOf('.');
        return i > 0 ? n.substring(i) : "";
    }

    private void shareSelected() {
        shareFiles(new ArrayList<>(selected), "分享");
    }

    /** 顶栏「分享」：有选中就发选中的，否则发当前目录全部（先确认张数） */
    private void shareCurrent() {
        if (!selected.isEmpty()) {
            shareSelected();
            return;
        }
        final List<File> all = new ArrayList<>();
        for (File f : items) if (!f.isDirectory()) all.add(f);
        if (all.isEmpty()) {
            Toast.makeText(this, "这里还没有可分享的照片", Toast.LENGTH_SHORT).show();
            return;
        }
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setMessage("分享当前目录的 " + all.size() + " 项？")
                .setPositiveButton("分享", (d, w) -> shareFiles(all, "分享"))
                .setNegativeButton("取消", null)
                .show();
    }

    /** 统一的分享出口：单张走 ACTION_SEND，多张走 SEND_MULTIPLE，全部通过 FileProvider 授权 */
    private void shareFiles(List<File> files, String title) {
        ArrayList<Uri> uris = new ArrayList<>();
        boolean allImages = true;
        for (File f : files) {
            if (f.isDirectory()) continue;
            try {
                uris.add(FileProvider.getUriForFile(this, getPackageName() + ".fileprovider", f));
            } catch (Throwable ignored) {
                continue;
            }
            String n = f.getName().toLowerCase(Locale.US);
            if (!(n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                    || n.endsWith(".webp"))) allImages = false;
        }
        if (uris.isEmpty()) {
            Toast.makeText(this, "没有可分享的文件", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Intent it;
            if (uris.size() == 1) {
                it = new Intent(Intent.ACTION_SEND);
                it.putExtra(Intent.EXTRA_STREAM, uris.get(0));
            } else {
                it = new Intent(Intent.ACTION_SEND_MULTIPLE);
                it.putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris);
            }
            it.setType(allImages ? "image/*" : "*/*");
            it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(it, title));
        } catch (Throwable t) {
            Toast.makeText(this, "分享失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void exportSelected() {
        File outDir = new File("/sdcard/Download/DSH-Go/export");
        if (!outDir.exists() && !outDir.mkdirs()) {
            outDir = new File(getExternalFilesDir(null), "export");
            outDir.mkdirs();
        }
        int n = 0;
        for (File f : selected) {
            if (copyOne(f, outDir, true)) n++;
        }
        Toast.makeText(this, "已导出 " + n + " 项到\n" + outDir.getAbsolutePath(),
                Toast.LENGTH_LONG).show();
        exitSelect();
    }

    private void showItemMenu(final File f) {
        String[] ops = f.isDirectory()
                ? new String[]{"重命名", "删除"}
                : new String[]{"重命名", "分享", "删除"};
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setItems(ops, (d, which) -> {
                    String op = ops[which];
                    if (op.equals("重命名")) rename(f);
                    else if (op.equals("删除")) confirmDelete(f);
                    else share(f);
                }).show();
    }

    private void confirmDelete(final File f) {
        String extra = f.isDirectory() ? "" : "\n手机相册里的同一张也会一起删掉。";
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setMessage("删除 " + f.getName() + "？" + extra)
                .setPositiveButton("删除", (d, w) -> {
                    List<File> one = new ArrayList<>();
                    one.add(f);
                    GallerySync.DeleteResult mirror = GallerySync.deletePublic(this, one);
                    if (deleteTree(f)) {
                        Toast.makeText(this, "已删除", Toast.LENGTH_SHORT).show();
                        reload();
                        askGalleryDelete(mirror);
                    } else {
                        Toast.makeText(this, "删除失败", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void rename(final File f) {
        final EditText et = new EditText(this);
        et.setText(f.getName());
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle("重命名")
                .setView(et)
                .setPositiveButton("确定", (d, w) -> {
                    String n = et.getText().toString().trim();
                    if (n.isEmpty() || n.equals(f.getName())) return;
                    File dst = new File(f.getParentFile(), n);
                    if (f.renameTo(dst)) {
                        // 名字变了要跟着改相册连线，否则对账时会当成「应用内已删」
                        GallerySync.renameEntry(this, f.getName(), n);
                        Toast.makeText(this, "已重命名", Toast.LENGTH_SHORT).show();
                        reload();
                    } else {
                        Toast.makeText(this, "重命名失败", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void share(File f) {
        List<File> one = new ArrayList<>();
        one.add(f);
        shareFiles(one, "分享");
    }

    @Override
    public void onBackPressed() {
        if (selecting) {
            exitSelect();
            return;
        }
        if (!current.equals(root) && current.getParentFile() != null) {
            current = current.getParentFile();
            reload();
            return;
        }
        super.onBackPressed();
    }

    private Bitmap decode(File f, int targetW) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), o);
            int sample = 1;
            while (o.outWidth / sample > targetW) sample *= 2;
            BitmapFactory.Options real = new BitmapFactory.Options();
            real.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), real);
        } catch (Throwable t) {
            return null;
        }
    }

    private String cacheKey(File f) {
        return f.getAbsolutePath() + "|" + f.lastModified();
    }

    /** 视频取首帧并压到 320px 级别，图片直接采样解码 */
    private Bitmap decodeVideoFrame(File f, int targetW) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(f.getAbsolutePath());
            String dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
            if (dur != null) {
                try {
                    videoDurations.put(cacheKey(f), Long.parseLong(dur));
                } catch (NumberFormatException ignored) {
                }
            }
            Bitmap bm = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
            if (bm == null) return null;
            int w = bm.getWidth();
            if (w > targetW) {
                int h = Math.max(1, Math.round(bm.getHeight() * (targetW / (float) w)));
                Bitmap scaled = Bitmap.createScaledBitmap(bm, targetW, h, true);
                if (scaled != bm) bm.recycle();
                bm = scaled;
            }
            return bm;
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static String fmtDuration(long ms) {
        long total = Math.max(0, ms) / 1000;
        long m = total / 60, s = total % 60;
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    /**
     * 录像走的是分片 MP4，容器里没有总时长（METADATA_KEY_DURATION 恒为 0），
     * 这时候显示 "0:00" 是假信息，直接标"视频"更诚实。
     */
    private static String videoBadge(Long durMs) {
        if (durMs == null || durMs <= 0) return "▶ 视频";
        return "▶ " + fmtDuration(durMs);
    }

    /** 一格里的全部子视图，复用而不是每次新建 */
    private static class Cell {
        FrameLayout box;
        ImageView image;
        TextView dirLabel;
        TextView badge;
        String bound;   // 当前绑定的缓存 key，用来丢弃迟到的解码结果
        File file;      // 当前这格对应的文件，滑动选时靠它就地重画选中框
    }

    /** 一行三格。ListView 回收的是整行，格子里再各自复用 */
    private static class RowCell {
        LinearLayout row;
        final Cell[] cells = new Cell[3];
    }

    private class AlbumAdapter extends BaseAdapter {
        private static final int TYPE_HEADER = 0;
        private static final int TYPE_ROW = 1;

        @Override
        public int getCount() {
            return rows.size();
        }

        @Override
        public Object getItem(int position) {
            return rows.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public int getViewTypeCount() {
            return 2;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).header ? TYPE_HEADER : TYPE_ROW;
        }

        private Cell buildCell() {
            Cell c = new Cell();
            FrameLayout box = new FrameLayout(AlbumActivity.this);
            box.setPadding(dp(4), dp(4), dp(4), dp(4));
            c.box = box;

            c.image = new ImageView(AlbumActivity.this);
            c.image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            box.addView(c.image, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            c.dirLabel = new TextView(AlbumActivity.this);
            c.dirLabel.setTextSize(11);
            c.dirLabel.setTextColor(TEXT);
            c.dirLabel.setGravity(Gravity.CENTER);
            c.dirLabel.setVisibility(View.GONE);
            box.addView(c.dirLabel, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            c.badge = new TextView(AlbumActivity.this);
            c.badge.setTextSize(9);
            c.badge.setTextColor(TEXT);
            c.badge.setTypeface(android.graphics.Typeface.MONOSPACE,
                    android.graphics.Typeface.BOLD);
            c.badge.setLetterSpacing(0.06f);
            GradientDrawable bb = new GradientDrawable();
            bb.setColor(0xB3101013);
            bb.setCornerRadius(dp(2));
            c.badge.setBackground(bb);
            c.badge.setPadding(dp(4), dp(1), dp(4), dp(1));
            c.badge.setVisibility(View.GONE);
            FrameLayout.LayoutParams blp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.gravity = Gravity.BOTTOM | Gravity.START;
            blp.leftMargin = dp(7);
            blp.bottomMargin = dp(7);
            box.addView(c.badge, blp);
            // 长按时顺着 Tag 找回这一格；滑动选也靠它就地改选中框，不必重建视图
            box.setTag(c);
            return c;
        }

        private RowCell buildRow() {
            RowCell rc = new RowCell();
            LinearLayout row = new LinearLayout(AlbumActivity.this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            rc.row = row;
            for (int i = 0; i < 3; i++) {
                Cell c = buildCell();
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, dp(120), 1f);
                lp.rightMargin = i < 2 ? dp(6) : 0;
                row.addView(c.box, lp);
                rc.cells[i] = c;
            }
            row.setTag(rc);
            return rc;
        }

        /** 日期分隔条：左砖红竖条 + 日期 + 星期/张数，右侧「分享」章一键发这一天 */
        private View buildHeader(final Row r) {
            LinearLayout box = new LinearLayout(AlbumActivity.this);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setPadding(dp(8), dp(16), dp(2), dp(7));

            View bar = new View(AlbumActivity.this);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(RED);
            bg.setCornerRadius(dp(1));
            bar.setBackground(bg);
            box.addView(bar, new LinearLayout.LayoutParams(dp(3), dp(15)));

            LinearLayout textCol = new LinearLayout(AlbumActivity.this);
            textCol.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(9);
            box.addView(textCol, tlp);

            TextView date = new TextView(AlbumActivity.this);
            date.setText(r.title);
            date.setTextSize(15);
            date.setTextColor(TEXT);
            date.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                    android.graphics.Typeface.BOLD));
            date.setLetterSpacing(0.08f);
            textCol.addView(date);

            TextView meta = new TextView(AlbumActivity.this);
            meta.setText(r.meta);
            meta.setTextSize(8);
            meta.setTextColor(ACCENT);
            meta.setTypeface(android.graphics.Typeface.MONOSPACE);
            meta.setLetterSpacing(0.16f);
            meta.setPadding(0, dp(2), 0, 0);
            textCol.addView(meta);

            TextView share = new TextView(AlbumActivity.this);
            share.setText("分享");
            share.setTextSize(11);
            share.setGravity(Gravity.CENTER);
            share.setTextColor(TEXT);
            share.setTypeface(android.graphics.Typeface.create("sans-serif-condensed",
                    android.graphics.Typeface.BOLD));
            share.setLetterSpacing(0.08f);
            share.setBackgroundResource(R.drawable.bg_album_chip);
            share.setMinHeight(dp(28));
            share.setPadding(dp(12), dp(4), dp(12), dp(4));
            share.setOnClickListener(v -> shareFiles(r.files, "分享这一天"));
            box.addView(share);

            return box;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Row r = rows.get(position);
            if (r.header) return buildHeader(r);

            RowCell rc;
            if (convertView instanceof LinearLayout && convertView.getTag() instanceof RowCell) {
                rc = (RowCell) convertView.getTag();
            } else {
                rc = buildRow();
            }
            for (int i = 0; i < 3; i++) {
                Cell c = rc.cells[i];
                if (i >= r.files.size()) {
                    c.bound = null;
                    c.file = null;
                    c.box.setVisibility(View.INVISIBLE);
                    c.box.setOnClickListener(null);
                    c.box.setOnLongClickListener(null);
                    c.image.setImageDrawable(null);
                    c.dirLabel.setVisibility(View.GONE);
                    c.badge.setVisibility(View.GONE);
                    continue;
                }
                bindCell(c, r.files.get(i));
            }
            return rc.row;
        }

        private void bindCell(final Cell c, final File f) {
            FrameLayout box = c.box;
            box.setVisibility(View.VISIBLE);
            c.file = f;
            box.setOnClickListener(v -> onFileClick(f));
            box.setOnLongClickListener(v -> {
                beginDragSelect(f, box);
                return true;
            });
            applyCellLook(c);

            if (f.isDirectory()) {
                c.bound = null;
                c.image.setImageDrawable(null);
                c.badge.setVisibility(View.GONE);
                c.image.setVisibility(View.GONE);
                c.dirLabel.setText("📁\n" + f.getName());
                c.dirLabel.setVisibility(View.VISIBLE);
                return;
            }

            final boolean video = isVideoName(f.getName());
            final String key = cacheKey(f);
            c.bound = key;
            c.dirLabel.setVisibility(View.GONE);
            c.image.setVisibility(View.VISIBLE);

            Bitmap cached = thumbCache.get(key);
            if (cached != null) {
                c.image.setImageBitmap(cached);
            } else {
                c.image.setImageDrawable(null);     // 先清掉，避免显示上一格的图
                loadThumbAsync(f, key, c, video);
            }

            if (video) {
                c.badge.setText(videoBadge(videoDurations.get(key)));
                c.badge.setVisibility(View.VISIBLE);
            } else {
                c.badge.setVisibility(View.GONE);
            }
        }
    }

    private void loadThumbAsync(final File f, final String key, final Cell cell, final boolean video) {
        thumbExecutor.execute(() -> {
            final Bitmap bm = video ? decodeVideoFrame(f, 320) : decode(f, 320);
            if (bm != null) thumbCache.put(key, bm);
            final Long dur = video ? videoDurations.get(key) : null;
            ui.post(() -> {
                if (key.equals(cell.bound) && bm != null) {
                    cell.image.setImageBitmap(bm);
                }
                if (video && key.equals(cell.bound) && dur != null) {
                    cell.badge.setText(videoBadge(dur));
                }
            });
        });
    }

    @Override
    protected void onDestroy() {
        thumbExecutor.shutdownNow();
        thumbCache.evictAll();
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    /** 选中态就是一道琥珀描边，跟相机页的方章同一套语言。滑动选时反复调用它重画 */
    private void applyCellLook(Cell c) {
        if (c == null || c.box == null) return;
        boolean on = c.file != null && selected.contains(c.file);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(CARD);
        bg.setCornerRadius(dp(2));
        bg.setStroke(dp(2), on ? ACCENT : 0x00000000);
        c.box.setBackground(bg);
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
