## Android and Android TV preview

This preview keeps the Bridge 20 package, version name and version code (174). Install the APK manually over Bridge 20. If Android reports a signature conflict, keep your existing installation and back up your profile before changing builds.

| Device | Download |
| --- | --- |
| Android phone or 64-bit Android TV | `Metrolist.apk` |
| 32-bit ARM Android TV | `Metrolist-Bridge-TV-arm32.apk` |

Windows users can continue using the [stable Bridge 20 installer](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/tag/v14.1.0-bridge.20).

## Changes

- The launcher icon and player now use the Bridge chain logo. Android TV also has a new launcher banner.
- TV playback controls slide away when idle. The Material 3 seek bar moves beneath the artwork when lyrics are visible.
- Open Devices directly from the TV profile menu. Move the remote focus to preview settings. External screens still require confirmation.
- The floating TV bar shows a separator only next to navigation tabs. Its shadow follows the shape of the bar, with background blur on Android 12 and later.
- Bridge remembers the selected connection mode across restarts. Automatic startup remains a separate choice.
- Android users can enable playback alongside other apps in playback settings. System background restrictions still apply.
- The About screen credits JustMax alongside the original Metrolist team.

## Verification

The Android and desktop code compiled successfully. Both APKs passed signature verification against Bridge 20. Playback and remote navigation still need on-device testing.
