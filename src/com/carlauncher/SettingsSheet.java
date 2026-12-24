package com.carlauncher;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.Locale;

/**
 * Material 3 Expressive Settings Sheet:
 * - Phone portrait: Modal Bottom Sheet with drag handle and grouped tonal cards.
 * - Car landscape: 2-column centered floating sheet with light dim so live floating
 *   lyrics remain visible while tuning font size, position, background, and offset.
 */
final class SettingsSheet {

    interface Host {
        boolean isWideLayout();
        int getLaunchMode();
        void setLaunchMode(int mode);
        String getDiagText();
        String getVersionName();
        boolean isCheckingUpdate();
        void onLyricsSettingsChanged();
        void onSourcePrefChanged();
        void onLyricsPlusUrlChanged();
        void onBackModeChanged();
        void onRemountCurrentDisplay();
        void onResetBackPosition();
        void onClearLyricCache();
        void onCheckUpdateRequested();
    }

    private final Context ctx;
    private final Host host;
    private Dialog dialog;
    private Dialog urlDialog;

    private UiKit.M3Switch lyricsSwitch;
    private UiKit.M3SegmentedControl scopeSeg;
    private UiKit.M3SegmentedControl sourceSeg;
    private TextView lyricsPlusUrlSubtitleView;
    private UiKit.M3SegmentedControl linesSeg;
    private UiKit.M3Switch tradToSimpSwitch;
    private UiKit.M3SegmentedControl posAnchorSeg;
    private UiKit.M3SegmentedControl bgSeg;
    private UiKit.M3SegmentedControl backModeSeg;
    private UiKit.M3SegmentedControl launchModeSeg;

    private TextView fontValueView;
    private TextView widthValueView;
    private TextView posSubtitleView;
    private TextView offsetValueView;
    private TextView diagTextView;
    private TextView checkUpdateLink;

    SettingsSheet(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
    }

    boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    void dismiss() {
        dismissUrlDialog();
        if (dialog != null) {
            try {
                if (dialog.isShowing()) {
                    dialog.dismiss();
                }
            } catch (Throwable ignored) {}
            dialog = null;
        }
    }

    private void dismissUrlDialog() {
        if (urlDialog != null) {
            try {
                if (urlDialog.isShowing()) {
                    urlDialog.dismiss();
                }
            } catch (Throwable ignored) {}
            urlDialog = null;
        }
    }

    void show() {
        dismiss();
        final boolean wide = host.isWideLayout();

        dialog = new Dialog(ctx);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setCanceledOnTouchOutside(true);

        LinearLayout sheet = new LinearLayout(ctx);
        sheet.setOrientation(LinearLayout.VERTICAL);
        if (wide) {
            sheet.setBackground(UiKit.tonalBg(ctx, UiKit.SURFACE_SHEET, 24));
            sheet.setPadding(dp(18), dp(14), dp(18), dp(16));
        } else {
            sheet.setBackground(UiKit.topRoundedBg(ctx, UiKit.SURFACE_SHEET, 28));
            sheet.setPadding(dp(16), dp(10), dp(16), dp(18));
        }

        // Drag handle on phone bottom sheet
        if (!wide) {
            View handle = new View(ctx);
            handle.setBackground(UiKit.tonalBg(ctx, Color.parseColor("#3B4457"), 3));
            LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(dp(36), dp(4));
            hLp.gravity = Gravity.CENTER_HORIZONTAL;
            hLp.bottomMargin = dp(10);
            sheet.addView(handle, hLp);
        }

        // Sheet header
        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams headerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        headerLp.bottomMargin = dp(12);
        sheet.addView(header, headerLp);

        TextView title = new TextView(ctx);
        title.setText("设置");
        title.setTextColor(UiKit.ON_SURFACE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        title.setTypeface(UiKit.mediumTypeface());
        title.setIncludeFontPadding(false);
        header.addView(title);

        TextView ver = new TextView(ctx);
        ver.setText("v" + host.getVersionName());
        ver.setTextColor(UiKit.ON_SURFACE_MUTED);
        ver.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        ver.setIncludeFontPadding(false);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.leftMargin = dp(8);
        header.addView(ver, vLp);

        header.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

        checkUpdateLink = UiKit.makeTextAction(ctx,
                host.isCheckingUpdate() ? "检查中…" : "检查更新",
                UiKit.PRIMARY, 12.5f, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.onCheckUpdateRequested();
                        refreshState();
                    }
                });
        header.addView(checkUpdateLink);

