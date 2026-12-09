package com.qqmusicbox.client;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parsed LRC with an optional translated second track, indexed by line start time. */
public final class Lyrics {

    private static final Pattern TS = Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?]");
    private static final Pattern QRC = Pattern.compile("\\[(\\d+),(\\d+)]");
    private static final Pattern QRC_TAG = Pattern.compile("<\\d+,\\d+>|\\(\\d+,\\d+\\)");

    public static final class Line {
        public final int timeMs;
        public final String text;
        public final String trans;

        Line(int timeMs, String text, String trans) {
            this.timeMs = timeMs;
            this.text = text;
            this.trans = trans;
        }
    }

    private final List<Line> lines = new ArrayList<>();

    public static final Lyrics EMPTY = new Lyrics();

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    public int size() {
        return lines.size();
    }

    public Line get(int i) {
        return lines.get(Math.max(0, Math.min(lines.size() - 1, i)));
    }

    /** Index of the line that should be highlighted at the given playback position. */
    public int indexAt(int positionMs) {
        if (lines.isEmpty()) return -1;
        int lo = 0, hi = lines.size() - 1, best = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs <= positionMs) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    public static Lyrics parse(String lrc, String transLrc) {
        Lyrics out = new Lyrics();
        if (lrc == null || lrc.isEmpty()) return out;
        List<int[]> times = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (String raw : lrc.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            int ms = -1;
            String text = line;
            Matcher q = QRC.matcher(line);
            if (q.find() && q.start() == 0) {
                ms = parseInt(q.group(1));
                text = line.substring(q.end());
            } else {
                Matcher m = TS.matcher(line);
                int lastEnd = -1;
                while (m.find()) {
                    int mm = parseInt(m.group(1));
                    int ss = parseInt(m.group(2));
                    String frac = m.group(3);
                    int milli = 0;
                    if (frac != null) {
                        milli = frac.length() == 1 ? parseInt(frac) * 100
                                : frac.length() == 2 ? parseInt(frac) * 10 : parseInt(frac);
                    }
                    ms = mm * 60_000 + ss * 1000 + milli;
                    lastEnd = m.end();
                }
                if (lastEnd < 0 || ms < 0) continue;
                text = line.substring(lastEnd);
            }
            text = QRC_TAG.matcher(text).replaceAll("").trim();
            if (text.isEmpty()) continue;
            if (text.startsWith("//") || text.startsWith("作词") || text.startsWith("作曲")) {
                // keep credits, they are part of the lyric sheet
            }
            times.add(new int[]{ms});
            texts.add(text);
        }
        if (times.isEmpty()) return out;
        // sort by time (QQ sometimes ships credits at the end)
        Integer[] order = new Integer[times.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, java.util.Comparator.comparingInt(i -> times.get(i)[0]));

        List<Line> trans = parseTrans(transLrc);
        int ti = 0;
        for (Integer idx : order) {
            int t = times.get(idx)[0];
            String tr = "";
            while (ti < trans.size() && trans.get(ti).timeMs < t - 120) ti++;
            if (ti < trans.size() && Math.abs(trans.get(ti).timeMs - t) <= 1500) {
                tr = trans.get(ti).text;
            }
            out.lines.add(new Line(t, texts.get(idx), tr));
        }
        return out;
    }

    private static List<Line> parseTrans(String transLrc) {
        List<Line> list = new ArrayList<>();
        if (transLrc == null || transLrc.isEmpty()) return list;
        for (String raw : transLrc.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            Matcher m = TS.matcher(line);
            int ms = -1;
            int end = -1;
            while (m.find()) {
                int mm = parseInt(m.group(1));
                int ss = parseInt(m.group(2));
                String frac = m.group(3);
                int milli = 0;
                if (frac != null) {
                    milli = frac.length() == 1 ? parseInt(frac) * 100
                            : frac.length() == 2 ? parseInt(frac) * 10 : parseInt(frac);
                }
                ms = mm * 60_000 + ss * 1000 + milli;
                end = m.end();
            }
            if (ms < 0 || end < 0) continue;
            String text = line.substring(end).trim();
            if (!text.isEmpty()) list.add(new Line(ms, text, ""));
        }
        return list;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }
}
