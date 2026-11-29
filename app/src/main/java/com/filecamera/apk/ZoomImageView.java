package com.filecamera.apk;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.widget.ImageView;

/**
 * 可缩放的图片视图：双指捏合放大 / 缩小，双击在「适应屏幕」与 2.5 倍之间切换，
 * 放大后单指拖动看细节，松手不会把图拖出边界。
 *
 * <p>基类是普通 {@link ImageView}，缩放靠矩阵完成：先把图按 FIT_CENTER 摆好记成
 * 最小比例，用户的所有操作都在这张矩阵上叠加，最后由 {@link #fixBounds()} 把画面
 * 拽回视口内——图比视口小时居中，比视口大时不许露出黑边。</p>
 */
public class ZoomImageView extends ImageView {

    /** 放大倍数上限（相对适应屏幕的比例，不是相对原图） */
    private static final float MAX_ZOOM_MULTIPLIER = 5f;
    /** 双击放大的目标倍数 */
    private static final float DOUBLE_TAP_MULTIPLIER = 2.5f;

    private final Matrix matrix = new Matrix();
    private final RectF bounds = new RectF();
    private final float[] values = new float[9];
    private final ScaleGestureDetector scaleDetector;
    private final GestureDetector tapDetector;

    private float minScale = 1f;
    private float maxScale = 5f;
    private boolean matrixReady;
    private ValueAnimator animator;
    /** 单击（确认不是双击的第一下）时的回调，由调用方决定是关闭还是退出放大 */
    private Runnable singleTapAction;

    public ZoomImageView(Context context) {
        super(context);
        setScaleType(ScaleType.MATRIX);

        scaleDetector = new ScaleGestureDetector(context,
                new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                    @Override
                    public boolean onScale(ScaleGestureDetector detector) {
                        cancelAnim();
                        zoomBy(detector.getScaleFactor(), detector.getFocusX(), detector.getFocusY());
                        return true;
                    }
                });

        tapDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
                // 捏合过程中不做平移，否则两指一动画面就抖
                if (e2 == null || scaleDetector.isInProgress()) return false;
                if (currentScale() <= minScale * 1.01f) return false;
                cancelAnim();
                matrix.postTranslate(-dx, -dy);
                fixBounds();
                setImageMatrix(matrix);
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                if (currentScale() > minScale * 1.05f) {
                    animateScaleTo(minScale, e.getX(), e.getY());
                } else {
                    animateScaleTo(Math.min(maxScale, minScale * DOUBLE_TAP_MULTIPLIER),
                            e.getX(), e.getY());
                }
                return true;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                // 只有确认不是双击的第一下才回调，否则"点一下关掉"会抢在双击生效之前
                Runnable action = singleTapAction;
                if (action != null) {
                    action.run();
                    return true;
                }
                return false;
            }
        });
    }

    /** 单击回调（会在双击判定窗口之后触发） */
    public void setSingleTapAction(Runnable action) {
        this.singleTapAction = action;
    }

    @Override
    public void setImageDrawable(Drawable drawable) {
        super.setImageDrawable(drawable);
        fitToView();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        fitToView();
    }

    /** 当前是否处于放大状态（用于判断单击该关闭还是该退出放大） */
    public boolean isZoomed() {
        return matrixReady && currentScale() > minScale * 1.02f;
    }

    /** 回到「整张图刚好放得下」的状态 */
    public void resetZoom() {
        cancelAnim();
        fitToView();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) cancelAnim();
        scaleDetector.onTouchEvent(event);
        tapDetector.onTouchEvent(event);
        super.onTouchEvent(event);
        return true;
    }

    /** 按 FIT_CENTER 计算基准矩阵，并记住缩放上下限 */
    private void fitToView() {
        Drawable d = getDrawable();
        int vw = getWidth();
        int vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0) {
            matrixReady = false;
            return;
        }
        float iw = d.getIntrinsicWidth();
        float ih = d.getIntrinsicHeight();
        if (iw <= 0 || ih <= 0) {
            matrixReady = false;
            return;
        }
        float base = Math.min(vw / iw, vh / ih);
        minScale = base;
        maxScale = base * MAX_ZOOM_MULTIPLIER;
        matrix.reset();
        matrix.postScale(base, base);
        matrix.postTranslate((vw - iw * base) / 2f, (vh - ih * base) / 2f);
        matrixReady = true;
        setImageMatrix(matrix);
    }

    private float currentScale() {
        matrix.getValues(values);
        return values[Matrix.MSCALE_X];
    }

    private void zoomBy(float factor, float focusX, float focusY) {
        if (!matrixReady) return;
        float cur = currentScale();
        if (cur <= 0f) return;
        float target = Math.max(minScale, Math.min(maxScale, cur * factor));
        float applied = target / cur;
        if (Math.abs(applied - 1f) < 0.0005f) return;
        matrix.postScale(applied, applied, focusX, focusY);
        fixBounds();
        setImageMatrix(matrix);
    }

    /** 把画面拽回视口：小图居中，大图不许露出黑边 */
    private void fixBounds() {
        Drawable d = getDrawable();
        int vw = getWidth();
        int vh = getHeight();
        if (d == null || vw <= 0 || vh <= 0) return;
        bounds.set(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        matrix.mapRect(bounds);

        float dx = 0f;
        float dy = 0f;
        if (bounds.width() <= vw) {
            dx = vw / 2f - bounds.centerX();
        } else if (bounds.left > 0f) {
            dx = -bounds.left;
        } else if (bounds.right < vw) {
            dx = vw - bounds.right;
        }
        if (bounds.height() <= vh) {
            dy = vh / 2f - bounds.centerY();
        } else if (bounds.top > 0f) {
            dy = -bounds.top;
        } else if (bounds.bottom < vh) {
            dy = vh - bounds.bottom;
        }
        if (dx != 0f || dy != 0f) matrix.postTranslate(dx, dy);
    }

    private void animateScaleTo(final float target, final float focusX, final float focusY) {
        cancelAnim();
        final float from = currentScale();
        if (Math.abs(from - target) < 0.001f) return;
        animator = ValueAnimator.ofFloat(from, target);
        animator.setDuration(220);
        animator.addUpdateListener(a -> {
            float scale = (float) a.getAnimatedValue();
            float cur = currentScale();
            if (cur <= 0f) return;
            float applied = scale / cur;
            matrix.postScale(applied, applied, focusX, focusY);
            fixBounds();
            setImageMatrix(matrix);
        });
        animator.start();
    }

    private void cancelAnim() {
        if (animator != null && animator.isRunning()) {
            animator.cancel();
        }
        animator = null;
    }
}
