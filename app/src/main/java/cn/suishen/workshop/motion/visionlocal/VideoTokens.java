package cn.suishen.workshop.motion.visionlocal;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The pinned tokenizer.json specifies Digits(individual) followed by GPT-2 byte-level BPE. */
final class VideoTokens {
    static final int START = 1, END = 49279, WRAPPER = 49189, GLOBAL = 49152, IMAGE = 49190;
    private static final Pattern DIGITS = Pattern.compile("\\p{N}|[^\\p{N}]+");
    private static final Pattern WORDS = Pattern.compile(
            "'(?:s|t|re|ve|m|ll|d)| ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+(?!\\S)|\\s+");
    private final int[] byteTokens = new int[256];
    private final int[] inverse = new int[512];
    private final String[] pieces;
    private final Map<Long, Integer> ranks = new HashMap<>();
    private final int[] merged;

    VideoTokens(File file) throws IOException, JSONException {
        JSONObject model = new JSONObject(new String(Files.readAllBytes(file.toPath()),
                StandardCharsets.UTF_8)).getJSONObject("model");
        JSONObject vocab = model.getJSONObject("vocab");
        pieces = new String[vocab.length()];
        for (Iterator<String> it = vocab.keys(); it.hasNext();) {
            String key = it.next();
            pieces[vocab.getInt(key)] = key;
        }
        Arrays.fill(inverse, -1);
        int next = 256;
        for (int i = 0; i < 256; i++) {
            boolean literal = (i >= 33 && i <= 126) || (i >= 161 && i <= 172) || i >= 174;
            int codePoint = literal ? i : next++;
            byteTokens[i] = vocab.optInt(String.valueOf((char) codePoint), -1);
            inverse[codePoint] = i;
        }
        JSONArray rules = model.getJSONArray("merges");
        merged = new int[rules.length()];
        for (int i = 0; i < rules.length(); i++) {
            JSONArray pair = rules.getJSONArray(i);
            String left = pair.getString(0), right = pair.getString(1);
            ranks.put(key(vocab.getInt(left), vocab.getInt(right)), i);
            merged[i] = vocab.getInt(left + right);
        }
    }

    private static long key(int left, int right) { return ((long) left << 32) | right; }

    List<Integer> encode(String text) {
        List<Integer> out = new ArrayList<>();
        Matcher blocks = DIGITS.matcher(text);
        while (blocks.find()) {
            Matcher words = WORDS.matcher(blocks.group());
            while (words.find()) addWord(words.group(), out);
        }
        return out;
    }

    private void addWord(String word, List<Integer> out) {
        byte[] bytes = word.getBytes(StandardCharsets.UTF_8);
        int[] ids = new int[bytes.length];
        int length = 0;
        for (byte value : bytes) {
            int id = byteTokens[value & 255];
            if (id >= 0) ids[length++] = id;
        }
        while (length > 1) {
            int best = Integer.MAX_VALUE, first = -1, second = -1;
            for (int i = 1; i < length; i++) {
                Integer rank = ranks.get(key(ids[i - 1], ids[i]));
                if (rank != null && rank < best) {
                    best = rank;
                    first = ids[i - 1];
                    second = ids[i];
                }
            }
            if (best == Integer.MAX_VALUE) break;
            int write = 0;
            for (int i = 0; i < length; i++) {
                if (ids[i] == first && i + 1 < length && ids[i + 1] == second) {
                    ids[write++] = merged[best];
                    i++;
                } else {
                    ids[write++] = ids[i];
                }
            }
            length = write;
        }
        for (int i = 0; i < length; i++) out.add(ids[i]);
    }

    String decode(List<Integer> ids) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int id : ids) {
            if (id < 0 || id >= pieces.length) continue;
            String piece = pieces[id];
            for (int j = 0; j < piece.length(); j++) {
                int ch = piece.charAt(j);
                if (ch < inverse.length && inverse[ch] >= 0) bytes.write(inverse[ch]);
            }
        }
        return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
    }
}
