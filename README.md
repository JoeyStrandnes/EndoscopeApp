# EndoscopeApp

<img src="Software/LightWeightApp/app/src/main/res/drawable-nodpi/wf150_logo.png" width="104" align="right" alt="EndoscopeApp logo">

**A lightweight, privacy-focused Android app for Wi-Fi inspection cameras.**

Inspect hard-to-reach spaces, document findings in photos and video, and keep a record of your work. EndoscopeApp connects directly to the WF150 endoscope over Wi-Fi, with a live view and flexible capture tools.

[Download APK](https://github.com/JoeyStrandnes/EndoscopeApp/releases) · [User guide](Documentation/Guide.md) · [Technical documentation](Documentation/WF150.md)

## Features

| Feature | Description |
| --- | --- |
| **Live preview** | Real-time camera view with vertical mirroring, optional detail enhancement, and support for portrait and landscape use. |
| **Easy connection** | Select and save a camera from the Wi-Fi picker, then reconnect automatically when the camera becomes available. |
| **Photo and video** | Capture JPEG photos and MP4 recordings from the app or using the endoscope’s physical Photo button. |
| **Inspection documentation** | Add project text and visible photo timestamps. Include phone location in photo and video metadata, or record spoken notes alongside video. |
| **Local file management** | Choose a save folder, inspect the last capture’s embedded coordinates, and export an original copy of the media. |
| **Device information** | View incoming frame dimensions and reported resolution modes, plus battery status when available. |

## Built for inspection

Ideal for inspecting pipes, machinery, cavities, and other confined or difficult-to-reach spaces. Project overlays, timestamps, location tags, and audio notes make it easier to document findings and organize inspection records.

The app uses a compact native Android interface with a marine-blue theme, so the live camera view remains the focus. There are no accounts, ads, analytics, or third-party runtime libraries. Location tagging and microphone recording are optional and disabled by default.

## Compatibility

| Device or platform | Support |
| --- | --- |
| WF150 | Live preview verified on physical hardware |
| WF200 and WF80D | Under investigation |
| Android | 8.0 and later |
| In-app Wi-Fi selection and automatic joining | Android 10 and later |

## Development

Further camera model support, resolution testing, and audio-note transcription are tracked in the [development roadmap](Documentation/Guide.md#development-roadmap).

## License

EndoscopeApp is open source under the [GNU General Public License v3.0](LICENSE).
