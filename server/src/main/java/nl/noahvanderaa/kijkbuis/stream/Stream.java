package nl.noahvanderaa.kijkbuis.stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import nl.noahvanderaa.kijkbuis.channel.Channel;
import nl.noahvanderaa.kijkbuis.net.KBSerializable;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * One user watching one channel. An ffmpeg process converts the channel to HLS with fMP4 segments, and pushes the
 * files to the {@link IngestServer}, which hands them to this stream to keep in memory.
 * <p>
 * The player fetches the files with a secret playback token in the URL instead of a session. That keeps the database
 * out of the most frequent requests, and lets players that can't send cookies (such as VLC or a Chromecast) play the
 * URL too.
 */
public class Stream implements nl.noahvanderaa.kijkbuis.api.stream.Stream, KBSerializable {

    public static final String PLAYLIST = "live.m3u8";
    private static final Logger LOGGER = LogManager.getLogger(Stream.class);
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int LOG_LINES = 20;
    private static final Duration KILL_TIMEOUT = Duration.ofSeconds(5);

    private final UUID id = UUID.randomUUID();
    private final String playbackToken = randomToken();
    private final String ingestToken = randomToken();
    private final User owner;
    private final String sessionId;
    private final Instant startedAt = Instant.now();
    private final Channel channel;
    private final String quality;
    private final EncodingPlan plan;
    private final int maxSourceHeight;
    private final Map<String, byte[]> files = new ConcurrentHashMap<>();
    private final CompletableFuture<Source> source = new CompletableFuture<>();
    /**
     * What ffmpeg listed of the input so far, while working out the {@link #source}
     */
    private boolean listingInput = false;
    private SourceVideo foundVideo = null;
    private final List<SourceAudio> foundAudio = new ArrayList<>();
    /**
     * Whether ffmpeg is listing what it makes of the input, which comes after the input
     */
    private boolean listingOutput = false;
    /**
     * The video the viewer gets, which is the channel's unless it's transcoded. ffmpeg lists it once it starts
     * producing the stream.
     */
    private volatile SourceVideo outputVideo = null;
    private final BitrateMeter bitrate;
    private final SpeedMeter speed = new SpeedMeter();
    private final CompletableFuture<Void> ready = new CompletableFuture<>();
    private final Deque<String> log = new ArrayDeque<>();
    private volatile long lastRequestedAt = System.currentTimeMillis();
    private volatile boolean stopped = false;
    /**
     * Makes sure plugins hear that the stream started before they hear it stopped
     */
    private final Object lifecycle = new Object();
    private volatile boolean started = false;
    private Process process = null;
    private Thread logReader = null;

    /**
     * @param owner           the user watching the stream
     * @param sessionId       the session that started it, see {@link nl.noahvanderaa.kijkbuis.auth.SessionManager#idOf}, or the API key
     * @param channel         the channel being watched
     * @param quality         the quality it plays at, which is auto, audio or a transcoding profile ID
     * @param plan            how the video is encoded
     * @param maxSourceHeight the largest channel that's transcoded, see
     *                        {@link nl.noahvanderaa.kijkbuis.config.KijkbuisConfig.TranscodingConfig#maxSourceHeight()}
     */
    Stream(@NotNull User owner, @NotNull String sessionId, @NotNull Channel channel, @NotNull String quality, @NotNull EncodingPlan plan,
           int maxSourceHeight) {
        this.owner = owner;
        this.sessionId = sessionId;
        this.channel = channel;
        this.quality = quality;
        this.plan = plan;
        this.maxSourceHeight = maxSourceHeight;
        this.bitrate = new BitrateMeter(FfmpegCommand.playedPlaylists(plan));
    }

    /**
     * Starts ffmpeg.
     *
     * @param command the ffmpeg command, see {@link FfmpegCommand}
     */
    void start(@NotNull List<String> command) throws IOException {
        if (this.plan.audioOnly() && !this.plan.audioTracks().isEmpty()) {
            // ffmpeg doesn't tie the audio tracks' playlists together in a way that works without video
            this.files.put(PLAYLIST, AudioOnlyPlaylist.build(this.plan.audioTracks()));
        }
        this.process = new ProcessBuilder(command).start();
        this.process.getOutputStream().close();
        this.logReader = Thread.ofVirtual().name("ffmpeg-" + this.id).start(this::readLog);
        Thread.ofVirtual().name("ffmpeg-progress-" + this.id).start(this::readProgress);
        this.process.onExit().thenRun(this::exited);
    }

