import type {AudioTrack} from './audioTracks';

/**
 * The shapes of what the backend sends, see docs/frontend-guide.md.
 */

export type Programme = {
    startsAt: string
    endsAt: string
    title: string
    subtitle: string | null
    description: string | null
    category: string | null
    /** An image of any shape */
    iconUrl: string | null
    /** A portrait poster */
    posterUrl: string | null
    /** A landscape background image */
    backdropUrl: string | null
};

export type Channel = {
    id: string
    playlistId: string
    name: string
    group: string | null
    logoUrl: string | null
    channelNumber: number | null
    tvgId: string | null
    epgChannelId: string | null
    now: Programme | null
    next: Programme | null
};

export type Guide = {
    from: string
    to: string
    /** Programmes by channel ID, only for channels that have any in the window */
    channels: Record<string, Programme[]>
};

/** A quality users with the transcode privilege can pick */
export type Profile = {
    id: string
    name: string
    /**
     * The profile is a 16:9 box of this width and height, which is on its side for portrait channels. Channels are
     * scaled down to fit in it, never up.
     */
    width: number
    height: number
    bitrateKbps: number
};

/** A playlist with the details only admins see */
export type Playlist = {
    id: string
    name: string
    channelCount: number
    url: string
    /** The EPG URL set by an admin, if any */
    epgUrl: string | null
    /** The EPG URL the playlist itself advertises, if any */
    detectedEpgUrl: string | null
    /** The EPG URL that's used: epgUrl, otherwise detectedEpgUrl */
    activeEpgUrl: string | null
    refreshIntervalMinutes: number
    lastRefreshAttemptAt: string | null
    lastRefreshedAt: string | null
    lastRefreshError: string | null
    nextRefreshAt: string
    epgLastRefreshAttemptAt: string | null
    epgLastRefreshedAt: string | null
    epgLastRefreshError: string | null
    epgRefreshing: boolean
    createdAt: string
};

/** A channel with the details only admins see */
export type AdminChannel = Channel & {
    streamUrl: string
    /** The EPG channel an admin mapped the channel to, overriding its tvg-id */
    epgChannelOverride: string | null
};

/** A channel in a playlist's EPG */
export type EpgChannel = {
    id: string
    /** Null if the EPG doesn't name the channel */
    displayName: string | null
    iconUrl: string | null
};

export type Privilege = 'admin' | 'transcode';

/** What the backend responds with when starting a stream */
export type StreamInfo = {
    id: string
    playlistUrl: string
    /** auto, audio or a profile ID */
    quality: string
    transcoding: boolean
    sourceVideoCodec: string | null
    sourceInterlaced: boolean
    /** The size the channel is shown at, if known */
    sourceWidth: number | null
    sourceHeight: number | null
    /** Whether the channel is over the backend's size limit for transcoding, so it only plays at its own quality */
    tooLargeToTranscode: boolean
    /** Whether the channel has sound. With video too, it can play audio only. */
    sourceHasAudio: boolean
    /** How many kilobits per second the sound takes, which is all an audio only stream takes */
    audioBitrateKbps: number
    /**
     * The audio tracks the viewer can switch between, in the order of the playlist's audio tracks. Empty if there's
     * only one (or none).
     */
    audioTracks: AudioTrack[]
};

/** Someone watching a channel, as admins see it */
export type ActiveStream = {
    id: string
    channelId: string
    channelName: string
    channelLogoUrl: string | null
    /** auto, audio or a profile ID */
    quality: string
    transcoding: boolean
    sourceVideoCodec: string | null
    sourceInterlaced: boolean
    /** The size the channel is shown at, if known */
    sourceWidth: number | null
    sourceHeight: number | null
    sourceFrameRate: number | null
    /**
     * The video the viewer gets, which is the channel's unless it's transcoded. Null without video, and until ffmpeg
     * is producing the stream.
     */
    outputVideoCodec: string | null
    outputWidth: number | null
    outputHeight: number | null
    outputFrameRate: number | null
    /** What the viewer downloads on average since the stream started, video and sound together */
    averageBitrateKbps: number | null
    /**
     * How fast ffmpeg worked through the channel over the last minute, compared to real time. About 1 while it keeps
     * up, lower when it falls behind. Null for the first half minute.
     */
    ffmpegSpeed: number | null
    startedAt: string
    user: { id: string, username: string, displayName: string }
    /** What the stream keeps in memory: its segments, init files and playlists */
    memory: StreamMemory
};

export type StreamMemory = {
    files: number
    bytes: number
};

/** A user as admins see them */
/** A browser the user is logged in on */
export type Session = {
    id: string
    /** Whether it's the browser asking */
    current: boolean
    /** Such as Firefox, or null if Kijkbuis doesn't recognise it */
    browser: string | null
    /** Such as macOS, or null if Kijkbuis doesn't recognise it */
    os: string | null
    createdAt: string
    /** When it was last used, which includes watching */
    lastSeenAt: string
    /** When the user has to log in again there */
    expiresAt: string
};

