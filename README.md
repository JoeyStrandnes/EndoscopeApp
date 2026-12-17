# EndoscopeApp

A lightweight Android viewer for the WF150 Wi-Fi endoscope. The first build provides live preview, automatic recovery when the stream drops, and a manual **Reconnect** button. It uses Android’s built-in JPEG decoder and connects directly to the camera over Wi-Fi. The app has no accounts, analytics, ads, or third-party runtime libraries.

## Run on your phone

1. Open [Software/LightWeightApp](Software/LightWeightApp) in Android Studio. Use JDK 17 and install Android SDK Platform 35 if prompted.
2. Select your Android phone (Android 8.0 or later) and run the `app` configuration.
3. Join the camera’s `Wifi Cam_…` network in Android Wi-Fi settings. If Android asks whether to stay connected without internet, choose to stay connected.
4. Open **WF150 Endoscope**. Live preview starts when the camera is reachable. If you switch Wi-Fi networks or power-cycle the camera, the app reconnects once the camera network returns.

To build a debug APK from PowerShell, run these commands from the repository root.

```powershell
cd Software/LightWeightApp
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The APK is written to `Software/LightWeightApp/app/build/outputs/apk/debug/app-debug.apk`. The project owner confirmed that the debug build works on their WF150.

## Project layout

- [Software/LightWeightApp](Software/LightWeightApp) contains the Android project.
- [Documentation/WF150.md](Documentation/WF150.md) records the package evidence, preview protocol, and phone test procedure.
- `Software/OriginalApp` holds the local vendor package used for analysis.
