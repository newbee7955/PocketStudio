package cn.suishen.workshop.motion.visionlocal;

import ai.onnxruntime.OnnxJavaType;
import ai.onnxruntime.OnnxTensor;
import ai.onnxruntime.OrtEnvironment;
import ai.onnxruntime.OrtException;
import ai.onnxruntime.OrtSession;
import android.graphics.Bitmap;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.nio.LongBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONException;

/**
 * CPU implementation of the pinned SmolVLM2-256M video graphs. Supply frames in display order.
 * A window shares visual embeddings and its tokenized frame prefix across all questions.
 */
public final class LocalVideoModel implements AutoCloseable {
    private static final int SIZE = 512, PATCHES = 64, WIDTH = 576, VOCAB = 49280;
    private static final String[] NUMBERS = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight"};
    private static final int[] YES = {9230, 10539, 9805, 10407}, NO = {2838, 5230, 787, 4607};
    private static final Set<String> CACHES = new LinkedHashSet<>();
    private static final Set<String> LOGITS = Collections.singleton("logits");
    private static final Set<String> GENERATE = new LinkedHashSet<>();
    static {
        for (int i = 0; i < 30; i++) {
            CACHES.add("present." + i + ".key");
            CACHES.add("present." + i + ".value");
        }
        GENERATE.addAll(CACHES);
        GENERATE.add("logits");
    }
    private final VideoTokens tokens;
    private final OrtEnvironment env;
    private final OrtSession vision, embed, decoder;
    private final OnnxTensor emptyPast, pixelMask;
    private boolean closed;

    private LocalVideoModel(VideoTokens tokens, OrtEnvironment env, OrtSession vision, OrtSession embed,
                            OrtSession decoder, OnnxTensor emptyPast, OnnxTensor pixelMask) {
        this.tokens = tokens;
        this.env = env;
        this.vision = vision;
        this.embed = embed;
        this.decoder = decoder;
        this.emptyPast = emptyPast;
        this.pixelMask = pixelMask;
    }

    public static LocalVideoModel open(File directory) throws IOException, JSONException, OrtException {
        VideoTokens tokens = new VideoTokens(new File(directory, "tokenizer.json"));
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        OrtSession vision = null, embed = null, decoder = null;
        OnnxTensor empty = null, mask = null;
        boolean ready = false;
        try (OrtSession.SessionOptions opt = new OrtSession.SessionOptions()) {
            opt.setIntraOpNumThreads(Math.min(4, Runtime.getRuntime().availableProcessors()));
            opt.setInterOpNumThreads(1);
            opt.setMemoryPatternOptimization(false);
            opt.setCPUArenaAllocator(false);
            opt.addConfigEntry("session.intra_op.allow_spinning", "0");
            vision = env.createSession(new File(directory, "vision_encoder_q4.onnx").getPath(), opt);
            embed = env.createSession(new File(directory, "embed_tokens_int8.onnx").getPath(), opt);
            decoder = env.createSession(new File(directory, "decoder_model_merged_q4.onnx").getPath(), opt);
            empty = OnnxTensor.createTensor(env, FloatBuffer.allocate(0), new long[]{1, 3, 0, 64});
            byte[] ones = new byte[SIZE * SIZE];
            Arrays.fill(ones, (byte) 1);
            mask = OnnxTensor.createTensor(env, ByteBuffer.wrap(ones), new long[]{1, 1, SIZE, SIZE}, OnnxJavaType.BOOL);
            LocalVideoModel model = new LocalVideoModel(tokens, env, vision, embed, decoder, empty, mask);
            ready = true;
            return model;
        } finally {
            if (!ready) {
                if (mask != null) mask.close();
                if (empty != null) empty.close();
                if (decoder != null) decoder.close();
                if (embed != null) embed.close();
                if (vision != null) vision.close();
            }
        }
    }

    /** frameTimesMs may be omitted when only the order of the frames is known. */
    public List<LocalObservation> inspect(List<Bitmap> frames, List<String> englishSteps) throws OrtException {
        return inspect(frames, englishSteps, Collections.emptyList());
    }

