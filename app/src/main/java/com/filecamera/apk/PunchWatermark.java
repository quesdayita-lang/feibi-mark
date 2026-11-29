package com.filecamera.apk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.TextUtils;
import android.util.Log;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 打卡样式水印：白底圆角卡片（打卡块 + 大时间 + 圆形院徽），
 * 下面左边一条黄色竖线，配两行地址、一行日期，再一行落款。
 * 所有尺寸按画面宽度等比换算。
 */
public final class PunchWatermark {
    private static final String TAG = "PunchWatermark";

    /** 地址每行最多 18 个字，到数就折行（宽度先到也会折）。 */
    private static final int ADDR_MAX_CHARS = 18;

    /** 院徽解码缓存：预览每次重绘都会走这里，不能让同一张图反复解码。 */
    private static final Object LOGO_LOCK = new Object();
    private static Bitmap cachedLogo;
    private static String cachedLogoKey = "";

    private static volatile String previewAddress = "";
    private static volatile Runnable previewInvalidator;

    /**
     * 指定本次绘制所用的时间戳（毫秒）。拍照从快门到点保存可能隔几分钟，
     * 水印上的时刻必须锁在快门那一瞬；不指定时仍按当前时间，供实时预览/缩略图使用。
     * ThreadLocal 保证并发绘制时不会互相串时间。
     */
    private static final ThreadLocal<Long> drawTimeMs = new ThreadLocal<>();

    private static long drawNow() {
        Long t = drawTimeMs.get();
        return t != null ? t : System.currentTimeMillis();
    }

    private PunchWatermark() {
    }

    public static void setAddress(String addr) {
        previewAddress = addr == null ? "" : addr;
        Runnable r = previewInvalidator;
        if (r != null) r.run();
    }

    public static String previewAddress() {
        return previewAddress;
    }

    public static void setPreviewInvalidator(Runnable r) {
        previewInvalidator = r;
    }

    public static void draw(Context ctx, Bitmap photo, String address, String chip, String footer,
                            String logoPath, float scale, int style, String title,
                            String content, String dept, String staff) {
        draw(ctx, photo, address, chip, footer, logoPath, scale, style,
                title, content, dept, staff, 0L);
    }

    /** 带指定时间戳的绘制：确认页预览与最终成片都传快门时间，保证两处时刻一致。 */
    public static void draw(Context ctx, Bitmap photo, String address, String chip, String footer,
                            String logoPath, float scale, int style, String title,
                            String content, String dept, String staff, long timestampMs) {
        if (photo == null) return;
        Long previous = drawTimeMs.get();
        boolean overridden = timestampMs > 0;
        if (overridden) drawTimeMs.set(timestampMs);
        try {
            Canvas c = new Canvas(photo);
            drawBlock(c, photo.getWidth(), photo.getHeight(), address, chip, footer, ctx,
                    logoPath, scale, style, title, content, dept, staff);
        } catch (Throwable t) {
            Log.e(TAG, "draw failed", t);
        } finally {
            if (overridden) {
                if (previous == null) drawTimeMs.remove();
                else drawTimeMs.set(previous);
            }
        }
    }

    /**
     * 拍照与预览共用：把整块水印画在区域左下角。
     *
     * @return 本次实际绘制的水印外接矩形（画布坐标），用于拖拽时把水印限制在画面内；
     * 未绘制时返回 null。
     */
    public static RectF drawBlock(Canvas canvas, int W, int H, String address, String chip,
                                 String footer, Context ctx, String logoPath, float scale,
                                 int style, String title, String content, String dept,
                                 String staff) {
        if (style == 2) {
            return drawRecordStyle(canvas, W, H, address, ctx, title, content, dept,
                    nowTime(), nowDate(), scale, staff);
        }
        if (style == 3) {
            return drawGlassStyle(canvas, W, H, address, chip, footer, ctx, logoPath, scale, staff);
        }
        if (style == 4) {
            return drawLedgerStyle(canvas, W, H, address, ctx, logoPath, scale,
                    title, content, dept, staff);
        }
        if (style == 5) {
            return drawPosterStyle(canvas, W, H, address, chip, footer, ctx, logoPath, scale,
                    title, content, dept, staff);
        }
        if (W <= 0 || H <= 0) return null;
        float w = W;
        if (scale <= 0f) scale = 1f;
        scale = Math.max(0.4f, Math.min(1.8f, scale));
        long now = drawNow();
        String time = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(now));
        String date = new SimpleDateFormat("yyyy.MM.dd", Locale.US).format(new Date(now));
        String week = weekdayCn(now);
        Bitmap logo = loadLogo(ctx, logoPath);

        // ---- 比例（相对画面宽度）----
        float margin = 0.012f * w;
        float cardPad = 0.007f * w * scale;
        float chipH = 0.034f * w * scale;
        float chipTextSize = 0.021f * w * scale;
        float timeSize = 0.047f * w * scale;
        float logoD = 0.050f * w * scale;
        float addrSize = 0.019f * w * scale;
        float dateSize = 0.0175f * w * scale;
        float footSize = 0.0135f * w * scale;
        float gapInCard = 0.006f * w * scale;
        float lineH = addrSize * 1.45f;

        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(timeSize);
        float timeW = p.measureText(time);
        p.setTextSize(chipTextSize);
        float chipW = Math.max(chipH * 1.45f, p.measureText(chip) + chipH * 0.5f);

        float innerH = Math.max(chipH, Math.max(logoD, timeSize * 1.05f));
        float cardW = cardPad * 2 + chipW + gapInCard * 2 + timeW + logoD;
        float cardH = innerH + cardPad * 2;

        // 地址：保持标准字号，按卡片宽度自动换行（要几行就几行，不缩字）
        float addrMaxW = Math.min(cardW * 1.48f, 0.42f * w);
        p.setTextSize(addrSize);
        String[] addrLines = wrapAllAddress(address, p, addrMaxW, 6);

