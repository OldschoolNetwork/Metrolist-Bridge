[Русский](README.ru.md) | **English**

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/bridge/bridge-dark.svg">
  <img src="docs/bridge/bridge-light.svg" width="400" alt="Metrolist Bridge">
</picture>

An independent [Metrolist](https://github.com/MetrolistGroup/Metrolist) fork. Choose music on your phone, follow lyrics on your TV and control the queue from your PC.

### Stable downloads

**[Android / TV · APK](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/latest/download/Metrolist.apk)** · **[TV · ARM 32-bit](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/latest/download/Metrolist-Bridge-TV-arm32.apk)** · **[Windows x64 · EXE](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/latest)** · [GitHub Releases](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases)

**[Bridge 24](https://github.com/OldschoolNetwork/Metrolist-Bridge/releases/tag/v14.1.0-bridge.24)** · [Choose what to transfer between Android phones](docs/phone-transfer.md#move-to-a-new-phone) via Wi-Fi or USB. Save downloaded tracks to your PC with the [ADB helper](docs/phone-transfer.md#adb-control-from-a-pc).

Bridge has its own Android package and update channel. On Windows, choose the installer ending in `.exe` under release assets. Use the ARM32 APK for a TV with 32-bit ARM.

## Features

| Feature | Android phone | Android TV | Windows |
| --- | --- | --- | --- |
| My Wave | Yes | Yes | Yes |
| AutoMix | Yes | Hardware dependent | Yes |
| Playback controls | Touch | Remote | Mouse and keyboard |
| Device linking | Show or scan QR | Show QR | Show QR |
| Full screen with auto-hiding controls | External display | Yes | Yes |
| ADB installation | Install on TV | Receive APK | Install on phone or TV |

**My Wave** combines familiar music and new recommendations in a continuous queue. **AutoMix** plans the transition between tracks and blends them together. If AutoMix is unavailable on a low-memory TV, use crossfade.

**Bridge** on Android supports proxy and VPN modes. You can configure automatic startup separately. On Windows, you can save proxy test results, use a Windows VPN profile or connect through a running local Tor client.

### Pure Black and Ambient Glow

In the Pure Black theme on Android phones, soft light from the cover artwork fades into black across the player and menus. The colors follow the current track. Open Appearance to choose a fixed color, including white, or switch the glow off.

### Visual casting

Send an Apple Music-style player to your TV with cover art, track details, synchronized lyrics and a progress bar. The background follows the artwork. With a separate Miracast display, the phone stays available as a remote. For Chromecast, enable video streaming in Google Cast.

### Three ways to play on TV

![Casting options](docs/bridge/cast.svg)

- **Metrolist TV** supports queue control and synchronized lyrics. Install Bridge on both devices and allow incoming connections on the TV.
- **Google Cast** works with a Chromecast receiver. Enable video streaming to see the player and lyrics. Video may add a few seconds of delay.
- **Miracast** can display a separate player if your phone supports a secondary display. Screen mirroring behavior depends on your phone.

### Move to a new Android phone

1. Join the same Wi-Fi network on both phones. Keep both apps open until the transfer finishes.
2. **New phone** — select **Transfer from old phone** on the last setup screen or in **Devices**. Allow local network access if prompted. A QR code appears for three minutes.
3. **Old phone** — open **Devices → Scan QR code** and scan the new phone’s screen. Check the device name, approve the link and choose **Send a copy**.
4. **New phone** — confirm **Restore and restart**. This replaces the current library, account and settings. Back them up first if you need to keep them. The old phone keeps its data.

The profile can contain API keys and subscriptions. Only show the QR code to your own device. Downloaded audio files are excluded.

### Link devices and copy a profile

![Pairing steps](docs/bridge/link.svg)

1. Connect both devices to the same network. Open Devices on the TV or PC.
2. In Devices on the phone, scan the QR code and check the device name.
3. Confirm the link. To copy a profile, select transfer and approve it on the receiving device. You can skip the copy and just use playback controls.

Keep QR codes and backups private. To install from your phone, open **Android TV · Google TV** in Devices. Turn off wireless debugging after installation.

### Install from Windows on a phone or TV

1. Extract [Android SDK Platform-Tools](https://developer.android.com/tools/releases/platform-tools). In Bridge open **Devices** and expand the Android installation card. Select the extracted `adb.exe` if Bridge cannot find it.
2. **USB** — enable USB debugging, connect a data cable, approve the computer on the device and refresh the list.
   **Wi-Fi** — connect both devices to the same network. Enter the IP and connection port from Wireless debugging. For older TVs using port 5555 the IP alone is enough. If pairing is required, open the six-digit code dialog on Android and enter its separate pairing port and code in Bridge.
3. Check the target device and select Install. Bridge downloads the APK from the latest stable release and checks its SHA-256 digest and signature. A signature conflict stops the update and leaves your installation intact.
4. Turn off debugging once you are done.

## Bridge in use

Phone, Android TV and Windows screenshots from different Bridge builds, followed by animated illustrations of playback and synchronization.

<p>
  <img src="docs/bridge/phone.png" width="19%" alt="Android">
  <img src="docs/bridge/tv.png" width="75%" alt="Android TV">
</p>
<img src="docs/bridge/desktop.png" width="95%" alt="Windows">
<p>
  <img src="docs/bridge/player.gif" width="47%" alt="AutoMix">
  <img src="docs/bridge/sync.gif" width="47%" alt="Android → TV">
</p>

[Build instructions](BUILD-BRIDGE.md) · [Changes](androidApp/src/main/assets/musicbridge/changes.md) · [Original Metrolist and contributors](README.upstream.md) · [GPL-3.0](LICENSE)

Mod by **JustMax**, founder of [Oldschool Network](https://github.com/OldschoolNetwork).