    public List<LocalObservation> inspect(List<Bitmap> frames, List<String> englishSteps,
                                           List<Long> frameTimesMs) throws OrtException {
        return inspect(frames, englishSteps, frameTimesMs, () -> {});
    }

    public synchronized List<LocalObservation> inspect(List<Bitmap> frames, List<String> englishSteps,
            List<Long> frameTimesMs, Runnable checkpoint) throws OrtException {
        if (closed) throw new IllegalStateException("本机视觉模型已关闭");
        if (englishSteps.isEmpty()) return Collections.emptyList();
        validateTimes(frames.size(), frameTimesMs);
        if (frames.size() < 2) return uncertain(englishSteps.size(), "此片段只有一帧或缺少可读取画面，无法核对动作过程。");
        if (frames.size() >= NUMBERS.length) throw new IllegalArgumentException("每个片段最多使用八帧");
        int[] previous = null;
        boolean changed = false;
        for (Bitmap frame : frames) {
            checkpoint.run();
            int[] tiny = pixels(frame, 32);
            if (!hasDetail(tiny)) return uncertain(englishSteps.size(), "片段中有画面过暗、过亮或缺少可辨细节。");
            if (previous != null) changed |= hasChange(previous, tiny);
            previous = tiny;
        }
        if (!changed) return uncertain(englishSteps.size(), "采样画面几乎相同，无法据此确认动作过程。");

        List<float[]> features = new ArrayList<>();
        for (Bitmap frame : frames) {
            checkpoint.run();
            features.add(encodeFrame(frame));
        }
        List<Integer> ids = videoPrefix(frames.size(), frameTimesMs);
        Window window = new Window(ids, features);
        List<float[]> reversed = new ArrayList<>(features);
        Collections.reverse(reversed);
        Window reverse = new Window(ids, reversed);
        // Neither question includes the user's requirements. A general scene caption may
        // transcribe an overlay while a brief action description attends to the movement.
        String action = describe(window, "What action is being performed? Give a short answer.", 12, checkpoint);
        String scene = describe(window, "Describe what is visible in this video in a single short sentence.", 24, checkpoint);
        VisualEvidence.Descriptions captions = new VisualEvidence.Descriptions(action, scene);
        List<LocalObservation> observations = new ArrayList<>();
        Map<String, LocalObservation> asked = new HashMap<>();
        for (String raw : englishSteps) {
            checkpoint.run();
            String step = raw == null ? "" : raw.trim().replaceAll("[.!?]+$", "").trim();
            LocalObservation observation = asked.get(step);
            if (observation == null) {
                observation = judge(window, reverse, captions, step, checkpoint);
                asked.put(step, observation);
            }
            observations.add(observation);
        }
        return observations;
    }

