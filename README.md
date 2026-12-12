# RemoteCam — Android app

A landscape Android app that finds an ESP32-S3 camera over Bluetooth, gives it your WiFi details, and plays its live video directly over WiFi, with no server. The firmware lives in the `EspCamera` project.

## What it does

1. **Find:** scans for BLE devices advertising the RemoteCam service (`RemoteCam-XXXX`).
2. **Set up WiFi:** pre-fills the phone's current WiFi name. You type the password once, and the camera saves it in flash so it reconnects after power cuts.
3. **Stream:** **Start video** opens a TCP control connection to the camera and does a token handshake. JPEG frames then arrive over UDP, with TCP as a fallback. **Stop video** pauses it.

Stage 1 needs the phone and the camera on the same WiFi. Stage 2 will add MQTT signaling and a P2P link so it works from anywhere.

## Requirements

- Android Studio with AGP 9.0.x. compileSdk 36, minSdk 24, targetSdk 36
- A phone with Bluetooth LE
- The camera running the `EspCamera` firmware

## Permissions

| Permission                                    | Why                                                 |
|-----------------------------------------------|-----------------------------------------------------|
| `BLUETOOTH_SCAN`, `BLUETOOTH_CONNECT` (12+)   | Find and talk to the camera                         |
| `ACCESS_FINE_LOCATION`                        | BLE scan on Android 11 and below; reading the current WiFi name on all versions |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE` | TCP video stream, WiFi info                |

Location is optional on Android 12+. Without it, the WiFi name isn't pre-filled. Android never lets apps read a saved WiFi password, so that field is always typed by hand.

## Project layout

```
app/src/main/java/com/kgjr/remotecam/
  MainActivity.kt                 permissions, Bluetooth enable, sets content
  core/
    protocol/RemoteCamProtocol.kt UUIDs, packet types, JSON message builders (mirrors docs/PROTOCOL.md)
    model/DeviceState.kt          parsed BLE state, ScannedDevice
    model/ViewerSettings.kt       StreamProfile, PictureSettings, PicturePreset
  data/
    ble/BleScanner.kt             BLE scan filtered by service UUID (Flow)
    ble/BleDeviceClient.kt        GATT client: MTU, discovery, notify, serialized ops, commands
    wifi/PhoneWifiProvider.kt     current SSID and band for pre-fill
    stream/StreamClient.kt        TCP control session, UDP video receive, TCP fallback, auto-reconnect
    stream/UdpFrameAssembler.kt   rebuilds JPEGs from UDP chunks, drops incomplete frames
    stream/FrameDecoder.kt        latest-frame-wins decoding with a reusable bitmap pool
    settings/ViewerSettingsStore  saved quality profile and picture settings
  ui/
    RemoteCamViewModel.kt         single source of truth, orchestrates data layer
    RemoteCamUiState.kt           immutable UI state
    screens/                      RemoteCamScreen (layout), FindCameraPane, CameraPane, PreviewPane, VideoSettingsSection, PermissionScreen
    components/Components.kt      shared buttons, text field, status pill, panel
    components/EnhancedFrame.kt   frame renderer: colour matrix + AGSL shader (denoise, CAS sharpen, detail, shadows)
    theme/                        dark colour palette, typography
docs/PROTOCOL.md                  wire protocol, shared with the firmware
AI_CONTEXT.md                     orientation for AI assistants
```

## Video quality and picture controls

| Profile  | Sent from camera          | Use when                          |
|----------|---------------------------|-----------------------------------|
| Smooth   | 320×240, q12, up to 25 fps | Weak or busy WiFi, motion matters |
| Balanced | 640×480, q22, up to 20 fps | Default: small frames, good detail |
| Sharp    | 640×480, q12, up to 15 fps | Strong WiFi, detail matters       |
| Detail   | 800×600, q15, up to 10 fps | Mostly still scenes               |

Frames are compressed harder on the camera (JPEG drops fine detail), then enhanced on the phone's GPU in a single shader pass:

| Control         | What it does                                                        | Needs        |
|-----------------|---------------------------------------------------------------------|--------------|
| Sharpness       | Contrast-adaptive sharpening (CAS): crisp edges without halos or noise boost | Android 13+ |
| Detail          | Wide-radius local contrast on midtones (texture, "clarity")         | Android 13+  |
| Noise reduction | Edge-preserving bilateral filter; hides JPEG blocks and sensor noise | Android 13+ |
| Shadows         | Gamma lift for dark scenes                                          | Android 13+  |
| Contrast, Brightness, Saturation, Warmth | Colour matrix                              | All versions |

### Picture presets

| Preset    | Best for                                    |
|-----------|---------------------------------------------|
| Original  | Seeing exactly what the camera sends        |
| Natural   | Default: light sharpening and cleanup       |
| Crisp     | Maximum sharpness and detail                |
| Vivid     | Punchy colour and contrast                  |
| Low light | Dark rooms: lifts shadows, strong noise reduction |
| Clean     | Heavily compressed profiles (Balanced/Smooth) |

Moving any slider switches to **Custom**. **Hold the video** to compare with the original. **Reset all settings** restores Balanced + Natural. The profile, preset and every slider are saved in SharedPreferences (`viewer_settings`).

Enhancement runs at display time, so it costs no decode time and never changes what is sent.

## Design

- Dark, minimal, always dark (no dynamic colour). Text colours are set explicitly on every surface, so nothing disappears in dark mode.
- Landscape only (`sensorLandscape`). Controls sit on the left (360 dp) and the live preview fills the rest.
- The screen stays on while video is live.

## Lifecycle

- **Leaving the app** (Home, switching apps, closing it): video stops, the camera is told goodbye, and Bluetooth disconnects. The camera goes back to Bluetooth mode right away.
- **Coming back:** the app reconnects to the camera you were using. On a fresh launch it uses a RemoteCam that's already connected, or else scans and auto-connects to the **last used** camera.
- **Disconnect** returns you to the camera list and won't auto-connect again until you pick a camera.

## Typical session

1. Power the camera. Open the app and allow Bluetooth.
2. Tap `RemoteCam-XXXX`.
3. First time: check the WiFi name, type the password, tap **Send to camera**. Status shows *Joining…* and then the camera's IP.
4. Make sure the phone is on the same WiFi. Tap **Start video**.

## Troubleshooting

| Message                                  | Meaning / fix                                              |
|------------------------------------------|------------------------------------------------------------|
| No cameras found                         | Board powered? Bluetooth and Location on? Press RST on the board |
| Couldn't join *network*                  | Wrong password or a 5 GHz network. The ESP32 supports 2.4 GHz only |
| Can't reach the camera                   | Phone not on the same WiFi, or the router has client isolation (common on shared/PG WiFi). Test with the phone's hotspot |
| Camera rejected the session              | The camera rebooted. Tap Disconnect and reconnect          |
| Another phone is already viewing         | Only one viewer at a time in stage 1                       |
