package com.carlauncher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class LrcParser {

    public static final class Line {
        public final long timeMs;
        public final String text;
        public String translation;

        public Line(long timeMs, String text, String translation) {
            this.timeMs = timeMs;
            this.text = text;
            this.translation = translation;
        }
    }

    // Matches [mm:ss], [mm:ss.xx], [mm:ss.xxx], [hh:mm:ss.xx]
    private static final Pattern TIME_TAG = Pattern.compile("\\[(?:(\\d+):)?(\\d{1,2}):(\\d{2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern OFFSET_TAG = Pattern.compile("\\[offset:\\s*([+-]?\\d+)\\s*]", Pattern.CASE_INSENSITIVE);
    private static final Pattern INLINE_WORD_TAG = Pattern.compile("<\\d{1,2}:\\d{2}(?:[.:]\\d{1,3})?>");

    private LrcParser() {}

    public static List<Line> parse(String lrc, String transLrc) {
        List<Line> mainLines = parseSingle(lrc);
        if (mainLines.isEmpty()) {
            return mainLines;
        }
        if (transLrc != null && !transLrc.trim().isEmpty()) {
            List<Line> transLines = parseSingle(transLrc);
            if (!transLines.isEmpty()) {
                mergeTranslations(mainLines, transLines);
            }
        }
        return mainLines;
    }

    private static List<Line> parseSingle(String raw) {
        List<Line> result = new ArrayList<>();
        if (raw == null || raw.trim().isEmpty()) {
            return result;
        }
        long globalOffsetMs = 0;
        Matcher offsetMatcher = OFFSET_TAG.matcher(raw);
        if (offsetMatcher.find()) {
            try {
                // Standard LRC: positive offset means lyrics appear earlier
                globalOffsetMs = Long.parseLong(offsetMatcher.group(1));
            } catch (NumberFormatException ignored) {}
        }

        String[] rows = raw.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        for (String row : rows) {
            if (row == null || row.trim().isEmpty()) continue;
            Matcher m = TIME_TAG.matcher(row);
            List<Long> timestamps = new ArrayList<>();
            int lastEnd = -1;
            while (m.find()) {
                long hours = m.group(1) != null ? safeLong(m.group(1)) : 0;
                long mins = safeLong(m.group(2));
                long secs = safeLong(m.group(3));
                String fracStr = m.group(4);
                long millis = 0;
                if (fracStr != null) {
                    if (fracStr.length() == 1) millis = safeLong(fracStr) * 100;
                    else if (fracStr.length() == 2) millis = safeLong(fracStr) * 10;
                    else millis = safeLong(fracStr.substring(0, 3));
                }
                long totalMs = hours * 3600000L + mins * 60000L + secs * 1000L + millis - globalOffsetMs;
                if (totalMs < 0) totalMs = 0;
                timestamps.add(totalMs);
                lastEnd = m.end();
            }
            if (timestamps.isEmpty() || lastEnd < 0) continue;
            String text = row.substring(lastEnd);
            text = INLINE_WORD_TAG.matcher(text).replaceAll("").trim();
            if (text.isEmpty()) continue;
            for (long ts : timestamps) {
                result.add(new Line(ts, text, null));
            }
        }

        Collections.sort(result, new Comparator<Line>() {
            @Override
            public int compare(Line a, Line b) {
                return Long.compare(a.timeMs, b.timeMs);
            }
        });

        // Collapse duplicate timestamps within 50ms into primary + translation
        List<Line> merged = new ArrayList<>();
        for (Line line : result) {
            if (!merged.isEmpty()) {
                Line prev = merged.get(merged.size() - 1);
                if (Math.abs(line.timeMs - prev.timeMs) <= 50) {
                    if (prev.translation == null && !line.text.equals(prev.text)) {
                        prev.translation = line.text;
                    }
                    continue;
                }
            }
            merged.add(line);
        }
        return merged;
    }

    private static void mergeTranslations(List<Line> mainLines, List<Line> transLines) {
        int j = 0;
        for (Line main : mainLines) {
            while (j < transLines.size() && transLines.get(j).timeMs < main.timeMs - 300) {
                j++;
            }
            if (j < transLines.size()) {
                Line candidate = transLines.get(j);
                if (Math.abs(candidate.timeMs - main.timeMs) <= 300 && !candidate.text.equals(main.text)) {
                    main.translation = candidate.text;
                    j++;
                }
            }
        }
    }

    public static int findIndex(List<Line> lines, long posMs) {
        if (lines == null || lines.isEmpty()) return -1;
        int lo = 0;
        int hi = lines.size() - 1;
        int ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs <= posMs) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }

    private static long safeLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
