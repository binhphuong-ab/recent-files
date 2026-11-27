package com.binhphuongab.recentfiles;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Matrix;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;

/**
 * ImageView with pinch-zoom, double-tap zoom and panning. At normal size, a horizontal fling
 * pages to the neighbouring photo and a downward fling closes the viewer.
 * Matrix = base (fit-centre) × user (zoom + pan); the user part is clamped so the picture
 * never drifts off-screen and stays centred while smaller than the view.
 */
public class ZoomImageView extends ImageView {
    interface Listener { void onPage(int direction); void onTap(); void onDismiss(); }

    private static final float MAX_SCALE = 8f, DOUBLE_TAP_SCALE = 2.5f;
    private final Matrix base = new Matrix(), user = new Matrix(), shown = new Matrix();
    private final RectF rect = new RectF();
    private float scale = 1f;                      // user zoom on top of fit-centre
    private Listener listener;
    private ValueAnimator anim;
    private final ScaleGestureDetector pinch;
    private final GestureDetector gestures;

    public ZoomImageView(Context c) {
        super(c);
        setScaleType(ScaleType.MATRIX);
        pinch = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector d) {
                zoomTo(scale * d.getScaleFactor(), d.getFocusX(), d.getFocusY());
                return true;
            }
        });
        gestures = new GestureDetector(c, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { if (anim != null) anim.cancel(); return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (listener != null) listener.onTap();
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e) {
                animateZoom(isZoomed() ? 1f : DOUBLE_TAP_SCALE, e.getX(), e.getY());
                return true;
            }
            @Override public boolean onScroll(MotionEvent a, MotionEvent b, float dx, float dy) {
                if (!isZoomed() || pinch.isInProgress()) return false;
                user.postTranslate(-dx, -dy);
                apply();
                return true;
            }
            @Override public boolean onFling(MotionEvent a, MotionEvent b, float vx, float vy) {
                if (isZoomed() || listener == null || pinch.isInProgress()) return false;
                if (Math.abs(vx) > Math.abs(vy) && Math.abs(vx) > 900) listener.onPage(vx < 0 ? 1 : -1);
                else if (vy > 1400 && vy > Math.abs(vx) * 1.5f) listener.onDismiss();
                return true;
            }
        });
    }

    void setListener(Listener l) { listener = l; }

    boolean isZoomed() { return scale > 1.01f; }

    @Override public void setImageDrawable(Drawable d) {
        super.setImageDrawable(d);
        resetBase();
    }

    @Override protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        resetBase();
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        pinch.onTouchEvent(e);
        gestures.onTouchEvent(e);
        return true;
    }

    /** Fit the picture inside the view and drop any zoom. */
    private void resetBase() {
        Drawable d = getDrawable();
        int vw = getWidth(), vh = getHeight();
        if (anim != null) anim.cancel();
        user.reset();
        scale = 1f;
        base.reset();
        if (d == null || vw == 0 || vh == 0 || d.getIntrinsicWidth() <= 0 || d.getIntrinsicHeight() <= 0) {
            setImageMatrix(base);
            return;
        }
        float dw = d.getIntrinsicWidth(), dh = d.getIntrinsicHeight();
        float s = Math.min(vw / dw, vh / dh);
        base.setScale(s, s);
        base.postTranslate((vw - dw * s) / 2f, (vh - dh * s) / 2f);
        apply();
    }

    private void zoomTo(float target, float fx, float fy) {
        target = Math.max(1f, Math.min(MAX_SCALE, target));
        float f = target / scale;
        user.postScale(f, f, fx, fy);
        scale = target;
        apply();
    }

    private void animateZoom(float target, float fx, float fy) {
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(scale, target);
        anim.setDuration(220);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> zoomTo((float) a.getAnimatedValue(), fx, fy));
        anim.start();
    }

    /** Compose base × user, clamp the pan, push to the ImageView. */
    private void apply() {
        Drawable d = getDrawable();
        if (d == null) return;
        shown.set(base);
        shown.postConcat(user);
        rect.set(0, 0, d.getIntrinsicWidth(), d.getIntrinsicHeight());
        shown.mapRect(rect);
        float vw = getWidth(), vh = getHeight(), dx = 0, dy = 0;
        if (rect.width() <= vw) dx = (vw - rect.width()) / 2f - rect.left;
        else if (rect.left > 0) dx = -rect.left;
        else if (rect.right < vw) dx = vw - rect.right;
        if (rect.height() <= vh) dy = (vh - rect.height()) / 2f - rect.top;
        else if (rect.top > 0) dy = -rect.top;
        else if (rect.bottom < vh) dy = vh - rect.bottom;
        if (dx != 0 || dy != 0) {
            user.postTranslate(dx, dy);
            shown.postTranslate(dx, dy);
        }
        setImageMatrix(shown);
    }
}
