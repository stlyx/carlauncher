package com.carlauncher;

import android.icu.text.Transliterator;
import android.os.Build;
import android.util.Log;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Zero-dependency Traditional-to-Simplified Chinese converter for lyrics.
 *
 * Uses Android's built-in ICU {@code Traditional-Simplified} transliterator on API 29+
 * (covering full Unicode CJK + contextual rules such as 甚麼→什么, 頭髮/發現, 皇后/後面,
 * 乾杯/乾燥, 麵條/見面), paired with:
 * - Fast path for pure non-CJK lines (zero allocation for English/instrumental lines).
 * - Script guard that leaves Japanese (Hiragana/Katakana) and Korean (Hangul) lines untouched,
 *   while still converting standalone Chinese translation lines in bilingual lyrics.
 * - Post-fix pass for common HK/TW lyric variants ICU leaves unchanged (e.g. 妳→你, 牠→它,
 *   甦→苏, 峯→峰, 衞→卫, 滙→汇, 汚→污, 殭→僵, 麪→面, 噁→恶, 反覆→反复, 回覆→回复, 答覆→答复)
 *   and preservation of 慰藉 / 狼藉 / 瞭望.
 * - Small bounded LRU cache so promoted next→current lines convert only once.
 */
public final class ChineseConverter {

    private static final String TAG = "CarLyrics";
    private static final int CACHE_CAPACITY = 96;

