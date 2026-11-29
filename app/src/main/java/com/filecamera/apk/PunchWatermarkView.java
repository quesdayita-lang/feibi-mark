package com.filecamera.apk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

/** 预览用的打卡水印视图：和照片上是同一套排版，所见即所得 */
public class PunchWatermarkView extends View {

    private String chip = "打卡";
    private String footer = "";
    private String staff = "";
    private String logoPath = null;
    private float scale = 1f;
    private int style = 1;
    private String title = "", content = "", dept = "";

    /** 上一次绘制的水印外接矩形（本视图坐标），拖拽时用来做边界约束 */
    private final RectF lastCardBounds = new RectF();

    public RectF getCardBounds() {
        return lastCardBounds.isEmpty() ? null : lastCardBounds;
    }

    public PunchWatermarkView(Context context) {
        super(context);
    }

    public PunchWatermarkView(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    public void setTexts(String chip, String footer, String logoPath, float scale,
                         int style, String title, String content, String dept, String staff) {
        this.style = style;
        this.title = title;
        this.content = content;
        this.dept = dept;
        this.chip = chip == null || chip.isEmpty() ? "打卡" : chip;
        this.footer = footer == null ? "" : footer;
        this.staff = staff == null ? "" : staff;
        this.logoPath = logoPath;
        this.scale = scale <= 0f ? 1f : scale;
        invalidate();
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int w = MeasureSpec.getSize(widthSpec);
        if (w <= 0) w = getResources().getDisplayMetrics().widthPixels;
        int h = Math.round(w * 0.36f);
        setMeasuredDimension(w, h);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        RectF r = PunchWatermark.drawBlock(canvas, getWidth(), getHeight(),
                PunchWatermark.previewAddress(), chip, footer, getContext(), logoPath, scale,
                style, title, content, dept, staff);
        if (r != null) {
            lastCardBounds.set(r);
        }
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        final PunchWatermarkView self = this;
        PunchWatermark.setPreviewInvalidator(() -> self.postInvalidate());
        postInvalidateDelayed(30000); // 时间戳大致每 30 秒刷一次
    }
}
