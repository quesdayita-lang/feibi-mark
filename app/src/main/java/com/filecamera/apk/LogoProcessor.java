package com.filecamera.apk;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * LOGO 预处理：把贴边的白底/黑底抠成透明。
 *
 * <p>为什么不是简单按亮度阈值：直接扫全图会把 LOGO 内部的白（比如黄色相机图标上的
 * 白色高光、印章上的白字）一起挖空。所以只从四条边向内做**连通泛洪**，
 * 遇到不像底色的像素就停，内部白色完整保留。</p>
 *
 * <p>边缘留 {@link #HARD}~{@link #SOFT} 的渐变带，避免抠完出现一圈硬锯齿。</p>
 */
public final class LogoProcessor {

    public static final int MODE_RAW = 0;
    public static final int MODE_WHITE = 1;
    public static final int MODE_BLACK = 2;

    /** 最长边上限：水印里的 LOGO 才 48dp，1024 已经绰绰有余。 */
    private static final int MAX_SIDE = 1024;

    /** 到目标色的距离 ≤ HARD：完全透明。 */
    private static final int HARD = 26;
    /** 到 SOFT 为止按比例降低不透明度，超过就当作前景，停止扩散。 */
    private static final int SOFT = 72;

    private LogoProcessor() {
    }

    /** 抠底结果：位图 + 被抠掉的像素数（0 表示这张图没有对应底色）。 */
    public static final class Result {
        public final Bitmap bitmap;
        public final int removed;

        Result(Bitmap bitmap, int removed) {
            this.bitmap = bitmap;
            this.removed = removed;
        }

        public boolean changed() {
            return removed > 0;
        }
    }

    // region --- 解码 ---

    /** 解码成 ARGB_8888、按 EXIF 摆正、最长边限制在 {@link #MAX_SIDE} 内。 */
    public static Bitmap decode(ContentResolver cr, Uri uri) throws Exception {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try (InputStream in = cr.openInputStream(uri)) {
            BitmapFactory.decodeStream(in, null, bounds);
        }
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        if (longest <= 0) throw new IllegalStateException("不是有效图片");

        int sample = 1;
        while (longest / sample > MAX_SIDE * 2) sample *= 2;

        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bm;
        try (InputStream in = cr.openInputStream(uri)) {
            bm = BitmapFactory.decodeStream(in, null, opts);
        }
        if (bm == null) throw new IllegalStateException("图片解码失败");

        int degree = readRotation(cr, uri);
        if (degree != 0) {
            Matrix m = new Matrix();
            m.postRotate(degree);
            Bitmap rotated = Bitmap.createBitmap(bm, 0, 0, bm.getWidth(), bm.getHeight(), m, true);
            if (rotated != bm) bm.recycle();
            bm = rotated;
        }

        int w = bm.getWidth();
        int h = bm.getHeight();
        int max = Math.max(w, h);
        if (max > MAX_SIDE) {
            float s = MAX_SIDE / (float) max;
            Bitmap scaled = Bitmap.createScaledBitmap(bm,
                    Math.max(1, Math.round(w * s)), Math.max(1, Math.round(h * s)), true);
            if (scaled != bm) bm.recycle();
            bm = scaled;
        }
        // JPG 解出来的是「无 alpha」位图：不显式打开标志，后面写进去的透明像素
        // 在绘制和 PNG 编码时都会被当成不透明，抠底等于白做。
        bm.setHasAlpha(true);
        return bm;
    }

    private static int readRotation(ContentResolver cr, Uri uri) {
        try (InputStream in = cr.openInputStream(uri)) {
            if (in == null) return 0;
            ExifInterface exif = new ExifInterface(in);
            int o = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL);
            switch (o) {
                case ExifInterface.ORIENTATION_ROTATE_90:
                    return 90;
                case ExifInterface.ORIENTATION_ROTATE_180:
                    return 180;
                case ExifInterface.ORIENTATION_ROTATE_270:
                    return 270;
                default:
                    return 0;
            }
        } catch (Throwable t) {
            return 0;
        }
    }

    // endregion

    // region --- 抠底 ---

    /**
     * 从四条边向内做泛洪，把与边缘连通的白（或黑）抠成透明。
     *
     * @param white true = 抠白底，false = 抠黑底
     */
    public static Result removeEdgeBackground(Bitmap src, boolean white) {
        final int w = src.getWidth();
        final int h = src.getHeight();
        if (w <= 0 || h <= 0) return new Result(src, 0);

        Bitmap out = src.copy(Bitmap.Config.ARGB_8888, true);
        if (out == null) return new Result(src, 0);
        // copy() 会继承源位图的 hasAlpha；JPG 源是 false，不强制打开的话
        // 下面写的 alpha=0 完全不生效（预览仍显示白底，存成 PNG 也没有透明通道）。
        out.setHasAlpha(true);

        final int total = w * h;
        int[] px = new int[total];
        out.getPixels(px, 0, w, 0, 0, w, h);

        boolean[] seen = new boolean[total];
        int[] queue = new int[total];
        int head = 0;
        int tail = 0;

        // 四个边都作为种子
        for (int x = 0; x < w; x++) {
            tail = push(px, seen, queue, tail, x, white);
            tail = push(px, seen, queue, tail, (h - 1) * w + x, white);
        }
        for (int y = 0; y < h; y++) {
            tail = push(px, seen, queue, tail, y * w, white);
            tail = push(px, seen, queue, tail, y * w + (w - 1), white);
        }

        int removed = 0;
        while (head < tail) {
            int idx = queue[head++];
            int c = px[idx];
            int a = (c >>> 24) & 0xFF;
            int r = (c >> 16) & 0xFF;
            int g = (c >> 8) & 0xFF;
            int b = c & 0xFF;
            int dist = white
                    ? 255 - Math.min(r, Math.min(g, b))
                    : Math.max(r, Math.max(g, b));

            int newAlpha;
            if (dist <= HARD) {
                newAlpha = 0;
            } else if (dist < SOFT) {
                newAlpha = (int) (a * (dist - HARD) / (float) (SOFT - HARD));
            } else {
                continue; // 碰到前景，这条分支到此为止
            }

            if (newAlpha != a) {
                px[idx] = (newAlpha << 24) | (r << 16) | (g << 8) | b;
                removed++;
            }

            int x = idx % w;
            int y = idx / w;
            if (x > 0) tail = push(px, seen, queue, tail, idx - 1, white);
            if (x < w - 1) tail = push(px, seen, queue, tail, idx + 1, white);
            if (y > 0) tail = push(px, seen, queue, tail, idx - w, white);
            if (y < h - 1) tail = push(px, seen, queue, tail, idx + w, white);
        }

        if (removed == 0) {
            out.recycle();
            return new Result(src, 0);
        }
        out.setPixels(px, 0, w, 0, 0, w, h);
        return new Result(out, removed);
    }

    private static int push(int[] px, boolean[] seen, int[] queue, int tail, int idx, boolean white) {
        if (idx < 0 || idx >= px.length || seen[idx]) return tail;
        seen[idx] = true;
        int c = px[idx];
        int r = (c >> 16) & 0xFF;
        int g = (c >> 8) & 0xFF;
        int b = c & 0xFF;
        int dist = white
                ? 255 - Math.min(r, Math.min(g, b))
                : Math.max(r, Math.max(g, b));
        if (dist >= SOFT) return tail; // 一眼就是前景，不进队列
        queue[tail] = idx;
        return tail + 1;
    }

    // endregion

    /** 统一存成 PNG：LOGO 要保留 alpha，JPEG 会直接丢掉透明。 */
    public static void savePng(Bitmap bm, File dst) throws Exception {
        // hasAlpha 为 false 的位图，PNG 编码器会直接写 RGB，透明通道被静默丢弃
        if (!bm.hasAlpha()) bm.setHasAlpha(true);
        try (FileOutputStream out = new FileOutputStream(dst)) {
            if (!bm.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                throw new IllegalStateException("PNG 编码失败");
            }
        }
    }
}
