# EndoscopeApp

A lightweight Android viewer for the WF150 Wi-Fi endoscope. It provides live preview, vertical mirroring, and automatic recovery when the stream drops. On Android 10 and later, it can find and join one saved sensor when opened. It uses Android’s built-in JPEG decoder and connects directly to the camera over Wi-Fi. The app has no accounts, analytics, ads, or third-party runtime libraries.

## Run on your phone

1. Open [Software/LightWeightApp](Software/LightWeightApp) in Android Studio. Use JDK 17 and install Android SDK Platform 35 if prompted.
2. Select your Android phone (Android 8.0 or later) and run the `app` configuration.
3. Power on the camera and open **WF150 Endoscope**. On Android 10 or later, tap the circular **+**, allow Android’s precise location permission for the Wi-Fi scan, and select your sensor’s network (for example, `Wifi Cam_733d5c`). The picker lists camera networks first and labels each network as open or WPA2 protected. For a WPA2-protected camera, enter its Wi-Fi password. Approve the connection prompt if Android shows one.
4. On subsequent launches the app keeps looking for the saved sensor while open, including when you turn the sensor on after opening the app. It can request the camera network while the phone is on another Wi-Fi network. Android manages any network switch and approval prompt. The preview shows a spinner while the app connects or retries. Rotate the phone to resize the live preview while keeping the camera connection. Use **Take photo** or **Record video** below the preview. By default, the app saves JPEG photos and silent MP4 recordings to **DCIM/WF150**.

**⋮ → Enhance preview** sharpens visible edges, including at the camera’s native display size. It uses a noise threshold and limits brightness changes at edges to reduce halos. The setting is off by default and affects the live view. Captures use the source frames and follow the vertical mirroring setting.

Press the physical **Photo** button once for a photo, or twice within about half a second to start or stop recording. A single press waits briefly for a possible second tap and saves the frame from the first press. **⋮ → Double-press to record** is on by default. Turn it off for immediate photos on each press. Android 8 and 9 require storage permission for the first capture.

On Android 8 and 9, or to connect manually on a newer phone, choose **⋮ → Wi-Fi settings** and join the camera network there. If Android asks whether to stay connected without internet, choose to stay connected. Return to the app for live preview.

## Capture settings

Open **⋮ → Capture settings** to configure both in-app and physical-button captures.

| Option | Behavior |
| --- | --- |
| Save folder | Choose a writable folder in Android’s folder picker for both photos and videos. **Use default folder** restores **DCIM/WF150**. |
| Project overlay | Enter a project name or other text to print on photos and videos. Clear it to remove the overlay. |
| Photo timestamp | Print the local capture time on photos. Off by default. |
| Capture location | One opt-in adds phone location to JPEG photos and MP4 videos. Off by default. |
| Video microphone | Record mono AAC audio from the phone’s microphone alongside the video. Off by default. |

Enable **Tag photos and videos with phone location** in **Capture settings**. The app uses a recent location fix at photo capture or when recording starts. The settings show when a fix is ready. Version 0.6.2 keeps location tagging enabled on upgrade if both older switches were on. Otherwise, enable the new switch to opt in to tagging both.

Open **⋮ → Last capture** to check the location already embedded in the saved file. **Save original copy** exports those same bytes to a location you choose. Android’s Photo Picker can hide location metadata when it hands a file to another app. [Android Photo Picker location access](https://developer.android.com/training/data-storage/shared/photo-picker/standard).

The battery icon appears next to **WF150** during live preview. **⋮ → Camera information** shows the incoming frame dimensions, the resolution modes the camera reports, and battery voltage or charging status when available. Photos keep the incoming frame dimensions.

## Build

To build a debug APK from PowerShell, run these commands from the repository root.

```powershell
cd Software/LightWeightApp
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The APK is written to `Software/LightWeightApp/app/build/outputs/apk/debug/app-debug.apk`. Live preview and physical photo events were verified on the project owner’s WF150. The WF200 and WF80D use a different camera module in the vendor app, and this viewer currently implements the WF150 stream protocol.

## In progress

- [ ] Validate the WF200, WF80D, and other Wi-Fi models on hardware before listing them as supported. The WF150 is currently the verified model.
- [ ] Confirm the battery readings and reported resolution modes on physical WF150 hardware. Compare detail across source modes before adding mode selection. The vendor app enlarges 1280 × 720 photos to 1920 × 1080 before saving. See the [WF150 resolution notes](Documentation/WF150.md#capture-resolution).
- [ ] Evaluate on-device transcription of recorded audio notes. Android 13 added recorded-audio input to its speech API, with support dependent on the installed recognizer. Android keyboard dictation can enter project text when supported by the keyboard. [Android speech input reference](https://developer.android.com/reference/android/speech/RecognizerIntent#EXTRA_AUDIO_SOURCE).

## Roadmap delivered in 0.6.0

| Area | Feature |
| --- | --- |
| Viewer | Marine-blue interface and an original endoscope launcher mark. |
| Viewer | Circular connection and reconnect indicator. |
| Device | Battery status icon and camera information panel. |
| Photos | Opt-in phone GPS in EXIF and optional visible capture timestamp. |
| Storage | User-selectable photo and video output folder. |
| Overlays | Optional project text on saved photos and videos. |
| Video | Optional microphone audio for spoken notes. |

## Publish a GitHub release

The [Publish Android release workflow](.github/workflows/android-release.yml) builds and tests the tagged source, signs the release APK, and attaches it and a SHA-256 checksum to GitHub Releases. It creates a draft by default.

1. Create a dedicated Android release keystore and retain it for future updates. In GitHub, add these repository secrets under **Settings → Secrets and variables → Actions**. [GitHub Actions secrets](https://docs.github.com/en/actions/security-for-github-actions/security-guides/using-secrets-in-github-actions).

   | Secret | Value |
   | --- | --- |
   | `ANDROID_RELEASE_KEYSTORE_BASE64` | Base64-encoded release keystore file |
   | `ANDROID_RELEASE_KEYSTORE_PASSWORD` | Keystore password |
   | `ANDROID_RELEASE_KEY_ALIAS` | Signing key alias |
   | `ANDROID_RELEASE_KEY_PASSWORD` | Signing key password |

2. Push the workflow to the default branch. Create and push a tag matching the app's `versionName`, for example `v0.6.3`, on the commit to release.
3. Go to **Actions → Publish Android release → Run workflow**, enter the tag, and leave **Publish** cleared to review the draft in Releases. Enable it to publish as soon as the workflow uploads both assets.

Android requires the same signing certificate for in-place updates. A release signed with the release key cannot upgrade a differently signed debug APK.

## Project layout

- [Software/LightWeightApp](Software/LightWeightApp) contains the Android project.
- [Documentation/WF150.md](Documentation/WF150.md) records the package evidence, preview protocol, and phone test procedure.
- `Software/OriginalApp` holds the local vendor package used for analysis.
