package com.filecamera.apk;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.util.AttributeSet;
import android.view.View;

/** 构图辅助层：三分网格 + 水平仪 */
public class GuideOverlayView extends View implements SensorEventListener {

    private boolean gridOn = false;
    private boolean levelOn = false;

    private final Paint gridPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint levelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint markPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private SensorManager sensorManager;
    private float roll;      // 横滚角（左右倾斜）
    private long lastEvent;

    public GuideOverlayView(Context c) {
        this(c, null);
    }

    public GuideOverlayView(Context c, AttributeSet a) {
        super(c, a);
        gridPaint.setColor(0x66FFFFFF);
        gridPaint.setStrokeWidth(dp(1f));
        levelPaint.setStrokeWidth(dp(1.6f));
        levelPaint.setColor(0xCCFFFFFF);
        markPaint.setColor(0xCCFFFFFF);
        setWillNotDraw(false);
    }

    public void setGridOn(boolean on) {
        gridOn = on;
        invalidate();
    }

    public boolean isGridOn() {
        return gridOn;
    }

    public void setLevelOn(boolean on) {
        levelOn = on;
        if (on) registerSensor();
        else unregisterSensor();
        invalidate();
    }

    public boolean isLevelOn() {
        return levelOn;
    }

    private void registerSensor() {
        if (sensorManager != null) return;
        sensorManager = (SensorManager) getContext().getSystemService(Context.SENSOR_SERVICE);
        if (sensorManager == null) return;
        Sensor acc = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
        if (acc != null) sensorManager.registerListener(this, acc, SensorManager.SENSOR_DELAY_UI);
    }

    private void unregisterSensor() {
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
            sensorManager = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        unregisterSensor();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w == 0 || h == 0) return;

        if (gridOn) {
            for (int i = 1; i <= 2; i++) {
                float x = w * i / 3f;
                float y = h * i / 3f;
                canvas.drawLine(x, 0, x, h, gridPaint);
                canvas.drawLine(0, y, w, y, gridPaint);
            }
        }

        if (levelOn) {
            boolean level = Math.abs(roll) < 1.0f;
            levelPaint.setColor(level ? 0xFF38D06A : 0xCCFFFFFF);
            canvas.save();
            canvas.rotate(-roll, w / 2f, h / 2f);
            float half = w * 0.28f;
            canvas.drawLine(w / 2f - half, h / 2f, w / 2f + half, h / 2f, levelPaint);
            canvas.restore();
            canvas.drawCircle(w / 2f, h / 2f, dp(3f), levelPaint);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor.getType() != Sensor.TYPE_ACCELEROMETER) return;
        long now = System.currentTimeMillis();
        if (now - lastEvent < 40) return;
        lastEvent = now;
        // 竖屏：左右倾斜对应 x 轴
        double r = Math.toDegrees(Math.atan2(event.values[0], event.values[1]));
        roll = (float) r;
        invalidate();
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }
}
