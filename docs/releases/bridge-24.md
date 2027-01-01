## Move to a new Android phone

Choose what to copy in **Devices → Move between phones**. You can also start on the last setup screen of a new phone. Select the library (including playlists and likes), app settings, accounts and API keys, Bridge subscriptions, or downloaded tracks. Accounts, subscriptions and audio are opt-in.

- **Wi-Fi** · Choose Send on the old phone. Choose Receive on the new one, scan the old phone’s QR code and review the selection.
- **USB via PC** · Connect both phones to a trusted computer with USB debugging enabled. The included [command-line helper](https://github.com/OldschoolNetwork/Metrolist-Bridge/blob/v14.1.0-bridge.24/docs/phone-transfer.md) relays the transfer without saving a profile on disk. You can also export just the downloaded tracks to a folder and import them later.

Use Bridge 24 on both phones for selective transfers. A separate Bridge 23 compatibility option still receives a full profile without audio. **Back up the destination first.** A library transfer replaces its database. A profile transfer restarts Bridge. A tracks-only transfer keeps the existing library and skips duplicate downloads. Only completed downloads in supported Metrolist storage are included, not the streaming cache or unrelated local media.

## Devices

Pairing and migration now have distinct entry points. Cast controls scroll with the device list. Android uses your chosen name and recognizes Galaxy S25 models.

| Platform | Download |
| --- | --- |
| Android phone or 64-bit Android TV | `Metrolist.apk` |
| 32-bit ARM Android TV | `Metrolist-Bridge-TV-arm32.apk` |
| Windows x64 | `metrolist-installer-windows-x64-14.1.0-bridge.24.exe` |
| PC helper for USB transfers | `bridge_transfer.py` |

Android version code 178. Close Bridge before updating Windows. The installer is unsigned. Verify downloads with `SHA256SUMS.txt`.