export type UserDetails = {
    id: string
    username: string
    displayName: string
    privileges: Privilege[]
    groups: string[]
    createdAt: string
    /** When they last used Kijkbuis, which includes watching */
    lastSeenAt: string
    /** How many browsers they're logged in on */
    sessionCount: number
    /** How many API keys they have that still work */
    apiKeyCount: number
};

/** A key that lets a script use the API as its owner. The key itself is only sent once, when it's made. */
export type ApiKey = {
    id: string
    name: string
    createdAt: string
    lastUsedAt: string | null
    /** When it stops working, or null if it doesn't */
    expiresAt: string | null
};

/** A section a plugin adds to a page */
export type PluginSection = {
    /** The ID of the plugin it comes from */
    plugin: string
    title: string
    components: PluginComponent[]
};

export type PluginComponent =
    | { type: 'text', text: string }
    | { type: 'stats', stats: { label: string, value: string }[] }
    | { type: 'list', items: PluginListItem[], emptyText: string | null, layout: PluginListLayout }
    | { type: 'table', columns: string[], rows: PluginTableCell[][], emptyText: string | null }
    | PluginForm
    | PluginFilter;

/** Text, a number, a time, a button that puts a channel on the TV, or nothing */
export type PluginTableCell = string | number | { time: string } | { watch: string } | null;

/**
 * How a list shows its items: below each other, or side by side as cards to scroll through sideways. Layouts this
 * frontend doesn't know are shown as rows.
 */
export type PluginListLayout = 'rows' | 'carousel';

export type PluginListItem = {
    title: string
    subtitle: string | null
    description: string | null
    detail: string | null
    /** When it happened */
    time: string | null
    imageUrl: string | null
    /** The ID of the channel its Watch button puts on the TV, if it has one */
    watch: string | null
};

/** A form a plugin added, which is saved by sending its values to the plugin's endpoint */
export type PluginForm = {
    type: 'form'
    /** The plugin's endpoint, to POST the values to as a JSON object */
    action: string
    inputs: PluginInput[]
    submitLabel: string
    successText: string
};

export type PluginInput = { name: string, label: string, help: string | null } & (
    | {
    type: 'text',
    value: string,
    placeholder: string | null,
    required: boolean,
    maxLength: number | null,
    multiline: boolean
}
    | {
    type: 'number',
    value: number | null,
    min: number | null,
    max: number | null,
    unit: string | null,
    required: boolean
}
    | { type: 'checkbox', value: boolean }
    | { type: 'select', value: string | null, options: { value: string, label: string }[] }
    | { type: 'dateRange', value: PluginDateRange | null, required: boolean }
    );

/** Days such as 2026-10-30, the last one included */
export type PluginDateRange = { from: string, to: string };

/** Every plugin Kijkbuis found and every one that's running, as admins see them */
export type PluginList = {
    plugins: PluginDetails[]
    /** Whether the config lets admins upload plugins */
    uploadsAllowed: boolean
    /** Whether Kijkbuis started without any plugins */
    safeMode: boolean
};

/** A plugin, as admins see it */
export type PluginDetails = {
    /** What it's turned on or off by, or null if it can't be, such as when its jar isn't a plugin */
    id: string | null
    /** Its jar, or null if it was deleted while it's running */
    file: string | null
    /** The jar's name if it doesn't have one */
    name: string
    version: string | null
    description: string | null
    /** The Kijkbuis version it's made for */
    apiVersion: string | null
    iconUrl: string | null
    /** Whether it comes with Kijkbuis, so it can't be deleted */
    builtIn: boolean
    running: boolean
    /** Whether it starts when Kijkbuis starts again */
    on: boolean
    /** Whether it was deleted while it's running, so it stops when Kijkbuis does */
    removed: boolean
    /** Why it can't start, or didn't, such as that it's made for another version */
    problem: string | null
    /** The pages it adds to the admin screens, while it's running */
    pages: { id: string, title: string, subPages: { id: string, title: string }[] }[]
};

/** Inputs that change what a plugin's page shows, by opening it again with what's filled in */
export type PluginFilter = {
    type: 'filter'
    inputs: PluginInput[]
    submitLabel: string
};

/** A page a plugin adds to the admin screens, or next to the channels and the guide */
export type PluginPage = {
    plugin: string
    /** The page it's a sub-page of, if any */
    parent: string | null
    id: string
    title: string
    sections: PluginSection[]
};

/** A page a plugin adds next to the channels and the guide, which the user may see, for the links to it */
export type ViewerPageLink = {
    plugin: string
    id: string
    title: string
    /** Shown as tabs on the page, next to one for the page itself */
    subPages: { id: string, title: string }[]
};
