import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.AudioTimestamp;

/**
 * T06915 发声时钟源探针（设备端，shell 进程即可运行，不依赖应用签名）。
 *
 * 目的：判定 `AudioTrack.getTimestamp` 在本机为何恒返回 UNKNOWN，以及不同
 * 构造参数（性能模式、低延迟 flag、缓冲大小、静态/流模式）是否能让它出数。
 *
 * 运行方式见同目录 run.ps1：javac -> d8 -> app_process。
 * 输出行为 `PROBE ...` 前缀，便于 grep 与后续解析。
 */
public final class AudioClockProbe {

    private static final int RATE = 48_000;
    private static final int CHANNELS = 2;
    private static final int BITS = 16;
    private static final int FRAME_BYTES = CHANNELS * BITS / 8;

    public static void main(String[] args) throws Exception {
        String only = args.length > 0 ? args[0] : "";
        System.out.println("PROBE-BEGIN sdk=" + android.os.Build.VERSION.SDK_INT
                + " abi=" + android.os.Build.SUPPORTED_ABIS[0] + " only=" + only);
        boolean all = only.isEmpty();
        if (all || only.contains("baseline")) runGuarded("media-baseline", 0, false, 2, false);
        if (all || only.contains("perf")) runGuarded("media-lowlat-perf", AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, false, 2, false);
        if (all || only.contains("flag")) runGuarded("media-lowlat-flag", AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, true, 2, false);
        if (all || only.contains("flagbuf")) runGuarded("media-lowlat-flag-buf1x", AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, true, 1, false);
        if (all || only.contains("movie")) runGuarded("movie-lowlat-buf1x", AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, false, 1, false);
        if (all || only.contains("static")) runGuarded("static-small", 0, false, 2, true);
        if (all || only.contains("staticperf")) runGuarded("static-lowlat", AudioTrack.PERFORMANCE_MODE_LOW_LATENCY, false, 2, true);
        System.out.println("PROBE-END");
    }

    private static void runGuarded(final String name, final int perfMode, final boolean lowLatencyFlag,
                                   final int bufferMultiplier, final boolean staticMode) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                AudioClockProbe.run(name, perfMode, lowLatencyFlag, bufferMultiplier, staticMode);
            }
        }, "probe-" + name);
        t.setDaemon(true);
        t.start();
        try {
            t.join(15_000L);
        } catch (InterruptedException ignored) {
        }
        if (t.isAlive()) {
            System.out.println("SUMMARY cfg=" + name + " HANG(>15s)");
        }
    }

    private static void run(String name, int perfMode, boolean lowLatencyFlag,
                            int bufferMultiplier, boolean staticMode) {
        AudioTrack track = null;
        Thread feeder = null;
        try {
            AudioAttributes.Builder attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE);
            if (lowLatencyFlag) attrs.setFlags(AudioAttributes.FLAG_LOW_LATENCY);

            int minBuffer = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_STEREO,
                    AudioFormat.ENCODING_PCM_16BIT);
            int bufferBytes = Math.max(minBuffer * bufferMultiplier, 4 * 1024);

            AudioTrack.Builder builder = new AudioTrack.Builder()
                    .setAudioFormat(new AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build())
                    .setBufferSizeInBytes(bufferBytes)
                    .setTransferMode(staticMode ? AudioTrack.MODE_STATIC : AudioTrack.MODE_STREAM)
                    .setAudioAttributes(attrs.build());
            if (perfMode != 0) builder.setPerformanceMode(perfMode);
            track = builder.build();

            final AudioTrack t = track;
            if (staticMode) {
                byte[] pcm = tone(400);
                int written = t.write(pcm, 0, pcm.length);
                System.out.println("PROBE cfg=" + name + " staticWrite=" + written
                        + "/" + pcm.length + " bufferBytes=" + bufferBytes
                        + " minBuffer=" + minBuffer);
            } else {
                final byte[] chunk = tone(40);
                feeder = new Thread(new Runnable() {
                    public void run() {
                        try {
                            while (!Thread.currentThread().isInterrupted()) {
                                if (t.write(chunk, 0, chunk.length) <= 0) break;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                });
                feeder.setDaemon(true);
                feeder.start();
            }

            t.play();
            Thread.sleep(120);

            AudioTimestamp ts = new AudioTimestamp();
            int ok = 0;
            int total = 0;
            long leadMin = Long.MAX_VALUE;
            long leadMax = Long.MIN_VALUE;
            long firstOkAtMs = -1;
            long t0 = System.nanoTime();
            for (int i = 0; i < 60; i++) {
                boolean got = false;
                try {
                    got = t.getTimestamp(ts);
                } catch (Throwable e) {
                    System.out.println("PROBE cfg=" + name + " exception=" + e.getClass().getSimpleName());
                    break;
                }
                total++;
                long now = System.nanoTime();
                int head = t.getPlaybackHeadPosition();
                if (got) {
                    ok++;
                    if (firstOkAtMs < 0) firstOkAtMs = (now - t0) / 1_000_000L;
                    long elapsedNs = Math.max(0L, now - ts.nanoTime);
                    long sounded = ts.framePosition + elapsedNs * RATE / 1_000_000_000L;
                    long leadMs = (head - sounded) * 1000L / RATE;
                    if (leadMs < leadMin) leadMin = leadMs;
                    if (leadMs > leadMax) leadMax = leadMs;
                    if (i % 10 == 0 || i == 59) {
                        System.out.println("PROBE cfg=" + name + " i=" + i + " ok=true"
                                + " frame=" + ts.framePosition
                                + " tsAgeMs=" + (elapsedNs / 1_000_000L)
                                + " head=" + head
                                + " leadMs=" + leadMs
                                + " bufFrames=" + t.getBufferSizeInFrames()
                                + " underruns=" + t.getUnderrunCount());
                    }
                } else if (i % 10 == 0) {
                    System.out.println("PROBE cfg=" + name + " i=" + i + " ok=false head=" + head
                            + " bufFrames=" + t.getBufferSizeInFrames());
                }
                Thread.sleep(50);
            }
            System.out.println("SUMMARY cfg=" + name + " ok=" + ok + "/" + total
                    + " firstOkAtMs=" + firstOkAtMs
                    + " leadMs=" + (ok > 0 ? (leadMin + ".." + leadMax) : "n/a")
                    + " perfMode=" + (perfMode == 0 ? "none" : String.valueOf(perfMode))
                    + " lowLatencyFlag=" + lowLatencyFlag
                    + " bufferMultiplier=" + bufferMultiplier
                    + " static=" + staticMode);
        } catch (Throwable e) {
            System.out.println("SUMMARY cfg=" + name + " FATAL=" + e);
        } finally {
            if (feeder != null) feeder.interrupt();
            if (track != null) {
                try {
                    track.stop();
                } catch (Throwable ignored) {
                }
                try {
                    track.release();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    /** 生成 ms 毫秒的 440Hz 正弦，16bit 立体声。 */
    private static byte[] tone(int ms) {
        int frames = RATE * ms / 1000;
        byte[] out = new byte[frames * FRAME_BYTES];
        for (int i = 0; i < frames; i++) {
            double v = Math.sin(2 * Math.PI * 440.0 * i / RATE);
            short s = (short) (v * 8000);
            out[i * 4] = (byte) (s & 0xff);
            out[i * 4 + 1] = (byte) ((s >> 8) & 0xff);
            out[i * 4 + 2] = (byte) (s & 0xff);
            out[i * 4 + 3] = (byte) ((s >> 8) & 0xff);
        }
        return out;
    }

    private AudioClockProbe() {
    }
}
