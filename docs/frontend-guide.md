# Kijkbuis frontend guide

How a frontend talks to the Kijkbuis backend. This covers the flow and the endpoints, not every field: the backend's
handlers document the details.

## Basics

- The frontend is served from the same origin as the API, so the session cookie is sent automatically. During
  development, proxy `/api` and `/live` to the backend (port 6742 by default), e.g. with Vite:
  ```js
  server: { proxy: { '/api': 'http://localhost:6742', '/live': 'http://localhost:6742' } }
  ```
- Requests and responses are JSON. Errors look like `{ "error": "A message you can show the user" }`, with a fitting
  HTTP status. A `401` anywhere means the user isn't logged in (anymore).
- Timestamps are ISO 8601 in UTC, such as `2026-10-26T20:00:00Z`.

## 1. Logging in

Logging in goes through SSO, and the backend handles the whole flow.

1. On startup, call `GET /api/me`.
   - `200` returns the user: `{ id, username, displayName, privileges, groups }`.
   - `401` means not logged in: send the browser to
     `/api/auth/login?redirect=<current path>`. After logging in, the user lands back on that path.
2. Use `privileges` to decide what to show:
   - `admin`: the admin screens
   - `transcode`: the quality picker
3. To log out, call `POST /api/auth/logout` (responds `204`). This only ends the Kijkbuis session, not the one at the
   identity provider. It also stops the streams this session started; the user's other devices keep theirs.

## 2. Channels and what's on

- `GET /api/channels` lists every channel the user can watch, in playlist order. Add `?playlist=<id>` for one
  playlist. Each channel has:
  `id, playlistId, name, group, logoUrl, channelNumber, tvgId, epgChannelId, now, next`
- `logoUrl` is `null` or a path on Kijkbuis (`/api/channels/<id>/logo?v=…`), which fetches the logo from wherever the
  playlist says, since browsers can't always reach that. The version changes with the logo, so it can be cached for
  good. It responds `502` if the logo can't be loaded; show something else in its place.
- `now` and `next` are programmes or `null`. A programme looks like
  `{ startsAt, endsAt, title, subtitle, description, category, iconUrl, posterUrl, backdropUrl }`.
- The images come straight from the EPG, any of them can be `null`. `posterUrl` is portrait, `backdropUrl` is
  landscape (a backdrop, or else a still from the programme), and `iconUrl` can be any shape. Load them with
  `referrerpolicy="no-referrer"`, since some image hosts refuse requests from other sites.
  Fetch the list again when `now` ends to keep it current.
- `GET /api/channels/<id>` returns a single channel, in the same shape.
- `GET /api/playlists` returns `{ id, name, channelCount }` per playlist, handy for grouping channels.

## 3. The guide

`GET /api/guide?from=<time>&to=<time>` returns the programmes in a time window:

```json
{ "from": "...", "to": "...", "channels": { "<channel id>": [ { "startsAt": "...", "title": "...", ... } ] } }
```

- The window defaults to the next 6 hours and can be at most 48 hours, so load more as the user scrolls.
- Optional filters: `playlist=<id>`, and `channel=<id>`, which may be repeated.
- Channels without programmes in the window are left out.

## 4. Watching a channel

### Start a stream

First find out which video codecs the browser can play:

```js
const candidates = { h264: 'avc1.640028', hevc: 'hvc1.1.6.L120.90', av1: 'av01.0.08M.08' };
const videoCodecs = Object.entries(candidates)
    .filter(([, codec]) => MediaSource.isTypeSupported(`video/mp4; codecs="${codec}"`))
    .map(([name]) => name);
```

Then start the stream:

```js
const response = await fetch('/api/streams', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ channelId, quality: 'auto', videoCodecs }),
});
const stream = await response.json();
// { id, channelId, playlistUrl, quality, transcoding, sourceVideoCodec, sourceInterlaced, sourceWidth, sourceHeight,
//   sourceFrameRate, outputVideoCodec, outputWidth, outputHeight, outputFrameRate, averageBitrateKbps, ffmpegSpeed,
//   tooLargeToTranscode, sourceHasAudio, audioBitrateKbps, audioTracks }
```

