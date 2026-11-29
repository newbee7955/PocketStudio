package cn.suishen.workshop.motion.visionlocal;

public final class LocalObservation {
    private final LocalVerdict verdict;
    private final String detail;

    LocalObservation(LocalVerdict verdict, String detail) {
        this.verdict = verdict;
        this.detail = detail;
    }

    public LocalVerdict getVerdict() { return verdict; }
    public String getDetail() { return detail; }
}
