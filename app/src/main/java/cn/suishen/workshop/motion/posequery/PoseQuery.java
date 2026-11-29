package cn.suishen.workshop.motion.posequery;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** A whole instruction must reduce to ordered, measurable changes in visible landmarks. */
final class PoseQuery {
    enum State {
        BELOW_HEAD("腕部低于头部"), ABOVE("腕部高过头部"), LOW("手臂在身侧"), WIDE("手臂向外平展"),
        UPRIGHT("身体直立"), BRACED("手腕撑在脚部所在的地面高度"),
        TUCKED("双手支撑且双脚靠近手部"), PLANK("双手支撑且双腿向后伸直");
        final String description;
        State(String description) { this.description = description; }
    }

    private static final class Phase {
        final State state;
        final int side; // MediaPipe anatomical left = 0, right = 1, both = -1.
        Phase(State state, int side) { this.state = state; this.side = side; }
    }

    static final class Result {
        final List<List<Long>> hits;
        final boolean absent;
        Result(List<List<Long>> hits, boolean absent) { this.hits = hits; this.absent = absent; }
    }

    private final List<Phase> phases = new ArrayList<>();
    private int armSide = -2;
    private static final String HEAD = "(?:头顶|头部|头)(?:上方|以上|上)?";
    private static final String SIDE = "(?:身侧|身体两侧|身体两旁)";

    static PoseQuery parse(String label) {
        if (label == null || label.length() > 300) return null;
        String t = label.toLowerCase(Locale.ROOT).trim().replaceAll("[。.!！]+$", "")
                .replaceAll("\\s+", " ")
                .replaceAll("双臂|两条手臂|双手|两只手|两手|两臂", "B")
                .replaceAll("左臂|左手臂|左手|左腕", "L").replaceAll("右臂|右手臂|右手|右腕", "R")
                .replaceAll("\\b(?:your |the )?(?:left) (?:hand|arm|wrist)\\b", "L")
                .replaceAll("\\b(?:your |the )?(?:right) (?:hand|arm|wrist)\\b", "R")
                .replaceAll("\\b(?:both (?:of )?(?:your |the )?|your |the )?(?:arms|hands|wrists)\\b", "B");
        if (t.matches(".*(?:然后|随后|接着|再|\\band|\\bthen)\\s*$")) return null;
        t = t.replaceAll("(撑地|撑住地面|撑在地上|支撑地面|支撑在地面上)(?:并且|并)?(?=(?:将|把)?(?:双腿|双脚|两腿|两脚)(?:向后|往后|向身后))", "$1，");
        PoseQuery result = new PoseQuery();
        for (String clause : t.split("(?:[，,；;、]|然后|再(?!次)|随后|接着|\\band then\\b|\\bthen\\b|\\band\\b)+", -1)) {
            String text = clause.trim().replaceFirst("^(?:请|先|first )", "");
            if (text.isEmpty()) continue;
            if (!result.readClause(text)) return null;
        }
        return result.phases.size() < 2 ? null : result;
    }