        ImageView closeBtn = UiKit.makeIconButton(ctx,
                new UiKit.ClearIconDrawable(UiKit.ON_SURFACE_VARIANT, dp(16)),
                34, UiKit.SURFACE_CONTAINER, "关闭设置", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dismiss();
                    }
                });
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        closeLp.leftMargin = dp(6);
        header.addView(closeBtn, closeLp);

        // Scrollable content body
        ScrollView scroll = new ScrollView(ctx);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);

        View lyricsCard = buildLyricsCard();
        View tuneCard = buildTuneCard();
        View systemCard = buildSystemCard();

        if (wide) {
            LinearLayout cols = new LinearLayout(ctx);
            cols.setOrientation(LinearLayout.HORIZONTAL);

            LinearLayout leftCol = new LinearLayout(ctx);
            leftCol.setOrientation(LinearLayout.VERTICAL);
            leftCol.addView(makeGroupLabel("悬浮歌词"));
            leftCol.addView(lyricsCard);

            LinearLayout rightCol = new LinearLayout(ctx);
            rightCol.setOrientation(LinearLayout.VERTICAL);
            rightCol.addView(makeGroupLabel("外观与微调"));
            rightCol.addView(tuneCard);
            TextView sysLabel = makeGroupLabel("返回键与系统");
            LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            slp.topMargin = dp(10);
            slp.bottomMargin = dp(6);
            rightCol.addView(sysLabel, slp);
            rightCol.addView(systemCard);

            cols.addView(leftCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            rLp.leftMargin = dp(14);
            cols.addView(rightCol, rLp);

            scroll.addView(cols, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            LinearLayout stack = new LinearLayout(ctx);
            stack.setOrientation(LinearLayout.VERTICAL);

            stack.addView(makeGroupLabel("悬浮歌词"));
            stack.addView(lyricsCard);

            TextView tuneLabel = makeGroupLabel("外观与微调");
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            tl.topMargin = dp(12);
            tl.bottomMargin = dp(6);
            stack.addView(tuneLabel, tl);
            stack.addView(tuneCard);

            TextView sysLabel = makeGroupLabel("返回键与系统");
            LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sl.topMargin = dp(12);
            sl.bottomMargin = dp(6);
            stack.addView(sysLabel, sl);
            stack.addView(systemCard);

            scroll.addView(stack, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        sheet.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(sheet);

        Window win = dialog.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setDimAmount(0.26f);
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = win.getAttributes();
            if (wide) {
                lp.width = Math.min(dp(880), (int) (dm.widthPixels * 0.94f));
                lp.height = Math.min(dp(385), (int) (dm.heightPixels * 0.92f));
                lp.gravity = Gravity.CENTER;
            } else {
                lp.width = WindowManager.LayoutParams.MATCH_PARENT;
                lp.height = (int) (dm.heightPixels * 0.80f);
                lp.gravity = Gravity.BOTTOM;
            }
            win.setAttributes(lp);
        }

        applyState(false);
        dialog.show();
    }

    void refreshState() {
        if (!isShowing()) return;
        applyState(true);
    }

    private void applyState(boolean animateSwitch) {
        if (lyricsSwitch != null) {
            lyricsSwitch.setChecked(LyricPrefs.isEnabled(ctx), animateSwitch);
        }
        if (scopeSeg != null) {
            scopeSeg.setSelectedIndex(LyricPrefs.isOnlyAppleAndYt(ctx) ? 0 : 1);
        }
        if (sourceSeg != null) {
            int pref = LyricPrefs.getPreferredSource(ctx);
            int idx = pref == LyricPrefs.SOURCE_LYRICSPLUS_FIRST ? 1
                    : (pref == LyricPrefs.SOURCE_LRCLIB_FIRST ? 2 : 0);
            sourceSeg.setSelectedIndex(idx);
        }
        if (lyricsPlusUrlSubtitleView != null) {
            String customUrl = LyricPrefs.getLyricsPlusUrl(ctx);
            if (customUrl.isEmpty()) {
                lyricsPlusUrlSubtitleView.setText("内置公共节点（Apple / QQ / MXM）");
            } else {
                String shortUrl = customUrl.replaceFirst("(?i)^https://", "");
                lyricsPlusUrlSubtitleView.setText("自定义：" + shortUrl);
            }
        }
        if (linesSeg != null) {
            linesSeg.setSelectedIndex(LyricPrefs.isTwoLines(ctx) ? 0 : 1);
        }
        if (tradToSimpSwitch != null) {
            tradToSimpSwitch.setChecked(LyricPrefs.isTradToSimp(ctx), animateSwitch);
        }
        if (posAnchorSeg != null) {
            int p = LyricPrefs.getPosition(ctx);
            posAnchorSeg.setSelectedIndex(p == LyricPrefs.POS_UPPER_MID ? 1 : (p == LyricPrefs.POS_BOTTOM ? 2 : 0));
        }
        if (bgSeg != null) {
            int a = LyricPrefs.getBgAlphaPct(ctx);
            bgSeg.setSelectedIndex(a <= 0 ? 2 : (a <= 55 ? 1 : 0));
        }
        if (fontValueView != null) {
            fontValueView.setText(LyricPrefs.getFontSizeSp(ctx) + "sp");
        }
        if (widthValueView != null) {
            int wSp = LyricPrefs.getMaxWidthSp(ctx);
            widthValueView.setText(wSp <= 0 ? "自动" : (wSp + "sp"));
        }
        if (posSubtitleView != null) {
            int x = LyricPrefs.getXOffsetDp(ctx);
            int y = LyricPrefs.getYOffsetDp(ctx);
            posSubtitleView.setText("X " + (x > 0 ? "+" : "") + x + "dp · Y " + y + "dp");
        }
        if (offsetValueView != null) {
            int off = LyricPrefs.getOffsetMs(ctx);
            offsetValueView.setText((off > 0 ? "+" : "") + String.format(Locale.US, "%.1fs", off / 1000.0));
        }
        if (backModeSeg != null) {
            backModeSeg.setSelectedIndex(LyricPrefs.getBackButtonMode(ctx));
        }
        if (launchModeSeg != null) {
            launchModeSeg.setSelectedIndex(host.getLaunchMode());
        }
        if (diagTextView != null) {
            diagTextView.setText(host.getDiagText());
        }
        if (checkUpdateLink != null) {
            boolean busy = host.isCheckingUpdate();
            checkUpdateLink.setEnabled(!busy);
            checkUpdateLink.setText(busy ? "检查中…" : "检查更新");
        }
    }

    private LinearLayout makeGroupCard() {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(UiKit.tonalBg(ctx, UiKit.SURFACE_CONTAINER, 18));
        card.setPadding(dp(14), dp(4), dp(14), dp(4));
        return card;
    }

    private TextView makeGroupLabel(String title) {
        TextView tv = new TextView(ctx);
        tv.setText(title);
        tv.setTextColor(UiKit.PRIMARY);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        tv.setTypeface(UiKit.mediumTypeface());
        tv.setIncludeFontPadding(false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(4);
        lp.bottomMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private LinearLayout makeSettingRow(String title, String subtitle, View trailing) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int padV = dp(host.isWideLayout() ? 7 : 9);
        row.setPadding(0, padV, 0, padV);

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(title);
        tvTitle.setTextColor(UiKit.ON_SURFACE);
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        tvTitle.setTypeface(UiKit.mediumTypeface());
        tvTitle.setIncludeFontPadding(false);
        textCol.addView(tvTitle);

        if (subtitle != null && !subtitle.isEmpty()) {
            TextView tvSub = new TextView(ctx);
            tvSub.setText(subtitle);
            tvSub.setTextColor(UiKit.ON_SURFACE_MUTED);
            tvSub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
            tvSub.setIncludeFontPadding(false);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            sLp.topMargin = dp(2);
            textCol.addView(tvSub, sLp);
        }

        row.addView(textCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (trailing != null) {
            LinearLayout.LayoutParams trLp = (trailing.getLayoutParams() instanceof LinearLayout.LayoutParams)
                    ? (LinearLayout.LayoutParams) trailing.getLayoutParams()
                    : new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            trLp.leftMargin = dp(10);
            row.addView(trailing, trLp);
        }
        return row;
    }

    private View buildLyricsCard() {
        LinearLayout card = makeGroupCard();

        // 1. Toggle lyrics switch
        lyricsSwitch = new UiKit.M3Switch(ctx);
        lyricsSwitch.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(26)));
        LinearLayout toggleRow = makeSettingRow("显示悬浮歌词", null, lyricsSwitch);
        toggleRow.setClickable(true);
        toggleRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setEnabled(ctx, !LyricPrefs.isEnabled(ctx));
                host.onLyricsSettingsChanged();
                refreshState();
            }
        });
        card.addView(toggleRow);
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 2. Scope
        scopeSeg = new UiKit.M3SegmentedControl(ctx, new String[]{"AM / YTM", "全部音乐"}, 0, 32, 11.5f,
                new UiKit.M3SegmentedControl.OnSelectListener() {
                    @Override
                    public void onSelect(int index) {
                        LyricPrefs.setOnlyAppleAndYt(ctx, index == 0);
                        host.onLyricsSettingsChanged();
                    }
                });
        scopeSeg.setLayoutParams(new LinearLayout.LayoutParams(dp(156), dp(32)));
        card.addView(makeSettingRow("监听范围", null, scopeSeg));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 3. Preferred source
        sourceSeg = new UiKit.M3SegmentedControl(ctx, new String[]{"网易云", "Lyrics+", "LRCLIB"}, 0, 32, 11f,
                new UiKit.M3SegmentedControl.OnSelectListener() {
                    @Override
                    public void onSelect(int index) {
                        int pref = index == 1 ? LyricPrefs.SOURCE_LYRICSPLUS_FIRST
                                : (index == 2 ? LyricPrefs.SOURCE_LRCLIB_FIRST : LyricPrefs.SOURCE_NETEASE_FIRST);
                        LyricPrefs.setPreferredSource(ctx, pref);
                        host.onSourcePrefChanged();
                    }
                });
        sourceSeg.setLayoutParams(new LinearLayout.LayoutParams(dp(192), dp(32)));
        card.addView(makeSettingRow("默认词源", null, sourceSeg));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 3b. Custom LyricsPlus server URL
        TextView configUrlAction = UiKit.makeTextAction(ctx, "配置", UiKit.PRIMARY, 12.5f,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        showLyricsPlusUrlDialog();
                    }
                });
        LinearLayout urlRow = makeSettingRow("Lyrics+ 节点", "内置公共节点（Apple / QQ / MXM）", configUrlAction);
        if (urlRow.getChildCount() > 0 && urlRow.getChildAt(0) instanceof LinearLayout) {
            LinearLayout textCol = (LinearLayout) urlRow.getChildAt(0);
            if (textCol.getChildCount() > 1 && textCol.getChildAt(1) instanceof TextView) {
                lyricsPlusUrlSubtitleView = (TextView) textCol.getChildAt(1);
                lyricsPlusUrlSubtitleView.setSingleLine(true);
                lyricsPlusUrlSubtitleView.setEllipsize(TextUtils.TruncateAt.END);
            }
        }
        urlRow.setClickable(true);
        urlRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showLyricsPlusUrlDialog();
            }
        });
        card.addView(urlRow);
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 4. Lines
        linesSeg = new UiKit.M3SegmentedControl(ctx, new String[]{"双行", "单行"}, 0, 32, 11.5f,
                new UiKit.M3SegmentedControl.OnSelectListener() {
                    @Override
                    public void onSelect(int index) {
                        LyricPrefs.setTwoLines(ctx, index == 0);
                        host.onLyricsSettingsChanged();
                    }
                });
        linesSeg.setLayoutParams(new LinearLayout.LayoutParams(dp(132), dp(32)));
        card.addView(makeSettingRow("显示行数", null, linesSeg));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 4b. Traditional-to-Simplified Chinese conversion
        tradToSimpSwitch = new UiKit.M3Switch(ctx);
        tradToSimpSwitch.setLayoutParams(new LinearLayout.LayoutParams(dp(44), dp(26)));
        LinearLayout tradRow = makeSettingRow("繁体转简体", "自动将繁体歌词转为简体", tradToSimpSwitch);
        tradRow.setClickable(true);
        tradRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setTradToSimp(ctx, !LyricPrefs.isTradToSimp(ctx));
                host.onLyricsSettingsChanged();
                refreshState();
            }
        });
        card.addView(tradRow);
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 5. Anchor position
        posAnchorSeg = new UiKit.M3SegmentedControl(ctx, new String[]{"顶部", "中上", "底部"}, 0, 32, 11.5f,
                new UiKit.M3SegmentedControl.OnSelectListener() {
                    @Override
                    public void onSelect(int index) {
                        int pos = index == 1 ? LyricPrefs.POS_UPPER_MID
                                : (index == 2 ? LyricPrefs.POS_BOTTOM : LyricPrefs.POS_TOP);
                        LyricPrefs.setPosition(ctx, pos);
                        host.onLyricsSettingsChanged();
                    }
                });
        posAnchorSeg.setLayoutParams(new LinearLayout.LayoutParams(dp(168), dp(32)));
        card.addView(makeSettingRow("位置锚点", null, posAnchorSeg));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 6. Background style
        bgSeg = new UiKit.M3SegmentedControl(ctx, new String[]{"深", "浅", "无背景"}, 0, 32, 11.5f,
                new UiKit.M3SegmentedControl.OnSelectListener() {
                    @Override
                    public void onSelect(int index) {
                        int alpha = index == 2 ? 0 : (index == 1 ? 45 : 76);
                        LyricPrefs.setBgAlphaPct(ctx, alpha);
                        host.onLyricsSettingsChanged();
                    }
                });
        bgSeg.setLayoutParams(new LinearLayout.LayoutParams(dp(168), dp(32)));
        card.addView(makeSettingRow("背景样式", null, bgSeg));

        return card;
    }

    private View buildTuneCard() {
        LinearLayout card = makeGroupCard();

        // 1. Font size stepper
        LinearLayout fontCtrl = new LinearLayout(ctx);
        fontCtrl.setOrientation(LinearLayout.HORIZONTAL);
        fontCtrl.setGravity(Gravity.CENTER_VERTICAL);
        fontCtrl.setBackground(UiKit.tonalBg(ctx, UiKit.SURFACE_CONTAINER_HIGH, 14));
        fontCtrl.setPadding(dp(3), dp(3), dp(3), dp(3));

        TextView fMinus = UiKit.makeTonalButton(ctx, "−", Color.TRANSPARENT, UiKit.ON_SURFACE, 15, 10, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setFontSizeSp(ctx, LyricPrefs.getFontSizeSp(ctx) - 2);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        fontValueView = UiKit.makeTonalButton(ctx, "26sp", UiKit.PRIMARY_CONTAINER, UiKit.ON_PRIMARY_CONTAINER, 12, 10, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        int cur = LyricPrefs.getFontSizeSp(ctx);
                        int[] presets = new int[]{18, 24, 30, 36, 42, 48};
                        int next = presets[0];
                        for (int p : presets) {
                            if (p > cur) {
                                next = p;
                                break;
                            }
                        }
                        LyricPrefs.setFontSizeSp(ctx, next);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        TextView fPlus = UiKit.makeTonalButton(ctx, "+", Color.TRANSPARENT, UiKit.ON_SURFACE, 15, 10, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setFontSizeSp(ctx, LyricPrefs.getFontSizeSp(ctx) + 2);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        fontCtrl.addView(fMinus, new LinearLayout.LayoutParams(dp(32), dp(26)));
        fontCtrl.addView(fontValueView, new LinearLayout.LayoutParams(dp(56), dp(26)));
        fontCtrl.addView(fPlus, new LinearLayout.LayoutParams(dp(32), dp(26)));
        card.addView(makeSettingRow("歌词字号", "点击数值切换预设档位", fontCtrl));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 1b. Max lyric width limit stepper (in sp)
        LinearLayout widthCtrl = new LinearLayout(ctx);
        widthCtrl.setOrientation(LinearLayout.HORIZONTAL);
        widthCtrl.setGravity(Gravity.CENTER_VERTICAL);
        widthCtrl.setBackground(UiKit.tonalBg(ctx, UiKit.SURFACE_CONTAINER_HIGH, 14));
        widthCtrl.setPadding(dp(3), dp(3), dp(3), dp(3));

        TextView wMinus = UiKit.makeTonalButton(ctx, "−", Color.TRANSPARENT, UiKit.ON_SURFACE, 15, 10, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        int cur = LyricPrefs.getMaxWidthSp(ctx);
                        int next = cur <= 0
                                ? LyricPrefs.MAX_MAX_WIDTH_SP
                                : Math.max(LyricPrefs.MIN_MAX_WIDTH_SP, cur - LyricPrefs.WIDTH_STEP_SP);
                        LyricPrefs.setMaxWidthSp(ctx, next);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        widthValueView = UiKit.makeTonalButton(ctx, "600sp", UiKit.PRIMARY_CONTAINER, UiKit.ON_PRIMARY_CONTAINER, 12, 8, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        int cur = LyricPrefs.getMaxWidthSp(ctx);
                        int[] presets = new int[]{280, 400, 520, 600, 720, 840, 0};
                        int next = presets[0];
                        if (cur > 0) {
                            next = 0;
                            for (int p : presets) {
                                if (p > cur) {
                                    next = p;
                                    break;
                                }
                            }
                        }
                        LyricPrefs.setMaxWidthSp(ctx, next);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        TextView wPlus = UiKit.makeTonalButton(ctx, "+", Color.TRANSPARENT, UiKit.ON_SURFACE, 15, 10, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        int cur = LyricPrefs.getMaxWidthSp(ctx);
                        int next;
                        if (cur <= 0 || cur >= LyricPrefs.MAX_MAX_WIDTH_SP) {
                            next = LyricPrefs.MAX_WIDTH_AUTO;
                        } else {
                            next = Math.min(LyricPrefs.MAX_MAX_WIDTH_SP, cur + LyricPrefs.WIDTH_STEP_SP);
                        }
                        LyricPrefs.setMaxWidthSp(ctx, next);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        widthCtrl.addView(wMinus, new LinearLayout.LayoutParams(dp(32), dp(26)));
        widthCtrl.addView(widthValueView, new LinearLayout.LayoutParams(dp(64), dp(26)));
        widthCtrl.addView(wPlus, new LinearLayout.LayoutParams(dp(32), dp(26)));
        card.addView(makeSettingRow("歌词宽度", "超宽换行 · 点击切换档位", widthCtrl));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 2. Position fine-tuning
        LinearLayout posRow = new LinearLayout(ctx);
        posRow.setOrientation(LinearLayout.HORIZONTAL);
        posRow.setGravity(Gravity.CENTER_VERTICAL);
        posRow.setPadding(0, dp(9), 0, dp(9));

        LinearLayout posText = new LinearLayout(ctx);
        posText.setOrientation(LinearLayout.VERTICAL);
        TextView posTitle = new TextView(ctx);
        posTitle.setText("位置微调");
        posTitle.setTextColor(UiKit.ON_SURFACE);
        posTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        posTitle.setTypeface(UiKit.mediumTypeface());
        posTitle.setIncludeFontPadding(false);
        posText.addView(posTitle);

        posSubtitleView = new TextView(ctx);
        posSubtitleView.setTextColor(UiKit.ON_SURFACE_MUTED);
        posSubtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        posSubtitleView.setIncludeFontPadding(false);
        LinearLayout.LayoutParams psLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        psLp.topMargin = dp(2);
        posText.addView(posSubtitleView, psLp);
        posRow.addView(posText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout padCtrl = new LinearLayout(ctx);
        padCtrl.setOrientation(LinearLayout.HORIZONTAL);
        padCtrl.setGravity(Gravity.CENTER_VERTICAL);
        padCtrl.setBackground(UiKit.tonalBg(ctx, UiKit.SURFACE_CONTAINER_HIGH, 14));
        padCtrl.setPadding(dp(3), dp(3), dp(3), dp(3));

        padCtrl.addView(makeNudgeBtn("↑", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int delta = LyricPrefs.getPosition(ctx) == LyricPrefs.POS_BOTTOM ? 10 : -10;
                LyricPrefs.setYOffsetDp(ctx, LyricPrefs.getYOffsetDp(ctx) + delta);
                host.onLyricsSettingsChanged();
                refreshState();
            }
        }));
        padCtrl.addView(makeNudgeBtn("↓", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                int delta = LyricPrefs.getPosition(ctx) == LyricPrefs.POS_BOTTOM ? -10 : 10;
                LyricPrefs.setYOffsetDp(ctx, LyricPrefs.getYOffsetDp(ctx) + delta);
                host.onLyricsSettingsChanged();
                refreshState();
            }
        }));
        padCtrl.addView(makeNudgeBtn("←", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setXOffsetDp(ctx, LyricPrefs.getXOffsetDp(ctx) - 20);
                host.onLyricsSettingsChanged();
                refreshState();
            }
        }));
        padCtrl.addView(makeNudgeBtn("→", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                LyricPrefs.setXOffsetDp(ctx, LyricPrefs.getXOffsetDp(ctx) + 20);
                host.onLyricsSettingsChanged();
                refreshState();
            }
        }));
        TextView resetPos = UiKit.makeTonalButton(ctx, "复位", UiKit.PRIMARY_CONTAINER, UiKit.ON_PRIMARY_CONTAINER, 11.5f, 8, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setXOffsetDp(ctx, 0);
                        LyricPrefs.setYOffsetDp(ctx, 0);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        padCtrl.addView(resetPos, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(26)));
        posRow.addView(padCtrl);
        card.addView(posRow);
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 3. Time offset stepper
        LinearLayout syncCtrl = new LinearLayout(ctx);
        syncCtrl.setOrientation(LinearLayout.HORIZONTAL);
        syncCtrl.setGravity(Gravity.CENTER_VERTICAL);
        syncCtrl.setBackground(UiKit.tonalBg(ctx, UiKit.SURFACE_CONTAINER_HIGH, 14));
        syncCtrl.setPadding(dp(3), dp(3), dp(3), dp(3));

        TextView oMinus = UiKit.makeTonalButton(ctx, "-0.2s", Color.TRANSPARENT, UiKit.ON_SURFACE, 11.5f, 7, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setOffsetMs(ctx, LyricPrefs.getOffsetMs(ctx) - 200);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        offsetValueView = UiKit.makeTonalButton(ctx, "0.0s", UiKit.PRIMARY_CONTAINER, UiKit.ON_PRIMARY_CONTAINER, 11.5f, 8, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setOffsetMs(ctx, 0);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        TextView oPlus = UiKit.makeTonalButton(ctx, "+0.2s", Color.TRANSPARENT, UiKit.ON_SURFACE, 11.5f, 7, 11,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setOffsetMs(ctx, LyricPrefs.getOffsetMs(ctx) + 200);
                        host.onLyricsSettingsChanged();
                        refreshState();
                    }
                });
        syncCtrl.addView(oMinus, new LinearLayout.LayoutParams(dp(44), dp(26)));
        syncCtrl.addView(offsetValueView, new LinearLayout.LayoutParams(dp(50), dp(26)));
        syncCtrl.addView(oPlus, new LinearLayout.LayoutParams(dp(44), dp(26)));
        card.addView(makeSettingRow("蓝牙延迟同步", "点击数值归零", syncCtrl));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 4. Clear cache
        TextView clearBtn = UiKit.makeTextAction(ctx, "清空缓存", UiKit.DANGER, 12.5f,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.onClearLyricCache();
                    }
                });
        card.addView(makeSettingRow("歌词本地缓存", "清空后重新在线匹配", clearBtn));

        return card;
    }

    private View buildSystemCard() {
        LinearLayout card = makeGroupCard();

        // 1. Back button mode
        backModeSeg = new UiKit.M3SegmentedControl(ctx, new String[]{"子应用", "始终", "关闭"}, 0, 32, 11.5f,
                new UiKit.M3SegmentedControl.OnSelectListener() {
                    @Override
                    public void onSelect(int index) {
                        LyricPrefs.setBackButtonMode(ctx, index);
                        host.onBackModeChanged();
                    }
                });
        backModeSeg.setLayoutParams(new LinearLayout.LayoutParams(dp(168), dp(32)));
        card.addView(makeSettingRow("悬浮返回键", "单击返回 · 长按回桌面", backModeSeg));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 2. Reset back button pos
        TextView resetBackLink = UiKit.makeTextAction(ctx, "复位位置", UiKit.PRIMARY, 12.5f,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.onResetBackPosition();
                    }
                });
        card.addView(makeSettingRow("返回键坐标", "恢复到车机屏左上角默认位置", resetBackLink));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 3. App launch mode (moved from main top bar into Settings!)
        launchModeSeg = new UiKit.M3SegmentedControl(ctx, new String[]{"同屏", "同栈", "避让栏"}, 0, 32, 11.5f,
                new UiKit.M3SegmentedControl.OnSelectListener() {
                    @Override
                    public void onSelect(int index) {
                        host.setLaunchMode(index);
                        String msg = index == 1 ? "已切为同栈启动（防弹回手机）"
                                : (index == 2 ? "已切为避让栏启动" : "已切为同屏新任务启动");
                        Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show();
                    }
                });
        launchModeSeg.setLayoutParams(new LinearLayout.LayoutParams(dp(168), dp(32)));
        card.addView(makeSettingRow("应用启动方式", "防弹回手机 / 避开侧栏", launchModeSeg));
        card.addView(UiKit.makeHairlineDivider(ctx));

        // 4. Diagnostics + remount
        LinearLayout diagRow = new LinearLayout(ctx);
        diagRow.setOrientation(LinearLayout.HORIZONTAL);
        diagRow.setGravity(Gravity.CENTER_VERTICAL);
        diagRow.setPadding(0, dp(9), 0, dp(9));

        diagTextView = new TextView(ctx);
        diagTextView.setTextColor(UiKit.ON_SURFACE_MUTED);
        diagTextView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        diagTextView.setMaxLines(6);
        diagTextView.setIncludeFontPadding(false);
        diagTextView.setClickable(true);
        diagTextView.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                CharSequence txt = diagTextView.getText();
                if (txt == null || txt.length() == 0) return;
                try {
                    ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(ClipData.newPlainText("CarLauncherDiag", txt));
                        Toast.makeText(ctx, "已复制诊断信息", Toast.LENGTH_SHORT).show();
                    }
                } catch (Throwable ignored) {}
            }
        });
        diagRow.addView(diagTextView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView remountLink = UiKit.makeTextAction(ctx, "重新挂载", UiKit.PRIMARY, 12.5f,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        host.onRemountCurrentDisplay();
                        refreshState();
                    }
                });
        LinearLayout.LayoutParams rlLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlLp.leftMargin = dp(8);
        diagRow.addView(remountLink, rlLp);
        card.addView(diagRow);

        return card;
    }

    private void showLyricsPlusUrlDialog() {
        dismissUrlDialog();
        final Dialog d = new Dialog(ctx);
        urlDialog = d;
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        d.setCanceledOnTouchOutside(true);

        LinearLayout box = new LinearLayout(ctx);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(UiKit.tonalBg(ctx, UiKit.SURFACE_SHEET, 22));
        box.setPadding(dp(18), dp(16), dp(18), dp(14));

        TextView title = new TextView(ctx);
        title.setText("配置 LyricsPlus 聚合节点");
        title.setTextColor(UiKit.ON_SURFACE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f);
        title.setTypeface(UiKit.mediumTypeface());
        title.setIncludeFontPadding(false);
        box.addView(title);

        TextView desc = new TextView(ctx);
        desc.setText("填写自建或第三方 LyricsPlus / YouLy+ 后端地址（需 https://）。留空则自动使用内置公共节点。");
        desc.setTextColor(UiKit.ON_SURFACE_MUTED);
        desc.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f);
        desc.setLineSpacing(dp(2), 1f);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(6);
        box.addView(desc, descLp);

        final EditText input = new EditText(ctx);
        input.setHint("https://lyricsplus.binimum.org");
        input.setHintTextColor(UiKit.ON_SURFACE_MUTED);
        input.setTextColor(UiKit.ON_SURFACE);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setBackground(UiKit.tonalBg(ctx, UiKit.SURFACE_CONTAINER, 14));
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        String existing = LyricPrefs.getLyricsPlusUrl(ctx);
        if (!existing.isEmpty()) {
            input.setText(existing);
            input.setSelection(existing.length());
        }
        LinearLayout.LayoutParams inLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inLp.topMargin = dp(12);
        box.addView(input, inLp);

        LinearLayout actions = new LinearLayout(ctx);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.topMargin = dp(14);

        TextView resetBtn = UiKit.makeTextAction(ctx, "恢复默认", UiKit.ON_SURFACE_VARIANT, 12.5f,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        LyricPrefs.setLyricsPlusUrl(ctx, "");
                        dismissUrlDialog();
                        host.onLyricsPlusUrlChanged();
                        refreshState();
                        Toast.makeText(ctx, "已恢复默认 LyricsPlus 公共节点", Toast.LENGTH_SHORT).show();
                    }
                });
        actions.addView(resetBtn);
        actions.addView(new View(ctx), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView cancelBtn = UiKit.makeTextAction(ctx, "取消", UiKit.ON_SURFACE_VARIANT, 12.5f,
                new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        dismissUrlDialog();
                    }
                });
        actions.addView(cancelBtn);

        TextView saveBtn = UiKit.makeTonalButton(ctx, "保存", UiKit.PRIMARY_CONTAINER, UiKit.ON_PRIMARY_CONTAINER,
                12.5f, 16, 16, new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        String raw = input.getText() == null ? "" : input.getText().toString();
                        if (!LyricPrefs.setLyricsPlusUrl(ctx, raw)) {
                            Toast.makeText(ctx, "请输入有效的 https:// 节点地址", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        dismissUrlDialog();
                        host.onLyricsPlusUrlChanged();
                        refreshState();
                        String saved = LyricPrefs.getLyricsPlusUrl(ctx);
                        Toast.makeText(ctx,
                                saved.isEmpty() ? "已恢复默认 LyricsPlus 公共节点" : "已保存自定义 LyricsPlus 节点",
                                Toast.LENGTH_SHORT).show();
                    }
                });
        LinearLayout.LayoutParams saveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        saveLp.leftMargin = dp(8);
        actions.addView(saveBtn, saveLp);

        box.addView(actions, actLp);
        d.setContentView(box);

        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setDimAmount(0.45f);
            DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = Math.min(dp(440), (int) (dm.widthPixels * 0.90f));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }
        d.show();
    }

    private TextView makeNudgeBtn(String arrow, View.OnClickListener listener) {
        TextView tv = UiKit.makeTonalButton(ctx, arrow, Color.TRANSPARENT, UiKit.ON_SURFACE, 13, 0, 11, listener);
        tv.setLayoutParams(new LinearLayout.LayoutParams(dp(30), dp(26)));
        return tv;
    }

    private int dp(int val) {
        return UiKit.dp(ctx, val);
    }
}
