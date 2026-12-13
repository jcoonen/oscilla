# Oscilla

**Oscilla** is an open-source, 100% on-device digital watch accuracy tracker for Android (`minSdk 35`).

Point your phone's camera at any digital watch and Oscilla automatically locks onto the sub-frame 1-second LCD transition, reads the displayed time on-device, compares it against an atomic reference clock, and plots your watch's long-term drift rate—with zero cloud backend, accounts, or API keys.

## Features

- **Deterministic Optical 1 Hz Locking**: Registers handheld 60 fps Camera2 frames sub-pixel via 2D FFT phase correlation + Gauss-Newton alignment, automatically locates the ticking seconds region, and fits the sub-frame LCD transition ramp using hardware sensor timestamps (`SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME` + mid-exposure compensation).
- **On-Device 7-Segment & Multi-Second Sequence OCR**: Combines adaptive local thresholding, multi-shear deskewing, and `+1 s` sequence consensus in pure Kotlin—supporting both positive and inverted LCD displays with zero third-party ML SDKs.
- **Macro Lens & Anti-Glare Torch**: Automatically discovers close-focus physical lenses via Camera2 `OutputConfiguration.setPhysicalCameraId`, pairs `CONTROL_ZOOM_RATIO` with `CONTROL_AF_MODE_MACRO`, and offers tunable torch brightness (`FLASH_STRENGTH_LEVEL`) to minimize crystal glare.
- **Atomic Reference Clock**: Syncs over UDP SNTP (`time.google.com`, `time.cloudflare.com`, `time.nist.gov`, `pool.ntp.org`) with HTTPS `Date` header fallback and RTT midpoint compensation, displaying a live sub-second sweep bar at the top of your Watch Vault for setting watches accurately.
- **Watch Vault, Second Equivalence & Drift Charts**: Tracks multiple watches with photos, time-since-last-measurement freshness indicators, watch reset baseline epoch tracking, OLS daily/monthly drift rates, second-equivalence ratios (`1 watch second = X true seconds`), interactive multi-watch charts, high-resolution PNG graph export/sharing, CSV export/import, and Android Auto Backup / Device-to-Device Transfer restore.
- **Tick Rate Lab (Experimental)**: Continuously tracks consecutive tick crossings over extended runs to fit live tick period, ppm, and 95% confidence margins alongside your watch's historical drift data.

## Privacy & Support

Oscilla runs on-device with no cloud backend, user accounts, or ads. Camera frames are processed strictly in memory and never leave your phone.
- Privacy Policy: [https://www.jeffcoonen.com/oscilla/privacy](https://www.jeffcoonen.com/oscilla/privacy) ([PRIVACY_POLICY.md](PRIVACY_POLICY.md))
- Support: [jeff@jeffcoonen.com](mailto:jeff@jeffcoonen.com)

## Building from Source

Requires Android Studio (JDK 17+) and Android SDK 36 (Android 15 / API 35+ device with Camera2 required to run):

```bash
# Run all unit tests and build the debug APK
./gradlew testDebugUnitTest assembleDebug

# Install onto a connected Android device
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

### Signed Release Builds (Google Play `.aab`)

Create a gitignored `keystore.properties` file in the repository root:

```properties
storeFile=path/to/upload-keystore.jks
storePassword=your-store-password
keyAlias=your-key-alias
keyPassword=your-key-password
```

Then build the R8-minified Play Store bundle:

```bash
./gradlew bundleRelease
```

## License

Copyright 2026 Jeff Coonen. Licensed under the [Apache License, Version 2.0](LICENSE).
