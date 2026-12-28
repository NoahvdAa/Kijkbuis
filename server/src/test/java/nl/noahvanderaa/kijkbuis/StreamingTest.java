package nl.noahvanderaa.kijkbuis;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import nl.noahvanderaa.kijkbuis.stream.Stream;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static nl.noahvanderaa.kijkbuis.TestServer.json;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Streams generated samples through a real ffmpeg. Skipped when ffmpeg isn't installed.
 */
class StreamingTest {

    private static final int SAMPLE_SECONDS = 12;
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @TempDir
    static Path tempDir;
    private static MockPlaylistServer upstream;
    private static TestServer server;
    private static String viewer;
    private static String otherViewer;
    private static String transcoder;
    private static String admin;
    private static final Map<String, String> channelIds = new HashMap<>();

    @BeforeAll
    static void startServers() throws Exception {
        assumeTrue(succeeds("ffmpeg", "-version"), "ffmpeg is not installed");
        assumeTrue(succeeds("ffprobe", "-version"), "ffprobe is not installed");
        upstream = new MockPlaylistServer();

        // H.264 with AC-3 audio, which browsers can't play so Kijkbuis always converts it
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/live.ts", "testsrc2=size=320x240:rate=25", "-c:v", "libx264", "-preset", "ultrafast", "-g", "25", "-pix_fmt", "yuv420p", "-c:a", "ac3");
        // MPEG-2 video, which browsers can't play at all. Served twice, so one channel is only watched by one test
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/mpeg2.ts", "testsrc2=size=320x240:rate=25", "-c:v", "mpeg2video", "-c:a", "mp2");
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/mpeg2-unwatched.ts", "testsrc2=size=320x240:rate=25", "-c:v", "mpeg2video", "-c:a", "mp2");
        // Interlaced PAL in 16:9 with non-square pixels, like many SD channels
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/anamorphic.ts", "testsrc2=size=720x576:rate=25", "-vf", "setsar=64/45", "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p", "-flags", "+ildct+ilme", "-x264-params", "interlaced=1:tff=1", "-c:a", "mp2");
        // Larger than the size limit for transcoding, which the anamorphic channel is exactly at
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/large.ts", "testsrc2=size=1280x720:rate=25", "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p", "-c:a", "mp2");
        // Portrait, like a phone held upright
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/portrait.ts", "testsrc2=size=240x320:rate=25", "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p", "-c:a", "mp2");

        // Dutch, and English with audio description
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/two-audio.ts", "testsrc2=size=320x240:rate=25", 2, "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p", "-c:a", "mp2", "-metadata:s:a:0", "language=dut", "-metadata:s:a:1", "language=eng", "-disposition:a:1", "visual_impaired");
        // Changes from three audio tracks to two in one test
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/changing-audio.ts", "testsrc2=size=320x240:rate=25", 3, "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p", "-c:a", "mp2");

        // The picture starts 1.5 seconds after the sound, like when ffmpeg joins a channel between keyframes: passed
        // through video can only start at the next one. With one audio track and with two.
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/late-video.ts", "testsrc2=size=320x240:rate=25", "-vf", "setpts=PTS+1.5/TB",
                "-c:v", "libx264", "-preset", "ultrafast", "-g", "25", "-pix_fmt", "yuv420p", "-fps_mode", "passthrough", "-c:a", "mp2");
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/late-video-two-audio.ts", "testsrc2=size=320x240:rate=25", 2, "-vf", "setpts=PTS+1.5/TB",
                "-c:v", "libx264", "-preset", "ultrafast", "-g", "25", "-pix_fmt", "yuv420p", "-fps_mode", "passthrough", "-c:a", "mp2");

        // No sound at all
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/silent.ts", "testsrc2=size=320x240:rate=25", 0, "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p");
        // No video, like a radio channel, with one audio track and with two
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/radio.ts", null, "-c:a", "mp2");
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/two-audio-radio.ts", null, 2, "-c:a", "mp2", "-metadata:s:a:0", "language=dut", "-metadata:s:a:1", "language=eng");

        upstream.serve("/channels.m3u", 200, """
                #EXTM3U
                #EXTINF:-1,Live
                %s
                #EXTINF:-1,MPEG-2
                %s
                #EXTINF:-1,Unwatched MPEG-2
                %s
                #EXTINF:-1,Anamorphic
                %s
                #EXTINF:-1,Large
                %s
                #EXTINF:-1,Portrait
                %s
                #EXTINF:-1,Broken
                %s
                #EXTINF:-1,Two audio tracks
                %s
                #EXTINF:-1,Changing audio
                %s
                #EXTINF:-1,Late video
                %s
                #EXTINF:-1,Late video with two audio tracks
                %s
                #EXTINF:-1,Silent
                %s
                #EXTINF:-1,Radio
                %s
                #EXTINF:-1,Two audio tracks radio
                %s
                #EXTINF:-1,Local file
                file:///etc/hosts
                """.formatted(upstream.url("/live.ts"), upstream.url("/mpeg2.ts"), upstream.url("/mpeg2-unwatched.ts"),
                upstream.url("/anamorphic.ts"), upstream.url("/large.ts"), upstream.url("/portrait.ts"), upstream.url("/missing.ts"), upstream.url("/two-audio.ts"), upstream.url("/changing-audio.ts"),
                upstream.url("/late-video.ts"), upstream.url("/late-video-two-audio.ts"), upstream.url("/silent.ts"), upstream.url("/radio.ts"), upstream.url("/two-audio-radio.ts")));

        server = TestServer.start(tempDir, """
                [streaming]
                idle-timeout-seconds = 2

                [transcoding]
                preset = "ultrafast"
                max-source-height = 576

                [[transcoding.profiles]]
                id = "low"
                name = "Low"
                height = 180
                bitrate-kbps = 300

                [[transcoding.profiles]]
                id = "high"
                name = "High"
                height = 720
                bitrate-kbps = 2000
                """);
        admin = server.login("admin-1", "admin", List.of("admins"));
        viewer = server.login("viewer-1", "viewer", List.of());
        otherViewer = server.login("viewer-2", "other", List.of());
        transcoder = server.login("transcoder-1", "transcoder", List.of("transcoders"));

        JsonObject body = new JsonObject();
        body.addProperty("name", "Test channels");
        body.addProperty("url", upstream.url("/channels.m3u"));
        assertEquals(201, server.send("POST", "/api/playlists", admin, body.toString()).statusCode());
        for (JsonElement channel : json(server.get("/api/channels", viewer)).getAsJsonArray()) {
            channelIds.put(channel.getAsJsonObject().get("name").getAsString(), channel.getAsJsonObject().get("id").getAsString());
        }
    }

    @AfterAll
    static void stopServers() {
        if (server != null) {
            server.close();
        }
        if (upstream != null) {
            upstream.close();
        }
    }

    @Test
    void streamsChannelAsFragmentedMp4WithAacAudio() throws Exception {
        JsonObject stream = startStream(viewer, "Live", null, null);
        assertEquals(channelIds.get("Live"), stream.get("channelId").getAsString());
        assertEquals("auto", stream.get("quality").getAsString());
        assertFalse(stream.get("transcoding").getAsBoolean());
        assertEquals("h264", stream.get("sourceVideoCodec").getAsString());
        assertFalse(stream.get("sourceInterlaced").getAsBoolean());

        HttpResponse<String> playlist = server.get(stream.get("playlistUrl").getAsString(), viewer);
        assertEquals(200, playlist.statusCode());
        assertEquals("application/vnd.apple.mpegurl", playlist.headers().firstValue("content-type").orElseThrow());
        assertTrue(playlist.body().contains("#EXT-X-MAP:URI=\"init.mp4\""), playlist.body());

        assertEquals(List.of("h264,320,240,1:1", "aac"), probe(viewer, stream), "Video should be copied, AC-3 audio converted to AAC");
        stopStream(viewer, stream);
    }

    @Test
    void givesEveryAudioTrackAPlaylistOfItsOwn() throws Exception {
        // The first time, Kijkbuis doesn't know the channel has two tracks yet, and starts again once ffmpeg says so
        for (int attempt = 0; attempt < 2; attempt++) {
            JsonObject stream = startStream(viewer, "Two audio tracks", null, null);
            assertEquals(JsonParser.parseString("""
                    [{"language": "dut", "audioDescription": false}, {"language": "eng", "audioDescription": true}]
                    """), stream.get("audioTracks"));

            String playlistUrl = stream.get("playlistUrl").getAsString();
            String master = server.get(playlistUrl, viewer).body();
            assertEquals(2, master.lines().filter((line) -> line.startsWith("#EXT-X-MEDIA:TYPE=AUDIO")).count(), master);
            assertTrue(master.contains("LANGUAGE=\"dut\""), master);
            assertTrue(master.contains("AUDIO=\"group_audio\""), master);

            String streamPath = playlistUrl.substring(0, playlistUrl.lastIndexOf('/') + 1);
            assertEquals(List.of("h264,320,240,1:1"), probe(viewer, streamPath + "stream_0.m3u8"), "The video's playlist has no audio");
            assertEquals(List.of("aac"), probe(viewer, streamPath + "stream_1.m3u8"));
            assertEquals(List.of("aac"), probe(viewer, streamPath + "stream_2.m3u8"));
            assertEquals("no-cache", server.get(streamPath + "stream_1.m3u8", viewer).headers().firstValue("cache-control").orElseThrow(),
                    "The renditions' playlists change every segment");
            for (int rendition = 0; rendition <= 2; rendition++) {
                String playlist = server.get(streamPath + "stream_" + rendition + ".m3u8", viewer).body();
                assertTrue(playlist.contains("#EXT-X-PROGRAM-DATE-TIME:"), "Players line the playlists up by time: " + playlist);
            }
            stopStream(viewer, stream);
        }
    }

    @Test
    void startsAgainWhenAChannelsAudioTracksChange() throws Exception {
        JsonObject first = startStream(viewer, "Changing audio", null, null);
        assertEquals(3, first.getAsJsonArray("audioTracks").size());
        stopStream(viewer, first);

        // ffmpeg is told to use three tracks, and stops when it finds two
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/changing-audio.ts", "testsrc2=size=320x240:rate=25", 2, "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p", "-c:a", "mp2");
        JsonObject second = startStream(viewer, "Changing audio", null, null);
        assertEquals(2, second.getAsJsonArray("audioTracks").size());
        String master = server.get(second.get("playlistUrl").getAsString(), viewer).body();
        assertEquals(2, master.lines().filter((line) -> line.startsWith("#EXT-X-MEDIA:TYPE=AUDIO")).count(), master);
        stopStream(viewer, second);
    }

    @Test
    void keepsVideoThatStartsAfterTheSoundInSync() throws Exception {
        JsonObject stream = startStream(viewer, "Late video", null, null);
        assertFalse(stream.get("transcoding").getAsBoolean(), "Transcoding fills the gap with the first picture");
        Map<String, Double> starts = startTimes(viewer, stream.get("playlistUrl").getAsString());
        assertEquals(1.5, starts.get("video") - starts.get("audio"), 0.1, "The video should start when it does on the channel");
        stopStream(viewer, stream);

        // Every playlist starts counting from its own first frame, unless told otherwise
        JsonObject twoAudio = startStream(viewer, "Late video with two audio tracks", null, null);
        assertEquals(2, twoAudio.getAsJsonArray("audioTracks").size());
        String playlistUrl = twoAudio.get("playlistUrl").getAsString();
        String streamPath = playlistUrl.substring(0, playlistUrl.lastIndexOf('/') + 1);
        double video = startTimes(viewer, streamPath + "stream_0.m3u8").get("video");
        for (int rendition = 1; rendition <= 2; rendition++) {
            assertEquals(1.5, video - startTimes(viewer, streamPath + "stream_" + rendition + ".m3u8").get("audio"), 0.1,
                    "The video should start when it does on the channel");
        }
        stopStream(viewer, twoAudio);
    }

    @Test
    void leavesTheVideoOutForAudioOnly() throws Exception {
        // Nothing is transcoded for it, so it doesn't take the transcode privilege
        JsonObject stream = startStream(viewer, "Live", "audio", null);
        assertEquals("audio", stream.get("quality").getAsString());
        assertFalse(stream.get("transcoding").getAsBoolean());
        assertEquals("h264", stream.get("sourceVideoCodec").getAsString(), "The channel still has video");
        assertTrue(stream.get("sourceHasAudio").getAsBoolean());
        assertEquals(128, stream.get("audioBitrateKbps").getAsInt());
        assertEquals(0, stream.getAsJsonArray("audioTracks").size());
        assertEquals(List.of("aac"), probe(viewer, stream));
        stopStream(viewer, stream);

        // Video the browser can't play doesn't need transcoding if it's left out
        JsonObject mpeg2 = startStream(viewer, "MPEG-2", "audio", null);
        assertEquals("audio", mpeg2.get("quality").getAsString());
        assertEquals(List.of("aac"), probe(viewer, mpeg2));
        stopStream(viewer, mpeg2);
    }

    @Test
    void audioOnlyKeepsEveryAudioTrack() throws Exception {
        // Whether or not Kijkbuis knows the channel has two tracks yet
        for (int attempt = 0; attempt < 2; attempt++) {
            JsonObject stream = startStream(viewer, "Two audio tracks", "audio", null);
            assertEquals("audio", stream.get("quality").getAsString());
            assertEquals(JsonParser.parseString("""
                    [{"language": "dut", "audioDescription": false}, {"language": "eng", "audioDescription": true}]
                    """), stream.get("audioTracks"));
            assertAudioOnlyMaster(stream);
            stopStream(viewer, stream);
        }
    }

    @Test
    void channelsWithoutSoundPlayWithTheirVideo() throws Exception {
        // The first time, Kijkbuis doesn't know the channel has no sound yet, and starts again once ffmpeg says so
        for (int attempt = 0; attempt < 2; attempt++) {
            JsonObject stream = startStream(viewer, "Silent", "audio", null);
            assertEquals("auto", stream.get("quality").getAsString(), "There's nothing to play without the video");
            assertFalse(stream.get("sourceHasAudio").getAsBoolean());
            assertEquals(List.of("h264,320,240,1:1"), probe(viewer, stream));
            stopStream(viewer, stream);
        }

        JsonObject auto = startStream(viewer, "Silent", null, null);
        assertFalse(auto.get("sourceHasAudio").getAsBoolean());
        assertEquals(List.of("h264,320,240,1:1"), probe(viewer, auto));
        stopStream(viewer, auto);
    }

    @Test
    void playsChannelsWithoutVideo() throws Exception {
        for (String quality : new String[]{null, "audio", "low"}) {
            JsonObject stream = startStream(transcoder, "Radio", quality, null);
            // Audio only is what it is, rather than something that was picked
            assertEquals("audio".equals(quality) ? "audio" : "auto", stream.get("quality").getAsString());
            assertFalse(stream.get("transcoding").getAsBoolean(), "There's nothing to transcode");
            assertTrue(stream.get("sourceVideoCodec").isJsonNull());
            assertTrue(stream.get("sourceHasAudio").getAsBoolean());
            assertEquals(List.of("aac"), probe(transcoder, stream));
            stopStream(transcoder, stream);
        }
    }

    @Test
    void channelsWithoutVideoKeepEveryAudioTrack() throws Exception {
        for (int attempt = 0; attempt < 2; attempt++) {
            JsonObject stream = startStream(viewer, "Two audio tracks radio", null, null);
            assertEquals("auto", stream.get("quality").getAsString());
            assertEquals(2, stream.getAsJsonArray("audioTracks").size());
            assertAudioOnlyMaster(stream);
            stopStream(viewer, stream);
        }
    }

    @Test
    void transcodesCodecsTheBrowserCannotPlay() throws Exception {
        // Kijkbuis doesn't know this channel's codec yet, so it starts passing the video through, and has to restart
        // ffmpeg once it sees the channel is MPEG-2
        JsonObject stream = startStream(transcoder, "Unwatched MPEG-2", null, null);
        assertTrue(stream.get("transcoding").getAsBoolean());
        assertEquals("mpeg2video", stream.get("sourceVideoCodec").getAsString());
        assertEquals("h264,320,240,1:1", probe(transcoder, stream).getFirst());
        stopStream(transcoder, stream);

        // Now Kijkbuis knows the channel's codec, so it transcodes right away
        JsonObject again = startStream(transcoder, "Unwatched MPEG-2", null, null);
        assertTrue(again.get("transcoding").getAsBoolean());
        assertEquals("h264,320,240,1:1", probe(transcoder, again).getFirst());
        stopStream(transcoder, again);
    }

    @Test
    void usersWithoutTranscodePrivilegeCannotWatchUnplayableCodecs() throws Exception {
        HttpResponse<String> response = server.send("POST", "/api/streams", viewer, startJson("MPEG-2", null, null));
        assertEquals(422, response.statusCode(), response.body());
        assertTrue(json(response).getAsJsonObject().get("error").getAsString().contains("mpeg2video"));
    }

    @Test
    void passesThroughCodecsTheBrowserSaysItCanPlay() throws Exception {
        JsonObject stream = startStream(transcoder, "Live", null, List.of("hvc1", "avc1"));
        assertFalse(stream.get("transcoding").getAsBoolean());
        stopStream(transcoder, stream);
    }

    @Test
    void transcodesToPickedQualityWithSquarePixels() throws Exception {
        JsonObject stream = startStream(transcoder, "Anamorphic", "low", null);
        assertEquals("low", stream.get("quality").getAsString());
        assertTrue(stream.get("transcoding").getAsBoolean());
        // 720x576 shown as 16:9 becomes 320x180 with square pixels, deinterlaced
        assertEquals("h264,320,180,1:1", probe(transcoder, stream).getFirst());
        assertEquals(1024, stream.get("sourceWidth").getAsInt(), "The size it's shown at, not the size it's sent at");
        assertEquals(576, stream.get("sourceHeight").getAsInt());
        assertFalse(stream.get("tooLargeToTranscode").getAsBoolean(), "It's exactly the size limit");
        stopStream(transcoder, stream);
    }

    @Test
    void transcodesPortraitChannelsToAsManyPixelsAsLandscapeOnes() throws Exception {
        JsonObject stream = startStream(transcoder, "Portrait", "low", null);
        assertEquals("low", stream.get("quality").getAsString());
        // The profile's 320x180 box on its side, which would otherwise make it 136x180
        assertEquals("h264,180,240,1:1", probe(transcoder, stream).getFirst());
        stopStream(transcoder, stream);
    }

    @Test
    void neverTranscodesChannelsOverTheSizeLimit() throws Exception {
        // The first time, Kijkbuis doesn't know the channel's size yet. It starts transcoding, and starts again
        // once ffmpeg says how large the channel is.
        for (int attempt = 0; attempt < 2; attempt++) {
            JsonObject stream = startStream(transcoder, "Large", "low", null);
            assertEquals("auto", stream.get("quality").getAsString(), "It plays at its own quality, whatever was picked");
            assertFalse(stream.get("transcoding").getAsBoolean());
            assertTrue(stream.get("tooLargeToTranscode").getAsBoolean());
            assertEquals("h264,1280,720,1:1", probe(transcoder, stream).getFirst());
            stopStream(transcoder, stream);
        }

        // A browser that can't play its codec would need it transcoded
        HttpResponse<String> response = server.send("POST", "/api/streams", transcoder, startJson("Large", null, List.of("hevc")));
        assertEquals(422, response.statusCode(), response.body());
        assertTrue(json(response).getAsJsonObject().get("error").getAsString().contains("too large to transcode"), response.body());

        // That's only decided once ffmpeg has looked at the channel, since it can be another size every time
        upstream.serveSample(tempDir, SAMPLE_SECONDS, "/large.ts", "testsrc2=size=320x240:rate=25", "-c:v", "libx264", "-preset", "ultrafast", "-g", "25",
                "-pix_fmt", "yuv420p", "-c:a", "mp2");
        JsonObject smaller = startStream(transcoder, "Large", null, List.of("hevc"));
        assertTrue(smaller.get("transcoding").getAsBoolean());
        assertFalse(smaller.get("tooLargeToTranscode").getAsBoolean());
        stopStream(transcoder, smaller);

        JsonObject picked = startStream(transcoder, "Large", "low", null);
        assertEquals("low", picked.get("quality").getAsString());
        // 4:3, so it's narrower than the profile's box
        assertEquals("h264,240,180,1:1", probe(transcoder, picked).getFirst());
        stopStream(transcoder, picked);
    }

    @Test
    void deinterlacesInterlacedChannelsForUsersWhoMayTranscode() throws Exception {
        // Browsers can play interlaced H.264, if not nicely, so users who may not transcode still get to watch it
        JsonObject passthrough = startStream(viewer, "Anamorphic", null, null);
        assertFalse(passthrough.get("transcoding").getAsBoolean());
        assertTrue(passthrough.get("sourceInterlaced").getAsBoolean());
        stopStream(viewer, passthrough);

        // Users who may transcode get it deinterlaced, with a frame for every field
        JsonObject deinterlaced = startStream(transcoder, "Anamorphic", null, null);
        assertTrue(deinterlaced.get("transcoding").getAsBoolean());
        assertEquals("50/1", frameRate(transcoder, deinterlaced));
        stopStream(transcoder, deinterlaced);

        // Progressive channels keep their frame rate when transcoded
        JsonObject progressive = startStream(transcoder, "Live", "high", null);
        assertFalse(progressive.get("sourceInterlaced").getAsBoolean());
        assertEquals("25/1", frameRate(transcoder, progressive));
        stopStream(transcoder, progressive);
    }

    @Test
    void doesNotUpscale() throws Exception {
        JsonObject stream = startStream(transcoder, "Live", "high", null);
        assertEquals("h264,320,240,1:1", probe(transcoder, stream).getFirst());
        stopStream(transcoder, stream);
    }

    @Test
    void onlyUsersWithTranscodePrivilegeCanPickQuality() throws Exception {
        HttpResponse<String> response = server.send("POST", "/api/streams", viewer, startJson("Live", "low", null));
        assertEquals(403, response.statusCode(), response.body());

        JsonArray profiles = json(server.get("/api/profiles", viewer)).getAsJsonArray();
        assertEquals(2, profiles.size());
        assertEquals("low", profiles.get(0).getAsJsonObject().get("id").getAsString());
        assertEquals(180, profiles.get(0).getAsJsonObject().get("height").getAsInt());
        assertEquals(320, profiles.get(0).getAsJsonObject().get("width").getAsInt());
        assertEquals(300, profiles.get(0).getAsJsonObject().get("bitrateKbps").getAsInt());
    }

    @Test
    void playbackUrlsWorkWithoutSessionButOnlyOwnersCanStop() throws Exception {
        JsonObject stream = startStream(viewer, "Live", null, null);
        String id = stream.get("id").getAsString();
        String playlistUrl = stream.get("playlistUrl").getAsString();
        assertTrue(playlistUrl.startsWith("/live/"), playlistUrl);

        // The token in the URL is all a player needs, so players that can't send cookies (VLC, Chromecast) work too
        assertEquals(200, server.get(playlistUrl, null).statusCode());
        assertEquals(404, server.get("/live/made-up-token/" + Stream.PLAYLIST, null).statusCode());
        assertEquals(404, server.send("DELETE", "/api/streams/" + id, otherViewer, null).statusCode());

        // Segments are already compressed video, so they aren't gzipped
        HttpResponse<byte[]> uncompressed = HTTP.send(HttpRequest.newBuilder(URI.create(server.baseUrl() + playlistUrl))
                .header("Accept-Encoding", "gzip").build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, uncompressed.statusCode());
        assertTrue(uncompressed.headers().firstValue("content-encoding").isEmpty());

        stopStream(viewer, stream);
        assertEquals(404, server.get(playlistUrl, null).statusCode());
    }

    @Test
    void adminsSeeAndStopEveryonesStreams() throws Exception {
        JsonObject stream = startStream(viewer, "Live", null, null);
        String id = stream.get("id").getAsString();
        assertEquals(403, server.get("/api/streams", viewer).statusCode());

        JsonObject listed = null;
        for (JsonElement element : json(server.get("/api/streams", admin)).getAsJsonArray()) {
            if (element.getAsJsonObject().get("id").getAsString().equals(id)) {
                listed = element.getAsJsonObject();
            }
        }
        assertNotNull(listed);
        assertEquals("viewer", listed.getAsJsonObject("user").get("username").getAsString());
        assertEquals("Live", listed.get("channelName").getAsString());
        assertTrue(listed.has("startedAt"));

        assertEquals(404, server.send("DELETE", "/api/streams/" + id, otherViewer, null).statusCode(), "Only admins can stop other people's streams");
        assertEquals(204, server.send("DELETE", "/api/streams/" + id, admin, null).statusCode());
        // The player is told an admin stopped it, so it doesn't start a new stream like it would after a hiccup
        HttpResponse<String> kicked = server.get(stream.get("playlistUrl").getAsString(), viewer);
        assertEquals(410, kicked.statusCode());
        assertEquals("An admin stopped this stream", json(kicked).getAsJsonObject().get("error").getAsString());
    }

    @Test
    void adminsSeeHowMuchMemoryStreamsTake() throws Exception {
        JsonObject stream = startStream(viewer, "Live", null, null);

        JsonObject memory = listedForAdmin(stream).getAsJsonObject("memory");
        // At least the playlist, the init file and a segment
        assertTrue(memory.get("files").getAsInt() >= 3, memory.toString());
        assertTrue(memory.get("bytes").getAsLong() > 0, memory.toString());
        stopStream(viewer, stream);
    }

    @Test
    void adminsSeeWhatTheViewerGets() throws Exception {
        // Passed through, so it's what the channel sends
        JsonObject passthrough = listedForAdmin(startStream(viewer, "Live", null, null));
        assertEquals("h264", passthrough.get("outputVideoCodec").getAsString());
        assertEquals(320, passthrough.get("outputWidth").getAsInt());
        assertEquals(240, passthrough.get("outputHeight").getAsInt());
        assertEquals(25, passthrough.get("sourceFrameRate").getAsDouble());
        assertEquals(25, passthrough.get("outputFrameRate").getAsDouble());
        assertTrue(passthrough.get("averageBitrateKbps").getAsInt() > 0, passthrough.toString());
        // Only known once ffmpeg has reported its progress for half a minute, which is longer than the sample lasts
        assertTrue(passthrough.has("ffmpegSpeed"), passthrough.toString());
        stopStream(viewer, passthrough);

        // Interlaced 720x576 shown as 16:9, deinterlaced to a frame per field and scaled down
        JsonObject transcoded = listedForAdmin(startStream(transcoder, "Anamorphic", "low", null));
        assertEquals("h264", transcoded.get("outputVideoCodec").getAsString());
        assertEquals(1024, transcoded.get("sourceWidth").getAsInt());
        assertEquals(320, transcoded.get("outputWidth").getAsInt());
        assertEquals(180, transcoded.get("outputHeight").getAsInt());
        assertEquals(25, transcoded.get("sourceFrameRate").getAsDouble());
        assertEquals(50, transcoded.get("outputFrameRate").getAsDouble());
        assertTrue(transcoded.get("averageBitrateKbps").getAsInt() > 0, transcoded.toString());
        stopStream(transcoder, transcoded);

        // Only the sound, which is all there is to download
        JsonObject audioOnly = listedForAdmin(startStream(viewer, "Live", "audio", null));
        assertTrue(audioOnly.get("outputVideoCodec").isJsonNull(), audioOnly.toString());
        int audioKbps = audioOnly.get("averageBitrateKbps").getAsInt();
        assertTrue(audioKbps > 64 && audioKbps < 256, audioOnly.toString());
        stopStream(viewer, audioOnly);

        // With a playlist per audio track, it's the video and the track that plays by default
        JsonObject twoAudio = listedForAdmin(startStream(viewer, "Two audio tracks", null, null));
        assertEquals(2, twoAudio.getAsJsonArray("audioTracks").size());
        assertEquals(320, twoAudio.get("outputWidth").getAsInt());
        assertTrue(twoAudio.get("averageBitrateKbps").getAsInt() > audioKbps, twoAudio.toString());
        stopStream(viewer, twoAudio);
    }

    @Test
    void loggingOutStopsThatSessionsStreams() throws Exception {
        String phone = server.login("viewer-4", "twice", List.of());
        String laptop = server.login("viewer-4", "twice", List.of());
        JsonObject onPhone = startStream(phone, "Live", null, null);
        JsonObject onLaptop = startStream(laptop, "Live", null, null);

        // Playback URLs work without a session, so logging out alone wouldn't stop the stream
        assertEquals(204, server.send("POST", "/api/auth/logout", phone, null).statusCode());
        assertEquals(404, server.get(onPhone.get("playlistUrl").getAsString(), null).statusCode());
        // The same user keeps watching on their other device
        assertEquals(200, server.get(onLaptop.get("playlistUrl").getAsString(), null).statusCode());
        stopStream(laptop, onLaptop);
    }

    @Test
    void signingOutAnotherSessionStopsItsStreams() throws Exception {
        String phone = server.login("viewer-5", "loser", List.of());
        String laptop = server.login("viewer-5", "loser", List.of());
        JsonObject onPhone = startStream(phone, "Live", null, null);
        assertEquals(200, server.get(onPhone.get("playlistUrl").getAsString(), null).statusCode());

        // Playback URLs work without a session, so signing out alone wouldn't stop the stream
        assertEquals(204, server.send("DELETE", "/api/me/sessions/" + currentSessionId(phone), laptop, null).statusCode());
        assertEquals(404, server.get(onPhone.get("playlistUrl").getAsString(), null).statusCode());
    }

    @Test
    void signingOutEverywhereElseStopsTheOtherSessionsStreams() throws Exception {
        String phone = server.login("viewer-7", "quitter", List.of());
        String laptop = server.login("viewer-7", "quitter", List.of());
        JsonObject onPhone = startStream(phone, "Live", null, null);
        assertEquals(200, server.get(onPhone.get("playlistUrl").getAsString(), null).statusCode());

        assertEquals(204, server.send("DELETE", "/api/me/sessions", laptop, null).statusCode());
        assertEquals(404, server.get(onPhone.get("playlistUrl").getAsString(), null).statusCode());
    }

    @Test
    void revokingAnApiKeyStopsItsStreams() throws Exception {
        String session = server.login("viewer-8", "scripter", List.of());
        JsonObject key = json(server.send("POST", "/api/me/api-keys", session, "{\"name\": \"Player\"}")).getAsJsonObject();
        Map<String, String> headers = Map.of("Authorization", "Bearer " + key.get("token").getAsString());
        HttpResponse<String> response = server.send("POST", "/api/streams", null, startJson("Live", null, null), headers);
        assertEquals(201, response.statusCode(), response.body());
        String playlistUrl = json(response).getAsJsonObject().get("playlistUrl").getAsString();
        assertEquals(200, server.get(playlistUrl, null).statusCode());

        // Playback URLs work without a key, so revoking it alone wouldn't stop the stream
        assertEquals(204, server.send("DELETE", "/api/me/api-keys/" + key.get("id").getAsString(), session, null).statusCode());
        assertEquals(404, server.get(playlistUrl, null).statusCode());
    }

    @Test
    void watchingCountsAsUsingTheSession() throws Exception {
        String session = server.login("viewer-6", "watcher", List.of());
        JsonObject stream = startStream(session, "Live", null, null);
        String sessionId = currentSessionId(session);
        Instant before = Instant.now();
        Thread.sleep(10L);

        assertEquals(200, server.get(stream.get("playlistUrl").getAsString(), null).statusCode());
        Instant lastSeenAt = server.app().sessionManager().listOf(UUID.fromString(json(server.get("/api/me", session)).getAsJsonObject().get("id").getAsString())).stream()
                .filter((listed) -> listed.id().equals(sessionId))
                .findFirst().orElseThrow().lastSeenAt();
        assertTrue(lastSeenAt.isAfter(before), lastSeenAt + " should be after " + before);
        stopStream(session, stream);
    }

    @Test
    void signingSomeoneOutStopsTheirStreams() throws Exception {
        String leaver = server.login("viewer-3", "leaver", List.of());
        JsonObject stream = startStream(leaver, "Live", null, null);
        String userId = json(server.get("/api/me", leaver)).getAsJsonObject().get("id").getAsString();

        // Playback URLs work without a session, so signing out alone wouldn't stop the stream
        assertEquals(204, server.send("DELETE", "/api/users/" + userId + "/sessions", admin, null).statusCode());
        assertEquals(410, server.get(stream.get("playlistUrl").getAsString(), null).statusCode());
    }

    @Test
    void stoppingAStreamStopsFfmpeg() throws Exception {
        JsonObject started = startStream(viewer, "Live", null, null);
        Stream stream = server.app().streamManager().find(UUID.fromString(started.get("id").getAsString()));
        assertNotNull(stream);
        assertTrue(stream.isFfmpegRunning());

        stopStream(viewer, started);
        assertEquals(404, server.get(started.get("playlistUrl").getAsString(), viewer).statusCode());
        awaitTrue(() -> !stream.isFfmpegRunning(), "ffmpeg should stop with the stream");
    }

    @Test
    void idleStreamsAreStopped() throws Exception {
        JsonObject started = startStream(viewer, "Live", null, null);
        UUID id = UUID.fromString(started.get("id").getAsString());
        Stream stream = server.app().streamManager().find(id);
        assertNotNull(stream);

        // Nothing requests the stream, so it should be stopped after the 2 second idle timeout
        awaitTrue(() -> server.app().streamManager().find(id) == null, "Idle stream should be stopped");
        awaitTrue(() -> !stream.isFfmpegRunning(), "ffmpeg should stop with the stream");
    }

    @Test
    void reportsChannelsThatCannotBeStarted() throws Exception {
        HttpResponse<String> broken = server.send("POST", "/api/streams", viewer, startJson("Broken", null, null));
        assertEquals(502, broken.statusCode(), broken.body());
        assertEquals("The channel could not be started", json(broken).getAsJsonObject().get("error").getAsString());

        HttpResponse<String> localFile = server.send("POST", "/api/streams", viewer, startJson("Local file", null, null));
        assertEquals(502, localFile.statusCode(), localFile.body());
        assertEquals("This channel's stream URL is not supported", json(localFile).getAsJsonObject().get("error").getAsString());
    }

    @Test
    void rejectsInvalidRequests() throws Exception {
        assertEquals(404, server.send("POST", "/api/streams", viewer, "{\"channelId\": \"" + UUID.randomUUID() + "\"}").statusCode());
        assertEquals(400, server.send("POST", "/api/streams", viewer, "{}").statusCode());
        assertEquals(400, server.send("POST", "/api/streams", viewer, "{\"channelId\": 5}").statusCode());
        assertEquals(400, server.send("POST", "/api/streams", transcoder, startJson("Live", "ultra", null)).statusCode());
        assertEquals(400, server.send("POST", "/api/streams", viewer, "{\"channelId\": \"" + channelIds.get("Live") + "\", \"videoCodecs\": \"h264\"}").statusCode());
        assertEquals(401, server.send("POST", "/api/streams", null, startJson("Live", null, null)).statusCode());
        assertEquals(404, server.send("DELETE", "/api/streams/" + UUID.randomUUID(), viewer, null).statusCode());
    }

    /**
     * Checks the playlists of a stream without video that has a Dutch and an English audio track.
     */
    private static void assertAudioOnlyMaster(@NotNull JsonObject stream) throws Exception {
        String playlistUrl = stream.get("playlistUrl").getAsString();
        String master = server.get(playlistUrl, viewer).body();
        assertEquals(2, master.lines().filter((line) -> line.startsWith("#EXT-X-MEDIA:TYPE=AUDIO")).count(), master);
        assertTrue(master.contains("LANGUAGE=\"dut\""), master);
        assertTrue(master.contains("LANGUAGE=\"eng\""), master);
        // ffmpeg would list each track as a stream, which players take for qualities to switch between by themselves
        assertEquals(1, master.lines().filter((line) -> line.startsWith("#EXT-X-STREAM-INF")).count(), master);
        assertEquals(List.of("stream_0.m3u8"), master.lines().filter((line) -> !line.startsWith("#") && !line.isBlank()).toList(),
                "The stream is the first track, which is also listed as a track");

        String streamPath = playlistUrl.substring(0, playlistUrl.lastIndexOf('/') + 1);
        for (int rendition = 0; rendition < 2; rendition++) {
            assertEquals(List.of("aac"), probe(viewer, streamPath + "stream_" + rendition + ".m3u8"));
            String playlist = server.get(streamPath + "stream_" + rendition + ".m3u8", viewer).body();
            assertTrue(playlist.contains("#EXT-X-PROGRAM-DATE-TIME:"), "Players line the playlists up by time: " + playlist);
        }
        assertEquals(404, server.get(streamPath + "stream_2.m3u8", viewer).statusCode(), "There's no playlist for video");
    }

    /**
     * @return the stream as it's listed for admins
     */
    @NotNull
    private static JsonObject listedForAdmin(@NotNull JsonObject stream) throws Exception {
        for (JsonElement element : json(server.get("/api/streams", admin)).getAsJsonArray()) {
            if (element.getAsJsonObject().get("id").equals(stream.get("id"))) {
                return element.getAsJsonObject();
            }
        }
        throw new AssertionError("The stream isn't listed: " + stream);
    }

    @NotNull
    private static JsonObject startStream(@NotNull String session, @NotNull String channelName, @Nullable String quality, @Nullable List<String> videoCodecs) throws Exception {
        HttpResponse<String> response = server.send("POST", "/api/streams", session, startJson(channelName, quality, videoCodecs));
        assertEquals(201, response.statusCode(), response.body());
        return json(response).getAsJsonObject();
    }

    @NotNull
    private static String currentSessionId(@NotNull String session) throws Exception {
        for (JsonElement listed : json(server.get("/api/me/sessions", session)).getAsJsonArray()) {
            if (listed.getAsJsonObject().get("current").getAsBoolean()) {
                return listed.getAsJsonObject().get("id").getAsString();
            }
        }
        throw new AssertionError("No session is marked as the current one");
    }

    private static void stopStream(@NotNull String session, @NotNull JsonObject stream) throws Exception {
        assertEquals(204, server.send("DELETE", "/api/streams/" + stream.get("id").getAsString(), session, null).statusCode());
    }

    @NotNull
    private static String startJson(@NotNull String channelName, @Nullable String quality, @Nullable List<String> videoCodecs) {
        JsonObject body = new JsonObject();
        body.addProperty("channelId", channelIds.get(channelName));
        if (quality != null) {
            body.addProperty("quality", quality);
        }
        if (videoCodecs != null) {
            JsonArray codecs = new JsonArray();
            videoCodecs.forEach(codecs::add);
            body.add("videoCodecs", codecs);
        }
        return body.toString();
    }

    /**
     * Downloads the stream's init segment and first media segment, and asks ffprobe what's in them.
     *
     * @return the video stream as codec,width,height,sample aspect ratio, followed by the audio codec
     */
    @NotNull
    private static List<String> probe(@NotNull String session, @NotNull JsonObject stream) throws Exception {
        return probe(session, stream.get("playlistUrl").getAsString());
    }

    /**
     * @param playlistUrl the playlist of the stream, or of one of its renditions
     * @see #probe(String, JsonObject)
     */
    @NotNull
    private static List<String> probe(@NotNull String session, @NotNull String playlistUrl) throws Exception {
        String output = ffprobe(download(session, playlistUrl), "-show_entries", "stream=codec_type,codec_name,width,height,sample_aspect_ratio");

        // ffprobe lists fields in its own order: codec_name,codec_type,width,height,sample_aspect_ratio
        List<String> streams = new ArrayList<>();
        for (String line : output.strip().split("\\R")) {
            String[] fields = line.split(",");
            streams.add(fields[1].equals("video") ? String.join(",", fields[0], fields[2], fields[3], fields[4]) : fields[0]);
        }
        return streams;
    }

    /**
     * @return the video's frame rate in the stream's first media segment, such as 25/1
     */
    @NotNull
    private static String frameRate(@NotNull String session, @NotNull JsonObject stream) throws Exception {
        return ffprobe(download(session, stream.get("playlistUrl").getAsString()), "-select_streams", "v:0", "-show_entries", "stream=r_frame_rate").strip();
    }

    /**
     * @return when the video and audio of a playlist's first media segment start, by codec type. That's the time their
     * fragments say they start at: players such as hls.js don't look at edit lists, so ffprobe is told not to either.
     */
    @NotNull
    private static Map<String, Double> startTimes(@NotNull String session, @NotNull String playlistUrl) throws Exception {
        String output = ffprobe(download(session, playlistUrl), "-ignore_editlist", "1", "-show_entries", "stream=codec_type,start_time");
        Map<String, Double> starts = new HashMap<>();
        for (String line : output.strip().split("\\R")) {
            String[] fields = line.split(",");
            starts.put(fields[0], Double.parseDouble(fields[1]));
        }
        return starts;
    }

    /**
     * Downloads a playlist's init segment and first media segment into one file.
     */
    @NotNull
    private static Path download(@NotNull String session, @NotNull String playlistUrl) throws Exception {
        String playlist = server.get(playlistUrl, session).body();
        String firstSegment = playlist.lines().filter((line) -> !line.startsWith("#") && !line.isBlank()).findFirst().orElseThrow();
        String streamPath = playlistUrl.substring(0, playlistUrl.lastIndexOf('/') + 1);
        Matcher map = Pattern.compile("#EXT-X-MAP:URI=\"([^\"]+)\"").matcher(playlist);
        assertTrue(map.find(), playlist);

        byte[] init = file(session, streamPath + map.group(1));
        assertEquals("ftyp", new String(init, 4, 4, StandardCharsets.US_ASCII));
        Path media = tempDir.resolve("probe-" + UUID.randomUUID() + ".mp4");
        Files.write(media, init);
        Files.write(media, file(session, streamPath + firstSegment), StandardOpenOption.APPEND);
        return media;
    }

    /**
     * @return ffprobe's output as CSV
     */
    @NotNull
    private static String ffprobe(@NotNull Path media, @NotNull String... options) throws Exception {
        List<String> command = new ArrayList<>(List.of("ffprobe", "-v", "error"));
        command.addAll(List.of(options));
        command.addAll(List.of("-of", "csv=p=0", media.toString()));
        Process probe = new ProcessBuilder(command).start();
        String output = new String(probe.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, probe.waitFor());
        return output;
    }

    private static byte @NotNull [] file(@NotNull String session, @NotNull String path) throws Exception {
        HttpResponse<byte[]> response = HTTP.send(HttpRequest.newBuilder(URI.create(server.baseUrl() + path)).header("Cookie", session).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, response.statusCode(), path);
        assertEquals("video/mp4", response.headers().firstValue("content-type").orElseThrow());
        return response.body();
    }

    private static void awaitTrue(@NotNull BooleanSupplier condition, @NotNull String message) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
        while (!condition.getAsBoolean()) {
            assertTrue(Instant.now().isBefore(deadline), message);
            Thread.sleep(100);
        }
    }

    private static boolean succeeds(@NotNull String... command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return process.waitFor() == 0;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

}