    private LocalObservation judge(Window window, Window reverse, VisualEvidence.Descriptions captions, String step,
                                   Runnable checkpoint) throws OrtException {
        if (step.isEmpty() || step.length() > 400 || !step.matches("(?s).*[a-zA-Z].*")) {
            return new LocalObservation(LocalVerdict.UNSURE, "本机视觉模型缺少可处理的英文动作描述。");
        }
        String supported = captions.supportFor(step);
        String caption = supported.isEmpty() ? captions.primary() : supported;
        String evidence = caption.isEmpty() ? "" : " 模型画面描述（英文）“" + caption + "”";
        if (VisualEvidence.exactTiming(step)) {
            return new LocalObservation(LocalVerdict.UNSURE, "这组采样帧无法核实要求中的持续时间或重复次数。" + evidence);
        }
        String question = "Does the video show " + step + "? Answer yes or no.";
        VisualEvidence.Answer first = ask(window, question);
        boolean positive = !supported.isEmpty();
        LocalObservation uncertain = new LocalObservation(LocalVerdict.UNSURE, "当前画面对所述动作的支持不足。" + evidence);
        if (!positive && !captions.unrelatedTo(step)) return uncertain;
        if (first.supports(!positive)) return uncertain;
        checkpoint.run();
        String secondQuestion = "Is this action visible in the video: " + step + "? Answer yes or no.";
        VisualEvidence.Answer second = ask(window, secondQuestion);
        if (second.supports(!positive)) return uncertain;
        int agreements = (first.supports(positive) ? 1 : 0) + (second.supports(positive) ? 1 : 0);
        if (agreements == 0) return uncertain;
        if (agreements == 1) {
            // A translated imperative or complete sentence may be ungrammatical within the
            // first prompt. Preserve it verbatim as its own sentence and require a second vote.
            checkpoint.run();
            VisualEvidence.Answer quoted = ask(window,
                    "Is the following action happening in the video? " + step + ". Answer yes or no.");
            if (!quoted.supports(positive)) return uncertain;
        }
        if (!positive) return new LocalObservation(LocalVerdict.NO,
                "模型在此窗口的至少两种问法中均未辨认出所述动作。" + evidence);
        if (VisualEvidence.direction(step)) {
            checkpoint.run();
            boolean useFirst = first.yes();
            VisualEvidence.Answer forward = useFirst ? first : second;
            VisualEvidence.Answer control = ask(reverse, useFirst ? question : secondQuestion);
            if (!(control.mass >= .80 && forward.logOdds - control.logOdds >= 1 && control.logOdds <= 0)) {
                return new LocalObservation(LocalVerdict.UNSURE, "倒放采样帧后模型仍难以区分动作方向或先后。" + evidence);
            }
        }
        return new LocalObservation(LocalVerdict.YES, "至少两种画面问法与独立画面描述相符。" + evidence);
    }

    private static void validateTimes(int frames, List<Long> times) {
        if (times.isEmpty()) return;
        if (frames != times.size()) throw new IllegalArgumentException("画面与时间数量不符");
        long prev = -1;
        for (long time : times) {
            if (time <= prev) throw new IllegalArgumentException("采样画面时间需要严格递增");
            prev = time;
        }
    }

    private static List<LocalObservation> uncertain(int count, String reason) {
        return Collections.nCopies(count, new LocalObservation(LocalVerdict.UNSURE, reason));
    }

    private static int[] pixels(Bitmap frame, int size) {
        Bitmap cpu = frame;
        Bitmap scaled = null;
        try {
            if (frame.getConfig() == Bitmap.Config.HARDWARE) cpu = frame.copy(Bitmap.Config.ARGB_8888, false);
            if (cpu == null) throw new IllegalArgumentException("无法读取录像画面");
            scaled = Bitmap.createScaledBitmap(cpu, size, size, true);
            int[] rgb = new int[size * size];
            scaled.getPixels(rgb, 0, size, 0, 0, size, size);
            return rgb;
        } finally {
            if (scaled != null && scaled != cpu) scaled.recycle();
            if (cpu != frame && cpu != null) cpu.recycle();
        }
    }

    private static boolean hasDetail(int[] pixels) {
        for (int shift : new int[]{0, 8, 16}) {
            long sum = 0, squares = 0;
            for (int pixel : pixels) {
                int value = (pixel >> shift) & 255;
                sum += value;
                squares += value * value;
            }
            double mean = (double) sum / pixels.length;
            if ((double) squares / pixels.length - mean * mean >= 25) return true;
        }
        return false;
    }

    private static boolean hasChange(int[] before, int[] after) {
        int changed = 0;
        for (int i = 0; i < before.length; i++) {
            int a = before[i], b = after[i];
            int r = Math.abs(((a >> 16) & 255) - ((b >> 16) & 255));
            int g = Math.abs(((a >> 8) & 255) - ((b >> 8) & 255));
            int blue = Math.abs((a & 255) - (b & 255));
            if (Math.max(r, Math.max(g, blue)) >= 12 && ++changed >= 6) return true;
        }
        return false;
    }

