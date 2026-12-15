package pl.edu.bidroom.client.ui;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.SourceDataLine;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/** Optional lightweight synthesized chimes using standard JDK audio APIs; never blocks JavaFX. */
final class SoundEffects implements AutoCloseable {
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();
    private final AtomicBoolean enabled = new AtomicBoolean(false);

    boolean isEnabled() { return enabled.get(); }
    void setEnabled(boolean value) { enabled.set(value); }

    void playBid() { play(new double[][]{{660, 70}, {880, 90}}); }
    void playExtend() { play(new double[][]{{523.25, 70}, {659.25, 70}, {783.99, 120}}); }
    void playOutbid() { play(new double[][]{{520, 90}, {390, 140}}); }
    void playWin() { play(new double[][]{{523.25, 90}, {659.25, 90}, {783.99, 90}, {1046.5, 220}}); }

    private void play(double[][] notes) {
        if (!enabled.get()) return;
        executor.submit((Callable<Void>) () -> {
            AudioFormat format = new AudioFormat(22050f, 16, 1, true, false);
            try (SourceDataLine line = AudioSystem.getSourceDataLine(format)) {
                line.open(format);
                line.start();
                for (double[] note : notes) {
                    writeTone(line, note[0], (int) note[1]);
                }
                line.drain();
            } catch (Exception ignored) { /* Audio device optional on desktop/headless environments. */ }
            return null;
        });
    }

    private static void writeTone(SourceDataLine line, double hz, int millis) {
        int samples = (int) (22050 * millis / 1000.0);
        byte[] buffer = new byte[samples * 2];
        for (int i = 0; i < samples; i++) {
            double progress = (double) i / samples;
            double envelope = Math.min(1.0, Math.min(progress * 10.0, (1.0 - progress) * 8.0));
            double angle = 2.0 * Math.PI * i * hz / 22050.0;
            short sample = (short) (Math.sin(angle) * 4200 * envelope);
            buffer[i * 2] = (byte) (sample & 0xFF);
            buffer[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        line.write(buffer, 0, buffer.length);
    }

    @Override public void close() { executor.shutdownNow(); }
}
