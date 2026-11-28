package nl.noahvanderaa.kijkbuis.stream;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class BitrateMeterTest {

    @Test
    void averagesTheSegmentsOverTheirDuration() {
        Map<String, byte[]> files = new HashMap<>();
        BitrateMeter meter = new BitrateMeter(List.of("live.m3u8"));
        assertNull(meter.averageKbps(), "Nothing to go by yet");

        // 250 kB in 2 seconds is 1000 kbps
        files.put("seg_0.m4s", new byte[250_000]);
        meter.count("live.m3u8", playlist(0, "#EXTINF:2.000000,\nseg_0.m4s"), files);
        assertEquals(1000, meter.averageKbps());

        // The same segment again, with a new one of 500 kB in 2 seconds
        files.put("seg_1.m4s", new byte[500_000]);
        meter.count("live.m3u8", playlist(0, "#EXTINF:2.000000,\nseg_0.m4s\n#EXTINF:2.000000,\nseg_1.m4s"), files);
        assertEquals(1500, meter.averageKbps(), "Every segment counts once");

        // The first segment is no longer listed, and gone
        files.remove("seg_0.m4s");
        files.put("seg_2.m4s", new byte[125_000]);
        meter.count("live.m3u8", playlist(1, "#EXTINF:2.000000,\nseg_1.m4s\n#EXTINF:4.000000,\n#EXT-X-PROGRAM-DATE-TIME:2026-11-28T15:09:12.009+0100\nseg_2.m4s"), files);
        assertEquals(875, meter.averageKbps(), "875 kB in 8 seconds");
    }

    @Test
    void addsUpThePlaylistsTheViewerPlays() {
        Map<String, byte[]> files = new HashMap<>();
        BitrateMeter meter = new BitrateMeter(List.of("stream_0.m3u8", "stream_1.m3u8"));
        files.put("seg_0_0.m4s", new byte[500_000]);
        meter.count("stream_0.m3u8", playlist(0, "#EXTINF:2.000000,\nseg_0_0.m4s"), files);
        assertNull(meter.averageKbps(), "The sound isn't known yet");

        files.put("seg_1_0.m4s", new byte[32_000]);
        meter.count("stream_1.m3u8", playlist(0, "#EXTINF:2.000000,\nseg_1_0.m4s"), files);
        assertEquals(2128, meter.averageKbps());

        files.put("seg_2_0.m4s", new byte[1_000_000]);
        meter.count("stream_2.m3u8", playlist(0, "#EXTINF:2.000000,\nseg_2_0.m4s"), files);
        assertEquals(2128, meter.averageKbps(), "Another audio track, which the viewer doesn't download");
    }

    private static byte[] playlist(int mediaSequence, String segments) {
        return ("#EXTM3U\n#EXT-X-VERSION:7\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:" + mediaSequence
                + "\n#EXT-X-MAP:URI=\"init.mp4\"\n" + segments + "\n").getBytes(StandardCharsets.UTF_8);
    }

}
