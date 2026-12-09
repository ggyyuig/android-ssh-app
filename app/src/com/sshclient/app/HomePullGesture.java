package com.sshclient.app;

/** Recognizes a deliberate downward pull that started at the top of the server list. */
final class HomePullGesture {
    private final float slop, threshold;
    private float startX, startY;
    private boolean eligible, captured, armed;

    HomePullGesture(float slop, float threshold) {
        this.slop = slop;
        this.threshold = Math.max(slop * 2f, threshold);
    }

    void begin(boolean atTop, float x, float y) {
        reset();
        eligible = atTop;
        startX = x;
        startY = y;
    }

    boolean move(float x, float y) {
        if (!eligible) return false;
        float dx = Math.abs(x - startX), down = y - startY;
        if (!captured) {
            if (down < -slop || (dx > slop && dx >= Math.abs(down))) {
                eligible = false;
                return false;
            }
            if (down <= slop || down <= dx) return false;
            captured = true;
        }
        armed = down >= threshold;
        return true;
    }

    boolean captured() { return captured; }
    boolean armed() { return armed; }

    boolean release() {
        boolean refresh = captured && armed;
        reset();
        return refresh;
    }

    void reset() {
        captured = false;
        armed = false;
        eligible = false;
    }
}