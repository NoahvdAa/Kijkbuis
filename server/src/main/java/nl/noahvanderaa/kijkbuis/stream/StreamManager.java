package nl.noahvanderaa.kijkbuis.stream;

import io.undertow.util.StatusCodes;
import nl.noahvanderaa.kijkbuis.api.event.stream.StreamStartedEvent;
import nl.noahvanderaa.kijkbuis.api.event.stream.StreamStartingEvent;
import nl.noahvanderaa.kijkbuis.api.event.stream.StreamStoppedEvent;
import nl.noahvanderaa.kijkbuis.api.user.Privilege;
import nl.noahvanderaa.kijkbuis.channel.Channel;
import nl.noahvanderaa.kijkbuis.config.KijkbuisConfig;
import nl.noahvanderaa.kijkbuis.http.ApiException;
import nl.noahvanderaa.kijkbuis.plugin.EventBus;
import nl.noahvanderaa.kijkbuis.user.User;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;

public class StreamManager {

    public static final String AUTO_QUALITY = "auto";
    /**
     * The quality that leaves the video out. Nothing is transcoded for it, so anyone can pick it.
     */
    public static final String AUDIO_QUALITY = "audio";
    private static final Logger LOGGER = LogManager.getLogger(StreamManager.class);
    /**
     * Stream URLs come from playlists, which come from third parties. Only allow network protocols, so a playlist
     * can't make ffmpeg read local files with file:// URLs.
     */
    private static final Set<String> SUPPORTED_SCHEMES = Set.of("http", "https", "rtmp", "rtmps", "rtsp", "rtp", "udp", "srt");
    /**
     * How long a player is told its stream was stopped by an admin, rather than that it doesn't exist
     */
    private static final Duration KICKED_MEMORY = Duration.ofMinutes(10);

    private final KijkbuisConfig.StreamingConfig config;
    private final KijkbuisConfig.TranscodingConfig transcodingConfig;
    private final EventBus eventBus;
    private final IngestServer ingestServer = new IngestServer(this);
    private final Map<UUID, Stream> streams = new ConcurrentHashMap<>();
    private final Map<String, Stream> streamsByPlaybackToken = new ConcurrentHashMap<>();
    /**
     * The playback tokens of streams an admin stopped, and when. Players would otherwise take the stream disappearing
     * for a hiccup, and start a new one.
     */
    private final Map<String, Instant> kickedPlaybackTokens = new ConcurrentHashMap<>();
    /**
     * What each channel's video and audio tracks were like when it was last watched, so the next stream can start
     * with the right settings.
     */
    private final Map<UUID, Source> sources = new ConcurrentHashMap<>();

    public StreamManager(@NotNull KijkbuisConfig.StreamingConfig config, @NotNull KijkbuisConfig.TranscodingConfig transcodingConfig,
                         @NotNull EventBus eventBus) {
        this.config = config;
        this.transcodingConfig = transcodingConfig;
        this.eventBus = eventBus;
    }

    public void initialize() {
        this.ingestServer.start();
    }