        float gapAfterCard = 0.013f * w * scale;
        float addrBlockH = addrLines.length * lineH;
        float dateBlockH = dateSize * 1.55f;
        boolean hasStaff = !TextUtils.isEmpty(staff);
        int metaCount = (hasStaff ? 1 : 0) + (TextUtils.isEmpty(footer) ? 0 : 1);
        float footBlockH = metaCount * footSize * 1.6f;
        float totalH = cardH + gapAfterCard + addrBlockH + dateBlockH + footBlockH;

        float top = H - margin - totalH;

        // ---- 卡片 ----
        Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        cardPaint.setColor(Color.WHITE);
        RectF cardRect = new RectF(margin, top, margin + cardW, top + cardH);
        float cardRadius = 0.010f * w;
        canvas.drawRoundRect(cardRect, cardRadius, cardRadius, cardPaint);

        // 打卡块
        float innerTop = top + cardPad;
        Paint chipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        chipPaint.setColor(Color.parseColor("#FFC34D"));
        RectF chipRect = new RectF(margin + cardPad, innerTop + (innerH - chipH) / 2f,
                margin + cardPad + chipW, innerTop + (innerH - chipH) / 2f + chipH);
        canvas.drawRoundRect(chipRect, 0.008f * w, 0.008f * w, chipPaint);

        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setTypeface(Typeface.DEFAULT_BOLD);
        txt.setColor(Color.parseColor("#1A1A1A"));
        txt.setTextSize(chipTextSize);
        float cw = txt.measureText(chip);
        Paint.FontMetrics cfm = txt.getFontMetrics();
        canvas.drawText(chip, chipRect.centerX() - cw / 2f,
                chipRect.centerY() - (cfm.ascent + cfm.descent) / 2f, txt);

        // 大时间
        txt.setColor(Color.parseColor("#15306E"));
        txt.setTextSize(timeSize);
        Paint.FontMetrics tfm = txt.getFontMetrics();
        float timeX = chipRect.right + gapInCard;
        canvas.drawText(time, timeX, innerTop + innerH / 2f - (tfm.ascent + tfm.descent) / 2f, txt);

        // 院徽
        if (logo != null) {
            float lx = margin + cardW - cardPad - logoD;
            float ly = innerTop + (innerH - logoD) / 2f;
            canvas.drawBitmap(logo, null, new RectF(lx, ly, lx + logoD, ly + logoD), cardPaint);
        }

        // ---- 左侧黄条 ----
        float barTop = top + cardH + gapAfterCard;
        float barW = 0.0035f * w;
        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setColor(Color.parseColor("#FFC34D"));
        float barH = addrBlockH + dateBlockH;
        canvas.drawRect(margin, barTop, margin + barW, barTop + barH, bar);

        // ---- 文字 ----
        Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setColor(Color.WHITE);
        text.setShadowLayer(0.005f * w, 0, 0.002f * w, 0x99000000);

        float textX = margin + barW + 0.008f * w;
        float y = barTop;
        text.setTextSize(addrSize);
        Paint.FontMetrics afm = text.getFontMetrics();
        float addrBaseline = y - afm.ascent;
        for (String line : addrLines) {
            canvas.drawText(line, textX, addrBaseline, text);
            addrBaseline += lineH;
        }

        float dateBaseline = y + addrBlockH + dateSize;
        text.setTextSize(dateSize);
        canvas.drawText(date + " " + week, textX, dateBaseline, text);

