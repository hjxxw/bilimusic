package com.local.bilimusic;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;

import java.util.ArrayList;
import java.util.List;

/**
 * 滚动歌词视图：当前行居中高亮，其余行上下淡出，切换时平滑滑动。
 *
 * 交互（对齐 QQ 音乐 / 网易云）：
 *  · 点某一句 → 跳到那一句开始的时间点
 *  · 上下拖动 → 自己翻歌词，松手后**停在原地**（悬停），不会弹回当前行；
 *    悬停期间高亮仍跟着真实播放位置走，点"回到当前"才归位。
 *
 * 流畅性：onDraw 里不再分配任何对象。渐隐用的 LinearGradient、
 * 每行截断后的文本、字号全部预计算缓存，逐帧只做 drawText。
 */
public class LyricsView extends View {

    /** 点歌词行的回调。 */
    public interface OnLineTap {
        void onLineTap(long timeMs, int index);
    }

    /** 悬停状态变化（用于显示"回到当前"按钮）。 */
    public interface OnHoverChange {
        void onHoverChange(boolean hovering);
    }

    private static final int BG_SOLID = 0xFF0F1115;
    private static final int FADE_ALPHA_0 = 0x000F1115;

    private final TextPaint normal = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint active = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint hintPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fadePaint = new Paint();

    private List<LrcParser.Line> lines = new ArrayList<LrcParser.Line>();
    /** 预计算：每行截断后的显示文本。 */
    private String[] shown = new String[0];
    private int index = -1;
    private float scrollY = 0f;          // 当前行号（浮点，用于平滑）
    private float targetY = 0f;          // 跟随播放时的目标行
    private String hint = "暂无歌词";

    private float lineHeight;
    private float textSize;
    private int viewW, viewH;
    private LinearGradient topFade, bottomFade;

    private OnLineTap lineTap;
    private OnHoverChange hoverChange;
    private boolean hovering = false;    // 拖完停住，等着用户点"回到当前"
    private boolean dragging;
    private float downY, downScroll;
    private boolean tapCandidate;
    private int touchSlop;
    private long lastFrameAt = 0;
    private int lastDrawnIndex = -1;