    private boolean readClause(String s) {
        int side = s.contains("L") ? 0 : s.contains("R") ? 1 : s.contains("B") ? -1 : armSide;
        boolean raise = s.matches("(?:把|将)?[BLR](?:(?:从|由)" + SIDE + ")?(?:向上)?(?:高)?(?:举|抬)(?:起)?(?:过|至|到|向)?" + HEAD)
                || s.matches("(?:举起|抬起|举|抬|高举)[BLR](?:过|至|到|向)?" + HEAD)
                || s.matches("(?:raise|lift) [BLR] (?:overhead|(?:over|above) (?:the |your )?head)");
        boolean wide = s.matches("(?:把|将)?[BLR](?:向|往)?(?:身体)?两侧(?:平举|张开|展开)")
                || s.matches("(?:向|往)?(?:身体)?两侧(?:平举|张开|展开)[BLR]")
                || s.matches("(?:spread|extend|stretch) [BLR] (?:out )?(?:to (?:the |your )?sides|sideways) at shoulder (?:height|level)");
        if (raise || wide) {
            if (side == -2) return false;
            armSide = side;
            State start = wide || s.contains("身侧") || s.contains("身体两") ? State.LOW : State.BELOW_HEAD;
            add(start, side);
            add(raise ? State.ABOVE : State.WIDE, side);
            return true;
        }
        boolean lower = s.matches("(?:把|将)?[BLR]?(?:放下|落下|放回|落回|垂回|垂下)(?:至|到)?" + SIDE + "?")
                || s.matches("(?:放下|垂下)[BLR]") || s.matches("lower (?:them|it|[BLR])(?: (?:back )?to (?:the |your )?sides?)?");
        if (lower && side == armSide && side != -2 && (last() == State.ABOVE || last() == State.WIDE)) {
            armSide = side;
            add(s.contains("侧") || s.contains("两旁") || s.contains("side") ? State.LOW : State.BELOW_HEAD, side);
            return true;
        }
        // A grounded fold and a subsequent extension must each be visible. A side, object,
        // count, speed, alternative, negation or other unconsumed qualifier declines this parser.
        if (s.matches("(?:从站姿)?(?:俯身|弯腰|屈身|弯下身)?(?:用)?B(?:撑地|撑在地上|撑住地面|支撑地面|支撑在地面上)")
                || s.matches("(?:bend (?:down|over) to )?(?:brace|place|plant) B on (?:the )?(?:floor|ground)")) {
            if (s.matches(".*(?:从站姿|俯身|弯腰|屈身|弯下身|bend (?:down|over)).*")) add(State.UPRIGHT, -1);
            add(State.BRACED, -1);
            return true;
        }
        if (s.matches("(?:把|将)?(?:双脚|双腿|两腿|两脚)(?:向后|往后|向身后)(?:蹬|伸)(?:直|至腿伸直|到腿伸直|到身体伸直|成平板(?:姿势)?|至平板(?:姿势)?)(?:成平板(?:姿势)?)?")
                || s.matches("extend (?:both |your )?(?:legs|feet) (?:backward|back|backwards) into a plank")) {
            if (last() != State.BRACED) return false;
            // The starting tucked pose already shows both hands braced before the feet move back.
            phases.remove(phases.size() - 1);
            add(State.TUCKED, -1);
            add(State.PLANK, -1);
            return true;
        }
        if (s.matches("(?:将|把)?(?:双脚|双腿|两脚|两腿)?(?:收回双脚|收回双腿|收回|收脚|收腿)(?:并)?(?:重新|回到|恢复|回)?(?:站起|站立|站姿|站直|起身)?")
                || s.matches("(?:draw|bring|tuck) (?:both |your )?(?:feet|legs) (?:back )?in")) {
            if (last() != State.PLANK) return false;
            add(State.TUCKED, -1);
            if (s.matches(".*(?:站起|站立|站姿|站直|起身)$")) add(State.UPRIGHT, -1);
            return true;
        }
        if (s.matches("(?:重新|再度)?(?:站起|站立|站直|起身)|(?:return to standing|stand (?:back )?up)")) {
            if (last() != State.TUCKED) return false;
            add(State.UPRIGHT, -1);
            return true;
        }
        return false;
    }

    private State last() { return phases.isEmpty() ? null : phases.get(phases.size() - 1).state; }

    private void add(State state, int side) {
        if (last() != state || phases.get(phases.size() - 1).side != side) phases.add(new Phase(state, side));
    }

    String key() {
        List<String> tokens = new ArrayList<>();
        for (Phase p : phases) tokens.add(p.state.name() + "/" + p.side);
        return "pose:" + String.join(">", tokens);
    }

    String describe(List<Long> times) {
        List<String> text = new ArrayList<>();
        for (int i = 0; i < times.size(); i++) {
            Phase p = phases.get(i);
            String side = p.side == 0 ? "左侧" : p.side == 1 ? "右侧" : "";
            text.add(String.format(Locale.ROOT, "%.2f 秒%s%s", times.get(i) / 1000.0, side, p.state.description));
        }
        for (Phase p : phases) if (p.state == State.PLANK) {
            text.add("双腕在同一处支撑，中间画面可见脚踝向身后移动");
            break;
        }
        return String.join("，", text) + "。";
    }