        float metaBaseline = dateBaseline;
        text.setTextSize(footSize);
        text.setTypeface(Typeface.DEFAULT);
        text.setColor(Color.parseColor("#EDEDED"));
        if (hasStaff) {
            metaBaseline += footSize * 1.6f;
            canvas.drawText(staff, textX, metaBaseline, text);
        }
        if (!TextUtils.isEmpty(footer)) {
            text.setColor(Color.parseColor("#EDEDED"));
            metaBaseline += footSize * 1.6f;
            canvas.drawText(footer, textX, metaBaseline, text);
        }
        return new RectF(margin, top, margin + cardW, H - margin);
    }

    private static String nowTime() {
        return new SimpleDateFormat("HH:mm", Locale.US).format(new Date(drawNow()));
    }

    private static String nowDate() {
        return new SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.US).format(new Date(drawNow()));
    }

    /** 方案 1：工程记录风（蓝标题条 + 白底黑字字段） */
    private static RectF drawRecordStyle(Canvas canvas, int W, int H, String address, Context ctx,
                                        String title, String content, String dept,
                                        String time, String dateTime, float scale,
                                        String staff) {
        float w = W;
        if (scale <= 0f) scale = 1f;
        scale = Math.max(0.4f, Math.min(1.8f, scale));

        float margin = 0.018f * w;
        float cardW = 0.66f * w * scale;
        float headH = 0.075f * w * scale;
        float bodySize = 0.030f * w * scale;
        float lineH = 0.042f * w * scale;
        float pad = 0.022f * w * scale;
        float corner = 0.012f * w * scale;

        // 三个字段都允许留空：留空就整行不画，而不是退回某个"默认文案"
        String t = title == null ? "" : title.trim();
        String c = content == null ? "" : content.trim();
        String d = dept == null ? "" : dept.trim();
        float textMaxW = cardW - pad * 2;
        Paint measure = new Paint(Paint.ANTI_ALIAS_FLAG);
        measure.setTypeface(Typeface.DEFAULT);
        measure.setTextSize(bodySize);
        java.util.List<String> body = new java.util.ArrayList<>();
        if (!c.isEmpty()) body.add("工作内容：" + c);
        body.add("拍摄时间：" + dateTime);
        String loc = "地点：" + (address == null || address.trim().isEmpty() ? "定位中" : address);
        for (String ln : wrapAllAddress(loc, measure, textMaxW, 3)) body.add(ln);
        if (staff != null && !staff.trim().isEmpty()) body.add(staff.trim());
        if (!d.isEmpty()) body.add("责任单位：" + d);

        boolean hasTitle = !t.isEmpty();
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(Typeface.DEFAULT_BOLD);
        p.setTextSize(0.045f * w * scale);
        String[] titleLines = hasTitle ? wrapAll(t, p, cardW * 0.8f, 2) : new String[0];
        float titleBlock = titleLines.length * 0.050f * w * scale;

        float bodyH = pad + body.size() * lineH + pad * 0.5f;
        float totalH = hasTitle ? (headH + Math.max(headH, titleBlock) + bodyH) : bodyH;
        float top = Math.max(0, H - margin - totalH);

        // 卡片底色
        Paint white = new Paint(Paint.ANTI_ALIAS_FLAG);
        white.setColor(Color.WHITE);
        RectF card = new RectF(margin, top, margin + cardW, top + totalH);
        canvas.drawRoundRect(card, corner, corner, white);

        // 没有标题就整条标题栏都不画，否则会剩一段空蓝条
        float realHead = 0f;
        if (hasTitle) {
            realHead = Math.max(headH, titleBlock + 0.02f * w * scale);

            // 蓝色标题条
            Paint blue = new Paint(Paint.ANTI_ALIAS_FLAG);
            blue.setColor(Color.parseColor("#1E6FE0"));
            canvas.save();
            Path clip = new Path();
            clip.addRoundRect(new RectF(margin, top, margin + cardW, top + realHead + corner),
                    new float[]{corner, corner, corner, corner, 0, 0, 0, 0}, Path.Direction.CW);
            canvas.clipPath(clip);
            canvas.drawRect(margin, top, margin + cardW, top + realHead, blue);
            canvas.restore();

            // 黄点
            Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
            dot.setColor(Color.parseColor("#FFCC00"));
            float dotR = 0.011f * w * scale;
            canvas.drawCircle(margin + 0.034f * w * scale, top + realHead / 2f, dotR, dot);

            // 标题
            p.setColor(Color.WHITE);
            p.setTextSize(0.045f * w * scale);
            Paint.FontMetrics tfm = p.getFontMetrics();
            float base = top + realHead / 2f - (titleBlock / 2f) - tfm.ascent;
            for (String line : titleLines) {
                float tw = p.measureText(line);
                canvas.drawText(line, margin + (cardW - tw) / 2f, base, p);
                base += 0.050f * w * scale;
            }
        }

        // 字段
        p.setColor(Color.parseColor("#191919"));
        p.setTextSize(bodySize);
        Paint.FontMetrics bfm = p.getFontMetrics();
        float y = top + realHead + pad - bfm.ascent;
        for (String line : body) {
            canvas.drawText(line, margin + pad, y, p);
            y += lineH;
        }
        return new RectF(margin, top, margin + cardW, top + totalH);
    }

    /**
     * 方案 3「极简玻璃条」：深色半透明圆角卡 + 左侧金条，超大时间主导，信息最瘦。
     *
     * <p>定位与方案 1 互补：方案 1 是白色实体卡，浅色或高亮背景上容易糊成一片；
     * 这一版是深色磨砂质感，压在天空、白墙、水泥地任何背景上都读得清，
     * 而且只占画面左下角一小块，尽量不挡风景。</p>
     */
    private static RectF drawGlassStyle(Canvas canvas, int W, int H, String address, String chip,
                                       String footer, Context ctx, String logoPath, float scale,
                                       String staff) {
        if (W <= 0 || H <= 0) return null;
        float w = W;
        if (scale <= 0f) scale = 1f;
        scale = Math.max(0.4f, Math.min(1.8f, scale));
        long now = drawNow();
        String time = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(now));
        String date = new SimpleDateFormat("yyyy.MM.dd", Locale.US).format(new Date(now));
        String week = weekdayCn(now);
        Bitmap logo = loadLogo(ctx, logoPath);

        float margin = 0.018f * w;
        float pad = 0.018f * w * scale;
        float barW = 0.0042f * w * scale;
        float gapBar = 0.013f * w * scale;
        float timeSize = 0.058f * w * scale;
        float dateSize = 0.0175f * w * scale;
        float addrSize = 0.0220f * w * scale;
        float metaSize = 0.0170f * w * scale;
        float pillSize = 0.0150f * w * scale;
        float logoD = 0.038f * w * scale;

        float cardW = Math.min(0.70f * w * scale, 0.88f * w);
        float textLeft = margin + barW + gapBar;
        float textMaxW = margin + cardW - pad - textLeft;

        Paint m = new Paint(Paint.ANTI_ALIAS_FLAG);
        m.setTextSize(addrSize);
        String[] addrLines = wrapAllAddress(address, m, textMaxW, 3);

        String metaText = "";
        if (!TextUtils.isEmpty(staff) && !TextUtils.isEmpty(footer)) {
            metaText = staff + " · " + footer;
        } else if (!TextUtils.isEmpty(staff)) {
            metaText = staff;
        } else if (!TextUtils.isEmpty(footer)) {
            metaText = footer;
        }
        Paint mm = new Paint(Paint.ANTI_ALIAS_FLAG);
        mm.setTextSize(metaSize);
        String[] metaLines = metaText.isEmpty() ? new String[0] : wrapAll(metaText, mm, textMaxW, 2);

        // ---- 度量 ----
        Paint boldP = new Paint(Paint.ANTI_ALIAS_FLAG);
        boldP.setTypeface(Typeface.DEFAULT_BOLD);
        boldP.setTextSize(timeSize);
        Paint.FontMetrics tfm = boldP.getFontMetrics();
        float timeH = tfm.descent - tfm.ascent;

        float pillH = pillSize * 2.05f;
        float lineH = addrSize * 1.40f;
        float metaH = metaSize * 1.45f;
        float gapSmall = 0.009f * w * scale;
        float divGap = 0.014f * w * scale;

        float contentH = pillH + gapSmall * 0.8f + timeH + gapSmall * 0.6f
                + addrLines.length * lineH
                + (metaLines.length > 0 ? divGap + Math.max(0.0012f * w, 1f) + divGap * 0.7f
                + metaLines.length * metaH : 0);
        float cardH = Math.max(contentH + pad * 2f, logoD + pad * 2f);
        float top = Math.max(0f, H - margin - cardH);

        // ---- 玻璃底 ----
        Paint glass = new Paint(Paint.ANTI_ALIAS_FLAG);
        glass.setColor(0xB3000000);
        float radius = 0.012f * w * scale;
        canvas.drawRoundRect(new RectF(margin, top, margin + cardW, top + cardH),
                radius, radius, glass);
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(Math.max(1f, 0.0012f * w));
        stroke.setColor(0x33FFFFFF);
        canvas.drawRoundRect(new RectF(margin, top, margin + cardW, top + cardH),
                radius, radius, stroke);

        // ---- 左侧金条 ----
        Paint bar = new Paint(Paint.ANTI_ALIAS_FLAG);
        bar.setColor(Color.parseColor("#FFC34D"));
        float barTop = top + pad * 0.55f;
        float barBot = top + cardH - pad * 0.55f;
        canvas.drawRoundRect(new RectF(margin + pad * 0.45f, barTop,
                margin + pad * 0.45f + barW, barBot), barW / 2f, barW / 2f, bar);

        // ---- 打卡小胶囊 ----
        float y = top + pad;
        Paint txt = new Paint(Paint.ANTI_ALIAS_FLAG);
        txt.setTextSize(pillSize);
        String chipText = TextUtils.isEmpty(chip) ? "打卡" : chip.trim();
        float chipW = txt.measureText(chipText) + pillSize * 1.6f;
        Paint pill = new Paint(Paint.ANTI_ALIAS_FLAG);
        pill.setStyle(Paint.Style.STROKE);
        pill.setStrokeWidth(Math.max(1f, 0.0012f * w));
        pill.setColor(0x66FFC34D);
        RectF pillRect = new RectF(textLeft, y, textLeft + chipW, y + pillH);
        canvas.drawRoundRect(pillRect, pillH / 2f, pillH / 2f, pill);
        Paint.FontMetrics pfm = txt.getFontMetrics();
        txt.setColor(Color.parseColor("#FFD070"));
        canvas.drawText(chipText, pillRect.centerX() - txt.measureText(chipText) / 2f,
                pillRect.centerY() - (pfm.ascent + pfm.descent) / 2f, txt);
        y += pillH + gapSmall * 0.8f;

        // ---- 大时间 + 右侧日期 ----
        Paint big = new Paint(Paint.ANTI_ALIAS_FLAG);
        big.setTypeface(Typeface.DEFAULT_BOLD);
        big.setTextSize(timeSize);
        big.setColor(Color.WHITE);
        canvas.drawText(time, textLeft, y - tfm.ascent, big);

        Paint small = new Paint(Paint.ANTI_ALIAS_FLAG);
        small.setTextSize(dateSize);
        small.setColor(0xCCD5DEE8);
        String dateText = date + " " + week;
        float dateRight = margin + cardW - pad;
        if (logo != null) dateRight -= logoD + gapBar * 0.8f;
        // 日期与大时间共用同一基线，避免被推到下一行压住地址
        canvas.drawText(dateText, dateRight - small.measureText(dateText),
                y - tfm.ascent, small);

        // ---- 院徽（右上角）----
        if (logo != null) {
            float lx = margin + cardW - pad - logoD;
            float ly = y + (timeH - logoD) / 2f;
            canvas.drawBitmap(logo, null, new RectF(lx, ly, lx + logoD, ly + logoD), glass);
        }
        y += timeH + gapSmall * 0.6f;

        // ---- 地址 ----
        Paint addr = new Paint(Paint.ANTI_ALIAS_FLAG);
        addr.setTextSize(addrSize);
        addr.setColor(0xF2FFFFFF);
        Paint.FontMetrics afm = addr.getFontMetrics();
        float addrBase = y - afm.ascent;
        for (String line : addrLines) {
            canvas.drawText(line, textLeft, addrBase, addr);
            addrBase += lineH;
        }
        y += addrLines.length * lineH;

        // ---- 分隔线 + 人员/单位 ----
        if (metaLines.length > 0) {
            y += divGap;
            Paint div = new Paint();
            div.setColor(0x4DFFFFFF);
            div.setStrokeWidth(Math.max(1f, 0.0012f * w));
            canvas.drawLine(textLeft, y, margin + cardW - pad, y, div);
            y += divGap * 0.7f;
            Paint meta = new Paint(Paint.ANTI_ALIAS_FLAG);
            meta.setTextSize(metaSize);
            meta.setColor(0xD0D8E0EA);
            Paint.FontMetrics mfm = meta.getFontMetrics();
            float metaBase = y - mfm.ascent;
            for (String line : metaLines) {
                canvas.drawText(line, textLeft, metaBase, meta);
                metaBase += metaH;
            }
        }
        return new RectF(margin, top, margin + cardW, top + cardH);
    }

    /**
     * 方案 4「通栏台账」：贴着画面底边整幅铺开的白色台账条，
     * 左侧蓝色色块写主题，右侧两列 label/value 字段网格。
     *
     * <p>这一版是给「要当凭证留档」的场景准备的：字段固定成网格，
     * 每条记录的版式完全一致，打印出来或拼进汇报里都能直接看。
     * 与前三个方案的浮动卡片形态完全不同，不占用画面中央。</p>
     */
    private static RectF drawLedgerStyle(Canvas canvas, int W, int H, String address, Context ctx,
                                        String logoPath, float scale, String title,
                                        String content, String dept, String staff) {
        if (W <= 0 || H <= 0) return null;
        float w = W;
        if (scale <= 0f) scale = 1f;
        scale = Math.max(0.4f, Math.min(1.8f, scale));
        long now = drawNow();
        String stamp = new SimpleDateFormat("yyyy.MM.dd HH:mm", Locale.US).format(new Date(now));
        String week = weekdayCn(now);

        // 三个字段都允许留空：留空就不画对应区块，也不会退成"默认文案"
        String t = title == null ? "" : title.trim();
        String c = content == null ? "" : content.trim();
        String d = dept == null ? "" : dept.trim();
        boolean hasTitle = !t.isEmpty();
        boolean hasContent = !c.isEmpty();
        boolean hasDept = !d.isEmpty();
        String loc = TextUtils.isEmpty(address) ? "定位中" : address.trim().replace("\n", " ");
        String who = TextUtils.isEmpty(staff) ? "—"
                : staff.trim().replaceFirst("^记录人[：:]\\s*", "");

        float pad = 0.022f * w * scale;
        float labelSize = 0.0160f * w * scale;
        float valueSize = 0.0205f * w * scale;
        float titleSize = 0.0235f * w * scale;
        float subSize = 0.0140f * w * scale;
        float accentW = 0.0f;
        float logoD = 0.052f * w * scale;
        float rowH = valueSize * 2.1f;
        float colGap = 0.030f * w * scale;

        Paint boldP = new Paint(Paint.ANTI_ALIAS_FLAG);
        boldP.setTypeface(Typeface.DEFAULT_BOLD);
        boldP.setTextSize(titleSize);
        float accentTextW = hasTitle ? boldP.measureText(t) : 0f;
        accentW = hasTitle ? accentTextW + pad * 1.6f : 0f;

        float rightLeft = accentW + pad;
        float rightRight = w - pad - (logoD > 0 ? logoD + colGap * 0.5f : 0f);
        float colW = (rightRight - rightLeft - colGap) / 2f;

        // 三行：地点(通栏) / 内容 + 记录人 / 时间 + 单位
        float bandH = pad * 1.5f + rowH * 3f + pad * 1.2f;
        float bandTop = H - bandH;
        if (bandTop < 0) bandTop = 0;

        // 白色台账底
        Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        bg.setColor(0xF7FFFFFF);
        canvas.drawRect(0, bandTop, w, bandTop + bandH, bg);

        // 顶边细线
        Paint topLine = new Paint();
        topLine.setColor(Color.parseColor("#1E6FE0"));
        topLine.setStrokeWidth(Math.max(1f, 0.0035f * w * scale));
        canvas.drawLine(0, bandTop, w, bandTop, topLine);

        // 左侧蓝色色块（标题留空时整块省掉，信息区顺势左移）
        if (hasTitle) {
            Paint accent = new Paint(Paint.ANTI_ALIAS_FLAG);
            accent.setColor(Color.parseColor("#1E6FE0"));
            canvas.drawRect(0, bandTop, accentW, bandTop + bandH, accent);

            Paint tp = new Paint(Paint.ANTI_ALIAS_FLAG);
            tp.setTypeface(Typeface.DEFAULT_BOLD);
            tp.setTextSize(titleSize);
            tp.setColor(Color.WHITE);
            Paint.FontMetrics tfm = tp.getFontMetrics();
            float titleBase = bandTop + bandH / 2f - (tfm.ascent + tfm.descent) / 2f - subSize * 0.65f;
            canvas.drawText(t, (accentW - accentTextW) / 2f, titleBase, tp);

            Paint sp = new Paint(Paint.ANTI_ALIAS_FLAG);
            sp.setTextSize(subSize);
            sp.setColor(0xCCFFFFFF);
            String sub = week;
            canvas.drawText(sub, (accentW - sp.measureText(sub)) / 2f,
                    titleBase + subSize * 1.9f, sp);
        }

        // 院徽
        Bitmap logo = loadLogo(ctx, logoPath);
        if (logo != null) {
            float lx = w - pad - logoD;
            float ly = bandTop + (bandH - logoD) / 2f;
            Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
            lp.setFilterBitmap(true);
            canvas.drawBitmap(logo, null, new RectF(lx, ly, lx + logoD, ly + logoD), lp);
        }

        Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
        label.setTextSize(labelSize);
        label.setColor(Color.parseColor("#8A94A6"));
        Paint value = new Paint(Paint.ANTI_ALIAS_FLAG);
        value.setTypeface(Typeface.DEFAULT_BOLD);
        value.setTextSize(valueSize);
        value.setColor(Color.parseColor("#12161C"));
        Paint.FontMetrics vfm = value.getFontMetrics();
        Paint.FontMetrics lfm = label.getFontMetrics();

        float rowTop = bandTop + pad * 1.5f;
        // 行 1：地点（通栏两列宽）
        drawLedgerCell(canvas, rightLeft, rowTop, colW * 2f + colGap, rowH,
                "地点", loc, label, lfm, value, vfm);
        rowTop += rowH;
        // 行 2：工作内容 / 记录人（内容留空就空着，格子结构不变）
        if (hasContent) {
            drawLedgerCell(canvas, rightLeft, rowTop, colW, rowH,
                    "内容", c, label, lfm, value, vfm);
        }
        drawLedgerCell(canvas, rightLeft + colW + colGap, rowTop, colW, rowH,
                "人员", who, label, lfm, value, vfm);
        rowTop += rowH;
        // 行 3：拍摄时间 / 责任单位
        drawLedgerCell(canvas, rightLeft, rowTop, colW, rowH,
                "时间", stamp, label, lfm, value, vfm);
        if (hasDept) {
            drawLedgerCell(canvas, rightLeft + colW + colGap, rowTop, colW, rowH,
                    "单位", d, label, lfm, value, vfm);
        }

        // 行间细线
        Paint div = new Paint();
        div.setColor(Color.parseColor("#E7EBF1"));
        div.setStrokeWidth(Math.max(1f, 0.0012f * w));
        for (int i = 1; i <= 2; i++) {
            float ly = bandTop + pad * 1.5f + rowH * i;
            canvas.drawLine(rightLeft, ly, rightRight, ly, div);
        }
        // 列间竖线
        float midX = rightLeft + colW + colGap / 2f;
        canvas.drawLine(midX, bandTop + pad * 1.5f + rowH, midX, bandTop + pad * 1.5f + rowH * 3f, div);
        return new RectF(0, bandTop, w, bandTop + bandH);
    }

    /** 台账单元格：灰色小标签 + 黑色粗体值，值超宽自动省略 */
    private static void drawLedgerCell(Canvas canvas, float x, float top, float width, float rowH,
                                       String labelText, String valueText,
                                       Paint label, Paint.FontMetrics lfm,
                                       Paint value, Paint.FontMetrics vfm) {
        float labelW = label.measureText(labelText);
        float base = top + rowH / 2f - (vfm.ascent + vfm.descent) / 2f;
        canvas.drawText(labelText, x, base, label);
        float vx = x + labelW + value.getTextSize() * 0.45f;
        float vMax = width - (vx - x);
        String val = ellipsize(valueText, value, vMax);
        canvas.drawText(val, vx, base, value);
    }

    /** 按宽度截断并加省略号 */
    private static String ellipsize(String s, Paint p, float maxW) {
        if (s == null) return "";
        if (p.measureText(s) <= maxW) return s;
        String r = s;
        while (r.length() > 1 && p.measureText(r + "…") > maxW) {
            r = r.substring(0, r.length() - 1);
        }
        return r + "…";
    }

    /**
     * 方案 5 · 铅印海报：奶油纸片（锯齿撕边）+ 砖红块 + 压缩大字时间 + 等宽小字 + 底部墨条。
     * 灵感来自印刷海报：纸、墨、编号、裁切标记，信息层级靠字号和黑度拉开，不靠圆角和阴影。
     */
    private static RectF drawPosterStyle(Canvas canvas, int W, int H, String address, String chip,
                                         String footer, Context ctx, String logoPath, float scale,
                                         String title, String content, String dept, String staff) {
        if (W <= 0 || H <= 0) return null;
        float w = W;
        if (scale <= 0f) scale = 1f;
        scale = Math.max(0.4f, Math.min(1.8f, scale));
        long now = drawNow();
        String time = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(now));
        String date = new SimpleDateFormat("yyyy.MM.dd", Locale.US).format(new Date(now));
        String week = weekdayCn(now);
        String loc = TextUtils.isEmpty(address) ? "定位中" : address.trim().replace("\n", " ");
        String chipText = TextUtils.isEmpty(chip) ? "打卡" : chip.trim();
        String who = staff == null ? "" : staff.trim();
        String foot = footer == null ? "" : footer.trim();
        String titleText = title == null ? "" : title.trim();

        float margin = 0.014f * w;
        float pad = 0.020f * w * scale;
        float chipSize = 0.033f * w * scale;
        float timeSize = 0.050f * w * scale;
        float metaSize = 0.0165f * w * scale;
        float microSize = 0.0120f * w * scale;
        float lineH = metaSize * 1.62f;
        float logoD = 0.050f * w * scale;
        float toothH = 0.013f * w;

        Bitmap logo = loadLogo(ctx, logoPath);
        float logoReserve = logo != null ? logoD * 1.15f : 0f;

        Paint chipPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        chipPaint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        chipPaint.setTextSize(chipSize);
        float chipW = chipPaint.measureText(chipText);

        Paint timePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        timePaint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        timePaint.setTextSize(timeSize);
        float timeW = timePaint.measureText(time);

        Paint metaPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        metaPaint.setTypeface(Typeface.MONOSPACE);
        metaPaint.setTextSize(metaSize);

        String[] addrLines = wrapAllAddress(loc, metaPaint, 0.50f * w, 2);
        float textW = 0f;
        for (String line : addrLines) textW = Math.max(textW, metaPaint.measureText(line));
        String stampLine = date + "  " + week;
        textW = Math.max(textW, metaPaint.measureText(stampLine));
        if (!who.isEmpty()) textW = Math.max(textW, metaPaint.measureText(who));
        if (!foot.isEmpty()) textW = Math.max(textW, metaPaint.measureText(foot));

        float headW = pad + chipW + pad * 1.4f + timeW + pad;
        float cardW = Math.max(headW, textW + pad * 2 + logoReserve);
        cardW = Math.min(cardW, 0.74f * w);

        int metaCount = addrLines.length + 1 + (who.isEmpty() ? 0 : 1) + (foot.isEmpty() ? 0 : 1);
        float blockH = chipSize * 1.55f;
        float headerH = Math.max(blockH, timeSize * 1.15f);
        float stripH = microSize * 3.1f;
        float cardH = pad + headerH + lineH * 0.45f + metaCount * lineH + pad * 0.8f + stripH;

        float top = H - margin - toothH - cardH;
        if (top < 0) top = 0;
        float left = margin;
        float right = Math.min(W - margin, left + cardW);
        float paperTop = top + toothH;
        float bottom = paperTop + cardH;

        // ---- 纸片（上沿锯齿 = 撕纸）----
        Paint paper = new Paint(Paint.ANTI_ALIAS_FLAG);
        paper.setColor(Color.parseColor("#F2E9D8"));
        Path path = new Path();
        path.moveTo(left, paperTop);
        int teeth = Math.max(8, Math.round((right - left) / (0.020f * w)));
        float step = (right - left) / teeth;
        for (int i = 0; i < teeth; i++) {
            float x0 = left + i * step;
            float peak = (i % 3 == 0) ? 0f : toothH * 0.45f;
            path.lineTo(x0 + step * 0.5f, top + peak);
            path.lineTo(x0 + step, paperTop);
        }
        path.lineTo(right, bottom);
        path.lineTo(left, bottom);
        path.close();
        canvas.drawPath(path, paper);

        // ---- 底部墨条：裁切标记栏 ----
        Paint ink = new Paint();
        ink.setColor(Color.parseColor("#15140F"));
        canvas.drawRect(left, bottom - stripH, right, bottom, ink);

        Paint microPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        microPaint.setTypeface(Typeface.MONOSPACE);
        microPaint.setTextSize(microSize);
        microPaint.setLetterSpacing(0.12f);
        microPaint.setColor(Color.parseColor("#C9BEA6"));
        Paint.FontMetrics mfm = microPaint.getFontMetrics();
        float microBase = bottom - stripH / 2f - (mfm.ascent + mfm.descent) / 2f;
        canvas.drawText("FIELD RECORD", left + pad * 0.75f, microBase, microPaint);
        float microRw = microPaint.measureText(titleText);
        if (!titleText.isEmpty()
                && pad * 0.75f + microRw + pad * 0.75f < right - left - microPaint.measureText("FIELD RECORD")) {
            canvas.drawText(titleText, right - pad * 0.75f - microRw, microBase, microPaint);
        }

        // ---- 头部：砖红块 + 大号时间 ----
        float headTop = paperTop + pad;
        Paint red = new Paint(Paint.ANTI_ALIAS_FLAG);
        red.setColor(Color.parseColor("#A8352A"));
        float blockW = chipW + chipSize * 0.9f;
        canvas.drawRect(left + pad, headTop, left + pad + blockW, headTop + blockH, red);

        Paint chipTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        chipTextPaint.setTypeface(Typeface.create("sans-serif-condensed", Typeface.BOLD));
        chipTextPaint.setTextSize(chipSize);
        chipTextPaint.setColor(Color.parseColor("#F6EEDC"));
        Paint.FontMetrics cfm = chipTextPaint.getFontMetrics();
        canvas.drawText(chipText, left + pad + chipSize * 0.45f,
                headTop + blockH / 2f - (cfm.ascent + cfm.descent) / 2f, chipTextPaint);

        timePaint.setColor(Color.parseColor("#15140F"));
        Paint.FontMetrics tfm = timePaint.getFontMetrics();
        canvas.drawText(time, right - pad - timeW,
                headTop + blockH / 2f - (tfm.ascent + tfm.descent) / 2f, timePaint);

        // 头部下的墨线
        Paint rule = new Paint();
        rule.setColor(0x4015140F);
        rule.setStrokeWidth(Math.max(1f, 0.0016f * w));
        float ruleY = headTop + blockH + lineH * 0.18f;
        canvas.drawLine(left + pad, ruleY, right - pad, ruleY, rule);

        // ---- 元信息：等宽小字，像档案打字机 ----
        metaPaint.setColor(Color.parseColor("#3A3527"));
        Paint.FontMetrics fm = metaPaint.getFontMetrics();
        float base = ruleY + lineH * 0.42f - fm.ascent;
        for (String line : addrLines) {
            canvas.drawText(line, left + pad, base, metaPaint);
            base += lineH;
        }
        canvas.drawText(stampLine, left + pad, base, metaPaint);
        base += lineH;
        metaPaint.setColor(Color.parseColor("#6B6350"));
        if (!who.isEmpty()) {
            canvas.drawText(who, left + pad, base, metaPaint);
            base += lineH;
        }
        if (!foot.isEmpty()) {
            canvas.drawText(foot, left + pad, base, metaPaint);
        }

        // ---- 院徽：压在墨条上沿右侧 ----
        if (logo != null) {
            float lx = right - pad - logoD;
            float ly = bottom - stripH - logoD - pad * 0.25f;
            if (ly < headTop + blockH) ly = headTop + blockH;
            Paint lp = new Paint(Paint.ANTI_ALIAS_FLAG);
            lp.setFilterBitmap(true);
            canvas.drawBitmap(logo, null, new RectF(lx, ly, lx + logoD, ly + logoD), lp);
        }

        return new RectF(left, top, right, bottom);
    }

    private static String weekdayCn(long ms) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(ms);
        String[] names = {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};
        return names[c.get(Calendar.DAY_OF_WEEK) - 1];
    }

    /** 按宽度自然换行，最多 maxLines 行（超出才截断），不缩字号 */
    private static String[] wrapAll(String s, Paint p, float maxW, int maxLines) {
        return wrapAll(s, p, maxW, maxLines, Integer.MAX_VALUE);
    }

    /**
     * 地址专用换行：一行最多 {@link #ADDR_MAX_CHARS} 个字就强制折行，
     * 同时仍然受卡片宽度约束（谁先到算谁），保证长地址不会被拉成一条细长线。
     */
    private static String[] wrapAllAddress(String s, Paint p, float maxW, int maxLines) {
        return wrapAll(s, p, maxW, maxLines, ADDR_MAX_CHARS);
    }

    private static String[] wrapAll(String s, Paint p, float maxW, int maxLines, int maxChars) {
        if (TextUtils.isEmpty(s)) return new String[]{"(未获取到地址)"};
        if (maxChars < 1) maxChars = Integer.MAX_VALUE;
        List<String> lines = new ArrayList<>();
        int start = 0;
        while (start < s.length()) {
            // 本行能放到哪：字符数上限与宽度上限取先到者
            int limit = (int) Math.min((long) s.length(), (long) start + maxChars);
            int end = limit;
            for (int i = start + 1; i <= limit; i++) {
                if (p.measureText(s.substring(start, i)) > maxW) {
                    end = i - 1;
                    break;
                }
            }
            if (end <= start) end = start + 1;
            if (end >= s.length()) {
                lines.add(s.substring(start));
                return lines.toArray(new String[0]);
            }
            if (lines.size() == maxLines - 1) {
                String rest = s.substring(start);
                while (p.measureText(rest + "…") > maxW && rest.length() > 1) {
                    rest = rest.substring(0, rest.length() - 1);
                }
                if (rest.length() > maxChars) rest = rest.substring(0, maxChars);
                lines.add(rest + "…");
                return lines.toArray(new String[0]);
            }
            lines.add(s.substring(start, end));
            start = end;
        }
        if (lines.isEmpty()) lines.add(s);
        return lines.toArray(new String[0]);
    }

    /**
     * 院徽加载（带缓存）。
     *
     * <p>预览每秒重绘一次，旧实现每次都要「读文件 + 解码 PNG」，
     * 中低端机上这笔 IO/解码开销比真正画水印还贵。这里按「路径 + 修改时间 + 大小」
     * 做 key 缓存一张解码结果；院徽换掉后 key 变化会自动重新加载。</p>
     */
    public static Bitmap loadLogo(Context ctx, String logoPath) {
        String path = logoPath == null ? "" : logoPath.trim();
        String key = path;
        try {
            boolean explicit = false;
            if (!path.isEmpty() && !path.startsWith("file:///android_asset/")) {
                if (path.startsWith("content://")) {
                    explicit = true;
                } else {
                    String p = path.startsWith("file://") ? path.substring(7) : path;
                    File pf = new File(p);
                    if (pf.isFile()) {
                        key = p + "|" + pf.lastModified() + "|" + pf.length();
                        explicit = true;
                    }
                }
            }
            // 自定义 LOGO 会盖住配置里的默认 asset 图标，所以它的时间戳必须进 key，
            // 否则换了 LOGO 还拿缓存里那张旧图。
            if (!explicit && ctx != null) {
                File appLogo = new File(ctx.getFilesDir(), "dsh_logo.png");
                key = appLogo.isFile()
                        ? "app|" + appLogo.lastModified() + "|" + appLogo.length()
                        : "def|" + path;
            }
        } catch (Throwable ignored) {
        }
        if (key.equals(cachedLogoKey) && cachedLogo != null && !cachedLogo.isRecycled()) {
            return cachedLogo;
        }
        Bitmap decoded = decodeLogo(ctx, path);
        synchronized (LOGO_LOCK) {
            cachedLogoKey = key;
            cachedLogo = decoded;
        }
        return decoded;
    }

    /**
     * LOGO 解析顺序：
     * <ol>
     *   <li>显式路径（content:// 或真实存在的文件）——最高优先级</li>
     *   <li>应用内自定义 LOGO（设置页「更换 LOGO」写入的 dsh_logo.png）</li>
     *   <li>配置里的默认值：{@code file:///android_asset/icon.png}（应用图标）</li>
     *   <li>配置目录下的 logo.png</li>
     *   <li>assets/icon.png / 系统里的启动图标——也就是"默认 LOGO"</li>
     * </ol>
     *
     * <p>注意顺序：默认值就是个 asset 路径，如果先解它，自定义 LOGO 永远被它盖住。</p>
     */
    private static Bitmap decodeLogo(Context ctx, String p) {
        try {
            if (!p.isEmpty() && !p.startsWith("file:///android_asset/")) {
                try {
                    if (p.startsWith("content://")) {
                        Bitmap bm = BitmapFactory.decodeStream(
                                ctx.getContentResolver().openInputStream(android.net.Uri.parse(p)));
                        if (bm != null) return bm;
                    } else {
                        String path = p.startsWith("file://") ? p.substring(7) : p;
                        File pf = new File(path);
                        if (pf.isFile()) {
                            Bitmap bm = BitmapFactory.decodeFile(path);
                            if (bm != null) return bm;
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            if (ctx != null) {
                File appLogo = new File(ctx.getFilesDir(), "dsh_logo.png");
                if (appLogo.isFile()) {
                    Bitmap bm = BitmapFactory.decodeFile(appLogo.getAbsolutePath());
                    if (bm != null) return bm;
                }
            }
            // 配置默认值：asset 里的应用图标
            if (ctx != null && p.startsWith("file:///android_asset/")) {
                String asset = p.substring("file:///android_asset/".length());
                try (java.io.InputStream in = ctx.getAssets().open(asset)) {
                    Bitmap bm = BitmapFactory.decodeStream(in);
                    if (bm != null) return bm;
                } catch (Throwable ignored) {
                }
            }
            File f = new File(StoragePaths.root(), "logo.png");
            if (f.isFile()) {
                Bitmap bm = BitmapFactory.decodeFile(f.getAbsolutePath());
                if (bm != null) return bm;
            }
            // 默认 LOGO = 应用图标（assets/icon.png 就是启动图标那张；万一缺了就直接问系统要）
            if (ctx != null) {
                try (java.io.InputStream in = ctx.getAssets().open("icon.png")) {
                    Bitmap bm = BitmapFactory.decodeStream(in);
                    if (bm != null) return bm;
                } catch (Throwable ignored) {
                }
                Bitmap launcher = launcherIcon(ctx);
                if (launcher != null) return launcher;
            }
        } catch (Throwable t) {
            Log.w(TAG, "logo 加载失败: " + t);
        }
        return null;
    }

    /** 直接取应用自己的启动图标，作为"默认 LOGO"的最后一道兜底 */
    private static Bitmap launcherIcon(Context ctx) {
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            android.content.pm.ApplicationInfo info = ctx.getApplicationInfo();
            android.graphics.drawable.Drawable d = pm.getApplicationIcon(info);
            if (d instanceof android.graphics.drawable.BitmapDrawable) {
                return ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
            }
            int w = Math.max(1, d.getIntrinsicWidth());
            int h = Math.max(1, d.getIntrinsicHeight());
            Bitmap bm = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(bm);
            d.setBounds(0, 0, w, h);
            d.draw(c);
            return bm;
        } catch (Throwable t) {
            return null;
        }
    }
}
