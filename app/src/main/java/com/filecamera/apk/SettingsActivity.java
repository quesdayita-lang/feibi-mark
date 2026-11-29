package com.filecamera.apk;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 设置页 · 铅印海报版式 + 自动保存。
 *
 * <p>三件事和旧版不同：
 * <ol>
 *     <li><b>分类</b>：拍摄 / 水印 / 存储 / 系统，四个页签分开，不再一条长滚动；</li>
 *     <li><b>自动保存</b>：开关点一下即写、输入框停手 400ms 即写、点模板即生效，
 *         页面底部没有「保存」按钮，右上角只有「完成」；</li>
 *     <li><b>纸感</b>：墨底 + 奶油纸卡片 + 砖红编号 + 等宽小字，和相机页同一套语言。</li>
 * </ol>
 */
public class SettingsActivity extends Activity {

    private static final String PREFS = "watermark_settings";

    // ---- 设计令牌（与 colors.xml 同一套值）----
    private static final int INK = 0xFF101013;
    private static final int PAPER = 0xFFEDE3D0;
    private static final int PAPER_INK = 0xFF15140F;
    private static final int PAPER_SUB = 0xFF6B6350;
    private static final int RED = 0xFFA8352A;
    private static final int AMBER = 0xFFD99B3C;

    private static final int REQ_LOGO = 1001;
    private static final int REQ_STORAGE = 1002;

    private JSONObject config;
    private int wmStyle = 1;
    private boolean watermarkMode;

    private String currentTab = "shoot";
    private LinearLayout tabRow;
    private LinearLayout contentHost;
    private TextView savedPill;