    /**
     * Waits until ffmpeg has looked at the channel and logged what its video and audio tracks are like. That happens
     * before it produces anything, so there's still time to restart it with different settings. ffmpeg may also stop
     * right after, such as when it was told to use an audio track the channel doesn't have (anymore).
     *
     * @return what the channel has
     * @throws IOException      if ffmpeg exited before that
     * @throws TimeoutException if it took too long
     */
    @NotNull
    Source awaitSource(@NotNull Duration timeout) throws IOException, TimeoutException, InterruptedException {
        return await(this.source, timeout);
    }

    /**
     * Waits until the first segment is available, of the video and of every audio track that has a playlist of its
     * own.
     *
     * @throws IOException      if ffmpeg exited before that
     * @throws TimeoutException if it took too long
     */
    void awaitReady(@NotNull Duration timeout) throws IOException, TimeoutException, InterruptedException {
        await(this.ready, timeout);
    }

    /**
     * Stores a file pushed by ffmpeg.
     */
    void putFile(@NotNull String name, byte @NotNull [] data) {
        if (this.stopped) {
            return;
        }
        this.files.put(name, data);
        if (!name.endsWith(".m3u8")) {
            return;
        }

        this.bitrate.count(name, data, this.files);
        if (this.playable() && this.ready.complete(null)) {
            // Give the viewer the full idle timeout to start playing
            this.lastRequestedAt = System.currentTimeMillis();
        }
    }

    /**
     * @return whether the player can start, which is when every playlist lists a segment. ffmpeg only lists segments
     * once they're fully uploaded. With an audio playlist per track, that's the playlists of the video, if any, and
     * each audio track, and the playlist that ties them together. ffmpeg writes that one once they all have a segment,
     * unless there's no video: then it's there from the start.
     */
    private boolean playable() {
        if (this.plan.audioTracks().isEmpty()) {
            return this.listsSegment(PLAYLIST);
        }
        if (!this.files.containsKey(PLAYLIST)) {
            return false;
        }
        for (int rendition = 0; rendition < this.plan.renditions(); rendition++) {
            if (!this.listsSegment(FfmpegCommand.renditionPlaylist(rendition))) {
                return false;
            }
        }
        return true;
    }

    private boolean listsSegment(@NotNull String playlist) {
        byte[] data = this.files.get(playlist);
        return data != null && new String(data, StandardCharsets.UTF_8).contains("#EXTINF");
    }

    void deleteFile(@NotNull String name) {
        this.files.remove(name);
    }

    /**
     * Gets a file for the viewer. This counts as activity, so the stream isn't stopped for being idle.
     *
     * @return the file's contents, or null if there is no such file (anymore)
     */
    public byte @Nullable [] file(@NotNull String name) {
        this.lastRequestedAt = System.currentTimeMillis();
        return this.files.get(name);
    }

    /**
     * @return how much of what ffmpeg pushed is kept in memory: the segments, init files and playlists. ffmpeg deletes
     * old segments as it adds new ones, so it stays about the same while the stream plays.
     */
    @NotNull
    public Memory memory() {
        int files = 0;
        long bytes = 0;
        for (byte[] data : this.files.values()) {
            files++;
            bytes += data.length;
        }
        return new Memory(files, bytes);
    }

    /**
     * @return whether nothing was requested from this stream for the given time. Streams that are still starting
     * are never idle, the startup timeout covers those.
     */
    boolean isIdle(@NotNull Duration timeout) {
        return this.ready.isDone() && System.currentTimeMillis() - this.lastRequestedAt > timeout.toMillis();
    }

    /**
     * Stops ffmpeg and discards the stream's files.
     */
    void stop() {
        this.stopped = true;
        this.files.clear();

        Process process = this.process;
        if (process != null && process.isAlive()) {
            process.destroy();
            CompletableFuture.delayedExecutor(KILL_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).execute(() -> {
                if (process.isAlive()) {
                    LOGGER.warn("ffmpeg for {} did not stop in time, killing it", this.channel.name());
                    process.destroyForcibly();
                }
            });
        }
    }

    /**
     * Marks the stream as started, unless it was stopped in the meantime, and announces that. Announcing that it
     * stopped waits for this, so it can't come first.
     *
     * @param announce lets plugins know, see {@link nl.noahvanderaa.kijkbuis.api.event.stream.StreamStartedEvent}
     * @return whether the stream started
     */
    boolean markStarted(@NotNull Runnable announce) {
        synchronized (this.lifecycle) {
            if (this.stopped) {
                return false;
            }
            this.started = true;
            announce.run();
            return true;
        }
    }

