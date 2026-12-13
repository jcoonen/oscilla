# Privacy Policy for Oscilla

**Effective Date:** December 13, 2026

Oscilla is an open-source, 100% on-device digital watch accuracy tracker. We do not collect, store, sell, or share personal information.

## Camera Access
- Oscilla requests access to your device camera solely to detect second transitions on your digital watch display and read the digits on-device.
- Camera video frames are processed strictly in memory (RAM) on your device and are never uploaded, transmitted, or shared with any external server.

## Local Storage, Photos & Device Backups
- Your watch list, accuracy measurements, and any watch face photos you select via the Android Photo Picker are stored locally on your device in app-private storage (Room database and local WebP/PNG files).
- If Android Auto Backup or Device-to-Device Transfer is enabled in your device settings, Android automatically includes Oscilla's local database and watch photos in your encrypted personal Google Account backup so your collection restores automatically when reinstalling or switching phones. You can turn this off anytime in Android System Settings.
- You can export your measurements as CSV or delete any watch or measurement at any time. Uninstalling the app removes all locally stored app data.

## Network Access
- Oscilla uses internet access solely to synchronize an accurate reference clock by querying public SNTP servers over UDP port 123 (`time.google.com`, `time.cloudflare.com`, `time.nist.gov`, `pool.ntp.org`), falling back to reading standard HTTPS `Date` headers (`time.google.com`, `cloudflare.com`, `google.com`) if UDP port 123 is blocked.
- No user identifiers, watch records, photos, analytics, or telemetry are sent over the network by Oscilla.

## Third-Party Services, Ads & Analytics
- Oscilla contains no advertisements, no user accounts, no cloud backend, and no analytics, telemetry, or third-party ML SDKs.
- All watch digit recognition runs 100% locally on your device using Oscilla's built-in 7-segment reader.

## Contact
If you have questions about this privacy policy, email [jeff@jeffcoonen.com](mailto:jeff@jeffcoonen.com) or open an issue on the Oscilla GitHub repository.