    private float[] encodeFrame(Bitmap frame) throws OrtException {
        int[] pixels = pixels(frame, SIZE);
        float[] rgb = new float[3 * pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            rgb[i] = ((pixels[i] >> 16) & 255) / 127.5f - 1f;
            rgb[i + pixels.length] = ((pixels[i] >> 8) & 255) / 127.5f - 1f;
            rgb[i + 2 * pixels.length] = (pixels[i] & 255) / 127.5f - 1f;
        }
        try (OnnxTensor input = OnnxTensor.createTensor(env, FloatBuffer.wrap(rgb), new long[]{1, 1, 3, SIZE, SIZE})) {
            Map<String, OnnxTensor> inputs = new HashMap<>();
            inputs.put("pixel_values", input);
            inputs.put("pixel_attention_mask", pixelMask);
            try (OrtSession.Result out = vision.run(inputs)) {
                float[] features = new float[PATCHES * WIDTH];
                ((OnnxTensor) out.get(0)).getFloatBuffer().get(features);
                return features;
            }
        }
    }

    private List<Integer> videoPrefix(int count, List<Long> times) {
        List<Integer> ids = new ArrayList<>();
        ids.add(VideoTokens.START);
        boolean timed = !times.isEmpty();
        String intro = "User: You are provided the following series of " + NUMBERS[count] + " frames from a ";
        if (timed) {
            long seconds = (times.get(count - 1) - times.get(0)) / 1000;
            intro += String.format(Locale.ROOT, "%d:%02d:%02d [H:MM:SS] video.\n", seconds / 3600, seconds / 60 % 60, seconds % 60);
        } else intro += "video, in chronological order.\n";
        ids.addAll(tokens.encode(intro));
        for (int i = 0; i < count; i++) {
            if (timed) {
                long seconds = (times.get(i) - times.get(0)) / 1000;
                ids.addAll(tokens.encode(String.format(Locale.ROOT, "\nFrame from %02d:%02d:", seconds / 60, seconds % 60)));
            } else ids.addAll(tokens.encode("\nFrame " + (i + 1) + ":"));
            ids.add(VideoTokens.WRAPPER);
            ids.add(VideoTokens.GLOBAL);
            for (int n = 0; n < PATCHES; n++) ids.add(VideoTokens.IMAGE);
            ids.add(VideoTokens.WRAPPER);
        }
        return ids;
    }

    private List<Integer> questionTokens(String question) {
        // Keep both newlines and the first question word in the same BPE call as the reference processor.
        List<Integer> ids = tokens.encode("\n\n" + question);
        ids.add(VideoTokens.END);
        ids.addAll(tokens.encode("\nAssistant:"));
        return ids;
    }

    private VisualEvidence.Answer ask(Window window, String question) throws OrtException {
        List<Integer> ids = questionTokens(question);
        try (State beforeAnswer = prefill(window, ids);
             State answer = run(ids.subList(ids.size() - 1, ids.size()), null, beforeAnswer, LOGITS)) {
            FloatBuffer logits = answer.logits();
            float max = -Float.MAX_VALUE;
            for (int i = 0; i < VOCAB; i++) max = Math.max(max, logits.get(i));
            double total = 0, yes = 0, no = 0;
            for (int i = 0; i < VOCAB; i++) total += Math.exp(logits.get(i) - max);
            for (int id : YES) yes += Math.exp(logits.get(id) - max);
            for (int id : NO) no += Math.exp(logits.get(id) - max);
            return new VisualEvidence.Answer(Math.log(yes / no), (yes + no) / total);
        }
    }

