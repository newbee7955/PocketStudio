package cn.suishen.workshop.sound;

final class MicLease {
    static final MicLease shared = new MicLease();
    private String owner;
    synchronized boolean take(String token) {
        if (owner != null) return false;
        owner = token;
        return true;
    }
    synchronized void release(String token) {
        if (token.equals(owner)) owner = null;
    }
}
