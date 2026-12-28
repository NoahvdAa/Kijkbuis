# Running Kijkbuis with Docker

The image builds the frontend and the backend, and runs the backend with ffmpeg. The backend serves the frontend
itself, so there's one port to expose: 6742. The config and the database live in `/data`.

## Build

From the root of the repository:

```sh
docker build -t kijkbuis .
```

## First start

Kijkbuis runs as UID 1000, so give it a data directory it can write to:

```sh
mkdir data && sudo chown 1000:1000 data
docker run --rm -v ./data:/data kijkbuis
```

This writes `data/kijkbuis.toml` and stops. Fill in at least:

- `[server] public-url`: the URL people reach Kijkbuis on, such as `https://tv.example.com`. Register
  `<public-url>/api/auth/callback` as the redirect URI with your identity provider.
- `[auth]`: the `issuer`, `client-id` and `client-secret`, and which groups get which privileges. To let everyone
  change the quality without being in a group, use `transcode = ["*"]`. Admin can only be given to groups.

Leave `frontend-dir` empty: the image serves its own frontend.

## Run

```sh
docker run -d --name kijkbuis --restart unless-stopped -p 6742:6742 -v ./data:/data kijkbuis
```

Or with Compose:

```yaml
services:
  kijkbuis:
    build: .
    restart: unless-stopped
    ports:
        - "6742:6742"
    volumes:
        - ./data:/data
```

## Things to know

- Put a reverse proxy with HTTPS in front. Login cookies are only marked Secure when `public-url` starts with
  `https://`. Starting a channel can take up to the startup timeout (20 seconds by default), so don't let the proxy
  time out sooner.
- Transcoding (lower qualities, unsupported codecs, interlaced channels) runs libx264 on the CPU, once per viewer.
  Large channels such as 4K take a lot of it. To keep those from being transcoded at all, set
  `transcoding.max-source-height`, e.g. to `1080`, which allows up to 1920x1080, or 1080x1920 for portrait channels.
  That goes by the size a channel has when it's started, not by its name or group, so channels that are only 4K some
  of the time are covered.
- Audio is always converted to AAC, which is cheap next to video. Channels with several audio tracks (up to 8) have
  each converted, so viewers can switch between them.
- Outside Docker, build the frontend with `npm run build` and point `server.frontend-dir` at `frontend/dist`.
- Plugins that come with Kijkbuis are on to begin with. Others go in `data/plugins`, which Kijkbuis creates on its
  first start, and are off until an admin turns them on. Changes take effect when Kijkbuis restarts, see
  [plugins.md](plugins.md). Every plugin keeps its data in a directory named after it in `data/plugins`.
- Admins can only upload plugins when `plugins.allow-uploads` is `true`. A plugin can do anything Kijkbuis can, so that
  lets any admin run code on the server.
- If a plugin keeps Kijkbuis from working, set the environment variable `KIJKBUIS_SAFE_MODE=true` to start without
  any plugins, and turn it off on the admin screens.
- Outside Docker, `./gradlew :server:distZip` builds Kijkbuis with its built-in plugins into
  `server/build/distributions`. Unpack it and run `bin/kijkbuis` with the path to the config.
- Scripts can use the API with a key instead of logging in, which anyone can make on their account page. For example,
  an admin's key can refresh a playlist and its guide when the provider has a new EPG. The playlist's ID is at the end
  of its URL on the admin screens:

  ```bash
  curl -X POST -H "Authorization: Bearer kijkbuis_..." https://kijkbuis.example.com/api/playlists/<id>/refresh
  ```

  A key can do everything its owner can, so an admin's is worth as much as their login. Kijkbuis only learns about
  changes in the identity provider when someone logs in, and scripts don't. To cut someone off right away, sign them
  out on the Users page, which revokes their keys too.
- Kijkbuis currently does NOT re-use connections to a source, nor does it provide a way to limit the number of
  concurrent viewers for a playlist. If you have a source that can only handle a few connections, consider putting a
  proxy in front of it that does connection pooling, like [Dispatcharr](https://github.com/dispatcharr/dispatcharr).
