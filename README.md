<div align="center">

<img src="docs/icon.svg" width="120" alt="ShutterMate icon">

# ShutterMate

Live photo coaching for Android, over any camera app.

[**Download**](https://github.com/HarshalR8/ShutterMate/releases/latest)

</div>

Point your camera at something. A small pill scores the shot and gives you one quick fix, like *"Step back to give it more room"*, until it's worth taking.

## Setup

1. Install the APK (Android 12+, 64-bit ARM).
2. Paste a [Gemini API key](https://aistudio.google.com/api-keys). A free one works.
3. Allow **Display over other apps**.
4. Tap **Start coaching** → **A single app** → your camera.

Tap the pill to pause, hold it to check now, drag it to move.

## Models

| | Best for |
|---|---|
| **Gemini Decision 2** | Fast, reliable scores and fixes (default) |
| **Gemini 3.5 Flash-Lite** | Tips written for your exact shot |
| **On-device** (WIP) | Offline use, with your own `.litertlm` model |

## Privacy

In Gemini mode, screenshots of what you share go to Google. With a free key, Google may use them to improve its products, and people may review them. On-device mode keeps everything on your phone. Your key is stored only on your phone.

## Build

```bash
./gradlew assembleDebug
```

Needs JDK 21 and the Android SDK.

## License

[GPL-3.0](LICENSE)
