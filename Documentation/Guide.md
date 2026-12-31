# User and development guide

## Install and connect

1. Install the APK from [GitHub Releases](https://github.com/JoeyStrandnes/EndoscopeApp/releases) on an Android 8.0 or later phone, or build and run the app from Android Studio using the instructions below.
2. Power on the camera and open **WF150 Endoscope**. On Android 10 or later, tap the circular **+**, allow Android’s precise location permission for the Wi-Fi scan, and select your sensor’s network (for example, `Wifi Cam_XXXXXX`). The picker lists camera networks first and labels each network as open or WPA2 protected. For a WPA2-protected camera, enter its Wi-Fi password. Approve the connection prompt if Android shows one.
3. On subsequent launches the app keeps looking for the saved sensor while open, including when you turn the sensor on after opening the app. It can request the camera network while the phone is on another Wi-Fi network. Android manages any network switch and approval prompt. The preview shows a spinner while the app connects or retries. Rotate the phone to resize the live preview while keeping the camera connection.

On Android 8 and 9, or to connect manually on a newer phone, choose **⋮ → Wi-Fi settings** and join the camera network there. If Android asks whether to stay connected without internet, choose to stay connected. Return to the app for live preview.

Android requires matching signing certificates for in-place updates. If you previously installed a differently signed debug build, you may need to remove it before installing a release APK.

## Viewing and capturing

**⋮ → Enhance preview** sharpens visible edges, including at the camera’s native display size. It uses a noise threshold and limits brightness changes at edges to reduce halos. The setting is off by default and affects the live view. Captures use the source frames and follow the vertical mirroring setting.

Use **Take photo** or **Record video** below the preview. By default, the app saves JPEG photos and silent MP4 recordings to **DCIM/WF150**.

Press the physical **Photo** button once for a photo, or twice within about half a second to start or stop recording. A single press waits briefly for a possible second tap and saves the frame from the first press. **⋮ → Double-press to record** is on by default. Turn it off for immediate photos on each press. Android 8 and 9 require storage permission for the first capture.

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

## Camera information

The battery icon appears next to **WF150** during live preview. **⋮ → Camera information** shows the incoming frame dimensions, the resolution modes the camera reports, and battery voltage or charging status when available. Photos keep the incoming frame dimensions.

Live preview and physical photo events have been verified on WF150 hardware. The WF200 and WF80D use a different camera module in the vendor app, and this viewer currently implements the WF150 stream protocol.

## Build

Open [Software/LightWeightApp](../Software/LightWeightApp) in Android Studio. Use JDK 17 and install Android SDK Platform 35 if prompted. Select an Android phone (Android 8.0 or later) and run the app configuration.

To build a debug APK from PowerShell, run these commands from the repository root.

```powershell
cd Software/LightWeightApp
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The APK is written to `Software/LightWeightApp/app/build/outputs/apk/debug/app-debug.apk`.

## Development roadmap

- [ ] Validate the WF200, WF80D, and other Wi-Fi models on hardware before listing them as supported.
- [ ] Confirm the battery readings and reported resolution modes on physical WF150 hardware. Compare detail across source modes before adding mode selection. The vendor app enlarges 1280 × 720 photos to 1920 × 1080 before saving. See the [WF150 resolution notes](WF150.md#capture-resolution).
- [ ] Evaluate on-device transcription of recorded audio notes. Android 13 added recorded-audio input to its speech API, with support dependent on the installed recognizer. Android keyboard dictation can enter project text when supported by the keyboard. [Android speech input reference](https://developer.android.com/reference/android/speech/RecognizerIntent#EXTRA_AUDIO_SOURCE).

## Project layout

- [Software/LightWeightApp](../Software/LightWeightApp) contains the Android project.
- [WF150.md](WF150.md) records the package evidence, preview protocol, capture implementation, and hardware test procedure.
- `Software/OriginalApp` holds the local vendor package used for analysis.
