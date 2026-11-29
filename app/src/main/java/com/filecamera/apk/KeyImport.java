package com.filecamera.apk;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.Toast;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 高德 Key 的导入小工具：从剪贴板抠 Key、跳申请页。
 *
 * <p>相机页和设置页共用一份，避免两边各写一套正则和跳转逻辑。
 * 只认 32 位十六进制，别的字符一律忽略——所以从网址里复制也能认出来。</p>
 */
public final class KeyImport {

    /** 高德开放平台 · Key 管理页（新建 Key 就在这一页）。 */
    public static final String APPLY_URL = "https://console.amap.com/dev/key/app";

    private static final Pattern KEY_PATTERN = Pattern.compile("[0-9a-fA-F]{32}");

    private KeyImport() {
    }

    /** 从任意文本里抠出 32 位十六进制串；没有就返回 null。 */
    public static String extractKey(String text) {
        if (text == null) return null;
        Matcher m = KEY_PATTERN.matcher(text.trim());
        return m.find() ? m.group() : null;
    }

    /** 读剪贴板里第一条可转文本的内容。 */
    public static String readClipboard(Context ctx) {
        try {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence cs = clip.getItemAt(0).coerceToText(ctx);
            return cs == null ? null : cs.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    /** 剪贴板里现成的 Key；没复制过就 null。 */
    public static String clipboardKey(Context ctx) {
        return extractKey(readClipboard(ctx));
    }

    /** 打开高德控制台去申请 Key；没有浏览器时给个兜底提示。 */
    public static void openApplyPage(Activity a) {
        try {
            a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(APPLY_URL)));
        } catch (Throwable t) {
            Toast.makeText(a, "没有可用浏览器，请手动打开 console.amap.com",
                    Toast.LENGTH_LONG).show();
        }
    }

    /** 脱敏展示：前 6 位 + 后 6 位，够看清是不是那一串，又不用整串露出来。 */
    public static String mask(String key) {
        if (key == null || key.length() < 14) return String.valueOf(key);
        return key.substring(0, 6) + " … " + key.substring(key.length() - 6);
    }
}
