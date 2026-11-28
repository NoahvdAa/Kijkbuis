package nl.noahvanderaa.kijkbuis.stream;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * Measures a stream's average bitrate since it started, by what a viewer downloads: the segments of the playlists they
 * play, over how long those playlists say the segments are. ffmpeg can't tell itself, since it doesn't keep track of
 * how much it uploads.
 */
final class BitrateMeter {

    private static final String MEDIA_SEQUENCE = "#EXT-X-MEDIA-SEQUENCE:";
    private static final String SEGMENT_DURATION = "#EXTINF:";

    private final Map<String, Tally> tallies = new HashMap<>();

    /**
     * @param playlists the playlists a viewer plays, see {@link FfmpegCommand#playedPlaylists}
     */
    BitrateMeter(@NotNull Collection<String> playlists) {
        for (String playlist : playlists) {
            this.tallies.put(playlist, new Tally());
        }
    }

    /**
     * Counts the segments a playlist lists for the first time. ffmpeg only lists segments once they're uploaded, and
     * only deletes them once they're no longer listed, so they're in the stream's files.
     *
     * @param name     the playlist's name
     * @param playlist the playlist
     * @param files    the stream's files
     */
    synchronized void count(@NotNull String name, byte @NotNull [] playlist, @NotNull Map<String, byte[]> files) {
        Tally tally = this.tallies.get(name);
        if (tally == null) {
            return;
        }

        long sequence = 0;
        double duration = 0;
        for (String line : new String(playlist, StandardCharsets.UTF_8).split("\n")) {
            line = line.strip();
            if (line.startsWith(MEDIA_SEQUENCE)) {
                // The number of the first segment listed, the others are numbered on from there
                sequence = parseLong(line.substring(MEDIA_SEQUENCE.length()));
            } else if (line.startsWith(SEGMENT_DURATION)) {
                // Such as #EXTINF:2.000000, with an optional title after the comma
                String value = line.substring(SEGMENT_DURATION.length());
                int comma = value.indexOf(',');
                duration = parseDouble(comma >= 0 ? value.substring(0, comma) : value);
            } else if (!line.isEmpty() && !line.startsWith("#")) {
                // A segment, which the tags before it were about
                byte[] data = files.get(line);
                if (sequence > tally.lastSequence && duration > 0 && data != null) {
                    tally.bytes += data.length;
                    tally.seconds += duration;
                    tally.lastSequence = sequence;
                }
                sequence++;
                duration = 0;
            }
        }
    }

    /**
     * @return the average bitrate in kilobits per second, or null until every playlist listed a segment
     */
    @Nullable
    synchronized Integer averageKbps() {
        double kbps = 0;
        for (Tally tally : this.tallies.values()) {
            if (tally.seconds <= 0) {
                return null;
            }
            kbps += tally.bytes * 8 / tally.seconds / 1000;
        }
        return this.tallies.isEmpty() ? null : (int) Math.round(kbps);
    }

    private static long parseLong(@NotNull String value) {
        try {
            return Long.parseLong(value.strip());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static double parseDouble(@NotNull String value) {
        try {
            return Double.parseDouble(value.strip());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /**
     * What was counted of a playlist.
     */
    private static final class Tally {

        /**
         * The number of the last segment that was counted
         */
        long lastSequence = -1;
        long bytes = 0;
        double seconds = 0;

    }

}
