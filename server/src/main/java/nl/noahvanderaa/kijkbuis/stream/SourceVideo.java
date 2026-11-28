package nl.noahvanderaa.kijkbuis.stream;

import nl.noahvanderaa.kijkbuis.config.KijkbuisConfig;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A channel's video, as ffmpeg found it. ffmpeg describes the video it makes of it in the same way, which is how a
 * stream finds out what the viewer gets.
 *
 * @param codec      the video codec as ffmpeg names it
 * @param interlaced whether the video is interlaced, as TV broadcasts often are
 * @param width      the width the picture is shown at, or 0 if unknown. Channels with non-square pixels (such as SD
 *                   channels sending 720x576 shown as 16:9) are shown wider than the width they send.
 * @param height     the height, or 0 if unknown
 * @param frameRate  the frames per second, or 0 if unknown. Interlaced video has two fields per frame.
 */
record SourceVideo(@NotNull String codec, boolean interlaced, int width, int height, double frameRate) {

    /**
     * Matches the lines in which ffmpeg describes the input's video, and later the output's, such as
     * {@code Stream #0:0[0x100]: Video: h264 (High) ([27][0][0][0] / 0x001B), yuv420p(tv, bt709, top first), 1920x1080 [SAR 1:1 DAR 16:9], 25 fps}
     */
    private static final Pattern INPUT_VIDEO = Pattern.compile("^\\s*Stream #0:\\d+\\S*: Video: (\\w+)");
    /**
     * Matches the field order of interlaced video in those lines. Progressive video says "progressive" instead, and
     * there's nothing if ffmpeg doesn't know.
     */
    private static final Pattern INTERLACED = Pattern.compile("\\b(?:top|bottom) (?:coded )?first\\b");
    /**
     * Matches the size in those lines, with the shape of the pixels if they aren't square, such as
     * {@code , 720x576 [SAR 64:45 DAR 16:9]}. It always follows a comma, unlike the codec tag (e.g. 0x001B).
     */
    private static final Pattern SIZE = Pattern.compile(", (\\d{1,5})x(\\d{1,5})(?: \\[SAR (\\d{1,9}):(\\d{1,9}))?");
    /**
     * Matches the frame rate in those lines, such as {@code , 25 fps} or {@code , 29.97 fps}, which ffmpeg leaves out
     * if it doesn't know. Thousands are written as 1k, like the time bases next to it.
     */
    private static final Pattern FRAME_RATE = Pattern.compile(", (\\d{1,6}(?:\\.\\d{1,4})?)(k?) fps\\b");

    /**
     * @param line a line of ffmpeg's log
     * @return the video the line describes, or null if the line doesn't describe the input's video
     */
    @Nullable
    static SourceVideo parse(@NotNull String line) {
        Matcher matcher = INPUT_VIDEO.matcher(line);
        if (!matcher.find()) {
            return null;
        }
        String codec = matcher.group(1);
        boolean interlaced = INTERLACED.matcher(line).find();

        Matcher fps = FRAME_RATE.matcher(line);
        double frameRate = fps.find() ? Double.parseDouble(fps.group(1)) * (fps.group(2).isEmpty() ? 1 : 1000) : 0;

        Matcher size = SIZE.matcher(line);
        if (!size.find()) {
            return new SourceVideo(codec, interlaced, 0, 0, frameRate);
        }
        int width = Integer.parseInt(size.group(1));
        int height = Integer.parseInt(size.group(2));
        if (size.group(3) != null) {
            // An unknown aspect ratio is reported as 0:1
            long sarNum = Long.parseLong(size.group(3));
            long sarDen = Long.parseLong(size.group(4));
            if (sarNum > 0 && sarDen > 0) {
                width = (int) Math.round((double) width * sarNum / sarDen);
            }
        }
        return new SourceVideo(codec, interlaced, width, height, frameRate);
    }

    /**
     * @param maxHeight the height of a 16:9 picture, such as 1080 for 1920x1080, or 0 for a picture of any size
     * @return whether the video is at most that large, by the size it's shown at. Portrait video counts as if it were
     * on its side, so 1080x1920 fits in 1080, since it takes as much to transcode as 1920x1080. Whatever its aspect
     * ratio, both its sides have to fit, so 2560x1080 doesn't fit in 1080. Video of unknown size fits.
     */
    boolean fitsIn(int maxHeight) {
        return maxHeight == 0 || (Math.min(this.width, this.height) <= maxHeight
                && Math.max(this.width, this.height) <= KijkbuisConfig.TranscodeProfile.widthOf(maxHeight));
    }

    /**
     * @return a short description for logs
     */
    @NotNull
    String describe() {
        return this.interlaced ? "interlaced " + this.codec : this.codec;
    }

}
