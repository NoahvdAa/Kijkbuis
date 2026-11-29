package nl.noahvanderaa.kijkbuis.stream;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * Measures how fast ffmpeg works through a channel compared to real time, from the progress it reports. ffmpeg's own
 * speed is the average since it started, which barely moves once it has been running for a while, so this goes by
 * the last minute.
 * <p>
 * A live channel can't be worked through faster than it's sent, so that's about 1x while ffmpeg keeps up. It's lower
 * when it can't, such as when transcoding takes more CPU than there is, or when the channel doesn't send fast enough.
 * <p>
 * Many channels send their video in bursts of a few seconds, such as a segment at a time, which ffmpeg gets through
 * right away before waiting for the next. Its progress goes up in steps then, so comparing where it was at two
 * moments says more about where those moments fell between steps than about its speed: with 4 second steps, 10
 * seconds can hold 8 or 12 seconds of the channel. So this fits a line through every report of the last minute, which
 * the steps go evenly around.
 */
final class SpeedMeter {

    private static final String OUT_TIME = "out_time_us=";
    private static final String PROGRESS = "progress=";
    /**
     * How far back the speed is measured. Long enough to even out bursts of up to 10 seconds to within a few percent.
     */
    private static final long WINDOW_NANOS = Duration.ofMinutes(1).toNanos();
    /**
     * How long the reports have to cover before they say anything
     */
    private static final long MIN_SPAN_NANOS = Duration.ofSeconds(30).toNanos();
    /**
     * How often ffmpeg reports, see {@link FfmpegCommand}. It does so even while it waits for the channel.
     */
    private static final long REPORT_INTERVAL_NANOS = Duration.ofSeconds(1).toNanos();
    /**
     * How late a report can be before ffmpeg counts as standing still
     */
    private static final long LATE_NANOS = 2 * REPORT_INTERVAL_NANOS;

    private final Deque<Report> reports = new ArrayDeque<>();
    private long outTimeUs = -1;

    /**
     * Reads a line of ffmpeg's progress output. Every report is a block of key=value lines, the last of which is
     * progress=continue, or progress=end once ffmpeg is done.
     *
     * @param at when the line was read, by {@link System#nanoTime()}
     */
    synchronized void read(@NotNull String line, long at) {
        if (line.startsWith(OUT_TIME)) {
            // How much of the channel ffmpeg got through, which is N/A until it produced anything
            try {
                this.outTimeUs = Long.parseLong(line.substring(OUT_TIME.length()).strip());
            } catch (NumberFormatException ex) {
                this.outTimeUs = -1;
            }
        } else if (line.startsWith(PROGRESS) && this.outTimeUs >= 0) {
            this.reports.addLast(new Report(at, this.outTimeUs));
            while (this.reports.size() > 2 && this.reports.getFirst().at() < at - WINDOW_NANOS) {
                this.reports.removeFirst();
            }
        }
    }

    /**
     * @param now the time, by {@link System#nanoTime()}
     * @return how many seconds of the channel ffmpeg got through per second over the last minute, or null until its
     * reports cover long enough to tell
     */
    @Nullable
    synchronized Double current(long now) {
        if (this.reports.isEmpty()) {
            return null;
        }
        Report last = this.reports.getLast();
        // ffmpeg reports even while it waits for the channel, so late reports mean it's stuck, or gone. It counts as
        // reporting that it stood still from when the reports were due, so the speed goes down like it does when
        // the channel stops sending.
        long end = Math.max(last.at(), now - LATE_NANOS);
        long windowStart = end - WINDOW_NANOS;
        List<Report> window = new ArrayList<>();
        for (Report report : this.reports) {
            // The last report is where ffmpeg still is, however long ago that was
            if (report.at() >= windowStart || report == last) {
                window.add(report);
            }
        }
        long missed = (end - last.at()) / REPORT_INTERVAL_NANOS;
        for (long i = Math.max(1, missed - WINDOW_NANOS / REPORT_INTERVAL_NANOS); i <= missed; i++) {
            window.add(new Report(last.at() + i * REPORT_INTERVAL_NANOS, last.outTimeUs()));
        }
        if (window.size() < 2 || end - window.getFirst().at() < MIN_SPAN_NANOS) {
            return null;
        }

        // The slope of the line that fits the reports best, by least squares, in seconds of the channel per second.
        // Times are counted from the first report, which keeps them small enough for doubles to be precise.
        Report first = window.getFirst();
        double meanTime = 0;
        double meanOut = 0;
        for (Report report : window) {
            meanTime += (report.at() - first.at()) / 1e9;
            meanOut += (report.outTimeUs() - first.outTimeUs()) / 1e6;
        }
        meanTime /= window.size();
        meanOut /= window.size();
        double covariance = 0;
        double variance = 0;
        for (Report report : window) {
            double time = (report.at() - first.at()) / 1e9 - meanTime;
            covariance += time * ((report.outTimeUs() - first.outTimeUs()) / 1e6 - meanOut);
            variance += time * time;
        }
        double speed = covariance / variance;
        // A channel whose clock jumped back says nothing about the speed
        return speed >= 0 ? speed : null;
    }

    /**
     * @param at        when ffmpeg reported, by {@link System#nanoTime()}
     * @param outTimeUs how much of the channel it got through by then, in microseconds
     */
    private record Report(long at, long outTimeUs) {
    }

}
