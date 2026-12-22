package pl.edu.bidroom.client.ui;

import javafx.animation.AnimationTimer;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/** Lightweight, click-through Canvas particle celebration (confetti cannons + golden sparkles) shown briefly on auction win. */
final class WinCelebrationOverlay {
    private static final Color[] CONFETTI_COLORS = {
        Color.web("#FFD166"), // warm gold
        Color.web("#FFF3B0"), // champagne highlight
        Color.web("#5CE1B8"), // BidRoom mint
        Color.web("#56CCF2"), // electric cyan
        Color.web("#B794F6"), // BidRoom violet
        Color.web("#FF6B9D"), // festive rose
        Color.web("#38BDF8")  // PK sky blue
    };
    private static final Color[] SPARKLE_COLORS = {
        Color.web("#FFD166"),
        Color.web("#FFF6CC"),
        Color.web("#56CCF2"),
        Color.web("#5CE1B8")
    };

    private enum Shape { CONFETTI, RIBBON, STAR, SPARK }

    private static final class Particle {
        double x, y, vx, vy;
        double size, aspect;
        double angle, spin;
        double flip, flipSpeed;
        double swayPhase, swayFreq, swayAmp;
        double gravity, drag;
        double delay, age, life;
        Color color;
        Shape shape;
    }

    private final StackPane host;
    private final List<Particle> particles = new ArrayList<>();
    private Canvas canvas;
    private AnimationTimer timer;
    private long lastNanos;

    WinCelebrationOverlay(StackPane host) {
        this.host = host;
    }

    void burst() {
        double w = host.getWidth();
        double h = host.getHeight();
        if (w < 120 || h < 120) return;

        ensureCanvas(w, h);
        particles.clear();

        ThreadLocalRandom rng = ThreadLocalRandom.current();
        spawnCannon(rng, w * 0.20, h * 0.96, -78, -42, h, 42);
        spawnCannon(rng, w * 0.80, h * 0.96, -138, -102, h, 42);
        spawnCrownSparkles(rng, w * 0.50, h * 0.20, 32);

        lastNanos = 0;
        if (timer == null) {
            timer = new AnimationTimer() {
                @Override public void handle(long now) {
                    step(now);
                }
            };
        }
        timer.start();
    }

    void stop() {
        if (timer != null) timer.stop();
        particles.clear();
        if (canvas != null) {
            host.getChildren().remove(canvas);
            canvas = null;
        }
    }

    private void ensureCanvas(double w, double h) {
        if (canvas == null) {
            canvas = new Canvas(w, h);
            canvas.setId("winCelebrationOverlay");
            canvas.setMouseTransparent(true);
            canvas.setManaged(false);
            host.getChildren().add(canvas);
        } else {
            canvas.setWidth(w);
            canvas.setHeight(h);
            canvas.toFront();
        }
        canvas.relocate(0, 0);
    }

    private void spawnCannon(ThreadLocalRandom rng, double originX, double originY,
                             double minDeg, double maxDeg, double viewHeight, int count) {
        double heightScale = Math.clamp(viewHeight / 720.0, 0.72, 1.35);
        for (int i = 0; i < count; i++) {
            Particle p = new Particle();
            double rad = Math.toRadians(rng.nextDouble(minDeg, maxDeg));
            double speed = rng.nextDouble(720, 1140) * heightScale;
            p.x = originX + rng.nextDouble(-18, 18);
            p.y = originY + rng.nextDouble(-10, 10);
            p.vx = Math.cos(rad) * speed;
            p.vy = Math.sin(rad) * speed;
            p.angle = rng.nextDouble(0, Math.PI * 2);
            p.spin = rng.nextDouble(-7.5, 7.5);
            p.flip = rng.nextDouble(0, Math.PI * 2);
            p.flipSpeed = rng.nextDouble(6.0, 12.5);
            p.swayPhase = rng.nextDouble(0, Math.PI * 2);
            p.swayFreq = rng.nextDouble(2.6, 5.2);
            p.swayAmp = rng.nextDouble(22, 54);
            p.gravity = rng.nextDouble(430, 580) * heightScale;
            p.drag = rng.nextDouble(0.95, 1.55);
            p.delay = rng.nextDouble(0.0, 0.12);
            p.life = rng.nextDouble(2.3, 3.4);
            p.color = CONFETTI_COLORS[rng.nextInt(CONFETTI_COLORS.length)];

            double pick = rng.nextDouble();
            if (pick < 0.54) {
                p.shape = Shape.CONFETTI;
                p.size = rng.nextDouble(8.5, 14.0);
                p.aspect = rng.nextDouble(0.48, 0.74);
            } else if (pick < 0.78) {
                p.shape = Shape.RIBBON;
                p.size = rng.nextDouble(13.5, 21.0);
                p.aspect = rng.nextDouble(0.24, 0.36);
            } else if (pick < 0.92) {
                p.shape = Shape.STAR;
                p.size = rng.nextDouble(8.5, 13.5);
                p.aspect = 1.0;
            } else {
                p.shape = Shape.SPARK;
                p.size = rng.nextDouble(4.0, 6.8);
                p.aspect = 1.0;
            }
            particles.add(p);
        }
    }

