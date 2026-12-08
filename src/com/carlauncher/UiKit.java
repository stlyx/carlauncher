package com.carlauncher;

import android.animation.ValueAnimator;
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
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Zero-dependency Material 3 Expressive dark cockpit UI primitives:
 * tonal surfaces (no wireframe clutter), animated M3 Switch, borderless M3 Segmented Control,
 * circular M3 IconButton, and crisp Canvas vector drawables.
 */
final class UiKit {

    // Material 3 Dark Tonal Surfaces
    static final int SURFACE = Color.parseColor("#0E1117");
    static final int SURFACE_SHEET = Color.parseColor("#141821");
    static final int SURFACE_CONTAINER = Color.parseColor("#1A1F2B");
    static final int SURFACE_CONTAINER_HIGH = Color.parseColor("#232A38");
    static final int DIVIDER = Color.parseColor("#242B3A");

    // Typography
    static final int ON_SURFACE = Color.parseColor("#ECEFF6");
    static final int ON_SURFACE_VARIANT = Color.parseColor("#95A0B4");
    static final int ON_SURFACE_MUTED = Color.parseColor("#6A758A");

    // M3 Expressive Semantic Tones
    static final int PRIMARY = Color.parseColor("#8AB4F8");
    static final int PRIMARY_TRACK = Color.parseColor("#4C8DF6");
    static final int PRIMARY_CONTAINER = Color.parseColor("#1E3456");
    static final int ON_PRIMARY_CONTAINER = Color.parseColor("#D6E6FF");

    static final int SUCCESS = Color.parseColor("#6DD5A5");
    static final int SUCCESS_CONTAINER = Color.parseColor("#16352A");
    static final int ON_SUCCESS_CONTAINER = Color.parseColor("#C7F3DE");

    static final int TEAL = Color.parseColor("#67C8F5");
    static final int TEAL_CONTAINER = Color.parseColor("#153345");
    static final int ON_TEAL_CONTAINER = Color.parseColor("#CDEEFF");

    static final int WARN = Color.parseColor("#F8C56B");
    static final int WARN_CONTAINER = Color.parseColor("#2F2212");
    static final int WARN_CHIP = Color.parseColor("#473218");
    static final int ON_WARN_CONTAINER = Color.parseColor("#FDE6B5");

    static final int DANGER = Color.parseColor("#F28B82");
    static final int DANGER_CONTAINER = Color.parseColor("#351D22");

    static final int PIN_GOLD = Color.parseColor("#FBBF24");

    private UiKit() {}