    Result evaluate(List<PoseFrame> frames, long duration) {
        boolean dense = frames.size() >= 4 && frames.get(0).time <= 220
                && duration - frames.get(frames.size() - 1).time <= 220;
        boolean[] alwaysNo = new boolean[phases.size()];
        java.util.Arrays.fill(alwaysNo, true);
        List<List<Long>> hits = new ArrayList<>();
        List<Long> witness = new ArrayList<>();
        PoseFrame previous = null;
        int priorWitness = -1;
        long lastVisible = -1;
        for (int frameIndex = 0; frameIndex < frames.size(); frameIndex++) {
            PoseFrame f = frames.get(frameIndex);
            if (previous != null && !f.follows(previous)) {
                witness.clear();
                dense = false;
            }
            previous = f;
            int[] truth = new int[phases.size()];
            for (int i = 0; i < phases.size(); i++) {
                Phase phase = phases.get(i);
                truth[i] = f.observe(phase.state, phase.side);
                if (truth[i] != PoseFrame.NO) alwaysNo[i] = false;
            }
            if (!witness.isEmpty() && f.time - witness.get(witness.size() - 1) > 3500) witness.clear();
            int wanted = witness.size();
            if (wanted > 0) {
                Phase from = phases.get(wanted - 1), to = phases.get(wanted);
                if (f.time - lastVisible > 360) {
                    witness.clear();
                    wanted = 0;
                } else if (from.state == State.UPRIGHT || to.state == State.UPRIGHT) {
                    // Folding from, or rising to, upright is measured at the torso and legs;
                    // wrists are tested at ground contact and throughout the foot displacement.
                    if (f.tracks(State.UPRIGHT, -1)) lastVisible = f.time;
                } else if (f.tracks(from.state, from.side) && f.tracks(to.state, to.side)) {
                    lastVisible = f.time;
                }
            }
            if (wanted > 1 && last() == phases.get(0).state &&
                    phases.get(phases.size() - 1).side == phases.get(0).side &&
                    truth[0] == PoseFrame.YES && truth[wanted] != PoseFrame.YES
                    && phases.get(wanted - 1).state != phases.get(0).state) {
                // Returning to the start before the required next phase ends this attempt.
                witness.clear();
                wanted = 0;
            }
            boolean transition = true;
            if (wanted > 0 && truth[wanted] == PoseFrame.YES) {
                State earlier = phases.get(wanted - 1).state;
                State next = phases.get(wanted).state;
                if (earlier == State.TUCKED && next == State.PLANK || earlier == State.PLANK && next == State.TUCKED) {
                    transition = PoseFrame.feetMovedWithHandsPlanted(frames, priorWitness, frameIndex, next == State.PLANK);
                } else if (phases.get(wanted - 1).side == phases.get(wanted).side &&
                        (next == State.ABOVE || next == State.WIDE ||
                        (earlier == State.ABOVE || earlier == State.WIDE) && (next == State.LOW || next == State.BELOW_HEAD))) {
                    transition = frames.get(priorWitness).wristsMovedTo(f, phases.get(wanted).side, next);
                }
            }
            if (truth[wanted] == PoseFrame.YES && transition) {
                witness.add(f.time);
                priorWitness = frameIndex;
                lastVisible = f.time;
                if (witness.size() == phases.size()) {
                    hits.add(new ArrayList<>(witness));
                    witness.clear();
                }
            } else if (wanted > 0 && truth[wanted - 1] == PoseFrame.YES) {
                witness.set(wanted - 1, f.time);
                priorWitness = frameIndex;
            }
        }
        boolean absent = false;
        if (dense) for (int i = 0; i < phases.size(); i++) {
            State target = phases.get(i).state;
            if (target == State.ABOVE || target == State.WIDE || target == State.PLANK || target == State.BRACED)
                absent |= alwaysNo[i];
        }
        return new Result(hits, absent);
    }
}