    private String describe(Window window, String question, int maxTokens, Runnable checkpoint) throws OrtException {
        checkpoint.run();
        List<Integer> ids = questionTokens(question);
        State state = prefill(window, ids);
        List<Integer> generated = new ArrayList<>();
        int input = ids.get(ids.size() - 1);
        try {
            for (int n = 0; n < maxTokens; n++) {
                checkpoint.run();
                State next = run(Collections.singletonList(input), null, state, GENERATE);
                state.close();
                state = next;
                FloatBuffer logits = next.logits();
                int best = 0;
                for (int i = 1; i < VOCAB; i++) if (logits.get(i) > logits.get(best)) best = i;
                if (best < 3 || best >= 49152) break;
                generated.add(best);
                String partial = tokens.decode(generated).trim();
                if (partial.endsWith(".") || partial.endsWith("!") || partial.endsWith("?")) return partial;
                if (generated.size() >= 3 && best == generated.get(n - 1) && best == generated.get(n - 2)) return "";
                input = best;
            }
            return tokens.decode(generated).trim();
        } finally {
            state.close();
        }
    }

    private static final class Window {
        final List<Integer> ids;
        final List<float[]> images;
        Window(List<Integer> ids, List<float[]> images) { this.ids = ids; this.images = images; }
    }

    // The released graph supports full prefill or cached single-token decoding. Full prefill
    // avoids dozens of tiny native calls and retrieving [sequence, vocabulary] prompt logits.
    private State prefill(Window window, List<Integer> suffix) throws OrtException {
        List<Integer> ids = new ArrayList<>(window.ids.size() + suffix.size() - 1);
        ids.addAll(window.ids);
        ids.addAll(suffix.subList(0, suffix.size() - 1));
        return run(ids, window.images, null, CACHES);
    }

    private final class State implements AutoCloseable {
        final OrtSession.Result result;
        final int length;
        State(OrtSession.Result result, int length) { this.result = result; this.length = length; }
        FloatBuffer logits() { return ((OnnxTensor) result.get("logits").get()).getFloatBuffer(); }
        @Override public void close() { result.close(); }
    }

    private State run(List<Integer> ids, List<float[]> images, State past, Set<String> outputs) throws OrtException {
        int start = past == null ? 0 : past.length;
        int total = start + ids.size();
        long[] inputIds = new long[ids.size()], positions = new long[ids.size()], mask = new long[total];
        Arrays.fill(mask, 1);
        for (int i = 0; i < ids.size(); i++) {
            inputIds[i] = ids.get(i);
            positions[i] = start + i;
        }
        try (OnnxTensor idTensor = longTensor(inputIds);
             OrtSession.Result embedding = embed.run(Collections.singletonMap("input_ids", idTensor));
             OnnxTensor positionTensor = longTensor(positions);
             OnnxTensor attention = longTensor(mask)) {
            OnnxTensor text = (OnnxTensor) embedding.get(0);
            OnnxTensor mixed = null;
            try {
                if (images != null) {
                    FloatBuffer values = text.getFloatBuffer();
                    int patch = 0;
                    for (int i = 0; i < inputIds.length; i++) if (inputIds[i] == VideoTokens.IMAGE) {
                        values.position(i * WIDTH);
                        values.put(images.get(patch / PATCHES), (patch % PATCHES) * WIDTH, WIDTH);
                        patch++;
                    }
                    if (patch != images.size() * PATCHES) throw new IllegalStateException("画面与视觉标记不符");
                    values.rewind();
                    mixed = OnnxTensor.createTensor(env, values, new long[]{1, ids.size(), WIDTH});
                }
                Map<String, OnnxTensor> inputs = new HashMap<>();
                inputs.put("inputs_embeds", mixed == null ? text : mixed);
                inputs.put("position_ids", positionTensor);
                inputs.put("attention_mask", attention);
                for (String present : CACHES) {
                    inputs.put("past_key_values" + present.substring(7),
                            past == null ? emptyPast : (OnnxTensor) past.result.get(present).get());
                }
                return new State(decoder.run(inputs, outputs), total);
            } finally {
                if (mixed != null) mixed.close();
            }
        }
    }

    private OnnxTensor longTensor(long[] data) throws OrtException {
        return OnnxTensor.createTensor(env, LongBuffer.wrap(data), new long[]{1, data.length});
    }

    @Override public synchronized void close() throws OrtException {
        if (closed) return;
        closed = true;
        pixelMask.close();
        emptyPast.close();
        decoder.close();
        embed.close();
        vision.close();
    }
}
