package org.findme.desktop;

/** 四个入口各有一根控制放大程度的弹簧和一根控制水平位置的弹簧。 */
final class BubbleMotion {
    private static final double[] PUSH = {0, 16, 8, 4};
    private final Spring[] lifts = new Spring[4];
    private final Spring[] offsets = new Spring[4];
    private int active = -1;

    BubbleMotion() {
        for (int i = 0; i < lifts.length; i++) {
            lifts[i] = new Spring();
            offsets[i] = new Spring();
        }
    }

    // 只改变目标。快速滑过几个入口时，保留当前位置和速度。
    void select(int index) {
        if (index < -1 || index >= lifts.length) throw new IllegalArgumentException("入口编号无效");
        active = index;
    }

    double lift(int index) {
        return lifts[index].value;
    }

    double offset(int index) {
        return offsets[index].value;
    }

    /** 按实际经过的秒数推进，全部静止后返回 false，界面即可停止逐帧更新。 */
    boolean advance(double seconds) {
        // 慢帧拆成小步长，避免弹簧数值发散。暂停超过一秒时只需算到静止。
        double elapsed = Math.clamp(seconds, 0, 1);
        int steps = Math.max(1, (int) Math.ceil(elapsed * 240));
        double dt = elapsed / steps;
        boolean moving = false;
        for (int i = 0; i < lifts.length; i++) {
            int delta = active == -1 ? 0 : i - active;
            int distance = Math.abs(delta);
            double target = Integer.signum(delta) * PUSH[distance];
            moving |= lifts[i].advance(i == active ? 1 : 0, 32, steps, dt);
            // 远处的气泡响应稍慢，让推力从中心向外传递。
            moving |= offsets[i].advance(target, 31 - 4 * distance, steps, dt);
        }
        return moving;
    }

    private static final class Spring {
        private double value;
        private double velocity;

        boolean advance(double target, double speed, int steps, double dt) {
            for (int i = 0; i < steps; i++) {
                double pull = speed * speed * (target - value);
                double damping = 1.5 * speed * velocity;
                velocity += (pull - damping) * dt;
                value += velocity * dt;
            }
            if (Math.abs(target - value) > 0.001 || Math.abs(velocity) > 0.01) return true;
            value = target;
            velocity = 0;
            return false;
        }
    }
}