    private static final Object LOCK = new Object();
    private static final LinkedHashMap<String, String> CACHE =
            new LinkedHashMap<String, String>(CACHE_CAPACITY + 1, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
                    return size() > CACHE_CAPACITY;
                }
            };

    private ChineseConverter() {}

    /**
     * Converts Traditional Chinese text to Simplified Chinese.
     * Non-CJK text and lines containing Japanese Kana or Korean Hangul are returned unchanged.
     */
    public static String toSimplified(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        if (!shouldConvert(text)) {
            return text;
        }
        synchronized (LOCK) {
            String cached = CACHE.get(text);
            if (cached != null) {
                return cached;
            }
        }
        String converted = convertInternal(text);
        synchronized (LOCK) {
            CACHE.put(text, converted);
        }
        return converted;
    }

    /**
     * Returns true when {@code text} contains at least one CJK ideograph and does not
     * contain Japanese Kana or Korean Hangul characters.
     */
    static boolean shouldConvert(String text) {
        boolean hasCjk = false;
        int len = text.length();
        for (int i = 0; i < len; i++) {
            char c = text.charAt(i);
            if (isJapaneseKana(c) || isKoreanHangul(c)) {
                return false;
            }
            if (!hasCjk && isCjkIdeograph(c)) {
                hasCjk = true;
            }
        }
        return hasCjk;
    }

    private static boolean isCjkIdeograph(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF)
                || (c >= 0x3400 && c <= 0x4DBF)
                || (c >= 0xF900 && c <= 0xFAFF);
    }

    private static boolean isJapaneseKana(char c) {
        // Hiragana letters (excludes combining marks/punctuation; covers ぁ..ゖ, ゝ..ゟ)
        if ((c >= 0x3041 && c <= 0x3096) || (c >= 0x309D && c <= 0x309F)) {
            return true;
        }
        // Katakana letters & prolonged sound mark ー (explicitly excludes 0x30FB middle dot ・
        // which occasionally appears in Chinese song titles/lyrics)
        if ((c >= 0x30A1 && c <= 0x30FA) || (c >= 0x30FC && c <= 0x30FF)) {
            return true;
        }
        // Katakana Phonetic Extensions & Halfwidth Katakana
        return (c >= 0x31F0 && c <= 0x31FF) || (c >= 0xFF66 && c <= 0xFF9F);
    }

    private static boolean isKoreanHangul(char c) {
        return (c >= 0xAC00 && c <= 0xD7AF)
                || (c >= 0x1100 && c <= 0x11FF)
                || (c >= 0x3130 && c <= 0x318F);
    }

    private static String convertInternal(String input) {
        String out = input;
        if (Build.VERSION.SDK_INT >= 29) {
            out = IcuApi29.transliterate(input);
        }
        return applyPostFixes(input, out);
    }

    /**
     * Applies targeted post-fixes on top of ICU's Traditional-Simplified output:
     * 1. Converts unambiguous HK/TW Traditional variants that ICU leaves untouched.
     * 2. Converts 反覆→反复, 回覆→回复, 答覆→答复 (avoiding 覆蓋/覆盖).
     * 3. Restores 慰藉, 狼藉, 瞭望 when present in the original input (ICU over-maps 藉→借, 瞭→了).
     */
    static String applyPostFixes(String original, String converted) {
        if (converted == null || converted.isEmpty()) {
            return converted;
        }
        int len = converted.length();
        char[] buf = null;

        for (int i = 0; i < len; i++) {
            char c = converted.charAt(i);
            char mapped = mapVariantChar(c);
            if (mapped != c) {
                if (buf == null) buf = converted.toCharArray();
                buf[i] = mapped;
                continue;
            }
            if (c == '覆' && i > 0) {
                char prev = (buf != null) ? buf[i - 1] : converted.charAt(i - 1);
                if (prev == '反' || prev == '回' || prev == '答') {
                    char next = (i + 1 < len) ? converted.charAt(i + 1) : 0;
                    if (next != '盖' && next != '蓋') {
                        if (buf == null) buf = converted.toCharArray();
                        buf[i] = '复';
                    }
                }
            }
        }

        // Preserve Simplified words that ICU's Traditional-Simplified over-converts
        if (original != null && original.length() == len) {
            for (int i = 0; i + 1 < len; i++) {
                char o0 = original.charAt(i);
                char o1 = original.charAt(i + 1);
                char c0 = (buf != null) ? buf[i] : converted.charAt(i);
                char c1 = (buf != null) ? buf[i + 1] : converted.charAt(i + 1);
                if ((o0 == '慰' || o0 == '狼') && o1 == '藉' && c0 == o0 && c1 == '借') {
                    if (buf == null) buf = converted.toCharArray();
                    buf[i + 1] = '藉';
                } else if (o0 == '瞭' && o1 == '望' && c0 == '了' && c1 == '望') {
                    if (buf == null) buf = converted.toCharArray();
                    buf[i] = '瞭';
                }
            }
        }

        return buf == null ? converted : new String(buf);
    }

    private static char mapVariantChar(char c) {
        switch (c) {
            case '妳': return '你';
            case '牠': return '它';
            case '甦': return '苏';
            case '峯': return '峰';
            case '衞': return '卫';
            case '滙': return '汇';
            case '汚': return '污';
            case '殭': return '僵';
            case '麪': return '面';
            case '値': return '值';
            case '敎': return '教';
            case '敍': return '叙';
            case '卽': return '即';
            case '旣': return '既';
            case '晩': return '晚';
            case '査': return '查';
            case '槪': return '概';
            case '窓': return '窗';
            case '彫': return '雕';
            case '噁': return '恶';
            default: return c;
        }
    }

    /**
     * Isolated API 29+ holder so ART on API 28 never verifies or loads
     * {@link android.icu.text.Transliterator}.
     */
    private static final class IcuApi29 {
        private static boolean initialized = false;
        private static Transliterator transliterator;

        private static synchronized Transliterator getTransliterator() {
            if (!initialized) {
                initialized = true;
                try {
                    transliterator = Transliterator.getInstance("Traditional-Simplified");
                } catch (Throwable t1) {
                    try {
                        transliterator = Transliterator.getInstance("Hant-Hans");
                    } catch (Throwable t2) {
                        Log.w(TAG, "ICU Traditional-Simplified unavailable", t2);
                        transliterator = null;
                    }
                }
            }
            return transliterator;
        }

        static String transliterate(String text) {
            Transliterator tr = getTransliterator();
            if (tr == null) {
                return text;
            }
            try {
                synchronized (IcuApi29.class) {
                    return tr.transliterate(text);
                }
            } catch (Throwable t) {
                Log.w(TAG, "ICU transliterate failed", t);
                return text;
            }
        }
    }
}
