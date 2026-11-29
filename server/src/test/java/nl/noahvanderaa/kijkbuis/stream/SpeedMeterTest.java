package nl.noahvanderaa.kijkbuis.stream;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SpeedMeterTest {

    private static final long SECOND = 1_000_000_000L;
    private static final long MICROS = 1_000_000L;

    @Test
    void needsHalfAMinuteOfReports() {
        SpeedMeter meter = new SpeedMeter();
        assertNull(meter.current(0));
        report(meter, "N/A", 0);
        assertNull(meter.current(0), "Nothing produced yet");
        for (int second = 1; second <= 30; second++) {
            report(meter, String.valueOf(second * MICROS), second * SECOND);
            assertNull(meter.current(second * SECOND), "Too short to tell at " + second + " seconds");
        }
        report(meter, String.valueOf(31 * MICROS), 31 * SECOND);
        assertEquals(1.0, meter.current(31 * SECOND), 1e-9);
    }

    @Test
    void evensOutChannelsThatSendInBursts() {
        // ffmpeg gets through every burst right away, so its progress goes up in steps
        for (int burstSeconds : new int[]{2, 4, 6, 8, 10}) {
            SpeedMeter meter = new SpeedMeter();
            for (int second = 0; second <= 180; second++) {
                long progress = (long) (second / burstSeconds) * burstSeconds;
                report(meter, String.valueOf(progress * MICROS), second * SECOND);
                Double speed = meter.current(second * SECOND);
                if (second >= 60) {
                    assertTrue(speed != null && speed > 0.96 && speed < 1.04,
                            "Bursts of " + burstSeconds + " seconds read " + speed + " at " + second + " seconds");
                }
            }
        }
    }

    @Test
    void noticesFallingBehind() {
        SpeedMeter meter = new SpeedMeter();
        for (int second = 0; second <= 60; second++) {
            report(meter, String.valueOf(second * MICROS), second * SECOND);
        }
        assertEquals(1.0, meter.current(60 * SECOND), 1e-9);

        // Transcoding at 9 tenths of real time from here on
        for (int second = 61; second <= 120; second++) {
            report(meter, String.valueOf(60 * MICROS + (second - 60) * 900_000L), second * SECOND);
            if (second == 100) {
                assertTrue(meter.current(100 * SECOND) < 0.95, "Noticed within 40 seconds");
            }
        }
        assertEquals(0.9, meter.current(120 * SECOND), 1e-9, "Only the last minute counts");
    }

    @Test
    void noticesTheChannelStoppingWithinSeconds() {
        // ffmpeg keeps reporting while it waits for the channel
        SpeedMeter meter = new SpeedMeter();
        for (int second = 0; second <= 75; second++) {
            report(meter, String.valueOf(Math.min(second, 60) * MICROS), second * SECOND);
        }
        assertTrue(meter.current(75 * SECOND) < 0.95);
    }

    @Test
    void slowsDownWhenReportsStop() {
        SpeedMeter meter = new SpeedMeter();
        for (int second = 0; second <= 60; second++) {
            report(meter, String.valueOf(second * MICROS), second * SECOND);
        }
        assertEquals(1.0, meter.current(62 * SECOND), 1e-9, "Not late yet");
        assertTrue(meter.current(75 * SECOND) < 0.95, "Standing still from when the next report was due");
        assertEquals(0.0, meter.current(300 * SECOND), 1e-9, "Gone for minutes");
    }

    @Test
    void ignoresTheClockJumpingBack() {
        SpeedMeter meter = new SpeedMeter();
        for (int second = 0; second <= 40; second++) {
            report(meter, String.valueOf((second < 20 ? 100 + second : second - 20) * MICROS), second * SECOND);
        }
        assertNull(meter.current(40 * SECOND));
    }

    /**
     * Reads a report like ffmpeg's -progress writes them, leaving out the lines that don't matter here.
     */
    private static void report(SpeedMeter meter, String outTimeUs, long at) {
        meter.read("frame=1", at);
        meter.read("out_time_us=" + outTimeUs, at);
        meter.read("out_time=00:00:01.000000", at);
        meter.read("speed=1x", at);
        meter.read("progress=continue", at);
    }

}
