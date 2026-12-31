## Android and Android TV

Bridge 22 makes the fixes from Bridge 21 Revision 2 available through the in-app update checker. The Android version code increases from 175 to 176. Install over your current Bridge app to keep your data.

- Select another server while connected. Bridge reconnects in the same proxy or VPN mode. A brief interruption is possible.
- Server latency results survive app restarts. Cancelling a test preserves previous results for unfinished probes.
- Diagnostics remembers the last successful speed test for each connection and shows when it was measured.

## Windows

The Windows build carries the same release number and includes the ADB installer introduced in Bridge 21. There are no new Windows playback or networking changes in this release. Close Bridge before running the unsigned installer.

## Downloads

| Device | File |
| --- | --- |
| Android phone or 64-bit Android TV | `Metrolist.apk` |
| 32-bit ARM Android TV | `Metrolist-Bridge-TV-arm32.apk` |
| Windows x64 | `metrolist-installer-windows-x64-14.1.0-bridge.22.exe` |

Use `SHA256SUMS.txt` to verify your download. The source archives include the Android fixes.