    /**
     * Starts streaming a channel for a user, and waits until the first segment is available.
     * <p>
     * The video is passed through if the user's browser can play it, and transcoded otherwise (if the user may).
     * Whether the browser can play it depends on the channel's codec and whether it's interlaced, which are only known
     * for sure once ffmpeg has looked at the channel. So ffmpeg starts with what the channel was like last time, and is
     * restarted with different settings if that turns out to be wrong, before it produced anything.
     * <p>
     * Channels over the size limit for transcoding are passed through whatever quality the user picked, so the stream's
     * quality is auto then. That goes by the size ffmpeg finds as the stream starts, not by what the channel was like
     * before.
     * <p>
     * Likewise, a channel without sound plays with its video when the user picked audio only, at auto quality.
     *
     * @param sessionId      the session or API key starting it, so it's stopped when that session logs out or the key is
     *                       revoked
     * @param profile        the quality the user picked, or null to pick automatically
     * @param audioOnly      whether the user picked audio only rather than a profile, which leaves the video out
     * @param playableCodecs the video codecs the user's browser can play
     */
    @NotNull
    public Stream start(@NotNull User user, @NotNull String sessionId, @NotNull Channel channel,
                        @Nullable KijkbuisConfig.TranscodeProfile profile, boolean audioOnly,
                        @NotNull Set<String> playableCodecs) throws InterruptedException {
        if (!SUPPORTED_SCHEMES.contains(scheme(channel.streamUrl()))) {
            throw new ApiException(StatusCodes.BAD_GATEWAY, "This channel's stream URL is not supported");
        }
        boolean mayTranscode = user.hasPrivilege(Privilege.TRANSCODE);
        if (profile != null && !mayTranscode) {
            throw new ApiException(StatusCodes.FORBIDDEN, "You are not allowed to change the quality");
        }

        StreamStartingEvent event = this.eventBus.call(new StreamStartingEvent(user, channel, profile != null ? profile.id() : audioOnly ? AUDIO_QUALITY : AUTO_QUALITY));
        if (event.isCancelled()) {
            LOGGER.info("A plugin stopped {} from watching {}: {}", user.username(), channel.name(), event.cancelMessage());
            throw new ApiException(StatusCodes.FORBIDDEN, event.cancelMessage());
        }

        Instant deadline = Instant.now().plus(this.config.startupTimeout());
        int maxSourceHeight = this.transcodingConfig.maxSourceHeight();
        EncodingPlan plan = EncodingPlan.decide(profile, audioOnly, this.sources.get(channel.id()), playableCodecs, mayTranscode, maxSourceHeight);
        if (plan == null) {
            // The channel couldn't be played last time, but it may have another codec or size by now, so start as if
            // it's not known yet, and go by what ffmpeg finds
            plan = Objects.requireNonNull(EncodingPlan.decide(profile, audioOnly, null, playableCodecs, mayTranscode, maxSourceHeight));
        }

        Stream stream = this.launch(user, sessionId, channel, plan, audioOnly);
        try {
            Source source = stream.awaitSource(remaining(deadline));
            this.sources.put(channel.id(), source);

            EncodingPlan actualPlan = EncodingPlan.decide(profile, audioOnly, source, playableCodecs, mayTranscode, maxSourceHeight);
            if (actualPlan == null) {
                this.discard(stream.id());
                throw unplayable(source.video(), mayTranscode);
            }
            if (!actualPlan.equals(plan)) {
                LOGGER.info("{} has {}, restarting its stream for {} with different settings", channel.name(),
                        source.describe(), user.username());
                this.discard(stream.id());
                stream = this.launch(user, sessionId, channel, actualPlan, audioOnly);
            }
            // Channels without video have nothing to transcode, whatever their size
            if (profile != null && actualPlan.profile() == null && !actualPlan.audioOnly()) {
                LOGGER.info("{} is too large to transcode, so {} gets it at its own quality rather than {}", channel.name(),
                        user.username(), profile.id());
            }
            if (audioOnly && !actualPlan.audioOnly()) {
                LOGGER.info("{} has no sound, so {} gets it with its video rather than audio only", channel.name(), user.username());
            }

            stream.awaitReady(remaining(deadline));
        } catch (IOException ex) {
            this.discard(stream.id());
            LOGGER.warn("Failed to start {} for {}: {}", channel.name(), user.username(), ex.getMessage());
            throw new ApiException(StatusCodes.BAD_GATEWAY, "The channel could not be started");
        } catch (TimeoutException ex) {
            this.discard(stream.id());
            LOGGER.warn("{} took too long to start for {}", channel.name(), user.username());
            throw new ApiException(StatusCodes.GATEWAY_TIME_OUT, "The channel took too long to start");
        } catch (InterruptedException ex) {
            this.discard(stream.id());
            throw ex;
        }

        // It can be stopped while it starts, such as by an admin or by logging out
        Stream started = stream;
        if (!started.markStarted(() -> this.eventBus.call(new StreamStartedEvent(started)))) {
            throw new ApiException(StatusCodes.BAD_GATEWAY, "The stream was stopped before it started");
        }

        LOGGER.info("{} started watching {}, {}", user.username(), channel.name(), started.plan().describe());
        return started;
    }

    @Nullable
    public Stream find(@NotNull UUID id) {
        return this.streams.get(id);
    }

    /**
     * @return the stream, or null if it doesn't exist or belongs to someone else
     */
    @Nullable
    public Stream findOwnedBy(@NotNull User user, @NotNull UUID id) {
        Stream stream = this.streams.get(id);
        return stream != null && stream.owner().id().equals(user.id()) ? stream : null;
    }

    /**
     * @return every running stream, the longest running first
     */
    @NotNull
    public List<Stream> all() {
        return this.streams.values().stream().sorted(Comparator.comparing(Stream::startedAt)).toList();
    }

    /**
     * Stops every stream a user is watching, such as when they're signed out. Their players are told an admin stopped
     * them.
     */
    public void kickAllOwnedBy(@NotNull UUID userId) {
        for (Stream stream : this.streams.values()) {
            if (stream.owner().id().equals(userId)) {
                this.kick(stream.id(), StreamStoppedEvent.Reason.ADMIN);
            }
        }
    }

    /**
     * Stops the streams a session started, when it logs out. The user's streams on other devices keep going.
     */
    public void stopAllOfSession(@NotNull String sessionId) {
        for (Stream stream : this.streams.values()) {
            if (stream.sessionId().equals(sessionId)) {
                this.stop(stream.id(), StreamStoppedEvent.Reason.VIEWER);
            }
        }
    }

    /**
     * Stops someone's stream on behalf of an admin. Its player is told so, and shouldn't start a new one.
     *
     * @param reason the reason plugins hear, which is {@link StreamStoppedEvent.Reason#VIEWER} if it's the admin's own
     *               stream
     * @return whether the stream existed
     */
    public boolean kick(@NotNull UUID id, @NotNull StreamStoppedEvent.Reason reason) {
        Stream stream = this.streams.get(id);
        if (stream == null) {
            return false;
        }
        this.kickedPlaybackTokens.put(stream.playbackToken(), Instant.now());
        return this.stop(id, reason);
    }

