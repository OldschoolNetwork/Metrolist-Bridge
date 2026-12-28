# Metrolist Bridge 14.1.0-bridge.18

- Floating TV tabs with an integrated mini player, simpler home rows, bounded caches and smaller buffers.
- Hardware-aware AutoMix. The ARMv7 TV package uses lightweight beat detection or crossfade.
- Experimental mixed stereo streaming from a faster Android phone to a paired TV when casting an existing queue with AutoMix enabled.

- TV header player and a like action in the menu. Playback source and receiver labels.
- External display support, a landscape player for system screen mirroring and a compatibility profile for older Chromecast devices.

# Metrolist Bridge 14.1.0-bridge.17

- Device discovery no longer takes over playback. The audio device can run AutoMix during a remote session.
- Dedicated TV player with a centered cover, a side-by-side lyrics mode and a contextual menu.
- TV navigation, a compact top player and a selectable remote shortcut. Lower artwork memory use.
- Scan a profile QR or install on Android TV over Wi-Fi from the phone's device settings.
- Faster device discovery, DLNA fixes, proxy startup and lyrics typography settings.
- Updates from the Bridge fork.

# Metrolist Bridge 14.1.0-bridge.16

## Casting and connections

- Audio is routed before preparing the live stream. Phone lyrics and progress follow the estimated receiver position.
- Classic Chromecast uses a lighter stream. Xiaomi TV keeps Full HD.
- Bridge now supports subscriptions, server tests and embedded Xray. Use the app proxy or connect Android VPN. Disconnect to restore your previous route.

## AutoMix 4.0 and Metrolist TV

- AutoMix checks percussion before applying a fading drum loop or echo. Turn off DJ FX for dry transitions. The mixing indicator covers tempo recovery.
- Improved preloading for mixed playlists and likes. Optional DJ ordering uses timed lyric phrases and known tempos. Offline next-track announcements are also opt-in.
- Metrolist TV sends player video, lyrics, translations and mixed audio to a Chromecast TV on the same local network with a few seconds of delay. Turn it off for speakers.
- Expanded phone controls and separate settings for downloads.

## AutoMix 3.0 and offline listening

- AutoMix detects silence and compares beats, levels and notes around potential transitions. A fading bass loop can carry the groove into sparse intros. Tempo recovers over 16 or 32 beats.
- Playback settings show which analysis ran and why a local fallback was used. Cloud suggestions can include an effect. The device keeps up to 250 cue decisions without audio or API keys, and pauses requests to a rate-limited model for 15 minutes.
- Home settings can restore Personal Mix. My Wave rotates artists and reduces repeats of recent or skipped tracks.
- Download 50 to 500 tracks from the wave menu. Collection continues in the background. Saved wave opens available tracks from the last selection. Offline waves use downloads and cached audio. A banner shows when the connection is unavailable.
- AI playlists have clearer instructions and a larger response budget. Complete entries can be recovered from truncated replies. Casting includes the wave type in the track title.

## AutoMix update

- On-device Beat This! analysis now runs alongside bass and midrange phrase matching. Faster analysis and reuse of beat grids help prepare the transition ahead of time.
- Compatible tracks exchange bass on a selected beat. The player checks timing drift during transitions. A short cut is possible for clashing tempos. Timing varies by song pair.

- The muted lead-in compensates for audio startup latency. The player fine-tunes synchronization from both media clocks.
- Optional cloud analysis in playback settings is off by default. When enabled, Gemini or OpenRouter receives up to 60 seconds from each song, about 5.1 MB per pair. Provider charges may apply. Turn it off to use Beat This! locally.
- Translation, Wave seeds, AI Playlist and AutoMix use independent model selectors. Keys are remembered per provider.

### My Wave

- Tap the Wave heading in the player to switch moods, activities, artists or events. Filters have individual colors and icons.
- Holiday radio keeps adding recommendations from YouTube Music. With all languages enabled, the opening alternates international and CIS songs. Radio can run out of music if the network is unavailable or no matching tracks remain.
- All Wave modes support a language allowlist and blocklist. Detection uses lyrics or song titles and can make mistakes. Unknown languages pass the blocklist only.
- AI can pick the starting songs for a radio session once. AI Playlist is a separate, finite selection. Improved parsing of JSON and annotated responses, song matching and error messages.

### Player

- AutoMix 2.0 chooses transitions using beat alignment, energy or live level changes independently of the standard crossfade slider. Added frequency blending, reverb and a beat loop for compatible transitions.
- The translation button keeps its full label in gray while waiting for the model.

# Metrolist Bridge 14.1.0-bridge.15

### Settings and translation

- Open MP3 and other supported audio files from an Android file manager. Open the file again if temporary access expires.
- Open Settings → Bridge and network for routing, proxy setup and diagnostics. Find music import in Backup and restore and the changelog in About.
- New AI lyrics translation now requests a fresh translation. You can dismiss the menu during generation, cancel with the close icon or retry after an error.
- Switching on translation shows progress immediately. In-app downloads retain completed translations and original lyrics when clearing the lyrics cache. Select the same language and mode to read them offline. This is separate from MP3 export.

### Listening

- DJ fade compares up to a minute from the end and start of each pair. Beat positions, tempo and energy determine the cue and overlap. Turn off skip silence. Direct streaming may use additional data. Other sources use the regular crossfade.
- PCM volume ramps reduce system volume calls during fades. Added a check for concurrent media playback on Android 8+.
- Wrapped chapters last 24 seconds. Pause the slideshow while music keeps playing. Highlights are selected by audio energy.

### My Wave

- Play or pause directly on the card. Choose moods, activities, events, seasonal sets and artists. The duration limit can be disabled.
- AI playlist uses the generative model selected for lyrics. The prompt and number of tracks go to that provider. Choose 1–50 songs. Search results depend on YouTube Music. Save the queue to a playlist in Wave settings.
- Not interested hides songs in the personal wave and reduces similar suggestions. Artist exclusion applies only to this artist. Manage these choices and dislikes in Library.

### Library and downloads

- Export songs, selections, albums, playlists and discographies to MP3, including existing downloads. Optional embedded lyrics use USLT when available. The [L] filename variant keeps existing files intact.
- Collection runs in the background with a progress notification and cancel action after confirmation.
- On device shows local music after Android grants audio access.

### My Wave

- Start the radio on Home. Tap the gear to set discovery and maximum length (10 minutes by default).
- Likes and at least two plays of 60% or more seed YouTube Music radio. Skips and recent plays affect selection. Disliked, blocked and unknown-length tracks are excluded.

### Downloads

- Collect all albums from the artist menu and confirm the track count.
- Save tagged MP3 copies to Music/Metrolist on Android 10 or newer. Artwork and album tags depend on source metadata.
- Playback settings include automatic MP3 export, liking finished downloads and removing app downloads on unlike. Exported files remain in Music.
- Retry incomplete downloads with a different stream strategy.

### Audio and lyrics

- Look up album art for visible music videos before playback.
- Crossfade has extra headroom. DJ fade can align downloaded songs with similar tempos. Beat This! runs on-device. Turn off skip silence for beat alignment. A shimmering Mixing indicator appears between the timers during overlap.
- Gemini model discovery and request handling have changed. Import a compatible .litertlm model for offline translation with Gemma.
- When Lyprio credentials are unavailable, use lrc.red and LRCLIB.

### Metrolist 14.1.0

Wrapped, new widgets, scheduled backups, word-level lyrics and Bluetooth fixes. [Upstream release notes](https://github.com/MetrolistGroup/Metrolist/releases/tag/v14.1.0).