    private void spawnCrownSparkles(ThreadLocalRandom rng, double cx, double cy, int count) {
        for (int i = 0; i < count; i++) {
            Particle p = new Particle();
            double rad = rng.nextDouble(0, Math.PI * 2);
            double speed = rng.nextDouble(75, 250);
            p.x = cx + rng.nextDouble(-90, 90);
            p.y = cy + rng.nextDouble(-24, 24);
            p.vx = Math.cos(rad) * speed;
            p.vy = Math.sin(rad) * speed - rng.nextDouble(40, 130);
            p.angle = rng.nextDouble(0, Math.PI * 2);
            p.spin = rng.nextDouble(-4.0, 4.0);
            p.flip = rng.nextDouble(0, Math.PI * 2);
            p.flipSpeed = rng.nextDouble(5.0, 9.5);
            p.swayPhase = rng.nextDouble(0, Math.PI * 2);
            p.swayFreq = rng.nextDouble(2.0, 4.2);
            p.swayAmp = rng.nextDouble(12, 28);
            p.gravity = rng.nextDouble(140, 240);
            p.drag = rng.nextDouble(1.8, 2.8);
            p.delay = rng.nextDouble(0.0, 0.18);
            p.life = rng.nextDouble(2.0, 3.0);
            p.color = SPARKLE_COLORS[rng.nextInt(SPARKLE_COLORS.length)];
            p.shape = rng.nextBoolean() ? Shape.STAR : Shape.SPARK;
            p.size = p.shape == Shape.STAR ? rng.nextDouble(9.0, 14.5) : rng.nextDouble(3.8, 6.5);
            p.aspect = 1.0;
            particles.add(p);
        }
    }

    private void step(long now) {
        if (canvas == null || canvas.getScene() == null) {
            stop();
            return;
        }
        double hostW = host.getWidth();
        double hostH = host.getHeight();
        if (Math.abs(canvas.getWidth() - hostW) > 1 || Math.abs(canvas.getHeight() - hostH) > 1) {
            canvas.setWidth(hostW);
            canvas.setHeight(hostH);
            canvas.relocate(0, 0);
        }

        double dt = lastNanos == 0 ? 0.016 : Math.min(0.04, (now - lastNanos) / 1_000_000_000.0);
        lastNanos = now;

        GraphicsContext g = canvas.getGraphicsContext2D();
        g.clearRect(0, 0, canvas.getWidth(), canvas.getHeight());

        Iterator<Particle> it = particles.iterator();
        while (it.hasNext()) {
            Particle p = it.next();
            if (p.delay > 0) {
                p.delay -= dt;
                continue;
            }
            p.age += dt;
            if (p.age >= p.life || p.y > hostH + 40) {
                it.remove();
                continue;
            }

            double damp = Math.exp(-p.drag * dt);
            p.vx *= damp;
            p.vy = p.vy * damp + p.gravity * dt;
            double flutter = Math.sin(p.swayPhase + p.age * p.swayFreq) * p.swayAmp;
            p.x += (p.vx + flutter) * dt;
            p.y += p.vy * dt;
            p.angle += p.spin * dt;
            p.flip += p.flipSpeed * dt;

            double progress = p.age / p.life;
            double fadeIn = Math.min(1.0, p.age / 0.12);
            double fadeOut = progress > 0.65 ? Math.max(0.0, 1.0 - (progress - 0.65) / 0.35) : 1.0;
            double alpha = fadeIn * fadeOut * fadeOut;
            if (alpha <= 0.01) continue;

            drawParticle(g, p, alpha);
        }

        if (particles.isEmpty()) {
            stop();
        }
    }

    private static void drawParticle(GraphicsContext g, Particle p, double alpha) {
        g.save();
        g.setGlobalAlpha(alpha);
        g.translate(p.x, p.y);
        g.rotate(Math.toDegrees(p.angle));

        switch (p.shape) {
            case CONFETTI -> {
                double tilt = Math.cos(p.flip);
                double drawH = Math.max(1.6, Math.abs(tilt) * p.size * p.aspect);
                Color fill = tilt >= 0 ? p.color : p.color.darker();
                g.setFill(fill);
                g.fillRoundRect(-p.size * 0.5, -drawH * 0.5, p.size, drawH, 2.0, 2.0);
            }
            case RIBBON -> {
                double tilt = Math.cos(p.flip);
                double w = p.size;
                double h = Math.max(1.8, Math.abs(tilt) * p.size * p.aspect);
                g.setFill(tilt >= 0 ? p.color : p.color.brighter());
                g.fillRoundRect(-w * 0.5, -h * 0.5, w, h, h, h);
            }
            case STAR -> {
                double pulse = 0.72 + 0.28 * Math.abs(Math.sin(p.flip));
                double outer = p.size * 0.58 * pulse;
                double inner = outer * 0.32;
                double[] xs = new double[8];
                double[] ys = new double[8];
                for (int i = 0; i < 8; i++) {
                    double r = (i % 2 == 0) ? outer : inner;
                    double a = i * (Math.PI / 4.0);
                    xs[i] = Math.cos(a) * r;
                    ys[i] = Math.sin(a) * r;
                }
                g.setFill(p.color);
                g.fillPolygon(xs, ys, 8);
            }
            case SPARK -> {
                double pulse = 0.65 + 0.35 * Math.abs(Math.sin(p.flip));
                double r = p.size * pulse;
                g.setFill(p.color);
                g.fillOval(-r * 0.5, -r * 0.5, r, r);
            }
        }
        g.restore();
    }
}