    private final Handler debounce = new Handler(Looper.getMainLooper());
    private Runnable pendingSave;
    private final java.util.concurrent.ExecutorService io =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "settings-io");
                t.setDaemon(true);
                return t;
            });

    // 水印页的视图引用（切页时会清空，避免持有已移除的视图）
    private EditText chipInput, footerInput, staffNameInput, staffIdInput;
    private EditText titleInput, contentInput, deptInput;
    private EditText locationInput;
    private TextView scaleValueLabel;
    private TextView logoHint, logoReset;
    private android.widget.ImageView logoThumb;
    private android.widget.ImageView cardA, cardB, cardC, cardD, cardE;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        watermarkMode = getIntent().getBooleanExtra("watermark_only", false);
        loadConfig();
        JSONObject pp = HotDev.punchPrefs(this);
        if (pp == null) pp = HotDev.punch();
        if (pp != null) wmStyle = pp.optInt("styleId", 1);

        setContentView(buildRoot());
        showTab(watermarkMode ? "watermark" : "shoot");
    }

    /** 关页面时带一次淡出，和相机页的淡入对称。 */
    private void closeWithFade() {
        finish();
        overridePendingTransition(R.anim.fade_in, R.anim.fade_out);
    }

    @Override
    public void onBackPressed() {
        // 自动保存：返回键只关页面，不需要「是否保存」的确认
        closeWithFade();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        debounce.removeCallbacksAndMessages(null);
    }

    private void loadConfig() {
        try {
            config = new JSONObject(WatermarkConfigManager.getInstance(this).getConfig());
        } catch (Throwable t) {
            config = new JSONObject();
        }
    }

    // region --- 骨架 ---

    private View buildRoot() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(INK);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        root.addView(col, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        col.addView(buildHeader());
        tabRow = new LinearLayout(this);
        tabRow.setOrientation(LinearLayout.HORIZONTAL);
        col.addView(tabRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));

        View rule = new View(this);
        rule.setBackgroundColor(0xFF2B2B31);
        col.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1)));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        contentHost = new LinearLayout(this);
        contentHost.setOrientation(LinearLayout.VERTICAL);
        contentHost.setPadding(dp(14), dp(14), dp(14), dp(40));
        scroll.addView(contentHost);
        col.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        savedPill = new TextView(this);
        savedPill.setText("已自动保存");
        savedPill.setTextSize(11);
        savedPill.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        savedPill.setLetterSpacing(0.1f);
        savedPill.setTextColor(PAPER_INK);
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(PAPER);
        pillBg.setCornerRadius(dp(2));
        pillBg.setStroke(dp(1), 0xFF15140F);
        savedPill.setBackground(pillBg);
        savedPill.setPadding(dp(14), dp(7), dp(14), dp(7));
        savedPill.setVisibility(View.GONE);
        FrameLayout.LayoutParams pillLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        pillLp.bottomMargin = dp(26);
        root.addView(savedPill, pillLp);

        return root;
    }

    private View buildHeader() {
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(dp(10), dp(10), dp(12), dp(10));
        head.setBackgroundColor(INK);

        TextView back = new TextView(this);
        back.setText("←");
        back.setTextSize(22);
        back.setTextColor(0xFFF3EDE1);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(8), 0, dp(10), 0);
        back.setOnClickListener(v -> closeWithFade());
        head.addView(back);

        View bar = new View(this);
        bar.setBackgroundColor(RED);
        head.addView(bar, new LinearLayout.LayoutParams(dp(3), dp(28)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(8);
        head.addView(titles, tlp);

        TextView title = new TextView(this);
        title.setText(watermarkMode ? "水印设置" : "设置");
        title.setTextSize(19);
        title.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        title.setLetterSpacing(0.08f);
        title.setTextColor(0xFFF3EDE1);
        title.setIncludeFontPadding(false);
        titles.addView(title);

        TextView sub = new TextView(this);
        sub.setText(watermarkMode ? "WATERMARK · 改动即时生效" : "SETTINGS · 改动即时生效，无需保存");
        sub.setTextSize(7);
        sub.setTypeface(Typeface.MONOSPACE);
        sub.setLetterSpacing(0.16f);
        sub.setTextColor(AMBER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(3);
        titles.addView(sub, slp);

        View spacer = new View(this);
        head.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView done = new TextView(this);
        done.setText("完成");
        done.setTextSize(12);
        done.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        done.setLetterSpacing(0.12f);
        done.setTextColor(0xFFF3EDE1);
        GradientDrawable dbg = new GradientDrawable();
        dbg.setColor(Color.TRANSPARENT);
        dbg.setStroke(dp(1), 0x66F3EDE1);
        dbg.setCornerRadius(dp(2));
        done.setBackground(dbg);
        done.setPadding(dp(14), dp(7), dp(14), dp(7));
        done.setOnClickListener(v -> closeWithFade());
        head.addView(done);

        return head;
    }

    private List<String[]> tabs() {
        List<String[]> list = new ArrayList<>();
        if (watermarkMode) {
            list.add(new String[]{"watermark", "01", "水印"});
            list.add(new String[]{"system", "02", "系统"});
            return list;
        }
        list.add(new String[]{"shoot", "01", "拍摄"});
        list.add(new String[]{"watermark", "02", "水印"});
        list.add(new String[]{"storage", "03", "存储"});
        list.add(new String[]{"system", "04", "系统"});
        return list;
    }

    private void showTab(String key) {
        currentTab = key;
        // 切页时先落一次待保存的输入，避免「刚打完字就切页」丢内容
        flushPending();

        chipInput = footerInput = staffNameInput = staffIdInput = null;
        titleInput = contentInput = deptInput = null;
        scaleValueLabel = null;
        logoThumb = null;
        logoHint = logoReset = null;
        cardA = cardB = cardC = cardD = cardE = null;

        tabRow.removeAllViews();
        for (String[] tab : tabs()) {
            tabRow.addView(tabView(tab[1], tab[2], tab[0].equals(key)), tabParams());
        }

        contentHost.removeAllViews();
        if ("shoot".equals(key)) buildShootTab();
        else if ("watermark".equals(key)) buildWatermarkTab();
        else if ("storage".equals(key)) buildStorageTab();
        else buildSystemTab();
    }

    private LinearLayout.LayoutParams tabParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        return lp;
    }

    private View tabView(final String index, final String label, boolean selected) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(selected ? PAPER : INK);
        box.setOnClickListener(v -> showTab(keyOf(label)));

        TextView idx = new TextView(this);
        idx.setText(index);
        idx.setTextSize(8);
        idx.setTypeface(Typeface.MONOSPACE);
        idx.setLetterSpacing(0.2f);
        idx.setGravity(Gravity.CENTER);
        idx.setTextColor(selected ? RED : 0x66D99B3C);
        idx.setIncludeFontPadding(false);
        // 必须显式 WRAP_CONTENT：LinearLayout 里默认是 MATCH_PARENT，文字会贴到左边被裁
        box.addView(idx, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView txt = new TextView(this);
        txt.setText(label);
        txt.setTextSize(14);
        txt.setTypeface(Typeface.create("sans-serif-condensed",
                selected ? Typeface.BOLD : Typeface.NORMAL));
        txt.setLetterSpacing(0.08f);
        txt.setTextColor(selected ? PAPER_INK : 0x99F3EDE1);
        txt.setIncludeFontPadding(false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(2);
        box.addView(txt, tlp);

        View underline = new View(this);
        underline.setBackgroundColor(selected ? RED : Color.TRANSPARENT);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(dp(22), dp(2));
        ulp.topMargin = dp(4);
        box.addView(underline, ulp);
        box.setTag(selected);
        return box;
    }

    private String keyOf(String label) {
        if ("拍摄".equals(label)) return "shoot";
        if ("水印".equals(label)) return "watermark";
        if ("存储".equals(label)) return "storage";
        return "system";
    }

    // endregion

    // region --- 页签 01：拍摄 ---

    private void buildShootTab() {
        LinearLayout cam = card();
        sectionHeader(cam, "01", "拍摄", "SHUTTER / FORMAT");

        cam.addView(rowSwitch("拍照声音", "按下快门时播放系统提示音",
                camBool("shutter_sound", true),
                v -> putCamera("shutter_sound", v)));

        cam.addView(rowSwitch("同时保存无水印原图", "每张照片额外存一份 *_原图.jpg",
                camBool("save_original", false),
                v -> putCamera("save_original", v)));

        cam.addView(rowSwitch("照片带水印", "关掉后照片是干净画面（预览也会隐藏）",
                CameraPrefs.photoWatermark(this),
                v -> {
                    CameraPrefs.setPhotoWatermark(this, v);
                    saved();
                }));

        cam.addView(rowSwitch("录像烧水印", "边录边把水印合成进 MP4",
                CameraPrefs.videoWatermark(this),
                v -> {
                    CameraPrefs.setVideoWatermark(this, v);
                    saved();
                }));

        cam.addView(rowSwitch("照片按日期分文件夹", "DCIM/Camera/yyyyMMdd",
                CameraPrefs.dateFolder(this),
                v -> {
                    CameraPrefs.setDateFolder(this, v);
                    saved();
                }));

        contentHost.addView(cam, blockParams(12));

        LinearLayout fmt = card();
        sectionHeader(fmt, "02", "画幅与画质", "FORMAT / QUALITY");
        fmt.addView(segRow("照片画幅", new String[]{"16:9", "4:3", "1:1"},
                camString("proportion", "16:9"), value -> putCamera("proportion", value)));
        fmt.addView(segRow("录像画质", new String[]{"1080p", "720p"},
                CameraPrefs.videoQuality(this), value -> {
                    CameraPrefs.setVideoQuality(this, value);
                    saved();
                }));
        contentHost.addView(fmt, blockParams(10));

        LinearLayout color = card();
        sectionHeader(color, "03", "曝光与色彩", "EXPOSURE / COLOR");
        color.addView(segRow("曝光补偿",
                new String[]{"-2", "-1", "0", "+1", "+2"},
                evLabel(CameraPrefs.exposureIndex(this)),
                value -> {
                    CameraPrefs.setExposureIndex(this, evToIndex(value));
                    saved();
                }));
        color.addView(segRow("色彩风格",
                new String[]{"标准", "鲜艳", "柔和"},
                styleLabel(CameraPrefs.colorStyle(this)),
                value -> {
                    CameraPrefs.setColorStyle(this, styleKey(value));
                    saved();
                }));
        color.addView(note("曝光补偿实时生效，拍逆光 +1、拍白墙 -1；"
                + "色彩风格作用在成片上，原图始终是相机直出。"));
        contentHost.addView(color, blockParams(10));

        LinearLayout perf = card();
        sectionHeader(perf, "04", "性能", "PERFORMANCE");
        perf.addView(rowSwitch("低配机模式", "水印刷新降到 2 秒、JPEG 质量 85、录像默认 720p",
                CameraPrefs.lowSpec(this), v -> {
                    CameraPrefs.setLowSpec(this, v);
                    saved();
                    showTab("shoot");
                }));
        perf.addView(note("\u5f00\u542f\u540e\u4e3b\u7ebf\u7a0b\u538b\u529b\u66f4\u5c0f\uff0c"
                + "\u4e2d\u4f4e\u7aef\u673a\u578b\u66f4\u6d41\u7545\u3002"));
        contentHost.addView(perf, blockParams(10));
    }

    // endregion

    // region --- 曝光/色彩 的标签换算 ---

    /** 曝光索引（1/3 EV 步进）→ 选项文字；只有整档，所以直接除 3。 */
    private static String evLabel(int index) {
        int ev = Math.round(index / 3f);
        if (ev > 0) return "+" + ev;
        return String.valueOf(ev);
    }

    private static int evToIndex(String label) {
        try {
            return Integer.parseInt(label.trim()) * 3;
        } catch (Exception e) {
            return 0;
        }
    }

    private static String styleLabel(String key) {
        if ("vivid".equals(key)) return "鲜艳";
        if ("soft".equals(key)) return "柔和";
        return "标准";
    }

    private static String styleKey(String label) {
        if ("鲜艳".equals(label)) return "vivid";
        if ("柔和".equals(label)) return "soft";
        return "standard";
    }

    // endregion

    // region --- 页签 02：水印 ---

    private void buildWatermarkTab() {
        LinearLayout style = card();
        sectionHeader(style, "01", "样式", "TEMPLATE");

        LinearLayout r1 = new LinearLayout(this);
        r1.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r1lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(112));
        r1lp.topMargin = dp(10);
        cardA = templateThumb("打卡", 1);
        cardB = templateThumb("工程记录", 2);
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        half.rightMargin = dp(8);
        r1.addView(cardA, half);
        r1.addView(cardB, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        style.addView(r1, r1lp);

        LinearLayout r2 = new LinearLayout(this);
        r2.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r2lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(112));
        r2lp.topMargin = dp(8);
        cardC = templateThumb("极简", 3);
        cardD = templateThumb("台账", 4);
        LinearLayout.LayoutParams half2 = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        half2.rightMargin = dp(8);
        r2.addView(cardC, half2);
        r2.addView(cardD, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        style.addView(r2, r2lp);

        // 第三行：铅印海报 + 提示语。与上面两行同尺寸，避免整行卡片把 720×486 的缩略图
        // 按高度缩放后左右各留一大片米白空底（看着像"白板"）。
        LinearLayout r3 = new LinearLayout(this);
        r3.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams r3lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(112));
        r3lp.topMargin = dp(8);
        cardE = templateThumb("铅印海报", 5);
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        eLp.rightMargin = dp(8);
        r3.addView(cardE, eLp);
        TextView hint = note("点一下即生效，回到相机就能看到新样式。");
        hint.setGravity(Gravity.CENTER_VERTICAL);
        r3.addView(hint, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        style.addView(r3, r3lp);
        contentHost.addView(style, blockParams(0));

        LinearLayout words = card();
        sectionHeader(words, "02", "文字", "COPY");
        JSONObject punch = HotDev.punchPrefs(this);
        if (punch == null) punch = HotDev.punch();
        String chip = punch != null ? punch.optString("chip", "打卡") : "打卡";
        String footer = punch != null ? punch.optString("footer", "") : "";

        words.addView(rowSwitch("启用打卡水印", "总开关；关掉后照片不带任何水印",
                wmBool("enable", true), v -> putWatermark("enable", v)));

        chipInput = addInput(words, "打卡块文字", chip, "样式上那枚彩色小块里的字");
        footerInput = addInput(words, "落款文字", footer, "可空，例如单位/部门");
        contentHost.addView(words, blockParams(10));

        LinearLayout place = card();
        sectionHeader(place, "03", "位置", "LOCATION");
        locationInput = addInput(place, "自定义位置", CameraPrefs.customLocation(this),
                "留空则自动使用定位获取的地址");
        Button2 useGps = new Button2("恢复自动定位", false);
        LinearLayout.LayoutParams useGpsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        useGpsLp.topMargin = dp(8);
        useGps.view.setOnClickListener(v -> {
            locationInput.setText("");
            saved();
        });
        place.addView(useGps.view, useGpsLp);
        place.addView(note("填写后水印和照片都显示这里写的文字，不再等候 GPS 解析；清空即恢复自动定位。"));
        contentHost.addView(place, blockParams(10));

        LinearLayout staff = card();
        sectionHeader(staff, "04", "记录人", "OPERATOR");
        staffNameInput = addInput(staff, "姓名", CameraPrefs.staffName(this), "可空");
        staffIdInput = addInput(staff, "工号", CameraPrefs.staffId(this), "可空");
        staff.addView(note("填了才会出现在水印上；两项都空则不显示这一行。"));
        contentHost.addView(staff, blockParams(10));

        LinearLayout size = card();
        sectionHeader(size, "05", "大小", "SCALE");
        addScaleRow(size);
        size.addView(buildLogoRow(), blockParams(8));
        size.addView(note("也可以在相机页长按水印，直接拖动位置、双指缩放。"));
        contentHost.addView(size, blockParams(10));

        LinearLayout record = card();
        sectionHeader(record, "06", "工程记录字段", "FIELDS");
        titleInput = addInput(record, "标题",
                punch != null ? punch.optString("title", "") : "", "留空则不显示标题条");
        contentInput = addInput(record, "工作内容",
                punch != null ? punch.optString("content", "") : "", "留空则不显示这一行");
        deptInput = addInput(record, "责任单位",
                punch != null ? punch.optString("dept", "") : "", "留空则不显示这一行");
        contentHost.addView(record, blockParams(10));
    }

    /**
     * 「更换 LOGO」行：左边一格缩略图，右边标题 + 状态；点缩略图或整行都能换图。
     * 没有自定义时显示的就是水印上实际用的那张（默认是应用图标）。
     */
    private View buildLogoRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(8), 0, dp(4));

        logoThumb = new android.widget.ImageView(this);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(0x14000000);
        frame.setStroke(dp(1), 0x6615140F);
        frame.setCornerRadius(dp(2));
        logoThumb.setBackground(frame);
        logoThumb.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        logoThumb.setPadding(dp(5), dp(5), dp(5), dp(5));
        row.addView(logoThumb, new LinearLayout.LayoutParams(dp(56), dp(56)));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(12);
        row.addView(col, clp);

        TextView title = new TextView(this);
        title.setText("更换 LOGO");
        title.setTextSize(13);
        title.setTextColor(PAPER_INK);
        title.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        title.setLetterSpacing(0.06f);
        col.addView(title);

        logoHint = new TextView(this);
        logoHint.setTextSize(11);
        logoHint.setTextColor(PAPER_SUB);
        logoHint.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.topMargin = dp(3);
        col.addView(logoHint, hlp);

        logoReset = new TextView(this);
        logoReset.setText("恢复默认");
        logoReset.setTextSize(11);
        logoReset.setTextColor(RED);
        logoReset.setTypeface(Typeface.MONOSPACE);
        logoReset.setPadding(dp(8), dp(6), dp(4), dp(6));
        logoReset.setOnClickListener(v -> resetLogo());
        row.addView(logoReset);

        View.OnClickListener pick = v -> pickLogo();
        row.setOnClickListener(pick);
        logoThumb.setOnClickListener(pick);
        col.setOnClickListener(pick);

        refreshLogoThumb();
        return row;
    }

    /** 缩略图始终显示「水印上真正会画的那张」：自定义图 or 默认图标 */
    private void refreshLogoThumb() {
        if (logoThumb == null) return;
        Bitmap bm = null;
        try {
            bm = PunchWatermark.loadLogo(this, currentLogoPath());
        } catch (Throwable ignored) {
        }
        logoThumb.setImageBitmap(bm);
        boolean custom = customLogoFile().isFile();
        if (logoHint != null) {
            logoHint.setText(custom
                    ? "已使用自定义 LOGO，点缩略图更换"
                    : "当前是默认图标，点缩略图更换");
        }
        if (logoReset != null) {
            logoReset.setVisibility(custom ? View.VISIBLE : View.GONE);
        }
    }

    /** 和相机侧同一套取值：配置里的 logo，没写就取 header.icon.value */
    private String currentLogoPath() {
        try {
            String logo = config != null ? config.optString("logo", "") : "";
            if (logo != null && !logo.trim().isEmpty()) return logo;
            if (config != null && config.has("header")) {
                JSONObject header = config.optJSONObject("header");
                if (header != null) {
                    JSONObject icon = header.optJSONObject("icon");
                    if (icon != null && !icon.optString("value", "").trim().isEmpty()) {
                        return icon.optString("value", "");
                    }
                }
            }
            // 打卡排版以 punch.json 的 logo 为准（和相机侧 parseWatermark 一致）
            JSONObject punch = HotDev.punchPrefs(this);
            if (punch == null) punch = HotDev.punch();
            if (punch != null) {
                String pl = punch.optString("logo", "");
                if (pl != null && !pl.trim().isEmpty()) return pl;
            }
        } catch (Throwable ignored) {
        }
        // 返回空串：交给 PunchWatermark 走默认链（自定义 LOGO → 配置目录 logo.png → 应用图标）
        return "";
    }

    private java.io.File customLogoFile() {
        return new java.io.File(getFilesDir(), "dsh_logo.png");
    }

    private void resetLogo() {
        try {
            java.io.File f = customLogoFile();
            if (f.isFile() && !f.delete()) {
                Toast.makeText(this, "恢复失败，文件被占用", Toast.LENGTH_SHORT).show();
                return;
            }
            refreshLogoThumb();
            saved();
            Toast.makeText(this, "已恢复默认 LOGO", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            Toast.makeText(this, "恢复失败", Toast.LENGTH_SHORT).show();
        }
    }

    private void addScaleRow(LinearLayout parent) {
        scaleValueLabel = new TextView(this);
        scaleValueLabel.setText(String.format(java.util.Locale.US, "%.2f×", wmDouble("scale", 1.0)));
        scaleValueLabel.setTextSize(13);
        scaleValueLabel.setTypeface(Typeface.MONOSPACE);
        scaleValueLabel.setTextColor(RED);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText("整体缩放");
        label.setTextSize(15);
        label.setTextColor(PAPER_INK);
        top.addView(label, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(scaleValueLabel);
        LinearLayout.LayoutParams topLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        topLp.topMargin = dp(10);
        parent.addView(top, topLp);

        SeekBar bar = new SeekBar(this);
        double current = wmDouble("scale", 1.0);
        bar.setMax(140); // 40% - 180%
        bar.setProgress((int) Math.round((current - 0.4) * 100));
        bar.setPadding(0, dp(6), 0, 0);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (scaleValueLabel != null) {
                    scaleValueLabel.setText(String.format(java.util.Locale.US, "%.2f×",
                            (progress + 40) / 100.0));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar seekBar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar seekBar) {
                double v = (seekBar.getProgress() + 40) / 100.0;
                putWatermark("scale", v);
            }
        });
        parent.addView(bar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    // endregion

    // region --- 页签 03：存储 ---

    private void buildStorageTab() {
        LinearLayout photo = card();
        sectionHeader(photo, "01", "照片位置", "PHOTOS");

        TextView current = new TextView(this);
        current.setText("当前：" + storageSummary());
        current.setTextSize(12);
        current.setTextColor(PAPER_SUB);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(8);
        photo.addView(current, clp);

        Button2 pick = new Button2("选择照片存储位置", true);
        photo.addView(pick.view, blockParams(10));
        pick.view.setOnClickListener(v -> {
            try {
                android.content.Intent it = new android.content.Intent(
                        android.content.Intent.ACTION_OPEN_DOCUMENT_TREE);
                it.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                        | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        | android.content.Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
                startActivityForResult(it, REQ_STORAGE);
            } catch (Throwable t) {
                Toast.makeText(this, "打不开目录选择器", Toast.LENGTH_SHORT).show();
            }
        });

        Button2 test = new Button2("测试写入", false);
        photo.addView(test.view, blockParams(6));
        test.view.setOnClickListener(v -> testStorageWrite());

        Button2 clear = new Button2("恢复默认（DCIM/Camera）", false);
        photo.addView(clear.view, blockParams(6));
        clear.view.setOnClickListener(v -> {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove("custom_dir_uri").apply();
            saved();
            showTab("storage");
        });
        photo.addView(note("选了自定义目录后，照片不再写入 DCIM/Camera。"));
        contentHost.addView(photo, blockParams(0));

        LinearLayout cfg = card();
        sectionHeader(cfg, "02", "配置目录", "CONFIG");
        TextView mode = new TextView(this);
        mode.setText(storageModeSummary());
        mode.setTextSize(11);
        mode.setTypeface(Typeface.MONOSPACE);
        mode.setTextColor(PAPER_SUB);
        mode.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = dp(8);
        cfg.addView(mode, mlp);

        Button2 switchRoot = new Button2("切换配置目录", false);
        cfg.addView(switchRoot.view, blockParams(10));
        switchRoot.view.setOnClickListener(v -> showStorageModeDialog());
        cfg.addView(note("punch.json / logo.png 会自动补齐到新目录。"));
        contentHost.addView(cfg, blockParams(10));
    }

    private String storageModeSummary() {
        boolean shared = StoragePaths.usingShared();
        return "配置目录：" + (shared ? "共享目录" : "应用专属目录")
                + "\n" + StoragePaths.root().getAbsolutePath()
                + (shared ? "\n（需要「所有文件访问」权限）" : "\n（不需要任何存储权限）");
    }

    private String storageSummary() {
        String uri = getSharedPreferences(PREFS, MODE_PRIVATE).getString("custom_dir_uri", "");
        if (uri == null || uri.isEmpty()) return "DCIM/Camera（默认）";
        try {
            androidx.documentfile.provider.DocumentFile dir =
                    androidx.documentfile.provider.DocumentFile.fromTreeUri(this, android.net.Uri.parse(uri));
            return dir != null && dir.getName() != null ? dir.getName() : "已选择";
        } catch (Throwable t) {
            return "已选择";
        }
    }

    private void showStorageModeDialog() {
        boolean shared = StoragePaths.usingShared();
        String target = shared ? "应用专属目录（推荐，免权限）" : "共享目录 Download/DSH-Go/filecamera（方便电脑改配置）";
        new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle("切换配置目录")
                .setMessage("当前：" + (shared ? "共享目录" : "应用专属目录")
                        + "\n\n切换后将使用：" + target
                        + "\n\n配置与 LOGO 会自动补齐到新目录（只补缺失文件，不覆盖）。照片存放位置不受影响。")
                .setPositiveButton("切换", (d, w) -> {
                    StoragePaths.setMode(this, shared ? StoragePaths.MODE_APP : StoragePaths.MODE_SHARED);
                    saved();
                    showTab("storage");
                    Toast.makeText(this, "已切换，重启相机后生效", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void testStorageWrite() {
        String uriStr = getSharedPreferences(PREFS, MODE_PRIVATE).getString("custom_dir_uri", "");
        if (uriStr == null || uriStr.isEmpty()) {
            Toast.makeText(this, "请先选择文件夹", Toast.LENGTH_SHORT).show();
            return;
        }
        io.execute(() -> {
            String msg;
            try {
                androidx.documentfile.provider.DocumentFile dir =
                        androidx.documentfile.provider.DocumentFile.fromTreeUri(this,
                                android.net.Uri.parse(uriStr));
                if (dir == null || !dir.canWrite()) {
                    msg = "目录不可写：" + uriStr;
                } else {
                    androidx.documentfile.provider.DocumentFile f =
                            dir.createFile("text/plain", "dsh_test.txt");
                    if (f == null) {
                        msg = "createFile 返回 null（该目录不允许创建文件）";
                    } else {
                        try (java.io.OutputStream out = getContentResolver().openOutputStream(f.getUri())) {
                            out.write("ok".getBytes());
                        }
                        msg = "写入成功：" + dir.getName() + "/" + f.getName();
                    }
                }
            } catch (Throwable t) {
                msg = "写入失败：" + t;
            }
            final String m = msg;
            runOnUiThread(() -> new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                    .setTitle("存储测试").setMessage(m)
                    .setPositiveButton("好", null).show());
        });
    }

    // endregion

    // region --- 页签 04：系统 ---

    private void buildSystemTab() {
        LinearLayout key = card();
        sectionHeader(key, "01", "高德 Key", "AMAP WEB KEY");
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        final String savedKey = sp.getString("gaodeWebKey", "");
        EditText keyInput = addInput(key, "Web 服务 Key", savedKey,
                "用于逆地理编码（地址解析）");
        keyInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                final String v = s.toString().trim();
                schedulePending(() -> saveKey(v));
            }
        });

        Button2 test = new Button2("测试这个 Key", false);
        key.addView(test.view, blockParams(10));
        test.view.setOnClickListener(v -> runKeyTest(keyInput.getText().toString().trim()));

        // 一键入口：去申请 / 从剪贴板粘贴。32 位手打不现实，这两条路才是主力。
        LinearLayout importRow = new LinearLayout(this);
        importRow.setOrientation(LinearLayout.HORIZONTAL);
        Button2 applyBtn = new Button2("高德地图申请", false);
        Button2 pasteBtn = new Button2("粘贴导入", false);
        LinearLayout.LayoutParams halfA = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfA.topMargin = dp(10);
        importRow.addView(applyBtn.view, halfA);
        LinearLayout.LayoutParams halfB = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        halfB.topMargin = dp(10);
        halfB.leftMargin = dp(8);
        importRow.addView(pasteBtn.view, halfB);
        key.addView(importRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        applyBtn.view.setOnClickListener(v -> KeyImport.openApplyPage(this));
        pasteBtn.view.setOnClickListener(v -> importKeyFromClipboard(keyInput));

        if (savedKey == null || savedKey.trim().length() != 32) {
            key.addView(alertNote("还没配置 Key：位置和天气会是空的。"
                    + "点「高德地图申请」拿一串 Key，复制后回来点「粘贴导入」，一秒填好。"));
        }
        key.addView(note("只保存在本机应用内，不写公共目录；重装或清除数据后需要重新填写。"));
        contentHost.addView(key, blockParams(0));

        LinearLayout about = card();
        sectionHeader(about, "02", "关于", "ABOUT");
        about.addView(infoRow("应用", "菲比印记 / FileCamera"));
        about.addView(infoRow("版本", versionText()));
        about.addView(infoRow("包名", getPackageName()));
        about.addView(note("拍摄的照片同时写入相册与本地档案库；水印样式在相机页可长按调整位置。"));
        contentHost.addView(about, blockParams(10));
    }

    private String versionText() {
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return info.versionName + " (" + info.getLongVersionCode() + ")";
        } catch (Throwable t) {
            return "-";
        }
    }

    private View infoRow(String label, String value) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(9), 0, dp(9));
        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(13);
        l.setTextColor(PAPER_SUB);
        row.addView(l, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(12);
        v.setTypeface(Typeface.MONOSPACE);
        v.setTextColor(PAPER_INK);
        row.addView(v);
        return row;
    }

    private void runKeyTest(final String key) {
        Toast.makeText(this, "测试中…", Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
            sp.edit().putString("gaodeWebKey", key).apply();
            String result;
            try {
                result = GaodeApi.getAddressFromGps(SettingsActivity.this, 104.0836, 30.4239);
            } catch (Throwable t) {
                result = "调用失败: " + t;
            }
            final String r = result == null ? "无结果" : result;
            runOnUiThread(() -> new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                    .setTitle("Key 测试结果").setMessage(r)
                    .setPositiveButton("知道了", null).show());
        });
    }

    /** 剪贴板里读到 32 位 Key 就直接填，省得手打。 */
    private void importKeyFromClipboard(EditText target) {
        String key = KeyImport.clipboardKey(this);
        if (key == null) {
            new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                    .setTitle("剪切板里没找到 Key")
                    .setMessage("先在高德控制台把那串 32 位的 Key 复制下来，再点一次。")
                    .setPositiveButton("知道了", null)
                    .setNeutralButton("去申请", (d, w) -> KeyImport.openApplyPage(this))
                    .show();
            return;
        }
        applyImportedKey(target, key);
    }

    /** 导入后立刻落盘（不走 400ms 防抖），避免用户填完马上退出。 */
    private void applyImportedKey(EditText target, String key) {
        getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putString("gaodeWebKey", key).apply();
        if (target != null) {
            target.setText(key);
        } else if ("system".equals(currentTab)) {
            showTab("system");
        }
        saved();
        Toast.makeText(this, "已填入 " + KeyImport.mask(key), Toast.LENGTH_SHORT).show();
    }

    /** 卡片里的红色小提醒，用来顶「还没配置」这类状态。 */
    private TextView alertNote(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(11);
        t.setTextColor(RED);
        t.setLineSpacing(dp(2), 1f);
        t.setPadding(0, dp(8), 0, 0);
        return t;
    }

    // endregion

    // region --- 自动保存 ---

    /** 统一的「已保存」提示：底部纸片淡出。 */
    private void saved() {
        if (savedPill == null) return;
        savedPill.animate().cancel();
        savedPill.setVisibility(View.VISIBLE);
        savedPill.setAlpha(1f);
        savedPill.animate().alpha(0f).setStartDelay(900).setDuration(280)
                .withEndAction(() -> {
                    if (savedPill != null) savedPill.setVisibility(View.GONE);
                }).start();
    }

    /** 防抖落盘：输入框停手 400ms 才写，避免每敲一个字都写一次配置。 */
    private void schedulePending(Runnable action) {
        if (pendingSave != null) debounce.removeCallbacks(pendingSave);
        pendingSave = () -> {
            try {
                action.run();
                saved();
            } catch (Throwable t) {
                Toast.makeText(this, "保存失败：" + t, Toast.LENGTH_SHORT).show();
            }
        };
        debounce.postDelayed(pendingSave, 400);
    }

    /** 立刻执行待保存动作（切页/退出前调用）。 */
    private void flushPending() {
        if (pendingSave != null) {
            debounce.removeCallbacks(pendingSave);
            Runnable r = pendingSave;
            pendingSave = null;
            try {
                r.run();
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        flushPending();
    }

    // ---- 具体落盘动作 ----

    private void putCamera(String key, Object value) {
        try {
            JSONObject c = config.optJSONObject("camera");
            if (c == null) {
                c = new JSONObject();
                config.put("camera", c);
            }
            c.put(key, value);
            WatermarkConfigManager.getInstance(this).saveConfig(config.toString());
            saved();
        } catch (Throwable t) {
            Toast.makeText(this, "保存失败：" + t, Toast.LENGTH_SHORT).show();
        }
    }

    private void putWatermark(String key, Object value) {
        try {
            JSONObject w = config.optJSONObject("watermark");
            if (w == null) {
                w = new JSONObject();
                config.put("watermark", w);
            }
            w.put(key, value);
            WatermarkConfigManager.getInstance(this).saveConfig(config.toString());
            saved();
        } catch (Throwable t) {
            Toast.makeText(this, "保存失败：" + t, Toast.LENGTH_SHORT).show();
        }
    }

    /** 打卡文字 / 落款 / 记录人 / 工程字段：一次性写入偏好 + 配置目录备份。 */
    private void savePunch(String chip, String footer, String title, String content, String dept) {
        HotDev.savePunchPrefs(this, chip, footer, wmStyle, title, content, dept);
        io.execute(() -> HotDev.savePunch(chip, footer, null, wmStyle, title, content, dept));
    }

    private void saveStaff(String name, String id) {
        CameraPrefs.setStaff(this, name, id);
    }

    private void saveKey(String key) {
        // 只写应用私有偏好；不再往公共目录备份，避免重装/清数据后 Key 自己"复活"
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString("gaodeWebKey", key).apply();
    }

    private String textOf(EditText e) {
        return e == null ? null : e.getText().toString().trim();
    }

    private void schedulePunchSave() {
        // 先把值读出来再延时：这样切页/销毁视图后也不会 NPE
        final String chip = textOf(chipInput);
        final String footer = textOf(footerInput);
        final String title = textOf(titleInput);
        final String content = textOf(contentInput);
        final String dept = textOf(deptInput);
        final String staffName = textOf(staffNameInput);
        final String staffId = textOf(staffIdInput);
        final String location = textOf(locationInput);
        schedulePending(() -> {
            savePunch(chip, footer,
                    title == null ? "" : title,
                    content == null ? "" : content,
                    dept == null ? "" : dept);
            if (staffName != null || staffId != null) saveStaff(staffName, staffId);
            CameraPrefs.setCustomLocation(this, location);
        });
    }

    // endregion

    // region --- 视图构件 ---

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        int p = dp(14);
        c.setPadding(p, dp(12), p, dp(14));
        c.setBackgroundResource(R.drawable.bg_paper_card);
        return c;
    }

    private LinearLayout.LayoutParams blockParams(int topMargin) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(topMargin);
        return lp;
    }

    /** 卡片头：砖红编号 + 压缩粗标题 + 等宽小字 + 一条墨线。 */
    private void sectionHeader(LinearLayout parent, String index, String title, String sub) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView idx = new TextView(this);
        idx.setText(index);
        idx.setTextSize(10);
        idx.setTypeface(Typeface.MONOSPACE);
        idx.setLetterSpacing(0.12f);
        idx.setTextColor(RED);
        row.addView(idx);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(16);
        t.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        t.setLetterSpacing(0.1f);
        t.setTextColor(PAPER_INK);
        t.setIncludeFontPadding(false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.leftMargin = dp(8);
        row.addView(t, tlp);

        View spacer = new View(this);
        row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView s = new TextView(this);
        s.setText(sub);
        s.setTextSize(7);
        s.setTypeface(Typeface.MONOSPACE);
        s.setLetterSpacing(0.14f);
        s.setTextColor(0x996B6350);
        row.addView(s);

        parent.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View rule = new View(this);
        rule.setBackgroundColor(0x3315140F);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        rlp.topMargin = dp(7);
        parent.addView(rule, rlp);
    }

    private View rowSwitch(String label, String desc, boolean value,
                           java.util.function.Consumer<Boolean> onChange) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(10), 0, dp(10));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(15);
        t.setTextColor(PAPER_INK);
        texts.addView(t);
        if (desc != null && !desc.isEmpty()) {
            TextView d = new TextView(this);
            d.setText(desc);
            d.setTextSize(10);
            d.setTextColor(PAPER_SUB);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            dlp.topMargin = dp(2);
            texts.addView(d, dlp);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(this);
        sw.setChecked(value);
        sw.setThumbTintList(android.content.res.ColorStateList.valueOf(value ? RED : 0xFFBFB29A));
        sw.setTrackTintList(android.content.res.ColorStateList.valueOf(value ? 0x55A8352A : 0x33000000));
        sw.setOnCheckedChangeListener((b, checked) -> {
            sw.setThumbTintList(android.content.res.ColorStateList.valueOf(checked ? RED : 0xFFBFB29A));
            sw.setTrackTintList(android.content.res.ColorStateList.valueOf(checked ? 0x55A8352A : 0x33000000));
            onChange.accept(checked);
        });
        row.addView(sw);
        return row;
    }

    /** 分段选择：纸上的三个小方章，选中即墨块反白。 */
    private View segRow(String label, String[] options, String current,
                        java.util.function.Consumer<String> onPick) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(10), 0, dp(2));

        TextView l = new TextView(this);
        l.setText(label);
        l.setTextSize(13);
        l.setTextColor(PAPER_SUB);
        box.addView(l);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        rlp.topMargin = dp(8);
        box.addView(row, rlp);

        for (int i = 0; i < options.length; i++) {
            final String opt = options[i];
            boolean selected = opt.equalsIgnoreCase(current);
            TextView chip = new TextView(this);
            chip.setText(opt);
            chip.setGravity(Gravity.CENTER);
            chip.setTextSize(13);
            chip.setTypeface(Typeface.create("monospace", Typeface.BOLD));
            chip.setTextColor(selected ? PAPER : PAPER_INK);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(selected ? PAPER_INK : Color.TRANSPARENT);
            bg.setStroke(dp(1), selected ? PAPER_INK : 0x6615140F);
            bg.setCornerRadius(dp(2));
            chip.setBackground(bg);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            clp.rightMargin = i == options.length - 1 ? 0 : dp(6);
            chip.setOnClickListener(v -> {
                onPick.accept(opt);
                refreshSegRow(row, options, opt);
            });
            row.addView(chip, clp);
        }
        return box;
    }

    private void refreshSegRow(LinearLayout row, String[] options, String current) {
        for (int i = 0; i < row.getChildCount() && i < options.length; i++) {
            View child = row.getChildAt(i);
            if (!(child instanceof TextView)) continue;
            boolean selected = options[i].equalsIgnoreCase(current);
            TextView chip = (TextView) child;
            chip.setTextColor(selected ? PAPER : PAPER_INK);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(selected ? PAPER_INK : Color.TRANSPARENT);
            bg.setStroke(dp(1), selected ? PAPER_INK : 0x6615140F);
            bg.setCornerRadius(dp(2));
            chip.setBackground(bg);
        }
    }

    private EditText addInput(LinearLayout parent, String label, String value, String hint) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(11);
        t.setLetterSpacing(0.04f);
        t.setTextColor(PAPER_SUB);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        parent.addView(t, lp);

        EditText e = new EditText(this);
        e.setText(value == null ? "" : value);
        e.setTextSize(14);
        e.setTextColor(PAPER_INK);
        e.setHint(hint == null ? "" : hint);
        e.setHintTextColor(0x806B6350);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFF7F0E1);
        bg.setStroke(dp(1), 0x5915140F);
        bg.setCornerRadius(dp(2));
        e.setBackground(bg);
        e.setPadding(dp(11), dp(9), dp(11), dp(9));
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = dp(5);
        parent.addView(e, elp);

        e.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b, int c) { }
            @Override public void afterTextChanged(Editable s) {
                schedulePunchSave();
            }
        });
        return e;
    }

    private TextView note(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(10);
        t.setTextColor(PAPER_SUB);
        t.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        t.setLayoutParams(lp);
        return t;
    }

    /** 纸上的描边按钮（true=砖红实心主按钮）。 */
    private final class Button2 {
        final TextView view;

        Button2(String text, boolean primary) {
            view = new TextView(SettingsActivity.this);
            view.setText(text);
            view.setTextSize(13);
            view.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
            view.setLetterSpacing(0.08f);
            view.setGravity(Gravity.CENTER);
            view.setTextColor(primary ? 0xFFF3EDE1 : PAPER_INK);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(primary ? RED : Color.TRANSPARENT);
            bg.setStroke(dp(1), primary ? RED : 0x6615140F);
            bg.setCornerRadius(dp(2));
            view.setBackground(bg);
            view.setPadding(0, dp(11), 0, dp(11));
        }
    }

    /** 模板缩略图：点一下选中（墨线粗框），并立刻生效。 */
    private android.widget.ImageView templateThumb(String name, final int styleId) {
        android.widget.ImageView iv = new android.widget.ImageView(SettingsActivity.this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(dp(5), dp(5), dp(5), dp(5));
        iv.setImageBitmap(renderStyleThumb(styleId));
        iv.setOnClickListener(v -> {
            wmStyle = styleId;
            refreshStyleSelection();
            schedulePunchSave();
            saved();
        });
        updateThumbBorder(iv, styleId == wmStyle);
        return iv;
    }

    private void updateThumbBorder(android.widget.ImageView iv, boolean selected) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFF7F0E1);
        bg.setCornerRadius(dp(2));
        bg.setStroke(selected ? dp(2) : dp(1), selected ? PAPER_INK : 0x5915140F);
        iv.setBackground(bg);
    }

    private void refreshStyleSelection() {
        if (cardA != null) updateThumbBorder(cardA, wmStyle == 1);
        if (cardB != null) updateThumbBorder(cardB, wmStyle == 2);
        if (cardC != null) updateThumbBorder(cardC, wmStyle == 3);
        if (cardD != null) updateThumbBorder(cardD, wmStyle == 4);
        if (cardE != null) updateThumbBorder(cardE, wmStyle == 5);
    }

    private Bitmap renderStyleThumb(int styleId) {
        // 比例对齐卡片内容区（452×306 ≈ 1.48），图片正好铺满，不留米白边
        int w = 720, h = 486;
        Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);

        // 背板做成一张暗调照片的样子：斜向渐变 + 右上微光。
        // 纯色底会让白色水印看着像孤零零一块牌子。
        Paint base = new Paint(Paint.ANTI_ALIAS_FLAG);
        base.setShader(new LinearGradient(0, 0, w * 0.40f, h,
                new int[]{0xFF3E3E46, 0xFF2A2A2F, 0xFF17171A},
                new float[]{0f, 0.52f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, base);
        Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        glow.setShader(new RadialGradient(w * 0.74f, h * 0.16f, h * 0.92f,
                new int[]{0x26FFFFFF, 0x0CFFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, glow);

        JSONObject punch = HotDev.punchPrefs(this);
        if (punch == null) punch = HotDev.punch();
        String chip = punch != null ? punch.optString("chip", "打卡") : "打卡";
        String footer = punch != null ? punch.optString("footer", "") : "";
        String title = punch != null ? punch.optString("title", "") : "";
        String content = punch != null ? punch.optString("content", "") : "";
        String dept = punch != null ? punch.optString("dept", "") : "";

        // 预览补样例文案：三项都留空时，台账只剩一条白条、海报只剩骨架，
        // 缩略图里就成了"白板"，看不出样式长什么样。预览只做排版演示，不影响成片。
        if (title.trim().isEmpty()) title = "巡检记录";
        if (content.trim().isEmpty()) content = "日常巡查";
        if (dept.trim().isEmpty()) dept = "示例单位";

        // 示例地址只用于缩略图排版演示，不要写真实地点
        PunchWatermark.drawBlock(c, w, h, "示例省示例市示例区示例路88号", chip, footer, this, null, 1.0f,
                styleId, title, content, dept, CameraPrefs.staffLine(this));
        return bm;
    }

    private int dp(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    // endregion

    // region --- 读配置的小工具 ---

    private double wmDouble(String key, double def) {
        try {
            JSONObject w = config.optJSONObject("watermark");
            return w != null ? w.optDouble(key, def) : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private boolean wmBool(String key, boolean def) {
        try {
            JSONObject w = config.optJSONObject("watermark");
            return w != null ? w.optBoolean(key, def) : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private boolean camBool(String key, boolean def) {
        try {
            JSONObject c = config.optJSONObject("camera");
            return c != null ? c.optBoolean(key, def) : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private String camString(String key, String def) {
        try {
            JSONObject c = config.optJSONObject("camera");
            return c != null ? c.optString(key, def) : def;
        } catch (Throwable t) {
            return def;
        }
    }

    // endregion

    // region --- 图片 / 目录选择回调 ---

    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_LOGO && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            copyLogo(data.getData());
        } else if (requestCode == REQ_STORAGE && resultCode == RESULT_OK
                && data != null && data.getData() != null) {
            android.net.Uri uri = data.getData();
            try {
                getContentResolver().takePersistableUriPermission(uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                                | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            } catch (Throwable t) {
                HotDev.appendDebug("takePersistable 失败: " + t);
            }
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                    .putString("custom_dir_uri", uri.toString()).apply();
            saved();
            showTab("storage");
            Toast.makeText(this, "已设置，建议点「测试写入」验证", Toast.LENGTH_LONG).show();
        }
    }

    /**
     * 选完图先别急着存：并排给出「原始 / 扣白底 / 扣黑底」三种结果，点哪个存哪个。
     *
     * <p>截图类 LOGO 常带一块白底，直接贴到照片上就是一个白方块；扣底只从边缘泛洪，
     * LOGO 内部的白会保留，所以预览里看到的效果就是最终效果。</p>
     */
    private void copyLogo(final android.net.Uri uri) {
        Toast.makeText(this, "处理中…", Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            final Bitmap base;
            try {
                base = LogoProcessor.decode(getContentResolver(), uri);
            } catch (Throwable t) {
                final String msg = String.valueOf(t.getMessage());
                runOnUiThread(() -> Toast.makeText(this, "读取图片失败：" + msg,
                        Toast.LENGTH_SHORT).show());
                return;
            }
            final LogoProcessor.Result white = LogoProcessor.removeEdgeBackground(base, true);
            final LogoProcessor.Result black = LogoProcessor.removeEdgeBackground(base, false);
            runOnUiThread(() -> showLogoChoice(base, white, black));
        });
    }

    private void showLogoChoice(final Bitmap raw,
                                final LogoProcessor.Result white,
                                final LogoProcessor.Result black) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setPadding(dp(10), dp(16), dp(10), dp(2));

        final AlertDialog dlg = new AlertDialog.Builder(this, R.style.Theme_Album_Dialog)
                .setTitle("LOGO 底色怎么处理")
                .setView(wrap)
                .setNegativeButton("取消", null)
                .create();

        addLogoOption(wrap, dlg, "原始", raw, false);
        addLogoOption(wrap, dlg, "扣白底", white.bitmap, !white.changed());
        addLogoOption(wrap, dlg, "扣黑底", black.bitmap, !black.changed());

        dlg.show();
    }

    /** 一个可点的预览格：棋盘格垫底，透明区域一眼能看出来。 */
    private void addLogoOption(LinearLayout parent, final AlertDialog dlg, final String label,
                               final Bitmap bm, boolean noEffect) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);

        android.graphics.drawable.BitmapDrawable checker =
                new android.graphics.drawable.BitmapDrawable(getResources(), checkerBitmap());
        checker.setTileModeXY(android.graphics.Shader.TileMode.REPEAT,
                android.graphics.Shader.TileMode.REPEAT);
        GradientDrawable frame = new GradientDrawable();
        frame.setColor(Color.TRANSPARENT);
        frame.setStroke(dp(1), 0x6615140F);
        frame.setCornerRadius(dp(2));
        android.graphics.drawable.LayerDrawable layers =
                new android.graphics.drawable.LayerDrawable(
                        new android.graphics.drawable.Drawable[]{checker, frame});
        layers.setLayerInset(1, 0, 0, 0, 0);

        android.widget.ImageView iv = new android.widget.ImageView(this);
        iv.setBackground(layers);
        iv.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        iv.setPadding(dp(7), dp(7), dp(7), dp(7));
        iv.setImageBitmap(bm);
        if (noEffect) iv.setAlpha(0.35f);
        cell.addView(iv, new LinearLayout.LayoutParams(dp(88), dp(88)));

        TextView tag = new TextView(this);
        tag.setText(noEffect ? label + "\n无变化" : label);
        tag.setTextSize(11);
        tag.setGravity(Gravity.CENTER);
        tag.setTextColor(noEffect ? PAPER_SUB : PAPER_INK);
        tag.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(7);
        cell.addView(tag, tlp);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(4);
        lp.rightMargin = dp(4);
        parent.addView(cell, lp);

        cell.setOnClickListener(v -> {
            saveLogoBitmap(bm, label);
            dlg.dismiss();
        });
    }

    private Bitmap checkerBitmap() {
        int s = Math.max(4, dp(5));
        Bitmap bm = Bitmap.createBitmap(s * 2, s * 2, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        c.drawColor(0xFF26262B);
        android.graphics.Paint p = new android.graphics.Paint();
        p.setColor(0xFF33333B);
        c.drawRect(0, 0, s, s, p);
        c.drawRect(s, s, s * 2, s * 2, p);
        return bm;
    }

    private void saveLogoBitmap(final Bitmap bm, final String label) {
        io.execute(() -> {
            try {
                LogoProcessor.savePng(bm, customLogoFile());
                runOnUiThread(() -> {
                    refreshLogoThumb();
                    saved();
                    Toast.makeText(this,
                            "原始".equals(label) ? "LOGO 已更换" : "LOGO 已更换（" + label + "）",
                            Toast.LENGTH_SHORT).show();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> Toast.makeText(this, "保存失败：" + t,
                        Toast.LENGTH_SHORT).show());
            }
        });
    }

    private void pickLogo() {
        try {
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_GET_CONTENT);
            it.setType("image/*");
            it.addCategory(android.content.Intent.CATEGORY_OPENABLE);
            startActivityForResult(
                    android.content.Intent.createChooser(it, "选择 LOGO 图片（下一步可扣底色）"),
                    REQ_LOGO);
        } catch (Throwable t) {
            Toast.makeText(this, "没有可用的图片选择器", Toast.LENGTH_SHORT).show();
        }
    }

    // endregion
}
