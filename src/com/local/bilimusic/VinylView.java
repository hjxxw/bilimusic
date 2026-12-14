package com.local.bilimusic;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.view.View;

/**
 * 黑胶唱片视图：黑色盘面 + 纹路 + 中间圆形封面，可匀速旋转。
 *
 * 旋转角速度按「一圈 20 秒」来，接近网易云的观感；
 * 暂停时缓慢停下，继续播放时从停下的角度接着转。
 */
public class VinylView extends View {

    /** 一圈用时（毫秒）。 */
    private static final long REV_MS = 20000L;

    private final Paint discPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint groovePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint coverPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint holePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private Bitmap cover;
    private final Matrix coverMatrix = new Matrix();
    private final Path clip = new Path();

    private float angle = 0f;
    private boolean spinning = false;
    private long lastFrameNs = 0;

    public VinylView(Context c) {
        super(c);
        discPaint.setStyle(Paint.Style.FILL);
        groovePaint.setStyle(Paint.Style.STROKE);
        groovePaint.setStrokeWidth(1.2f);
        groovePaint.setColor(0x22FFFFFF);
        coverPaint.setFilterBitmap(true);
        coverPaint.setAntiAlias(true);
        ringPaint.setStyle(Paint.Style.STROKE);
        holePaint.setColor(0xFF0F1115);
        holePaint.setStyle(Paint.Style.FILL);
        shinePaint.setStyle(Paint.Style.STROKE);
        shadowPaint.setColor(0x55000000);
        shadowPaint.setStyle(Paint.Style.FILL);
        setLayerType(LAYER_TYPE_HARDWARE, null);
    }

    public void setCover(Bitmap b) {
        this.cover = b;
        invalidate();
    }

    public void setSpinning(boolean s) {
        if (this.spinning == s) {
            return;
        }
        this.spinning = s;
        this.lastFrameNs = 0;
        invalidate();
    }

    public boolean isSpinning() {
        return spinning;
    }

    public float getAngle() {
        return angle;
    }

    public void setAngle(float a) {
        this.angle = a;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas cv) {
        int w = getWidth();
        int h = getHeight();
        float cx = w / 2f;
        float cy = h / 2f;
        float r = Math.min(w, h) / 2f;
        if (r <= 1) {
            return;
        }

        long now = System.nanoTime();
        if (spinning && lastFrameNs > 0) {
            float d = (now - lastFrameNs) / 1e6f;
            angle = (angle + 360f * d / REV_MS) % 360f;
        }
        lastFrameNs = now;

        // 盘面阴影
        cv.drawCircle(cx, cy + r * 0.02f, r * 0.995f, shadowPaint);

        // 盘面底色：黑胶的深灰黑
        discPaint.setShader(new RadialGradient(cx, cy - r * 0.3f, r * 1.2f,
                new int[]{0xFF2A2D34, 0xFF15171C, 0xFF0A0B0E},
                new float[]{0f, 0.6f, 1f}, Shader.TileMode.CLAMP));
        cv.drawCircle(cx, cy, r, discPaint);
        discPaint.setShader(null);

        // 纹路（跟着旋转，视觉上才像在转）
        cv.save();
        cv.rotate(angle, cx, cy);
        int rings = 26;
        for (int i = 0; i < rings; i++) {
            float rr = r * (0.40f + 0.58f * i / (float) rings);
            if (rr > r * 0.985f) {
                break;
            }
            groovePaint.setAlpha(i % 2 == 0 ? 46 : 20);
            cv.drawCircle(cx, cy, rr, groovePaint);
        }
        cv.restore();

        // 反光高光
        SweepGradient sg = new SweepGradient(cx, cy,
                new int[]{0x00FFFFFF, 0x18FFFFFF, 0x00FFFFFF, 0x00FFFFFF},
                new float[]{0f, 0.08f, 0.18f, 1f});
        shinePaint.setShader(sg);
        shinePaint.setStrokeWidth(r * 0.10f);
        cv.drawCircle(cx, cy, r * 0.72f, shinePaint);
        shinePaint.setShader(null);

        // 中心封面
        float cr = r * 0.40f;
        if (cover != null && cover.getWidth() > 0) {
            cv.save();
            clip.reset();
            clip.addCircle(cx, cy, cr, Path.Direction.CW);
            cv.clipPath(clip);
            cv.rotate(angle, cx, cy);
            float scale = (cr * 2) / Math.min(cover.getWidth(), cover.getHeight());
            coverMatrix.reset();
            coverMatrix.setTranslate(-cover.getWidth() / 2f, -cover.getHeight() / 2f);
            coverMatrix.postScale(scale, scale);
            coverMatrix.postTranslate(cx, cy);
            cv.drawBitmap(cover, coverMatrix, coverPaint);
            cv.restore();
        } else {
            coverPaint.setColor(0xFF22262F);
            cv.drawCircle(cx, cy, cr, coverPaint);
        }

        // 封面外圈
        ringPaint.setColor(0x33FFFFFF);
        ringPaint.setStrokeWidth(2f);
        cv.drawCircle(cx, cy, cr, ringPaint);

        // 中心孔
        cv.drawCircle(cx, cy, r * 0.045f, holePaint);
        ringPaint.setColor(0xFFFB7299);
        ringPaint.setStrokeWidth(2.5f);
        cv.drawCircle(cx, cy, r * 0.045f, ringPaint);

        // 外边缘细线
        ringPaint.setColor(0x1AFFFFFF);
        ringPaint.setStrokeWidth(2f);
        cv.drawCircle(cx, cy, r - 1.5f, ringPaint);

        if (spinning) {
            postInvalidateOnAnimation();
        }
    }
}
