# EndoscopeApp

A lightweight Android viewer for the WF150 Wi-Fi endoscope. It provides live preview, automatic recovery when the stream drops, and a manual **Reconnect** button. On Android 10 and later, it can find and join one saved camera network when opened. It uses Android’s built-in JPEG decoder and connects directly to the camera over Wi-Fi. The app has no accounts, analytics, ads, or third-party runtime libraries.

## Run on your phone

1. Open [Software/LightWeightApp](Software/LightWeightApp) in Android Studio. Use JDK 17 and install Android SDK Platform 35 if prompted.
2. Select your Android phone (Android 8.0 or later) and run the `app` configuration.
3. Power on the camera and open **WF150 Endoscope**. On Android 10 or later, tap **Add device**, enter its exact Wi-Fi name (for example, `Wifi Cam_733d5c`), and leave the password blank for an open network. For a WPA2-protected camera, enter its Wi-Fi password. Tap **Save**, grant the Wi-Fi permission, and approve the Android connection prompt if shown.
4. On subsequent launches the app looks for the saved network. Android may ask for approval again. If the camera is off or out of range when the search ends, power it on and tap **Reconnect**. Use **Saved device** to edit or forget the entry.

On Android 8 and 9, or to connect manually on a newer phone, tap **Wi-Fi settings** in the app and join the camera network there. If Android asks whether to stay connected without internet, choose to stay connected. Return to the app for live preview.

To build a debug APK from PowerShell, run these commands from the repository root.

```powershell
cd Software/LightWeightApp
.\gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
```

The APK is written to `Software/LightWeightApp/app/build/outputs/apk/debug/app-debug.apk`. The project owner confirmed live preview on their WF150 using the original debug build. The new startup connection still needs a phone test. The WF200 and WF80D use a different camera module in the vendor app, and this viewer currently implements the WF150 stream protocol.

## Project layout

- [Software/LightWeightApp](Software/LightWeightApp) contains the Android project.
- [Documentation/WF150.md](Documentation/WF150.md) records the package evidence, preview protocol, and phone test procedure.
- `Software/OriginalApp` holds the local vendor package used for analysis.