    /**
     * Announces that the stream stopped, if it started. Call this after {@link #stop()}.
     *
     * @param announce lets plugins know, see {@link nl.noahvanderaa.kijkbuis.api.event.stream.StreamStoppedEvent}
     */
    void announceStopped(@NotNull Runnable announce) {
        synchronized (this.lifecycle) {
            if (this.started) {
                announce.run();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return this.started && !this.stopped;
    }

    /**
     * @return whether ffmpeg is still running, which it can stop doing before the stream is stopped, such as when the
     * channel cuts out
     */
    public boolean isFfmpegRunning() {
        return this.process != null && this.process.isAlive();
    }

    @Override
    @NotNull
    public UUID id() {
        return this.id;
    }

    @Override
    @NotNull
    public User owner() {
        return this.owner;
    }

    /**
     * @return the session that started the stream
     */
    @NotNull
    public String sessionId() {
        return this.sessionId;
    }

    @Override
    @NotNull
    public Instant startedAt() {
        return this.startedAt;
    }

    @Override
    @NotNull
    public Channel channel() {
        return this.channel;
    }

    @Override
    @NotNull
    public String quality() {
        return this.quality;
    }

    @NotNull
    public EncodingPlan plan() {
        return this.plan;
    }

    @Override
    public boolean transcoding() {
        return this.plan.transcode();
    }

    @NotNull
    String playbackToken() {
        return this.playbackToken;
    }

    @NotNull
    String ingestToken() {
        return this.ingestToken;
    }

    @Override
    @NotNull
    public JsonObject serialize(@NotNull User user) {
        JsonObject obj = new JsonObject();

        obj.addProperty("id", this.id.toString());
        obj.addProperty("channelId", this.channel.id().toString());
        obj.addProperty("channelName", this.channel.name());
        obj.addProperty("channelLogoUrl", this.channel.logoPath());
        obj.addProperty("playlistUrl", "/live/" + this.playbackToken + "/" + PLAYLIST);
        obj.addProperty("quality", this.quality);
        obj.addProperty("transcoding", this.plan.transcode());
        Source source = this.source.isDone() && !this.source.isCompletedExceptionally() ? this.source.join() : null;
        SourceVideo video = source != null ? source.video() : null;
        obj.addProperty("sourceVideoCodec", video != null ? video.codec() : null);
        obj.addProperty("sourceInterlaced", video != null && video.interlaced());
        // The size it's shown at, so non-square pixels are accounted for
        obj.addProperty("sourceWidth", video != null && video.width() > 0 ? video.width() : null);
        obj.addProperty("sourceHeight", video != null && video.height() > 0 ? video.height() : null);
        obj.addProperty("sourceFrameRate", video != null && video.frameRate() > 0 ? video.frameRate() : null);
        // The video the viewer gets, in the same way. It's the channel's unless it's transcoded, and only known once
        // ffmpeg is producing the stream.
        SourceVideo output = this.outputVideo;
        obj.addProperty("outputVideoCodec", output != null ? output.codec() : null);
        obj.addProperty("outputWidth", output != null && output.width() > 0 ? output.width() : null);
        obj.addProperty("outputHeight", output != null && output.height() > 0 ? output.height() : null);
        obj.addProperty("outputFrameRate", output != null && output.frameRate() > 0 ? output.frameRate() : null);
        // What the viewer downloads on average, video and sound together
        obj.addProperty("averageBitrateKbps", this.bitrate.averageKbps());
        // How fast ffmpeg works through the channel lately, compared to real time. Below 1 it's falling behind.
        obj.addProperty("ffmpegSpeed", this.speed.current(System.nanoTime()));
        // Whether the channel is over the size limit for transcoding, so it only plays at its own quality
        obj.addProperty("tooLargeToTranscode", video != null && !video.fitsIn(this.maxSourceHeight));
        // Channels with both video and sound can play audio only
        obj.addProperty("sourceHasAudio", source != null && source.hasAudio());
        // What the sound takes, which is all an audio only stream takes
        obj.addProperty("audioBitrateKbps", FfmpegCommand.AUDIO_BITRATE_KBPS);
        // The tracks the viewer can switch between, in the order of the playlist's audio tracks. Empty if there's
        // nothing to switch between.
        JsonArray audioTracks = new JsonArray();
        for (SourceAudio track : this.plan.audioTracks()) {
            JsonObject item = new JsonObject();
            item.addProperty("language", track.language());
            item.addProperty("audioDescription", track.audioDescription());
            audioTracks.add(item);
        }
        obj.add("audioTracks", audioTracks);
        obj.add("memory", this.memory().serialize());
        obj.addProperty("startedAt", this.startedAt.toString());
        obj.add("user", this.owner.serialize(user));

        return obj;
    }

    private void readLog() {
        try (BufferedReader reader = this.process.errorReader()) {
            String line;
            while ((line = reader.readLine()) != null) {
                // The stream URL usually contains provider credentials, keep those out of the logs
                line = line.replace(this.channel.streamUrl(), "<stream url>");
                LOGGER.debug("[ffmpeg {}] {}", this.id, line);
                this.detectStreams(line);
                synchronized (this.log) {
                    if (this.log.size() == LOG_LINES) {
                        this.log.removeFirst();
                    }
                    this.log.addLast(line);
                }
            }
        } catch (IOException ignored) {
            // ffmpeg is gone
        }
    }

    /**
     * Reads the progress ffmpeg reports on stdout. It has to be read for as long as ffmpeg runs, or ffmpeg gets stuck
     * once the pipe is full.
     */
    private void readProgress() {
        try (BufferedReader reader = this.process.inputReader()) {
            String line;
            while ((line = reader.readLine()) != null) {
                this.speed.read(line, System.nanoTime());
            }
        } catch (IOException ignored) {
            // ffmpeg is gone
        }
    }

    /**
     * Collects what ffmpeg lists of the input, and then of the output, which it lists in the same way.
     */
    private synchronized void detectStreams(@NotNull String line) {
        this.detectSource(line);
        if (line.startsWith("Output #")) {
            this.listingOutput = true;
        } else if (this.listingOutput && this.outputVideo == null) {
            // The output only has the one video stream, if any
            this.outputVideo = SourceVideo.parse(line);
        }
    }

    /**
     * Collects what ffmpeg lists of the input, until it moves on to the output.
     */
    private void detectSource(@NotNull String line) {
        if (this.source.isDone()) {
            return;
        }
        if (line.startsWith("Input #")) {
            this.listingInput = true;
        } else if (!this.listingInput) {
            return;
        } else if (line.startsWith("Stream mapping:") || line.startsWith("Output #")) {
            this.finishSource();
            return;
        }

        // The first video stream ffmpeg lists is the one that's used, since the command maps 0:v:0
        SourceVideo video = SourceVideo.parse(line);
        if (video != null) {
            if (this.foundVideo == null) {
                this.foundVideo = video;
            }
            return;
        }
        SourceAudio audio = SourceAudio.parse(line, this.foundAudio.size());
        if (audio != null) {
            this.foundAudio.add(audio);
        }
    }

    private synchronized void finishSource() {
        this.source.complete(new Source(this.foundVideo, this.foundAudio));
    }

    private void exited() {
        try {
            // Make sure we have ffmpeg's last words before reporting them
            this.logReader.join(Duration.ofSeconds(1));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }

        int exitCode = this.process.exitValue();
        synchronized (this) {
            // It can stop right after listing the input, such as when an audio track it was told to use isn't there
            if (this.listingInput) {
                this.finishSource();
            } else {
                this.source.completeExceptionally(new IOException("ffmpeg exited with code " + exitCode + " before it found the channel's codecs: " + this.logTail()));
            }
        }
        if (!this.ready.isDone()) {
            this.ready.completeExceptionally(new IOException("ffmpeg exited with code " + exitCode + " before the stream started: " + this.logTail()));
        } else if (exitCode != 0 && !this.stopped) {
            LOGGER.warn("ffmpeg for {} exited with code {}: {}", this.channel.name(), exitCode, this.logTail());
        }
    }

    @NotNull
    private String logTail() {
        synchronized (this.log) {
            return this.log.isEmpty() ? "(no output)" : String.join(" | ", this.log);
        }
    }

    /**
     * How much of a stream is kept in memory.
     *
     * @param files how many files
     * @param bytes their size in bytes
     */
    public record Memory(int files, long bytes) {

        @NotNull
        public JsonObject serialize() {
            JsonObject obj = new JsonObject();
            obj.addProperty("files", this.files);
            obj.addProperty("bytes", this.bytes);
            return obj;
        }

    }

    /**
     * @return a random 256-bit token, which is unguessable
     */
    @NotNull
    private static String randomToken() {
        byte[] token = new byte[32];
        RANDOM.nextBytes(token);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(token);
    }

    private static <T> T await(@NotNull CompletableFuture<T> future, @NotNull Duration timeout) throws IOException, TimeoutException, InterruptedException {
        try {
            return future.get(Math.max(0, timeout.toMillis()), TimeUnit.MILLISECONDS);
        } catch (ExecutionException ex) {
            if (ex.getCause() instanceof IOException ioException) {
                throw ioException;
            }
            throw new IOException(ex.getCause());
        }
    }

}
