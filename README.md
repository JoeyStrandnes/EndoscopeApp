# EndoscopeApp

A lightweight Android viewer for the WF150 Wi-Fi endoscope. It provides live preview, vertical mirroring, and automatic recovery when the stream drops. On Android 10 and later, it can find and join one saved sensor when opened. It uses Android’s built-in JPEG decoder and connects directly to the camera over Wi-Fi. The app has no accounts, analytics, ads, or third-party runtime libraries.

## Run on your phone

1. Open [Software/LightWeightApp](Software/LightWeightApp) in Android Studio. Use JDK 17 and install Android SDK Platform 35 if prompted.
2. Select your Android phone (Android 8.0 or later) and run the `app` configuration.
3. Power on the camera and open **WF150 Endoscope**. On Android 10 or later, tap the circular **+**, allow Android’s precise location permission for the Wi-Fi scan, and select your sensor’s network (for example, `Wifi Cam_733d5c`). For a WPA2-protected camera, enter its Wi-Fi password. Approve the connection prompt if Android shows one.
4. On subsequent launches the app looks for the saved network. Rotate the phone to resize the live preview while keeping the camera connection. Use **Take photo** or **Record video** below the preview. The app saves JPEG photos and silent MP4 recordings to **DCIM/WF150**.

**⋮ → Enhance preview** sharpens visible edges, including at the camera’s native display size. It uses a noise threshold and limits brightness changes at edges to reduce halos. The setting is off by default and affects the live view. Captures use the source frames and follow the vertical mirroring setting.

Short-press the physical **Photo** button to take a photo. Long-press it to start recording, then long-press again to stop. Long-press recording depends on the camera firmware sending its video key event. Android 8 and 9 require storage permission for the first capture.

On Android 8 and 9, or to connect manually on a newer phone, choose **⋮ → Wi-Fi settings** and join the camera network there. If Android asks whether to stay connected without internet, choose to stay connected. Return to the app for live preview.

To build a debug APK from PowerShell, run these commands from the repository root.

```powershell
cd Software/LightWeightApp
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The APK is written to `Software/LightWeightApp/app/build/outputs/apk/debug/app-debug.apk`. The project owner confirmed live preview on their WF150. The physical button mapping still needs a test on the camera. The WF200 and WF80D use a different camera module in the vendor app, and this viewer currently implements the WF150 stream protocol.

## Project layout

- [Software/LightWeightApp](Software/LightWeightApp) contains the Android project.
- [Documentation/WF150.md](Documentation/WF150.md) records the package evidence, preview protocol, and phone test procedure.
- `Software/OriginalApp` holds the local vendor package used for analysis.
