package cn.suishen.workshop.sound;

import java.util.*;

public final class SoundRules {
    public static final class Cue {
        public final long start, end;
        public final String text;
        public Cue(long start, long end, String text) { this.start=start; this.end=end; this.text=text; }
    }
    public static List<Cue> captions(String[] tokens, float[] seconds, long duration) {
        List<Cue> cues = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        long start = 0, last = 0;
        for (int i = 0; i < Math.min(tokens.length, seconds.length); i++) {
            String token = tokens[i].replace('▁', ' ');
            long time = Math.round(seconds[i] * 1000f);
            if (token.isEmpty() || !Float.isFinite(seconds[i]) || time >= duration) continue;
            time = Math.max(last, Math.max(0, time));
            boolean wordStart = token.startsWith(" ") || Character.UnicodeScript.of(token.codePointAt(0)) == Character.UnicodeScript.HAN;
            if (line.length() > 0 && time > start && (time - last >= 650 || wordStart && (time - start >= 4900 || line.length() >= 36))) {
                addCue(cues, start, Math.min(time, last + 450), line);
                line.setLength(0);
            }
            if (line.length() == 0) start = time;
            line.append(token);
            last = time;
        }
        addCue(cues, start, Math.min(duration, last + 650), line);
        return cues;
    }
    private static void addCue(List<Cue> cues, long start, long end, StringBuilder line) {
        String content = line.toString().trim();
        if (!content.isEmpty() && end > start) cues.add(new Cue(start, end, content));
    }
    private static String stamp(long ms) {
        return String.format(Locale.ROOT, "%02d:%02d:%02d,%03d", ms/3600000, ms/60000%60, ms/1000%60, ms%1000);
    }
    public static String srt(List<Cue> cues) {
        StringBuilder out = new StringBuilder();
        int i = 1;
        for (Cue cue : cues) {
            out.append(i++).append("\n").append(stamp(cue.start)).append(" --> ").append(stamp(cue.end))
               .append("\n").append(cue.text).append("\n\n");
        }
        return out.toString();
    }
    public static boolean canEdit(List<Cue> cues, int i, long start, long end, long duration, String text) {
        if (i < 0 || i >= cues.size() || text.trim().isEmpty() || end <= start) return false;
        long minimum = i == 0 ? 0 : cues.get(i - 1).end;
        long maximum = i == cues.size() - 1 ? duration : cues.get(i + 1).start;
        return start >= minimum && end <= maximum;
    }
    public static final class Gate {
        private String current = "";
        private final Map<String, Long> last = new HashMap<>();
        private int consecutive;
        public boolean detect(String label, float score, float rms, long ms) {
            if (label.isEmpty() || label.equals("Silence") || score < .30f || rms < .0025f) {
                current = "";
                consecutive = 0;
                return false;
            }
            consecutive = label.equals(current) ? consecutive + 1 : 1;
            current = label;
            boolean transientSound = label.equals("Knock") || label.equals("Ding-dong") || label.equals("Doorbell");
            boolean confidentTransient = consecutive == 1 && transientSound && score >= .75f;
            if ((!confidentTransient && consecutive != 2) || ms - last.getOrDefault(label, -3000L) < 2500) return false;
            last.put(label, ms);
            return true;
        }
    }
}
