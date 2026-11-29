package cn.suishen.workshop.motion.visionlocal;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative vetoes for a small VLM. The model itself is queried with every supplied action. */
final class VisualEvidence {
    private static final Pattern WORD = Pattern.compile("[a-z]+|[0-9]+");
    private static final Set<String> FUNCTION = new HashSet<>(Arrays.asList((
            "a an the this that these those is are was were be being been has have had " +
            "he she they his her their them its it himself herself themselves me my your " +
            "person someone somebody individual man woman people subject actor player " +
            "in of to by at and with for as doing does do"
    ).split(" ")));
    private static final Pattern EXACT_TIMING = Pattern.compile(
            "\\b(?:once|twice|thrice|repeatedly|times|milliseconds|seconds|minutes|hours|" +
            "(?:[0-9]+|a|one) (?:time|millisecond|second|minute|hour))\\b");
    private static final Pattern NEGATIVE = Pattern.compile("\\b(?:not|never|without|no)\\b|n't\\b");
    private static final Pattern DIRECTION = Pattern.compile(
            "\\b(?:left(?:ward|wards)?|right(?:ward|wards)?|up|down|upwards?|downwards?|forward[s]?|" +
            "backward[s]?|back|before|after|then|toward[s]?|away|into|onto|off|out|from|" +
            "(?:counter|anti)?clockwise|open(?:s|ed|ing)?|clos(?:e|es|ed|ing)|" +
            "rais(?:e|es|ed|ing)|lower(?:s|ed|ing)?|lift(?:s|ed|ing)?|drop(?:s|ped|ping)?|" +
            "insert(?:s|ed|ing)?|remov(?:e|es|ed|ing)|pick(?:s|ed|ing)?|put(?:s|ting)?|" +
            "enter(?:s|ed|ing)?|exit(?:s|ed|ing)?|plac(?:e|es|ed|ing)|turn(?:s|ed|ing)?)\\b");

    static boolean exactTiming(String step) { return EXACT_TIMING.matcher(step.toLowerCase(Locale.ROOT)).find(); }
    static boolean direction(String step) { return DIRECTION.matcher(step.toLowerCase(Locale.ROOT)).find(); }

    // A noun alone (e.g. a cup) cannot corroborate the unrelated verb "drink".
    // Requiring all material words deliberately leaves unrecognized paraphrases for review.
    static boolean corroborated(String caption, String step) {
        return negative(caption) == negative(step) && mentions(caption, step);
    }

    private static boolean negative(String text) {
        return NEGATIVE.matcher(text.toLowerCase(Locale.ROOT)).find();
    }

    private static boolean mentions(String caption, String step) {
        List<String> request = words(step);
        if (request.isEmpty()) return false;
        int next = 0;
        for (String word : words(caption)) {
            if (word.equals(request.get(next))) {
                next++;
                if (next == request.size()) return true;
            }
        }
        return false;
    }

    static boolean unrelated(String caption, String step) {
        List<String> visible = words(caption), request = words(step);
        return !visible.isEmpty() && !request.isEmpty() && Collections.disjoint(visible, request);
    }

    static final class Descriptions {
        private final String action, scene;
        Descriptions(String action, String scene) { this.action = action; this.scene = scene; }

        String primary() { return action.isEmpty() ? scene : action; }

        String supportFor(String step) {
            if (negative(action) != negative(step) && mentions(action, step)) return "";
            if (negative(scene) != negative(step) && mentions(scene, step)) return "";
            if (corroborated(action, step)) return action;
            return corroborated(scene, step) ? scene : "";
        }

        boolean unrelatedTo(String step) {
            return !primary().isEmpty() && (action.isEmpty() || unrelated(action, step))
                    && (scene.isEmpty() || unrelated(scene, step));
        }
    }

    private static List<String> words(String text) {
        List<String> result = new ArrayList<>();
        Matcher m = WORD.matcher(text.toLowerCase(Locale.ROOT));
        while (m.find()) {
            String word = m.group();
            if (FUNCTION.contains(word)) continue;
            if (word.length() > 5 && word.endsWith("ing")) word = word.substring(0, word.length() - 3);
            else if (word.length() > 4 && word.endsWith("ied")) word = word.substring(0, word.length() - 3) + "y";
            else if (word.length() > 4 && word.endsWith("ed")) word = word.substring(0, word.length() - 2);
            else if (word.length() > 4 && word.endsWith("ies")) word = word.substring(0, word.length() - 3) + "y";
            else if (word.length() > 3 && word.endsWith("s") && !word.endsWith("ss")) word = word.substring(0, word.length() - 1);
            if (word.length() > 3 && word.endsWith("e")) word = word.substring(0, word.length() - 1);
            result.add(word);
        }
        return result;
    }

    static final class Answer {
        final double logOdds, mass;
        Answer(double logOdds, double mass) { this.logOdds = logOdds; this.mass = mass; }
        boolean yes() { return mass >= .80 && logOdds >= .50; }
        boolean no() { return mass >= .80 && logOdds <= -1.50; }
        boolean supports(boolean positive) { return positive ? yes() : no(); }
    }

    private VisualEvidence() {}
}