The request only returns once the first segment is ready, which usually takes a few seconds. Show a loading state in
the meantime.

When `quality` is `auto`:
- Video the browser can play is passed through untouched.
- Anything else is transcoded to H.264, if the user has the `transcode` privilege.
- Interlaced video is transcoded to deinterlace it, since browsers show it with combing. Users without the `transcode`
  privilege get it passed through.
- `transcoding` in the response tells you whether it's transcoded.

Admins can set a size limit for transcoding (`transcoding.max-source-height` in the config), since large channels such
as 4K take a lot of CPU. A channel over the limit is never transcoded, and has `tooLargeToTranscode` set:
- It's passed through if the browser can play it, whatever `quality` was asked for. `quality` in the response is the
  one the stream plays at, so it's `auto` then.
- It isn't deinterlaced, and it can't be started (`422`) if the browser can't play its video.
- That goes by the size the channel has as the stream starts, so the same channel can be over the limit one time and
  under it the next.

### Play it

Play `stream.playlistUrl` (HLS with fMP4 segments) with [hls.js](https://github.com/video-dev/hls.js), or natively
where hls.js isn't supported:

```js
if (Hls.isSupported()) {
    const hls = new Hls();
    hls.loadSource(stream.playlistUrl);
    hls.attachMedia(video);
} else if (video.canPlayType('application/vnd.apple.mpegurl')) {
    video.src = stream.playlistUrl;
}
```

The playlist URL contains a secret token and works without the session cookie. So you can also hand
`location.origin + stream.playlistUrl` to VLC, a Chromecast or AirPlay.

### Stop it

- Call `DELETE /api/streams/<id>` when the player closes or switches channel.
- When the page is closed, use `fetch(url, { method: 'DELETE', keepalive: true })`.
- Streams that nobody requests anything from are stopped automatically after the idle timeout (30 seconds by
  default). That can also happen to a long-paused player. If segments start returning `404`, start a new stream.

### When starting fails

| Status | Meaning                                                                                                   |
|--------|-----------------------------------------------------------------------------------------------------------|
| 403    | The user picked a profile without the `transcode` privilege                                               |
| 404    | The channel doesn't exist                                                                                 |
| 422    | The browser can't play the channel's codec, and the user may not transcode or the channel is too large to |
| 502    | The channel couldn't be started, e.g. because the provider is down                                        |
| 504    | The channel took too long to start                                                                        |

The `error` message is fine to show as is.

### Picking a quality

- `GET /api/profiles` returns the qualities `{ id, name, width, height, bitrateKbps }`. Only show the picker to users
  with the `transcode` privilege.
- A profile is a 16:9 box: channels are scaled down to fit in it, keeping their aspect ratio, and never up. For
  portrait channels the box is on its side, so 720p is 720x1280 for those. So only offer a profile when the channel
  reaches it: `max(sourceWidth, sourceHeight) >= width || min(sourceWidth, sourceHeight) >= height`. `sourceWidth` and
  `sourceHeight` are the size the channel is shown at, so channels with non-square pixels (720x576 shown as 16:9 is
  1024x576) and any aspect ratio work out. They're `null` if unknown.
- Don't offer any profile when the stream has `tooLargeToTranscode` set: picking one gets the channel at its own
  quality anyway. Keep the quality the user picked earlier for the next channel, though.
- To switch quality:
  1. Start a new stream with `quality: '<profile id>'`.
  2. Switch the player over to it.
  3. Stop the old stream.

### Audio only

`quality: 'audio'` leaves the video out, for listening on a slow or metered connection. Nothing is transcoded for it,
so it doesn't take the `transcode` privilege, and it works for channels whose video the browser can't play.

- Only offer it when the channel has both video and sound: `sourceVideoCodec !== null && sourceHasAudio`.
- A channel without sound plays with its video anyway. Its `quality` in the response is `auto` then, like for a
  channel that's too large to transcode.
- A channel without video (`sourceVideoCodec` is `null`), such as a radio channel, is audio only whatever was asked
  for, so there's no quality to pick. Its `quality` is only `audio` if that's what was asked for.
- `audioBitrateKbps` is what the sound of any stream takes, which is all an audio only stream takes.
- There's no picture, so show something in its place, such as the channel's name.
- The audio tracks can be switched like those of any other stream.

### Picking an audio track

Some channels have several audio tracks, such as other languages or audio description. `audioTracks` lists the ones
the viewer can switch between, as `{ language, audioDescription }`:

- `language` is the code the channel labels the track with, such as `dut`, `nld` or `eng`, or `null` if it doesn't.
  `new Intl.DisplayNames(['en'], { type: 'language' }).of(code)` turns it into a name. `qaa` is often the original
  language.
- `audioDescription` is whether the track describes what's on screen, for people who can't see it.
- The list is empty when there's nothing to switch between, which is for channels with one audio track or none.

Each track has its own playlist, so switching doesn't need a new stream. The tracks are in the playlist's audio group
in the same order: set `hls.audioTrack` to the track's index, or enable it in `video.audioTracks` where the browser
plays HLS itself. hls.js only knows the tracks once it has loaded the playlist (`Hls.Events.AUDIO_TRACKS_UPDATED`).
The first track plays unless another is picked. A new stream of the same channel, such as for another quality, starts
with the first track too, so switch it again if the viewer picked another.

### Showing captions

Some channels have CEA-608 captions (closed captions) inside their video. They come along in the video when it's passed
through or transcoded, so there's nothing about them in the API: not even ffmpeg lists them until it decodes some. Only
the player can tell, once it finds text in there. It can take a while, on channels that only have captions for some
programmes. An audio only stream has none, since they're left out with the video.

hls.js reads them, but only adds them to a text track of its own after appending video on its own, which never happens
for streams with their audio in the same segments. Have it hand them over instead, and put them in your own track:

```js
const hls = new Hls({ renderTextTracksNatively: false });
const sets = new Map();
hls.on(Hls.Events.CUES_PARSED, (event, { type, cues, track }) => {
    if (type !== 'captions') {
        return;
    }
    // hls.js calls the sets of captions textTrack1 to textTrack4
    if (!sets.has(track)) {
        sets.set(track, video.addTextTrack('captions', track.replace('textTrack', 'CC')));
    }
    for (const cue of cues) {
        // hls.js counts the rows of the picture from 1, but lines count from 0
        cue.line--;
        sets.get(track).addCue(cue);
    }
});
```

- Set `track.mode` to `showing` or `hidden` to turn them on or off. A hidden track still gets its cues, and fires
  `cuechange`, so that's a good moment to offer a captions button.
- A video can have up to four sets of captions, CC1 to CC4, such as a second language. hls.js only knows their numbers,
  so that's all there is to call them. Show the lowest one unless the viewer picks another: which set has text first
  depends on when the stream starts, so going by that shows another set after every new stream.
- Browsers fit fewer than 15 rows at the size they give captions by default, and move a row that doesn't fit to a free
  line, which is above the row it should be under. A slightly smaller `video::cue { font-size: 90%; }` avoids that.
- Hide the track before removing cues, for example when the stream stops. Browsers keep showing captions that are on
  screen when they're removed from a track that's showing.
- A stream can play for days, so remove cues that showed a while ago.

Teletext, DVB and WebVTT subtitles aren't supported yet.

### Multiview

Each tile is simply its own stream: start, play and stop them independently, and mute all but one. For small tiles,
consider picking a lower quality if the user may transcode.

## 5. Plugin sections

Plugins can add sections to some pages. `GET /api/ui/<slot>` returns them for the current user, where the slot is
`account` or `admin-overview` (admins only, `403` otherwise):

```json
[ { "plugin": "watchhistory", "title": "Recently watched", "components": [ ... ] } ]
```

Each component has a `type`:

| Type    | Fields                                                                                          |
|---------|-------------------------------------------------------------------------------------------------|
| `text`  | `text`, with line breaks to keep                                                                |
| `stats` | `stats`: `{ label, value }` each                                                                |
| `list`  | `items`: `{ title, subtitle, description, detail, time, imageUrl, watch }` each, `emptyText` for an empty list, and `layout` |
| `table` | `columns` (headings), `rows` (a cell per column each), and `emptyText` for an empty table       |
| `form`  | `action`, `inputs`, `submitLabel` and `successText`, see below                                  |

A form's inputs all have `type`, `name`, `label` and `help`, plus:

| Type        | Fields                                                       | Sent as                                 |
|-------------|--------------------------------------------------------------|-----------------------------------------|
| `text`      | `value`, `placeholder`, `required`, `maxLength`, `multiline` | A string                                |
| `number`    | `value`, `min`, `max`, `unit`, `required` (whole numbers)    | A number, or `null` if left empty       |
| `checkbox`  | `value`                                                      | `true` or `false`                       |
| `select`    | `value`, `options`: `{ value, label }` each                  | The picked option's `value`             |
| `dateRange` | `value`: `{ from, to }` or `null`, `required`                | `{ from, to }`, or `null` if left empty |

A date range's days are dates such as `2026-10-30`, both included. Send both or neither, with `to` no earlier than
`from`.

To save a form, POST a JSON object with each input's value under its `name` to `action`, which is
`/api/plugins/<plugin id>/<action>`. `204` means it's saved: show `successText` and load the sections again. Otherwise
show the `error` message: `400` is the plugin saying what's wrong with the values, and `404` means the plugin doesn't
handle the form (anymore).

When saving a form or loading a plugin's page (see "Plugins" below), send the browser's time zone in an `X-Time-Zone`
header, such as `Europe/Amsterdam` (`Intl.DateTimeFormat().resolvedOptions().timeZone`). Plugins use it to tell which
days the user means. Without it, they get the server's.

- Everything is plain text. A list's `emptyText`, and an item's `subtitle`, `description`, `detail`, `time`, `imageUrl`
  and `watch` can be `null`.
- A list's `layout` is `rows`, for items below each other, or `carousel`, for cards side by side with the image on top,
  which scroll sideways. Show layouts you don't know as rows.
- A table cell is text, a number, `{ time }`, `{ watch }` or `null`. Show numbers in the viewer's format, lined up on
  the right if their column has nothing else, and times in the viewer's time zone.
- `watch` is a channel's ID. Show a Watch button that plays it, like picking it from the channels.
- Show `time` in the viewer's time zone. `imageUrl` is always http(s); load it with `referrerpolicy="no-referrer"` and
  show it as a 16:9 thumbnail.
- Skip component types you don't know. If the request fails, show the page without the sections.

### Pages next to the guide

Plugins can also add pages of their own next to the channels and the guide.

- `GET /api/pages` lists the ones the user may see, in order: `{ plugin, id, title, subPages }`, with `subPages` as
  `{ id, title }`. Link to them next to the channels and the guide, and show a page's sub-pages as tabs on it, next
  to one for the page itself.
- `GET /api/pages/<plugin id>/<page id>` puts a page together, and `/api/pages/<plugin id>/<page id>/<sub-page id>`
  a sub-page. They work like a plugin's admin pages (see "Plugins" below), filters included, but any logged-in user
  the plugin lets see them can load them. Everyone else gets a `404`.

## 6. Admin screens

These require the `admin` privilege.

### Playlists

| Endpoint                             | Does                                                                    |
|--------------------------------------|-------------------------------------------------------------------------|
| `GET /api/playlists`                 | Lists playlists, with URLs and refresh status for admins                |
| `POST /api/playlists`                | Adds a playlist: `{ name, url, epgUrl?, refreshIntervalMinutes? }`      |
| `PATCH /api/playlists/<id>`          | Changes the fields you send. `"epgUrl": null` clears it                 |
| `DELETE /api/playlists/<id>`         | Removes a playlist and its channels                                     |
| `POST /api/playlists/<id>/refresh`   | Reloads the channels now, and then the EPG                              |

Things to know:
- Adding a playlist, changing its URL and refreshing it all respond once the channels are loaded. A problem with the
  URL shows up in `lastRefreshError`.
- The EPG then loads in the background. Poll the playlist while `epgRefreshing` is `true`, and show
  `epgLastRefreshError` if it's set.
- Scheduled refreshes only download the EPG if the EPG server says it changed. Refreshing by hand always downloads
  it again.
- `activeEpgUrl` is the EPG URL that's actually used: `epgUrl` if set, otherwise the one the playlist advertises
  (`detectedEpgUrl`).
- `refreshIntervalMinutes` defaults to 720 (12 hours), and can be anything from 5 to 10080.

### Fixing the EPG for a channel

When a channel shows no programmes, its tvg-id probably doesn't match the EPG:

1. `GET /api/playlists/<id>/epg-channels` lists the EPG's channels as `{ id, displayName, iconUrl }`. Let the admin
   pick one.
2. `PATCH /api/channels/<id>` with `{ "epgChannelId": "<picked id>" }` maps the channel to it. Use `null` to go back
   to the tvg-id. The EPG reloads in the background afterwards.

Admins also see `streamUrl` and `epgChannelOverride` on channels.

### Who's watching

- `GET /api/streams` lists every running stream, the longest running first. Each one is a stream as described above,
  plus `channelName`, `channelLogoUrl`, `startedAt`, `user` (`{ id, username, displayName, privileges, groups }`) and
  `memory`: `{ files, bytes }`, what the stream keeps in memory (its segments, init files and playlists).
- The `source*` fields describe what the channel sends, and the `output*` fields the video the viewer gets, which only
  differs when it's transcoded. The `output*` fields are `null` without video. `averageBitrateKbps` is what the viewer
  downloads on average since the stream started, video and sound together (`null` until the first segment).
- `ffmpegSpeed` is how fast ffmpeg got through the channel over the last minute, compared to real time (`null` for
  the first half minute). It's about 1 while ffmpeg keeps up, and lower when it falls behind, such as when transcoding
  needs more CPU than there is.
- Admins can stop anyone's stream with `DELETE /api/streams/<id>`. The viewer's player then gets `410 Gone` for its
  files (for 10 minutes), and should show the error instead of starting a new stream like it would after a `404`.

### Users

- `GET /api/users` lists everyone who ever logged in, most recently seen first: `{ id, username, displayName,
  privileges, groups, createdAt, lastSeenAt, sessionCount, apiKeyCount }`. `lastSeenAt` is when they last used
  Kijkbuis, which includes watching a stream, but not other requests with their API keys. `apiKeyCount` leaves out
  expired keys.
- `DELETE /api/users/<id>/sessions` signs a user out everywhere, stops their streams, like stopping them one by one
  does, and revokes their API keys. Their groups are read again when they log back in, so this applies group changes in
  the identity provider right away.

### API keys

Keys let scripts use the API as the user who made them, by sending them as `Authorization: Bearer kijkbuis_...` instead
of the session cookie. A key can do everything its owner can.

| Endpoint                          | Does                                                                          |
|-----------------------------------|-------------------------------------------------------------------------------|
| `GET /api/me/api-keys`            | Lists the user's own keys, the newest first                                   |
| `POST /api/me/api-keys`           | Makes one: `{ name, expiresAt? }`                                             |
| `DELETE /api/me/api-keys/<id>`    | Revokes one of the user's own keys, and stops the streams it started          |
| `GET /api/api-keys`               | Lists everyone's keys, with the `userId` of their owner (admins only)         |
| `DELETE /api/api-keys/<id>`       | Revokes anyone's key, and stops the streams it started (admins only)          |

- Keys are `{ id, name, createdAt, lastUsedAt, expiresAt }`. `lastUsedAt` is `null` if it was never used, and can be a
  minute behind. `expiresAt` is `null` if it doesn't expire. Expired keys stay listed until they're revoked.
- Making a key responds `201` with the key and its `token`, which is what scripts send. It's the only time Kijkbuis
  has it, so let the user copy it right away.
- An unknown, revoked or expired key gets a `401`.

### Plugins

- `GET /api/plugins` lists every plugin Kijkbuis found, and every one that's running: `{ plugins, uploadsAllowed,
  safeMode }`. The plugins are `{ id, file, name, version, description, apiVersion, iconUrl, builtIn, running, on,
  removed, problem, pages }`, the built-in ones first. Grey out the ones that aren't `running`.
  - `on` is whether it starts when Kijkbuis starts again, so a plugin that's `running` but not `on` stops then, and
    the other way around. `removed` ones were deleted while they're running, so they stop then too. Changes only take
    effect when Kijkbuis restarts, so say so when any are waiting.
  - `id` is `null` when it can't be turned on or off, such as for a jar that isn't a plugin, or one with the ID of
    another. `file` is the jar's name, `null` for removed ones. `name` is the jar's name for jars without one.
    `version`, `description`, `apiVersion`, `iconUrl` and `problem` can be `null`.
  - `problem` says why it can't start, or didn't when Kijkbuis started, such as `it's made for Kijkbuis 2.0, this is
    Kijkbuis 1.4`. It starts with a lowercase letter, to follow something like "Can't start: ".
  - `pages` are `{ id, title, subPages }`, the pages a running plugin adds to the admin screens, with `subPages` as
    `{ id, title }`. Link to them in the admin menu, with the sub-pages below their page while it or one of them is
    open.
  - `safeMode` is whether Kijkbuis started without any plugins, because of `KIJKBUIS_SAFE_MODE`.
- `PATCH /api/plugins/<id>` with `{ "on": true }` or `false` turns a plugin on or off for when Kijkbuis starts
  again, and responds with the plugin.
- `POST /api/plugins` with a plugin's jar as the body adds it, or replaces the plugin with its ID. It's off until it's
  turned on. It responds `201` with the plugin, `400` with an `error` saying why it's not a plugin Kijkbuis can load
  or can't be uploaded, `413` if it's over 50 MB, or `403` if `uploadsAllowed` is `false`.
- `DELETE /api/plugins/<id>` deletes a plugin that isn't `builtIn`, keeping its data. Add `?data=true` to delete
  its data too, which only works when it isn't running. `409` says why it can't be deleted.
- `iconUrl` is a path on Kijkbuis (`/api/plugins/<id>/icon?v=…`). Any logged-in user can load a running plugin's,
  and admins the others' too. The version changes with the icon, so it can be cached for good.
- `GET /api/plugins/<id>/pages/<page id>` puts a page together: `{ plugin, parent, id, title, sections }`, with
  sections like the ones in "Plugin sections". Pass what's filled in in its filters as the query, such as
  `?days=30&user=noah`. For a sub-page, add its ID: `/api/plugins/<id>/pages/<page id>/<sub-page id>`. `parent` is the
  page's ID then, and `null` otherwise.
- A page's sections can have a `filter` component: `{ type: "filter", inputs, submitLabel }`, with inputs like a
  form's. Applying it opens the page again with each input's value in the query: checkboxes as `true` or `false`, date
  ranges as their days with two dots in between (`period=2026-10-01..2026-10-30`), and other inputs left out when
  they're empty. Keep the query in the page's URL, so lookups can be bookmarked.