    /**
     * @return whether an admin stopped the stream with this playback token recently
     */
    public boolean wasKicked(@NotNull String playbackToken) {
        return this.kickedPlaybackTokens.containsKey(playbackToken);
    }

    /**
     * Finds the stream a playback URL belongs to. Knowing the token is all it takes to watch the stream.
     *
     * @return the stream, or null if there is no stream with this token
     */
    @Nullable
    public Stream findByPlaybackToken(@NotNull String token) {
        return this.streamsByPlaybackToken.get(token);
    }

    /**
     * Finds the stream ffmpeg is pushing files for.
     *
     * @return the stream, or null if it doesn't exist or the token is wrong
     */
    @Nullable
    Stream findForIngest(@NotNull String id, @NotNull String token) {
        Stream stream;
        try {
            stream = this.streams.get(UUID.fromString(id));
        } catch (IllegalArgumentException ex) {
            return null;
        }

        if (stream == null || !MessageDigest.isEqual(stream.ingestToken().getBytes(StandardCharsets.UTF_8), token.getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        return stream;
    }

    /**
     * Stops a stream, and lets plugins know why.
     *
     * @return whether the stream existed
     */
    public boolean stop(@NotNull UUID id, @NotNull StreamStoppedEvent.Reason reason) {
        Stream stream = this.discard(id);
        if (stream == null) {
            return false;
        }
        // Only streams that started, after plugins heard that
        stream.announceStopped(() -> this.eventBus.call(new StreamStoppedEvent(stream, reason)));
        return true;
    }

    /**
     * Stops a stream without letting plugins know, for streams that failed to start.
     *
     * @return the stream, or null if it didn't exist
     */
    @Nullable
    private Stream discard(@NotNull UUID id) {
        Stream stream = this.streams.remove(id);
        if (stream == null) {
            return null;
        }
        this.streamsByPlaybackToken.remove(stream.playbackToken());
        stream.stop();
        return stream;
    }

    /**
     * Stops streams nobody requested anything from for a while, such as when the viewer closed their browser.
     */
    public void stopIdle() {
        for (Stream stream : this.streams.values()) {
            if (stream.isIdle(this.config.idleTimeout())) {
                LOGGER.info("Stopping idle stream of {}", stream.channel().name());
                this.stop(stream.id(), StreamStoppedEvent.Reason.IDLE);
            }
        }
        Instant forgetBefore = Instant.now().minus(KICKED_MEMORY);
        this.kickedPlaybackTokens.values().removeIf((kickedAt) -> kickedAt.isBefore(forgetBefore));
    }

    public void close() {
        for (UUID id : this.streams.keySet()) {
            this.stop(id, StreamStoppedEvent.Reason.SHUTDOWN);
        }
        this.ingestServer.stop();
    }

    /**
     * Creates a stream and starts its ffmpeg.
     *
     * @param audioOnly whether the user picked audio only
     */
    @NotNull
    private Stream launch(@NotNull User user, @NotNull String sessionId, @NotNull Channel channel, @NotNull EncodingPlan plan,
                          boolean audioOnly) {
        // The quality it plays at, which isn't the one the user picked if the channel is too large to transcode, or
        // has no sound to play on its own. A channel without video is only audio only if that's what the user picked.
        String quality = plan.profile() != null ? plan.profile().id() : audioOnly && plan.audioOnly() ? AUDIO_QUALITY : AUTO_QUALITY;
        Stream stream = new Stream(user, sessionId, channel, quality, plan, this.transcodingConfig.maxSourceHeight());
        this.streams.put(stream.id(), stream);
        this.streamsByPlaybackToken.put(stream.playbackToken(), stream);
        try {
            stream.start(FfmpegCommand.build(this.config.ffmpegPath(), this.transcodingConfig.preset(), this.transcodingConfig.deinterlaceDoubleRate(),
                    channel.streamUrl(), this.ingestServer.ingestUri(stream), plan));
        } catch (IOException ex) {
            this.discard(stream.id());
            LOGGER.error("Failed to start ffmpeg, check streaming.ffmpeg-path in the config", ex);
            throw new ApiException(StatusCodes.INTERNAL_SERVER_ERROR, "Streaming is not available right now");
        }
        return stream;
    }

    /**
     * @param mayTranscode whether the user may transcode, in which case it's the channel's size that's in the way
     */
    @NotNull
    private static ApiException unplayable(@Nullable SourceVideo source, boolean mayTranscode) {
        return new ApiException(StatusCodes.UNPROCESSABLE_ENTITY, "Your browser can't play this channel's video ("
                + (source != null ? source.codec() : null) + "), and "
                + (mayTranscode ? "the channel is too large to transcode" : "you're not allowed to transcode it"));
    }

    @NotNull
    private static Duration remaining(@NotNull Instant deadline) {
        return Duration.between(Instant.now(), deadline);
    }

    @Nullable
    private static String scheme(@NotNull String url) {
        try {
            String scheme = URI.create(url).getScheme();
            return scheme != null ? scheme.toLowerCase(Locale.ROOT) : null;
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

}
