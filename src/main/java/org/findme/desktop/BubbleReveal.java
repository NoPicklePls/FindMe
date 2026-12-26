package org.findme.desktop;

import javafx.animation.Interpolator;
import javafx.animation.Transition;
import javafx.scene.layout.Region;
import javafx.scene.shape.Circle;
import javafx.util.Duration;

import java.util.function.DoubleConsumer;

/** 裁剪出从入口扩散的圆形，页面中的文字和控件始终维持原尺寸。 */
final class BubbleReveal extends Transition {
    private final Region page;
    private final Region origin;
    private final Circle mask = new Circle();
    private final boolean opening;
    private final DoubleConsumer updateControls;

    BubbleReveal(Region page, Region origin, boolean opening, DoubleConsumer updateControls) {
        this.page = page;
        this.origin = origin;
        this.opening = opening;
        this.updateControls = updateControls;
        setCycleDuration(Duration.millis(opening ? 460 : 370));
        setInterpolator(Interpolator.SPLINE(0.32, 0.06, 0.2, 1));
    }

    void start(Runnable onFinish) {
        page.setClip(mask);
        interpolate(0);
        setOnFinished(event -> {
            page.setClip(null);
            page.setOpacity(1);
            onFinish.run();
        });
        playFromStart();
    }

    @Override
    protected void interpolate(double progress) {
        double initialRadius = 0;
        if (origin == null) {
            // 首次启动还没有点击来源，从首页操作区中间展开。
            mask.setCenterX(page.getWidth() / 2);
            mask.setCenterY(page.getHeight() * 0.4);
        } else {
            var bounds = page.sceneToLocal(origin.localToScene(origin.getLayoutBounds()));
            mask.setCenterX(bounds.getCenterX());
            mask.setCenterY(bounds.getCenterY());
            initialRadius = bounds.getWidth() / 2;
        }
        // 每帧按当前窗口重新计算，缩放窗口时也能覆盖最远的角。
        double dx = Math.max(mask.getCenterX(), page.getWidth() - mask.getCenterX());
        double dy = Math.max(mask.getCenterY(), page.getHeight() - mask.getCenterY());
        double endRadius = Math.hypot(dx, dy) + 1;
        double spread = opening ? progress : 1 - progress;
        mask.setRadius(initialRadius + spread * (endRadius - initialRadius));
        page.setOpacity(fade(spread / 0.55));
        updateControls.accept(spread);
    }

    static double fade(double fraction) {
        double t = Math.clamp(fraction, 0, 1);
        return t * t * (3 - 2 * t);
    }
}
