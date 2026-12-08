package com.carlauncher;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ReplacementSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Lightweight zero-dependency dark cockpit UI primitives (palette, ripple pills,
 * segmented controls, crisp Canvas vector icons, and wrapping FlowLayout).
 */
final class UiKit {

    // Surface & Typography palette
    static final int BG_ROOT = Color.parseColor("#0D1017");
    static final int BG_SURFACE = Color.parseColor("#151A25");
    static final int BG_PANEL = Color.parseColor("#121722");
    static final int BG_TILE = Color.parseColor("#161C28");
    static final int BORDER_SUBTLE = Color.parseColor("#242D40");
    static final int BORDER_PANEL = Color.parseColor("#2B364D");
    static final int BORDER_TILE = Color.parseColor("#222A3A");
    static final int DIVIDER = Color.parseColor("#2A3449");

    static final int TEXT_PRIMARY = Color.parseColor("#F1F5F9");
    static final int TEXT_SECONDARY = Color.parseColor("#94A3B8");
    static final int TEXT_MUTED = Color.parseColor("#6B7A90");
    static final int TEXT_LYRIC = Color.parseColor("#8EC5FF");
    static final int TEXT_PIN = Color.parseColor("#FBBF24");

    // Semantic Pill styles
    static final int STYLE_NEUTRAL = 0;
    static final int STYLE_PRIMARY_OFF = 1;
    static final int STYLE_PRIMARY_ON = 2;
    static final int STYLE_SUCCESS = 3;
    static final int STYLE_TEAL = 4;
    static final int STYLE_WARN = 5;
    static final int STYLE_DANGER = 6;
    static final int STYLE_GHOST = 7;

    static final int DOT_GREEN = Color.parseColor("#34D399");
    static final int DOT_TEAL = Color.parseColor("#38BDF8");
    static final int DOT_AMBER = Color.parseColor("#FBBF24");
    static final int DOT_RED = Color.parseColor("#F87171");
    static final int DOT_BLUE = Color.parseColor("#60A5FA");
    static final int DOT_MUTED = Color.parseColor("#64748B");

    private UiKit() {}

    static int dp(Context ctx, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }

    static float dpF(Context ctx, float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics());
    }

    static GradientDrawable cardBg(Context ctx, int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dpF(ctx, radiusDp));
        if (strokeColor != 0) {
            gd.setStroke(Math.max(1, dp(ctx, 1)), strokeColor);
        }
        return gd;
    }

    static Drawable rippleCardBg(Context ctx, int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable content = cardBg(ctx, fillColor, strokeColor, radiusDp);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dpF(ctx, radiusDp));
        return new RippleDrawable(ColorStateList.valueOf(0x30FFFFFF), content, mask);
    }

    static Drawable rippleSegmentBg(Context ctx, int radiusDp, boolean roundLeft, boolean roundRight) {
        float r = dpF(ctx, radiusDp);
        float[] radii = new float[]{
                roundLeft ? r : 0f, roundLeft ? r : 0f,
                roundRight ? r : 0f, roundRight ? r : 0f,
                roundRight ? r : 0f, roundRight ? r : 0f,
                roundLeft ? r : 0f, roundLeft ? r : 0f
        };
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadii(radii);
        return new RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, mask);
    }

    static TextView makePill(Context ctx, String text, int style, int textSp,
                             int padHDp, int radiusDp, View.OnClickListener listener) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        tv.setPadding(dp(ctx, padHDp), 0, dp(ctx, padHDp), 0);
        tv.setClickable(true);
        tv.setFocusable(true);
        applyPillStyle(ctx, tv, style, radiusDp, 0);
        if (listener != null) {
            tv.setOnClickListener(listener);
        }
        return tv;
    }

    static void applyPillStyle(Context ctx, TextView tv, int style, int radiusDp, int dotColor) {
        int fill;
        int stroke;
        int textColor;
        switch (style) {
            case STYLE_PRIMARY_OFF:
                fill = Color.parseColor("#1A3052");
                stroke = Color.parseColor("#325D9E");
                textColor = Color.parseColor("#DBEAFE");
                break;
            case STYLE_PRIMARY_ON:
                fill = Color.parseColor("#2563EB");
                stroke = Color.parseColor("#60A5FA");
                textColor = Color.WHITE;
                break;
            case STYLE_SUCCESS:
                fill = Color.parseColor("#143B31");
                stroke = Color.parseColor("#26755E");
                textColor = Color.parseColor("#D1FAE5");
                break;
            case STYLE_TEAL:
                fill = Color.parseColor("#14364A");
                stroke = Color.parseColor("#2B6E94");
                textColor = Color.parseColor("#E0F2FE");
                break;
            case STYLE_WARN:
                fill = Color.parseColor("#3B2412");
                stroke = Color.parseColor("#B45309");
                textColor = Color.parseColor("#FEF3C7");
                break;
            case STYLE_DANGER:
                fill = Color.parseColor("#381D23");
                stroke = Color.parseColor("#883040");
                textColor = Color.parseColor("#FECDD3");
                break;
            case STYLE_GHOST:
                fill = Color.parseColor("#171E2C");
                stroke = Color.parseColor("#283348");
                textColor = Color.parseColor("#CBD5E1");
                break;
            case STYLE_NEUTRAL:
            default:
                fill = Color.parseColor("#1C2434");
                stroke = Color.parseColor("#2E3A52");
                textColor = Color.parseColor("#E2E8F0");
                break;
        }
        tv.setTextColor(textColor);
        tv.setBackground(rippleCardBg(ctx, fill, stroke, radiusDp));
        if (dotColor != 0) {
            Drawable dot = new DotDrawable(dotColor, dp(ctx, 7));
            tv.setCompoundDrawablesRelative(dot, null, null, null);
            tv.setCompoundDrawablePadding(dp(ctx, 5));
        } else {
            tv.setCompoundDrawablesRelative(null, null, null, null);
        }
    }

    static CharSequence textWithTrailingDrawable(String text, Drawable drawable, int gapPx) {
        SpannableString ss = new SpannableString(text + " ");
        ss.setSpan(new CenteredDrawableSpan(drawable, gapPx), text.length(), ss.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return ss;
    }

    private static final class CenteredDrawableSpan extends ReplacementSpan {
        private final Drawable drawable;
        private final int gapPx;

        CenteredDrawableSpan(Drawable drawable, int gapPx) {
            this.drawable = drawable;
            this.gapPx = gapPx;
        }

        @Override
        public int getSize(Paint paint, CharSequence text, int start, int end, Paint.FontMetricsInt fm) {
            return gapPx + drawable.getIntrinsicWidth();
        }

        @Override
        public void draw(Canvas canvas, CharSequence text, int start, int end,
                         float x, int top, int y, int bottom, Paint paint) {
            Paint.FontMetricsInt pfm = paint.getFontMetricsInt();
            int textCenterY = y + (pfm.ascent + pfm.descent) / 2;
            int dh = drawable.getIntrinsicHeight();
            int dw = drawable.getIntrinsicWidth();
            int drawTop = textCenterY - dh / 2;
            canvas.save();
            canvas.translate(x + gapPx, drawTop);
            drawable.setBounds(0, 0, dw, dh);
            drawable.draw(canvas);
            canvas.restore();
        }
    }

    static LinearLayout makeSegmentedContainer(Context ctx, int heightPx) {
        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setBackground(cardBg(ctx, Color.parseColor("#19202F"), Color.parseColor("#2D384F"), 9));
        box.setLayoutParams(new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, heightPx));
        return box;
    }

    static View makeVerticalDivider(Context ctx, int heightPx) {
        View v = new View(ctx);
        v.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.max(1, dp(ctx, 1)), heightPx);
        v.setLayoutParams(lp);
        return v;
    }

    static TextView makeSegmentButton(Context ctx, String text, int textColor, int textSp,
                                      int minWidthDp, int padHDp, boolean roundLeft, boolean roundRight,
                                      View.OnClickListener listener) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        if (minWidthDp > 0) {
            tv.setMinWidth(dp(ctx, minWidthDp));
        }
        tv.setPadding(dp(ctx, padHDp), 0, dp(ctx, padHDp), 0);
        tv.setBackground(rippleSegmentBg(ctx, 9, roundLeft, roundRight));
        tv.setClickable(true);
        tv.setFocusable(true);
        if (listener != null) {
            tv.setOnClickListener(listener);
        }
        return tv;
    }

    /**
     * Wrapping horizontal flow layout so phone portrait controls and settings never require
     * horizontal scrolling.
     */
    static final class FlowLayout extends ViewGroup {
        private final int hGap;
        private final int vGap;

        FlowLayout(Context ctx, int hGapDp, int vGapDp) {
            super(ctx);
            this.hGap = dp(ctx, hGapDp);
            this.vGap = dp(ctx, vGapDp);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            int maxWidth = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                    ? Integer.MAX_VALUE
                    : MeasureSpec.getSize(widthMeasureSpec);
            int availW = Math.max(0, maxWidth - getPaddingLeft() - getPaddingRight());

            int lineW = 0;
            int lineH = 0;
            int totalH = 0;
            int maxLineW = 0;
            boolean anyOnLine = false;

            int count = getChildCount();
            for (int i = 0; i < count; i++) {
                View child = getChildAt(i);
                if (child.getVisibility() == GONE) continue;
                LayoutParams lp = child.getLayoutParams();
                int childWSpec = getChildMeasureSpec(
                        MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST), 0,
                        lp != null ? lp.width : LayoutParams.WRAP_CONTENT);
                int childHSpec = (lp != null && lp.height > 0)
                        ? MeasureSpec.makeMeasureSpec(lp.height, MeasureSpec.EXACTLY)
                        : MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
                child.measure(childWSpec, childHSpec);
                int cw = child.getMeasuredWidth();
                int ch = child.getMeasuredHeight();

                int nextW = anyOnLine ? (lineW + hGap + cw) : cw;
                if (anyOnLine && nextW > availW) {
                    maxLineW = Math.max(maxLineW, lineW);
                    totalH += lineH + vGap;
                    lineW = cw;
                    lineH = ch;
                } else {
                    lineW = nextW;
                    lineH = Math.max(lineH, ch);
                    anyOnLine = true;
                }
            }
            if (anyOnLine) {
                maxLineW = Math.max(maxLineW, lineW);
                totalH += lineH;
            }

            int measuredW = resolveSize(maxLineW + getPaddingLeft() + getPaddingRight(), widthMeasureSpec);
            int measuredH = resolveSize(totalH + getPaddingTop() + getPaddingBottom(), heightMeasureSpec);
            setMeasuredDimension(measuredW, measuredH);
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int availW = Math.max(0, (r - l) - getPaddingLeft() - getPaddingRight());
            int x = getPaddingLeft();
            int y = getPaddingTop();
            int lineH = 0;
            boolean anyOnLine = false;

            int count = getChildCount();
            // First pass per line to vertically center items of slightly different heights
            int lineStart = 0;
            int i = 0;
            while (i < count) {
                int lineW = 0;
                lineH = 0;
                anyOnLine = false;
                lineStart = i;
                while (i < count) {
                    View child = getChildAt(i);
                    if (child.getVisibility() == GONE) {
                        i++;
                        continue;
                    }
                    int cw = child.getMeasuredWidth();
                    int ch = child.getMeasuredHeight();
                    int nextW = anyOnLine ? (lineW + hGap + cw) : cw;
                    if (anyOnLine && nextW > availW) {
                        break;
                    }
                    lineW = nextW;
                    lineH = Math.max(lineH, ch);
                    anyOnLine = true;
                    i++;
                }
                if (!anyOnLine) break;
                x = getPaddingLeft();
                boolean firstInRow = true;
                for (int j = lineStart; j < i; j++) {
                    View child = getChildAt(j);
                    if (child.getVisibility() == GONE) continue;
                    if (!firstInRow) x += hGap;
                    int cw = child.getMeasuredWidth();
                    int ch = child.getMeasuredHeight();
                    int top = y + (lineH - ch) / 2;
                    child.layout(x, top, x + cw, top + ch);
                    x += cw;
                    firstInRow = false;
                }
                y += lineH + vGap;
            }
        }
    }

    /**
     * ScrollView with an upper height cap so an expanded settings drawer never pushes
     * the app grid completely off a short car screen.
     */
    static final class MaxHeightScrollView extends ScrollView {
        private final int maxHeightPx;

        MaxHeightScrollView(Context ctx, int maxHeightPx) {
            super(ctx);
            this.maxHeightPx = maxHeightPx;
            setVerticalScrollBarEnabled(false);
            setOverScrollMode(OVER_SCROLL_NEVER);
        }

        @Override
        protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
            if (maxHeightPx > 0) {
                int hMode = MeasureSpec.getMode(heightMeasureSpec);
                int hSize = MeasureSpec.getSize(heightMeasureSpec);
                if (hMode == MeasureSpec.UNSPECIFIED || hSize > maxHeightPx) {
                    heightMeasureSpec = MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST);
                }
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        }
    }

    // --- Crisp Canvas Drawables (consistent across AOSP & ColorOS) ---

    static final class DotDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;

        DotDrawable(int color, int sizePx) {
            this.size = Math.max(4, sizePx);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float r = Math.min(b.width(), b.height()) * 0.5f;
            canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), r, paint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class SearchIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;

        SearchIconDrawable(int color, int sizePx) {
            this.size = Math.max(8, sizePx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(Math.max(1.5f, sizePx * 0.13f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            float cx = b.left + w * 0.43f;
            float cy = b.top + h * 0.43f;
            float r = Math.min(w, h) * 0.29f;
            canvas.drawCircle(cx, cy, r, paint);
            float startX = cx + r * 0.72f;
            float startY = cy + r * 0.72f;
            canvas.drawLine(startX, startY, b.left + w * 0.86f, b.top + h * 0.86f, paint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class ClearIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;

        ClearIconDrawable(int color, int sizePx) {
            this.size = Math.max(8, sizePx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(Math.max(1.6f, sizePx * 0.14f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float p = b.width() * 0.24f;
            canvas.drawLine(b.left + p, b.top + p, b.right - p, b.bottom - p, paint);
            canvas.drawLine(b.right - p, b.top + p, b.left + p, b.bottom - p, paint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class RefreshIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path headPath = new Path();
        private final RectF arcRect = new RectF();
        private final int size;

        RefreshIconDrawable(int color, int sizePx) {
            this.size = Math.max(10, sizePx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(Math.max(1.7f, sizePx * 0.125f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float inset = b.width() * 0.20f;
            arcRect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
            // Clockwise arc from 35 deg (bottom-right) sweeping 285 deg to 320 deg (-40 deg, top-right)
            float startDeg = 35f;
            float sweepDeg = 285f;
            canvas.drawArc(arcRect, startDeg, sweepDeg, false, paint);

            double endRad = Math.toRadians(startDeg + sweepDeg);
            float r = arcRect.width() * 0.5f;
            float tipX = arcRect.centerX() + r * (float) Math.cos(endRad);
            float tipY = arcRect.centerY() + r * (float) Math.sin(endRad);

            // Tangent direction at end of clockwise arc is endRad + pi/2; arrow wings point backward from tip
            double backRad = endRad - Math.PI * 0.5;
            float wingLen = b.width() * 0.22f;
            double wing1 = backRad - Math.toRadians(36.0);
            double wing2 = backRad + Math.toRadians(44.0);

            headPath.reset();
            headPath.moveTo(tipX + wingLen * (float) Math.cos(wing1),
                    tipY + wingLen * (float) Math.sin(wing1));
            headPath.lineTo(tipX, tipY);
            headPath.lineTo(tipX + wingLen * (float) Math.cos(wing2),
                    tipY + wingLen * (float) Math.sin(wing2));
            canvas.drawPath(headPath, paint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class MusicNoteDrawable extends Drawable {
        private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;

        MusicNoteDrawable(int color, int sizePx) {
            this.size = Math.max(10, sizePx);
            fillPaint.setStyle(Paint.Style.FILL);
            fillPaint.setColor(color);
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeCap(Paint.Cap.ROUND);
            strokePaint.setStrokeJoin(Paint.Join.ROUND);
            strokePaint.setStrokeWidth(Math.max(1.5f, sizePx * 0.13f));
            strokePaint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        void setColor(int color) {
            fillPaint.setColor(color);
            strokePaint.setColor(color);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            float r = w * 0.17f;
            float lx = b.left + w * 0.28f;
            float ly = b.top + h * 0.77f;
            float rx = b.left + w * 0.74f;
            float ry = b.top + h * 0.68f;
            canvas.drawCircle(lx, ly, r, fillPaint);
            canvas.drawCircle(rx, ry, r, fillPaint);
            float stemTopL = b.top + h * 0.26f;
            float stemTopR = b.top + h * 0.17f;
            canvas.drawLine(lx + r * 0.75f, ly, lx + r * 0.75f, stemTopL, strokePaint);
            canvas.drawLine(rx + r * 0.75f, ry, rx + r * 0.75f, stemTopR, strokePaint);
            canvas.drawLine(lx + r * 0.75f, stemTopL, rx + r * 0.75f, stemTopR, strokePaint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) {
            fillPaint.setAlpha(alpha);
            strokePaint.setAlpha(alpha);
        }
        @Override public void setColorFilter(ColorFilter cf) {
            fillPaint.setColorFilter(cf);
            strokePaint.setColorFilter(cf);
        }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class ChevronDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int size;
        private final boolean up;

        ChevronDrawable(int color, int sizePx, boolean up) {
            this.size = Math.max(8, sizePx);
            this.up = up;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(Math.max(1.5f, sizePx * 0.16f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float x1 = b.left + b.width() * 0.20f;
            float xm = b.exactCenterX();
            float x2 = b.right - b.width() * 0.20f;
            float yTop = b.top + b.height() * 0.34f;
            float yBot = b.bottom - b.height() * 0.34f;
            path.reset();
            if (up) {
                path.moveTo(x1, yBot);
                path.lineTo(xm, yTop);
                path.lineTo(x2, yBot);
            } else {
                path.moveTo(x1, yTop);
                path.lineTo(xm, yBot);
                path.lineTo(x2, yTop);
            }
            canvas.drawPath(path, paint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
