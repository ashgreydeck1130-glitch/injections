package ai.injections.audio;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.LineEvent;
import javax.sound.sampled.LineListener;
import javax.sound.sampled.LineUnavailableException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Runtime-synthesised 16-bit mono 44.1 kHz PCM jingles. No audio library. */
public final class Jingle {
    private static final Logger LOG = Logger.getLogger("ai.injections.audio");
    private static final int RATE = 44100;

    private Jingle() {
    }

    public static void playOpen() {
        play(synthesiseOpen(), "open");
    }

    public static void playSuccess() {
        play(synthesiseSuccess(), "success");
    }

    public static void playFailure() {
        play(synthesiseFailure(), "failure");
    }

    private static void play(final byte[] pcm, final String name) {
        final AudioFormat format = new AudioFormat((float) RATE, 16, 1, true, false);
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                Clip clip = null;
                try {
                    DataLine.Info info = new DataLine.Info(Clip.class, format);
                    if (!AudioSystem.isLineSupported(info)) {
                        LOG.log(Level.WARNING, "Audio line unavailable for " + name + " jingle (not supported)");
                        return;
                    }
                    clip = (Clip) AudioSystem.getLine(info);
                    final CountDownLatch stopped = new CountDownLatch(1);
                    clip.addLineListener(new LineListener() {
                        @Override
                        public void update(LineEvent event) {
                            if (event.getType() == LineEvent.Type.STOP) {
                                stopped.countDown();
                            }
                        }
                    });
                    clip.open(format, pcm, 0, pcm.length);
                    clip.start();
                    long lengthMs = (long) (pcm.length / 2) * 1000L / RATE;
                    stopped.await(lengthMs + 400L, TimeUnit.MILLISECONDS);
                } catch (LineUnavailableException e) {
                    LOG.log(Level.WARNING, "Audio line unavailable for " + name + " jingle: " + e.getMessage());
                } catch (RuntimeException e) {
                    LOG.log(Level.WARNING, "Audio playback failed for " + name + " jingle: " + e.getMessage());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    if (clip != null) {
                        try {
                            clip.stop();
                        } catch (RuntimeException ignored) {
                            // The line may already be closed.
                        }
                        try {
                            clip.close();
                        } catch (RuntimeException ignored) {
                            // Swallow close failures so the daemon thread always exits.
                        }
                    }
                }
            }
        }, "injections-jingle-" + name);
        thread.setDaemon(true);
        thread.start();
    }

    /** Four-note rising minor arpeggio (A4 C5 E5 A5), detuned square + sine sub + noise transient. */
    private static byte[] synthesiseOpen() {
        int noteMs = 110;
        int tailMs = 40;
        int noteSamples = RATE * noteMs / 1000;
        int tailSamples = RATE * tailMs / 1000;
        int total = noteSamples * 4 + tailSamples;
        double[] notes = {440.0, 523.251, 659.255, 880.0};
        double[] mix = new double[total];
        for (int n = 0; n < 4; n++) {
            double freq = notes[n];
            int start = n * noteSamples;
            int length = noteSamples + (n == 3 ? tailSamples : 0);
            double phase = 0.0;
            for (int i = 0; i < length; i++) {
                int index = start + i;
                if (index >= total) {
                    break;
                }
                double t = i / (double) RATE;
                double env = envelope(i, length, n == 3 ? tailSamples : 0);
                double sqA = square(2.0 * Math.PI * (freq * 1.003) * t + phase);
                double sqB = square(2.0 * Math.PI * (freq * 0.997) * t + phase);
                double detuned = 0.5 * (sqA + sqB);
                double sub = Math.sin(2.0 * Math.PI * (freq * 0.5) * t);
                double value = detuned * 0.42 + sub * 0.34;
                if (n == 0 && i < RATE / 100) {
                    double noiseEnv = Math.exp(-i / (RATE * 0.004));
                    value += (Math.random() * 2.0 - 1.0) * 0.32 * noiseEnv;
                }
                mix[index] += value * env * 0.5;
            }
        }
        return pcm(mix);
    }

    /** Short rising blip for a successful injection. */
    private static byte[] synthesiseSuccess() {
        int total = RATE * 170 / 1000;
        double[] mix = new double[total];
        double phase = 0.0;
        for (int i = 0; i < total; i++) {
            double t = i / (double) total;
            double freq = 620.0 + 760.0 * t * t;
            phase += 2.0 * Math.PI * freq / RATE;
            double env = Math.min(1.0, i / (RATE * 0.006)) * Math.exp(-t * 4.2);
            double value = 0.72 * Math.sin(phase) + 0.22 * Math.signum(Math.sin(phase * 0.5));
            mix[i] = value * env * 0.5;
        }
        return pcm(mix);
    }

    /** Low thud for a failed injection. */
    private static byte[] synthesiseFailure() {
        int total = RATE * 190 / 1000;
        double[] mix = new double[total];
        double phase = 0.0;
        for (int i = 0; i < total; i++) {
            double t = i / (double) total;
            double freq = 128.0 * Math.pow(0.36, t);
            phase += 2.0 * Math.PI * freq / RATE;
            double env = Math.min(1.0, i / (RATE * 0.004)) * Math.exp(-t * 4.8);
            double body = Math.sin(phase) + 0.25 * Math.sin(phase * 2.0) + (Math.random() * 2.0 - 1.0) * 0.05;
            mix[i] = body * env * 0.55;
        }
        return pcm(mix);
    }

    private static double envelope(int i, int length, int tailSamples) {
        int attack = Math.max(1, RATE * 4 / 1000);
        int release = Math.max(1, RATE * 8 / 1000);
        double env = 1.0;
        if (i < attack) {
            env = i / (double) attack;
        }
        int noteLength = length - tailSamples;
        if (i >= noteLength && tailSamples > 0) {
            env *= Math.exp(-(i - noteLength) / (tailSamples / 4.5));
        } else if (i > noteLength - release) {
            env *= Math.max(0.0, (noteLength - i) / (double) release);
        }
        return env;
    }

    private static double square(double angle) {
        return Math.sin(angle) >= 0.0 ? 1.0 : -1.0;
    }

    private static byte[] pcm(double[] mix) {
        byte[] out = new byte[mix.length * 2];
        for (int i = 0; i < mix.length; i++) {
            double soft = Math.tanh(mix[i] * 1.25) * 0.85;
            int sample = (int) Math.round(Math.max(-1.0, Math.min(1.0, soft)) * 32767.0);
            out[i * 2] = (byte) (sample & 0xFF);
            out[i * 2 + 1] = (byte) ((sample >> 8) & 0xFF);
        }
        return out;
    }
}