    public LyricsView(Context c) {
        super(c);
        textSize = sp(17);
        lineHeight = textSize * 2.35f;
        touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();

        normal.setTextSize(textSize);
        normal.setColor(0xFFEDEFF3);
        normal.setTextAlign(Paint.Align.CENTER);
        normal.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.NORMAL));

        active.setTextSize(textSize * 1.12f);
        active.setColor(0xFFFB7299);
        active.setTextAlign(Paint.Align.CENTER);
        active.setTypeface(Typeface.create(Typeface.DEFAULT, Typeface.BOLD));

        hintPaint.setTextSize(sp(15));
        hintPaint.setColor(0x66FFFFFF);
        hintPaint.setTextAlign(Paint.Align.CENTER);
    }

    private float sp(float v) {
        return v * getResources().getDisplayMetrics().scaledDensity;
    }

    private float dp(float v) {
        return v * getResources().getDisplayMetrics().density;
    }

    public void setOnLineTap(OnLineTap l) {
        this.lineTap = l;
    }

    public void setOnHoverChange(OnHoverChange l) {
        this.hoverChange = l;
    }

    public void setLines(List<LrcParser.Line> ls) {
        this.lines = ls == null ? new ArrayList<LrcParser.Line>() : ls;
        this.index = -1;
        this.scrollY = 0f;
        this.targetY = 0f;
        this.lastFrameAt = 0;
        setHovering(false);
        rebuild();
        invalidate();
    }

    public void setHint(String h) {
        this.hint = h == null ? "暂无歌词" : h;
        invalidate();
    }

    private void setHovering(boolean h) {
        if (hovering == h) {
            return;
        }
        hovering = h;
        if (hoverChange != null) {
            hoverChange.onHoverChange(h);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        viewW = w;
        viewH = h;
        // 渐隐遮罩的 shader 在这里建一次，onDraw 里不再 new
        if (h > 0) {
            topFade = new LinearGradient(0, 0, 0, h * 0.28f,
                    BG_SOLID, FADE_ALPHA_0, Shader.TileMode.CLAMP);
            bottomFade = new LinearGradient(0, h * 0.72f, 0, h,
                    FADE_ALPHA_0, BG_SOLID, Shader.TileMode.CLAMP);
        }
        rebuild();
    }

    /** 预计算每行的显示文本（超长就截断加省略号）。只在换歌词/换尺寸时跑。 */
    private void rebuild() {
        int n = lines.size();
        shown = new String[n];
        if (n == 0) {
            return;
        }
        float maxW = viewW > 0 ? viewW - dp(48) : 0f;
        active.setTextSize(textSize * 1.12f);
        for (int i = 0; i < n; i++) {
            String t = lines.get(i).text;
            if (t == null) {
                t = "";
            }
            if (maxW > 0 && t.length() > 4) {
                float tw = active.measureText(t);
                if (tw > maxW) {
                    float ratio = maxW / tw;
                    int keep = Math.max(4, (int) (t.length() * ratio) - 1);
                    if (keep < t.length()) {
                        t = t.substring(0, keep) + "…";
                    }
                }
            }
            shown[i] = t;
        }
    }

    public void setProgressMs(long ms) {
        if (lines.isEmpty()) {
            return;
        }
        int i = LrcParser.indexAt(lines, ms);
        boolean changed = (i != index);
        // 高亮行永远跟着真实播放位置走，悬停时也一样（网易云就是这么做的）
        index = i;
        if (dragging || hovering) {
            if (changed) {
                invalidate();
            }
            return;
        }
        if (changed) {
            targetY = Math.max(0, i);
        }
        if (Math.abs(scrollY - targetY) > 0.01f) {
            postInvalidateOnAnimation();
        } else if (changed) {
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas cv) {
        int w = viewW > 0 ? viewW : getWidth();
        int h = viewH > 0 ? viewH : getHeight();
        float cx = w / 2f;
        float cy = h / 2f;

        if (lines.isEmpty()) {
            cv.drawText(hint, cx, cy, hintPaint);
            return;
        }

        // 拖动 / 悬停时绝对不许自动归位，否则手指每移动一点就被拉回当前行，
        // 表现就是"歌词不跟着动"。
        if (!dragging && !hovering) {
            long now = android.os.SystemClock.uptimeMillis();
            float d = targetY - scrollY;
            if (Math.abs(d) > 0.004f) {
                // 与帧率无关的指数逼近，掉帧时不会忽快忽慢
                float dt = lastFrameAt == 0 ? 0.016f
                        : Math.min(0.064f, (now - lastFrameAt) / 1000f);
                lastFrameAt = now;
                float k = 1f - (float) Math.exp(-dt * 13f);
                scrollY += d * k;
            } else {
                scrollY = targetY;
                lastFrameAt = 0;
            }
        } else {
            lastFrameAt = 0;
        }

        int n = lines.size();
        int from = Math.max(0, (int) Math.floor(scrollY) - 4);
        int to = Math.min(n - 1, (int) Math.ceil(scrollY) + 4);
        lastDrawnIndex = index;

        for (int i = from; i <= to; i++) {
            float offset = i - scrollY;
            float y = cy + offset * lineHeight;
            if (y < -lineHeight || y > h + lineHeight) {
                continue;
            }
            boolean isCur = (i == index);
            if (isCur) {
                cv.drawText(shown[i], cx, y, active);
            } else {
                float dist = Math.abs(offset);
                int a = (int) Math.max(0, 216 * (1f - dist / 4.5f));
                normal.setAlpha(Math.max(0, Math.min(255, a)));
                cv.drawText(shown[i], cx, y + textSize * 0.18f, normal);
            }
        }

        // 上下渐隐遮罩（shader 已缓存）
        if (topFade != null) {
            fadePaint.setShader(topFade);
            cv.drawRect(0, 0, w, h * 0.28f, fadePaint);
            fadePaint.setShader(bottomFade);
            cv.drawRect(0, h * 0.72f, w, h, fadePaint);
            fadePaint.setShader(null);
        }
    }

    // ------------------------------------------------------------ 触摸

    private float clampIndex(float v) {
        int n = lines.size();
        if (n <= 0) {
            return 0f;
        }
        return Math.max(0f, Math.min(n - 1, v));
    }

    /** 直接定位到某一行，不做滑动动画。 */
    public void snapTo(int i) {
        index = i;
        targetY = i;
        scrollY = i;
        lastFrameAt = 0;
        setHovering(false);
        invalidate();
    }

    /** 点"回到当前"：从悬停位置滑回正在唱的那句。 */
    public void backToCurrent() {
        if (lines.isEmpty()) {
            return;
        }
        int i = Math.max(0, index);
        targetY = i;
        lastFrameAt = 0;
        setHovering(false);
        postInvalidateOnAnimation();
    }

    public boolean isHovering() {
        return hovering;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (lines.isEmpty()) {
            return super.onTouchEvent(e);
        }
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downY = e.getY();
                downScroll = scrollY;
                dragging = false;
                tapCandidate = true;
                lastFrameAt = 0;
                // 真机上外层容器（LinearLayout / 手势区）会抢竖直滑动，
                // 不锁定的话手指一动就被父视图接管，表现就是"歌词不跟着动"。
                if (getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dy = e.getY() - downY;
                if (!dragging && Math.abs(dy) > touchSlop) {
                    dragging = true;
                    // 一进入拖动就锁死，别让 onDraw 抢位置
                    setHovering(true);
                    downY = e.getY();
                    downScroll = scrollY;
                }
                if (dragging) {
                    tapCandidate = false;
                    scrollY = clampIndex(downScroll - (e.getY() - downY) / lineHeight);
                    invalidate();
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
                if (tapCandidate && !dragging) {
                    int i = Math.round(scrollY + (e.getY() - viewH / 2f) / lineHeight);
                    if (i >= 0 && i < lines.size()) {
                        if (lineTap != null) {
                            lineTap.onLineTap(lines.get(i).timeMs, i);
                        }
                        // 点完那一句就回到跟随，这一句立刻成为当前行
                        snapTo(i);
                        performClick();
                    }
                } else if (dragging) {
                    // 松手停在原地（悬停），不自动弹回
                    setHovering(true);
                }
                tapCandidate = false;
                dragging = false;
                return true;

            case MotionEvent.ACTION_CANCEL:
                tapCandidate = false;
                dragging = false;
                return true;
        }
        return super.onTouchEvent(e);
    }

    @Override
    public boolean performClick() {
        return super.performClick();
    }

    public int currentIndex() {
        return index;
    }
}