    static int dp(Context ctx, int value) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics()));
    }

    static float dpF(Context ctx, float value) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, value, ctx.getResources().getDisplayMetrics());
    }

    static Typeface mediumTypeface() {
        return Typeface.create("sans-serif-medium", Typeface.NORMAL);
    }

    static GradientDrawable tonalBg(Context ctx, int fillColor, int radiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        gd.setCornerRadius(dpF(ctx, radiusDp));
        return gd;
    }

    static GradientDrawable topRoundedBg(Context ctx, int fillColor, int topRadiusDp) {
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(fillColor);
        float r = dpF(ctx, topRadiusDp);
        gd.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        return gd;
    }

    static Drawable rippleTonalBg(Context ctx, int fillColor, int radiusDp) {
        GradientDrawable content = tonalBg(ctx, fillColor, radiusDp);
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setCornerRadius(dpF(ctx, radiusDp));
        return new RippleDrawable(ColorStateList.valueOf(0x28FFFFFF), content, mask);
    }

    static Drawable rippleCircleBg(Context ctx, int fillColor) {
        GradientDrawable content = null;
        if (fillColor != Color.TRANSPARENT) {
            content = new GradientDrawable();
            content.setShape(GradientDrawable.OVAL);
            content.setColor(fillColor);
        }
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        return new RippleDrawable(ColorStateList.valueOf(0x2EFFFFFF), content, mask);
    }

    static ImageView makeIconButton(Context ctx, Drawable icon, int sizeDp, int fillColor,
                                    String contentDesc, View.OnClickListener listener) {
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(icon);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setBackground(rippleCircleBg(ctx, fillColor));
        iv.setContentDescription(contentDesc);
        iv.setClickable(true);
        iv.setFocusable(true);
        if (listener != null) {
            iv.setOnClickListener(listener);
        }
        iv.setLayoutParams(new LinearLayout.LayoutParams(dp(ctx, sizeDp), dp(ctx, sizeDp)));
        return iv;
    }

    static TextView makeTonalButton(Context ctx, String text, int fillColor, int textColor,
                                    float textSp, int padHDp, int radiusDp, View.OnClickListener listener) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setTypeface(mediumTypeface());
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        tv.setPadding(dp(ctx, padHDp), 0, dp(ctx, padHDp), 0);
        tv.setBackground(rippleTonalBg(ctx, fillColor, radiusDp));
        tv.setClickable(true);
        tv.setFocusable(true);
        if (listener != null) {
            tv.setOnClickListener(listener);
        }
        return tv;
    }

    static TextView makeTextAction(Context ctx, String text, int textColor, float textSp,
                                   View.OnClickListener listener) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
        tv.setTypeface(mediumTypeface());
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setIncludeFontPadding(false);
        tv.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        tv.setBackground(rippleTonalBg(ctx, Color.TRANSPARENT, 12));
        tv.setClickable(true);
        tv.setFocusable(true);
        if (listener != null) {
            tv.setOnClickListener(listener);
        }
        return tv;
    }

    static View makeHairlineDivider(Context ctx) {
        View v = new View(ctx);
        v.setBackgroundColor(DIVIDER);
        v.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(ctx, 1))));
        return v;
    }

    /**
     * Authentic Material 3 Switch with smooth thumb scale & slide animation.
     */
    static final class M3Switch extends View {
        private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint checkPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF trackRect = new RectF();
        private final Path checkPath = new Path();

        private boolean checked = false;
        private float progress = 0f;
        private ValueAnimator animator;

        M3Switch(Context ctx) {
            super(ctx);
            trackPaint.setStyle(Paint.Style.FILL);
            thumbPaint.setStyle(Paint.Style.FILL);
            checkPaint.setStyle(Paint.Style.STROKE);
            checkPaint.setStrokeCap(Paint.Cap.ROUND);
            checkPaint.setStrokeJoin(Paint.Join.ROUND);
            checkPaint.setStrokeWidth(Math.max(1.8f, dpF(ctx, 1.7f)));
            checkPaint.setColor(PRIMARY_TRACK);
        }

        void setChecked(boolean isChecked, boolean animate) {
            if (this.checked == isChecked && (animate || progress == (isChecked ? 1f : 0f))) {
                return;
            }
            this.checked = isChecked;
            float target = isChecked ? 1f : 0f;
            if (animator != null) {
                animator.cancel();
                animator = null;
            }
            if (!animate || !isAttachedToWindow()) {
                progress = target;
                invalidate();
                return;
            }
            animator = ValueAnimator.ofFloat(progress, target);
            animator.setDuration(170L);
            animator.setInterpolator(new DecelerateInterpolator());
            animator.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator animation) {
                    progress = (Float) animation.getAnimatedValue();
                    invalidate();
                }
            });
            animator.start();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (w <= 0f || h <= 0f) return;

            float radius = h * 0.5f;
            trackRect.set(0f, 0f, w, h);
            trackPaint.setColor(blendColor(Color.parseColor("#2E3648"), PRIMARY_TRACK, progress));
            canvas.drawRoundRect(trackRect, radius, radius, trackPaint);

            // M3 Expressive thumb grows slightly when checked
            float thumbR = lerp(h * 0.29f, h * 0.39f, progress);
            float minCx = radius;
            float maxCx = w - radius;
            float cx = lerp(minCx, maxCx, progress);
            float cy = h * 0.5f;

            thumbPaint.setColor(blendColor(Color.parseColor("#98A4BA"), Color.WHITE, progress));
            canvas.drawCircle(cx, cy, thumbR, thumbPaint);

            if (progress > 0.55f) {
                float alphaF = (progress - 0.55f) / 0.45f;
                checkPaint.setAlpha(Math.round(255f * alphaF));
                float s = thumbR * 0.55f;
                checkPath.reset();
                checkPath.moveTo(cx - s * 0.85f, cy + s * 0.05f);
                checkPath.lineTo(cx - s * 0.15f, cy + s * 0.72f);
                checkPath.lineTo(cx + s * 0.92f, cy - s * 0.55f);
                canvas.drawPath(checkPath, checkPaint);
            }
        }

        private static float lerp(float a, float b, float t) {
            return a + (b - a) * t;
        }

        private static int blendColor(int c1, int c2, float t) {
            float inv = 1f - t;
            int a = Math.round(Color.alpha(c1) * inv + Color.alpha(c2) * t);
            int r = Math.round(Color.red(c1) * inv + Color.red(c2) * t);
            int g = Math.round(Color.green(c1) * inv + Color.green(c2) * t);
            int b = Math.round(Color.blue(c1) * inv + Color.blue(c2) * t);
            return Color.argb(a, r, g, b);
        }
    }

    /**
     * Borderless Material 3 Segmented Selector: soft track container with tonal active indicator.
     */
    static final class M3SegmentedControl extends LinearLayout {
        interface OnSelectListener {
            void onSelect(int index);
        }

        private final TextView[] items;
        private int selectedIndex = 0;

        M3SegmentedControl(Context ctx, String[] labels, int initialIndex,
                           int heightDp, float textSp, final OnSelectListener listener) {
            super(ctx);
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            int pad = dp(ctx, 3);
            setPadding(pad, pad, pad, pad);
            setBackground(tonalBg(ctx, SURFACE_CONTAINER_HIGH, 14));
            setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(ctx, heightDp)));

            this.items = new TextView[labels.length];
            for (int i = 0; i < labels.length; i++) {
                final int idx = i;
                TextView tv = new TextView(ctx);
                tv.setText(labels[i]);
                tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp);
                tv.setTypeface(mediumTypeface());
                tv.setSingleLine(true);
                tv.setGravity(Gravity.CENTER);
                tv.setIncludeFontPadding(false);
                tv.setPadding(dp(ctx, 5), 0, dp(ctx, 5), 0);
                tv.setClickable(true);
                tv.setFocusable(true);
                tv.setOnClickListener(new OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (selectedIndex != idx) {
                            setSelectedIndex(idx);
                            if (listener != null) {
                                listener.onSelect(idx);
                            }
                        }
                    }
                });
                items[i] = tv;
                addView(tv, new LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
            }
            setSelectedIndex(initialIndex);
        }

        void setSelectedIndex(int idx) {
            if (items.length == 0) return;
            selectedIndex = Math.max(0, Math.min(items.length - 1, idx));
            Context ctx = getContext();
            for (int i = 0; i < items.length; i++) {
                boolean active = (i == selectedIndex);
                items[i].setTextColor(active ? ON_PRIMARY_CONTAINER : ON_SURFACE_VARIANT);
                items[i].setBackground(active
                        ? rippleTonalBg(ctx, PRIMARY_CONTAINER, 11)
                        : rippleTonalBg(ctx, Color.TRANSPARENT, 11));
            }
        }
    }

    /**
     * Wrapping flow container for rare permission chips on ultra-narrow viewports.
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
            setMeasuredDimension(
                    resolveSize(maxLineW + getPaddingLeft() + getPaddingRight(), widthMeasureSpec),
                    resolveSize(totalH + getPaddingTop() + getPaddingBottom(), heightMeasureSpec));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            int availW = Math.max(0, (r - l) - getPaddingLeft() - getPaddingRight());
            int y = getPaddingTop();
            int count = getChildCount();
            int i = 0;
            while (i < count) {
                int lineW = 0;
                int lineH = 0;
                boolean anyOnLine = false;
                int lineStart = i;
                while (i < count) {
                    View child = getChildAt(i);
                    if (child.getVisibility() == GONE) {
                        i++;
                        continue;
                    }
                    int cw = child.getMeasuredWidth();
                    int ch = child.getMeasuredHeight();
                    int nextW = anyOnLine ? (lineW + hGap + cw) : cw;
                    if (anyOnLine && nextW > availW) break;
                    lineW = nextW;
                    lineH = Math.max(lineH, ch);
                    anyOnLine = true;
                    i++;
                }
                if (!anyOnLine) break;
                int x = getPaddingLeft();
                boolean first = true;
                for (int j = lineStart; j < i; j++) {
                    View child = getChildAt(j);
                    if (child.getVisibility() == GONE) continue;
                    if (!first) x += hGap;
                    int cw = child.getMeasuredWidth();
                    int ch = child.getMeasuredHeight();
                    int top = y + (lineH - ch) / 2;
                    child.layout(x, top, x + cw, top + ch);
                    x += cw;
                    first = false;
                }
                y += lineH + vGap;
            }
        }
    }

    // =========================================================================
    // CRISP CANVAS VECTOR DRAWABLES
    // =========================================================================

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
            paint.setStrokeWidth(Math.max(1.6f, sizePx * 0.125f));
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
            canvas.drawLine(cx + r * 0.72f, cy + r * 0.72f, b.left + w * 0.86f, b.top + h * 0.86f, paint);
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
            paint.setStrokeWidth(Math.max(1.6f, sizePx * 0.135f));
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
            paint.setStrokeWidth(Math.max(1.7f, sizePx * 0.115f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float inset = b.width() * 0.20f;
            arcRect.set(b.left + inset, b.top + inset, b.right - inset, b.bottom - inset);
            float startDeg = 35f;
            float sweepDeg = 285f;
            canvas.drawArc(arcRect, startDeg, sweepDeg, false, paint);

            double endRad = Math.toRadians(startDeg + sweepDeg);
            float r = arcRect.width() * 0.5f;
            float tipX = arcRect.centerX() + r * (float) Math.cos(endRad);
            float tipY = arcRect.centerY() + r * (float) Math.sin(endRad);

            double backRad = endRad - Math.PI * 0.5;
            float wingLen = b.width() * 0.21f;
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

    static final class SettingsGearDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int size;

        SettingsGearDrawable(int color, int sizePx) {
            this.size = Math.max(12, sizePx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(Math.max(1.7f, sizePx * 0.11f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float cx = b.exactCenterX();
            float cy = b.exactCenterY();
            float r = Math.min(b.width(), b.height()) * 0.5f;
            float innerR = r * 0.30f;
            float ringR = r * 0.62f;
            float toothInner = r * 0.68f;
            float toothOuter = r * 0.88f;

            canvas.drawCircle(cx, cy, innerR, paint);
            canvas.drawCircle(cx, cy, ringR, paint);
            for (int i = 0; i < 8; i++) {
                double rad = Math.toRadians(i * 45.0);
                float cos = (float) Math.cos(rad);
                float sin = (float) Math.sin(rad);
                canvas.drawLine(cx + toothInner * cos, cy + toothInner * sin,
                        cx + toothOuter * cos, cy + toothOuter * sin, paint);
            }
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class BackArrowDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path headPath = new Path();
        private final int size;

        BackArrowDrawable(int color, int sizePx) {
            this.size = Math.max(10, sizePx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(Math.max(1.7f, sizePx * 0.13f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        void setColor(int color) {
            paint.setColor(color);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float cy = b.exactCenterY();
            float tipX = b.left + b.width() * 0.22f;
            float tailX = b.left + b.width() * 0.80f;
            float head = b.width() * 0.24f;
            headPath.reset();
            headPath.moveTo(tipX + head, cy - head);
            headPath.lineTo(tipX, cy);
            headPath.lineTo(tipX + head, cy + head);
            canvas.drawPath(headPath, paint);
            canvas.drawLine(tipX + paint.getStrokeWidth() * 0.3f, cy, tailX, cy, paint);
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
            strokePaint.setStrokeWidth(Math.max(1.5f, sizePx * 0.125f));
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
            float r = w * 0.16f;
            float lx = b.left + w * 0.28f;
            float ly = b.top + h * 0.77f;
            float rx = b.left + w * 0.74f;
            float ry = b.top + h * 0.68f;
            canvas.drawCircle(lx, ly, r, fillPaint);
            canvas.drawCircle(rx, ry, r, fillPaint);
            float stemTopL = b.top + h * 0.25f;
            float stemTopR = b.top + h * 0.16f;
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

    static final class SwapSourceDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int size;

        SwapSourceDrawable(int color, int sizePx) {
            this.size = Math.max(10, sizePx);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(Math.max(1.5f, sizePx * 0.12f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        void setColor(int color) {
            paint.setColor(color);
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            float l = b.left + w * 0.18f;
            float r = b.left + w * 0.82f;
            float y1 = b.top + h * 0.34f;
            float y2 = b.top + h * 0.66f;
            float head = w * 0.16f;

            // Top arrow ->
            canvas.drawLine(l, y1, r, y1, paint);
            path.reset();
            path.moveTo(r - head, y1 - head);
            path.lineTo(r, y1);
            path.lineTo(r - head, y1 + head);
            canvas.drawPath(path, paint);

            // Bottom arrow <-
            canvas.drawLine(r, y2, l, y2, paint);
            path.reset();
            path.moveTo(l + head, y2 - head);
            path.lineTo(l, y2);
            path.lineTo(l + head, y2 + head);
            canvas.drawPath(path, paint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }

    static final class PlayIconDrawable extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int size;

        PlayIconDrawable(int color, int sizePx) {
            this.size = Math.max(8, sizePx);
            paint.setStyle(Paint.Style.FILL_AND_STROKE);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStrokeWidth(Math.max(1f, sizePx * 0.12f));
            paint.setColor(color);
            setBounds(0, 0, this.size, this.size);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            float w = b.width();
            float h = b.height();
            path.reset();
            path.moveTo(b.left + w * 0.28f, b.top + h * 0.18f);
            path.lineTo(b.left + w * 0.82f, b.top + h * 0.50f);
            path.lineTo(b.left + w * 0.28f, b.top + h * 0.82f);
            path.close();
            canvas.drawPath(path, paint);
        }

        @Override public int getIntrinsicWidth() { return size; }
        @Override public int getIntrinsicHeight() { return size; }
        @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
        @Override public void setColorFilter(ColorFilter cf) { paint.setColorFilter(cf); }
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
    }
}
