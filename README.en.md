# Feibi Mark · Field Inspection Watermark Camera

An Android watermark camera built for on-site inspection work. Open it and shoot — watermark templates are
customisable, photos are grouped by date, and the in-app gallery stays in sync with the system gallery.
Written in plain Java, no ads, no accounts, works offline.

[![License: MIT](https://img.shields.io/badge/License-MIT-101013.svg)](./LICENSE)
[![minSdk](https://img.shields.io/badge/minSdk-29%20(Android%2010)-2C3E50.svg)](#requirements)
[![Build](https://github.com/quesdayita-lang/feibi-mark/actions/workflows/android.yml/badge.svg)](https://github.com/quesdayita-lang/feibi-mark/actions/workflows/android.yml)
[![Release](https://img.shields.io/github/v/release/quesdayita-lang/feibi-mark?color=8C3B2E)](https://github.com/quesdayita-lang/feibi-mark/releases/latest)

**[Download APK v1.14](https://github.com/quesdayita-lang/feibi-mark/releases/latest)** · Android 10+ · free, no ads

![Camera](docs/screenshots/camera.png)

## Features

### Camera

- **Camera2** pipeline, camera-first launch, cold start 115–140 ms (device a8b2ddd5)
- Aspect ratios 16:9 / 4:3 / 1:1, front/back switch, tap to focus
- Zoom presets **0.5x / 1x / 2x**; clamped to the device minimum when 0.5x is unsupported
- Flash off / on; torch available while recording
- Exposure compensation −2 … +2 EV in real time; colour style Standard / Vivid / Soft (applies to output only)
- Video 1080p / 720p, **watermark burned in while recording**, standard MP4 output
- Low-spec mode: slower watermark refresh, JPEG quality 85, 720p video

### Two-stage capture: preview first, composite on save

The shutter only decodes a 1440 px sample and draws the watermark on it, so the confirm screen appears fast.
Full-resolution compositing, EXIF writing, gallery and library insertion all happen **after you tap Save**.

| Stage | Time (2304×4096) |
| --- | --- |
| Shutter → confirm screen | 311–514 ms |
| Full-size composite on save | 180–292 ms |

The watermark timestamp is **locked to the shutter moment**, not to the moment you save.

### Watermarks

Five templates: **Clock-in · Engineering Record · Minimal · Ledger · Letterpress Poster**.

- Configurable chip text, signature line, title, work content, responsible unit, operator (name / staff ID);
  empty fields are simply not drawn
- **Custom location**: type the place name yourself instead of waiting for geocoding; clear it to fall back to GPS
- Addresses wrap automatically at **18 characters**
- Replaceable logo with one-tap **white-background / black-background removal** (edge flood fill, keeps inner whites)
- Long-press to drag the watermark, pinch to resize on the camera screen

<p align="center">
  <img src="docs/screenshots/watermark.png" width="72%" alt="Watermark detail: 18-character address wrapping" />
</p>

### Gallery

- Grouped by date (Today / Yesterday / 11.13), newest first, folders always on top
- Multi-select by tap, **long-press then drag to select a range**, and **select all** (files only, never folders)
- Delete / move / copy / share / export / import / rename / sort
- Photo viewer with **pinch zoom** (up to 5×), double-tap zoom and panning
- **Two-way sync with the system gallery**: delete in the phone gallery and it disappears here, and vice versa

### Location

![AMap key settings](docs/screenshots/amap-key.png)

- Coordinates come from Android `LocationManager` (GPS + network) — **no API key required**
- Addresses come from AMap (Gaode) Web Service reverse geocoding — **key optional**; without a key the watermark
  shows latitude/longitude, with a key it shows a full address
- Falls back to the last valid location when the signal is weak
- Key can be pasted from the clipboard (32-hex auto-extraction) with a one-time first-run guide

### Settings

Four tabs, **auto-saved** on every change (switches write immediately, text fields debounce 400 ms):

| Tab | Contents |
| --- | --- |
| 01 Capture | shutter sound, keep unmarked original, photo/video watermark switches, date folders, aspect, video quality, exposure, colour, low-spec mode |
| 02 Watermark | template, copy, location, operator, scale & logo, engineering fields |
| 03 Storage | photo directory (any SAF folder), write test, config directory |
| 04 System | AMap key, about |

## Requirements

- Android 10 (API 29) or newer
- Build: JDK 17+ (21 recommended), Android SDK Platform 34, Gradle 9.x (wrapper included)

## Build

```bash
git clone https://github.com/quesdayita-lang/feibi-mark.git
cd feibi-mark
./gradlew assembleDebug
```

Output: `app/build/outputs/apk/debug/app-debug.apk`

Behind the Great Firewall, add the mirror flag for a much faster first sync:

```bash
./gradlew assembleDebug -PcnMirrors
```

For a release build, create `keystore.properties` in the repo root (already git-ignored):

```properties
storeFile=keystore/release.jks
storePassword=your-password
keyAlias=your-alias
keyPassword=your-password
```

Without this file, `assembleRelease` falls back to the debug keystore so you can still produce a testable APK.
See [docs/BUILD.md](docs/BUILD.md) for details.

## AMap key (optional)

1. Apply for a **Web Service** key at the [AMap console](https://console.amap.com/dev/key/app) (no package name
   or SHA1 binding needed)
2. In the app: **Settings → System → AMap Key**, then paste it
3. The camera screen checks it once on first launch

Without a key the app still works; the watermark address shows coordinates instead.

## Privacy

- Photos, watermark settings and keys stay on the device; nothing is uploaded
- The only outbound request is AMap reverse geocoding, and only when a key is configured
- Permission usage: [docs/PRIVACY.md](docs/PRIVACY.md)

## Tech stack

| Area | Choice |
| --- | --- |
| Language | Java 17 |
| min / target SDK | 29 / 34 |
| Camera | Camera2 + GLSurfaceView |
| Video muxing | MediaCodec + AndroidX Media3 Muxer |
| Imaging | Canvas / Bitmap, ExifInterface |
| Build | AGP 9.2.1 / Gradle 9.4.1 |

## Contributing

Issues and PRs are welcome — please read [CONTRIBUTING.md](CONTRIBUTING.md) first.

## Credits

Derived from [FileCamera (巡查相机)](https://gitee.com/zjywchenhui/filecamera) (MIT).
See [NOTICE.md](NOTICE.md) for the full attribution and the list of changes.

## License

[MIT License](./LICENSE) © 2025 zjywchenhui · © 2026 Feibi Mark contributors
