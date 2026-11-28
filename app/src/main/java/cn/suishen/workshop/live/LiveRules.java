package cn.suishen.workshop.live;

final class LiveRules {
    private LiveRules() {}

    static final class Hold {
        private String label = "";
        private long start, last;
        private boolean sent;

        void reset() { label = ""; sent = false; }

        Boolean step(String next, long time) {
            if (time - last > 600 || time < last) reset();
            last = time;
            if (!next.equals(label)) {
                label = next;
                start = time;
                sent = false;
            }
            if (sent || time - start < 400) return null;
            if (!label.equals("Open_Palm") && !label.equals("Closed_Fist")) return null;
            sent = true;
            return label.equals("Open_Palm");
        }
    }

    static final class Squat {
        private boolean ready, down;
        private long uprightSince = -1, last = -1, descent = -1;
        long completedFrom;

        void reset() { ready = down = false; uprightSince = last = descent = -1; }

        boolean step(Double knee, long time) {
            if (knee == null || time < last || time - last > 750) reset();
            last = time;
            if (knee == null) return false;
            if (knee < 155) {
                uprightSince = -1;
                if (ready && descent < 0) descent = time;
                if (ready && knee <= 115) down = true;
                return false;
            }
            if (uprightSince < 0) uprightSince = time;
            if (time - uprightSince < 220) return false;
            boolean completed = down;
            if (completed) completedFrom = descent;
            descent = -1;
            ready = true;
            down = false;
            return completed;
        }
    }

    static boolean pinched(boolean previous, double ratio) {
        return ratio < (previous ? .48 : .30);
    }
}
