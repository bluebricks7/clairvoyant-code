# Meta Ray-Ban glasses

The `glasses` build of the app uses Meta's official **Wearables Device Access Toolkit (DAT) 1.1.1** for Android. It is published on Maven Central, so building needs no GitHub token. It works with Ray-Ban Meta and the other Meta AI glasses the toolkit supports.

## What you need

- An Android 12+ phone with the **Meta AI** app, with your glasses paired in it.
- **Developer Mode** turned on in the Meta AI app. In Meta AI, open **Settings → App Info**, tap the version number five times, then turn on **Developer Mode**. Developer Mode can switch itself off after app or firmware updates, so check it again if the glasses stop working.
- The `VisionClaude-glasses.apk` build.

## Connect

1. Install the glasses APK and pair it with your computer (scan the dashboard QR code with the phone camera).
2. In VisionClaude open **Settings → Meta Ray-Ban glasses → Connect glasses via Meta AI**. Allow Bluetooth, then approve VisionClaude in the Meta AI app and come back.
3. Tap **Use glasses camera** (or the camera toggle at the top right of the main screen). The first time, Meta AI asks you to allow camera access for VisionClaude.
4. Unfold and put on the glasses. The live view appears in the app, and photos sent to Claude now come from the glasses.

## How it works

- The app opens a `DeviceSession` with the glasses and adds a camera stream (`Low` 360×640, `Medium` 504×896, `High` 720×1280, 15 fps). The stream is **compressed (HEVC)** because the toolkit keeps compressed streams running while the phone is locked or in your pocket; raw streams pause in the background.
- **Photos for Claude:** while the live view is on screen, the app sends the current frame right away. Otherwise, or if *Take still photos* is on in Settings, it asks the glasses for a full still photo, which is sharper but takes a second or two.
- **Microphone:** the glasses are also a Bluetooth headset. With *Use Bluetooth / glasses microphone* on, the app routes the mic through them while listening and back to normal for replies, so the voice plays in full quality. Bluetooth call-audio routing differs between phones. If recognition is poor, turn this off and the phone's mic is used instead.
- **Approvals hands-free:** with the phone in your pocket, Claude's permission prompts are read aloud and you answer "yes" or "no".

## Publishing your own build

Developer Mode builds use `0` for the app ID and client token. To share the app with others through Meta's release channels, register the app in the [Wearables Developer Center](https://wearables.developer.meta.com/), then put your values in `android/local.properties`:

```properties
mwdat_application_id=YOUR_APP_ID
mwdat_client_token=YOUR_CLIENT_TOKEN
```

Analytics and crash reporting from the Meta SDK are turned off in the app manifest (`ANALYTICS_OPT_OUT`).

## If something goes wrong

| What you see | Try |
|---|---|
| "Glasses not connected" | Settings → Connect glasses via Meta AI, and approve in Meta AI. Check Developer Mode is on. |
| "Looking for your glasses…" | Power on and unfold the glasses; keep them near the phone; check they show as connected in Meta AI. |
| "Camera access … was not allowed" | Meta AI → your glasses → App connections/permissions → VisionClaude → allow camera, then switch the camera to Glasses again. |
| Video paused | A tap on the glasses, folding them, heat or low battery pauses the stream; it resumes by itself. |
| Black preview, photos still work | The phone's HEVC decoder could not start; photos fall back to still capture. |

Meta documentation: [Android integration guide](https://wearables.developer.meta.com/docs/develop/dat/build-integration-android/) · [SDK repository](https://github.com/facebook/meta-wearables-dat-android)
