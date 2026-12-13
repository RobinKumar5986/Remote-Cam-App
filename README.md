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
    model/ViewerSettings.kt       QualityLadder, QualityChoice, LatencyMode, PictureSettings, PicturePreset
  data/
    ble/BleScanner.kt             BLE scan filtered by service UUID (Flow)
    ble/BleDeviceClient.kt        GATT client: MTU, discovery, notify, serialized ops, commands
    wifi/PhoneWifiProvider.kt     current SSID and band for pre-fill
    stream/StreamClient.kt        TCP control session, UDP video receive, TCP fallback, auto-reconnect
    stream/UdpFrameAssembler.kt   rebuilds JPEGs from UDP chunks, FEC recovery, drops incomplete frames
    stream/VideoPipeline.kt       adaptive jitter buffer, paced playout, decoding, LinkStats
    stream/AdaptiveQuality.kt     Auto quality ladder + FEC on/off from LinkStats
    p2p/StunClient.kt             public address + NAT type via STUN
    p2p/CellularNetwork.kt        binds the remote socket to mobile data
    p2p/RemoteStreamClient.kt     hole punching, UDP control, remote video
    settings/ViewerSettingsStore  saved quality profile and picture settings
  ui/
    RemoteCamViewModel.kt         single source of truth, orchestrates data layer
    RemoteCamUiState.kt           immutable UI state
    screens/                      RemoteCamScreen (layout), FindCameraPane, CameraPane (header + video card + tabs),
                                  StatusTab, RemoteTab, QualityTab, PictureTab, WifiSetupCard, PreviewPane, PermissionScreen
    components/Components.kt      design-system components: RcCard, buttons, RcTextField, StatusChip, OverlayPill,
                                  InfoRow, Notice, SegmentedTabs, ChoiceGrid, SettingSlider
    components/EnhancedFrame.kt   frame renderer: colour matrix + AGSL shader (denoise, CAS sharpen, detail, shadows)
    theme/                        Midnight Iris palette (Color.kt), Space/Radius/Sizes tokens (Dimens.kt), typography
docs/PROTOCOL.md                  wire protocol, shared with the firmware
AI_CONTEXT.md                     orientation for AI assistants
```

## Video quality, latency and picture controls

### Quality: Auto or fixed

**Auto** (default) works like the adaptive streaming in video-call apps. Each second the app measures received fps, packet loss and jitter, and moves along this ladder:

| Step | Resolution | JPEG q | fps |
|------|-----------|--------|-----|
| 0 | 120p (160×120) | 20 | 12 |
| 1 | 120p | 14 | 15 |
| 2 | 180p (240×176) | 18 | 15 |
| 3 | 180p | 12 | 20 |
| 4 | 240p (320×240) | 20 | 15 |
| 5 | 240p | 12 | 20 |
| 6 | 320p (480×320) | 15 | 20 |
| 7 | 480p (640×480) | 22 | 20 ← start |
| 8 | 480p | 14 | 20 |
| 9 | 600p (800×600) | 16 | 15 |
| 10 | 720p (1280×720) | 16 | 12 |

- **Down fast:** 2 bad seconds (loss > 6 %, jitter > 250 ms, or fps collapsing).
- **Up slowly:** 8 healthy seconds, and never within 15 s of a step down.
- The camera sends a **report** every second (frames it actually sent, time spent sending). If frames are sent but don't arrive, that's the network, so Auto steps down. If the sensor itself is slow (dim light), nothing is lost, and Auto leaves the resolution alone instead of restarting the camera for nothing.
- Resolution changes restart the camera driver, so Auto allows at most one every 10 s.
- **FEC** (one parity packet per 5) switches on as soon as loss appears and off after 30 s without loss.

The fixed choices are 120p, 180p, 240p, 320p, 480p, 600p and 720p. 120p and 180p are for weak links (slow mobile data, crowded WiFi). **1080p** is manual only: the OV3660 manages only about 5 fps at Full HD.

### Latency: the jitter buffer

| Mode | Buffer | Feel |
|------|--------|------|
| Low | 0–200 ms | Near-instant; stutters on a bad network |
| Balanced (default) | 40–300 ms | Smooth with little delay; follows measured jitter |
| Smooth | 1–2 s | Like YouTube Live: very smooth, clearly delayed |

Frames carry the camera's capture time. The buffer shows them at even intervals, grows immediately when jitter rises, and shrinks slowly (40 ms/s) once the network calms down.

### Live stats

While streaming, the preview shows `LIVE · AUTO 480p · P2P · 20 fps` on the left and `buffer · jitter · loss · fixed · kbps` on the right. Logcat tags: `RemoteCam/Stream`, `RemoteCam/P2P` (per-second stats) and `RemoteCam/ABR` (every quality change and its reason).

### Picture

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

Moving any slider switches to **Custom**. **Hold the video** to compare with the original. **Reset all settings** restores Auto quality, Balanced latency and the Natural picture. The profile, preset and every slider are saved in SharedPreferences (`viewer_settings`).

Enhancement runs at display time, so it costs no decode time and never changes what is sent.

## Design

- **Layout:** landscape only. A 372 dp control panel sits on the left, and the live preview fills the rest.
- **Panel:** brand header, then the camera header (name + Bluetooth chip + Disconnect), then the **Live video** card (Start/Stop, always visible), then four tabs: **Status**, **Remote**, **Quality**, **Picture**.
- **Preview overlays:** a top row holds the `LIVE · 480p · 20 fps` and `AUTO · UDP` pills, and "Original" while holding. A bottom stats bar shows buffer, jitter, loss, FEC and rate, plus "Hold to compare". Nothing overlaps.
- **Colours ("Midnight Iris"):** neutral surfaces stepped by elevation (`Background → Surface → SurfaceRaised → SurfaceHigh`), one iris accent `#8B9DFF`, and status colours for success, warning, danger and live. Every text colour is chosen for at least 4.5:1 contrast on the surface it sits on. It is always dark, with no dynamic colour.
- **WiFi setup:** the SSID field has a ↻ button that re-reads the phone's current WiFi name, for when you've switched networks.

## Remote link test (stage 2 proof of concept)

Tests a direct phone ↔ camera connection over the internet. It uses no server for video; the addresses are swapped over Bluetooth for now.

1. Make sure the camera is on WiFi and the app is connected over Bluetooth. **Remote link (test)** shows the camera's public address and NAT type.
2. Leave **Use mobile data** on. The app sends this test over mobile data even if the phone is on WiFi, exactly as if you were away from home.
3. Tap **Connect remotely**. The app finds the phone's public address, sends it over Bluetooth, and both sides punch through.
4. When it says "Connected directly over the internet", tap **Start video**. The badge shows `P2P`.
5. You can now walk out of Bluetooth range; video keeps flowing over the internet.

Logcat tag `RemoteCam/P2P` shows each step: `local public endpoint`, `hole punched`, `remote session authenticated`, and `stats[p2p]`.

| NAT (camera / phone) | Expected result |
|---|---|
| cone / cone | Direct link should work |
| either symmetric | Punching will probably time out, and a relay (TURN) would be needed |

## Remote access (pairing + MQTT)

The app ships with no broker credentials. Everything it needs comes from the camera:

1. Connect to a camera over Bluetooth within 10 minutes of powering it on. The app reads the camera's profile (broker address, shared app login, camera ID, private pairing key) and saves it under **My cameras**.
2. Away from home, tap **Watch** on a saved camera. The app logs into the broker with the saved login, sees the camera's status, and sends it a command signed with the pairing key.
3. The phone's and camera's public addresses are swapped, both punch through their routers, and video flows directly.

**Remote → Address exchange** chooses how addresses are swapped: Auto (Bluetooth when nearby, else internet), Bluetooth only, or Internet only. **Reset access** (Bluetooth only) gives the camera a new key, so every phone has to pair again.

WiFi settings can only be changed over Bluetooth.

## Camera recovery

If the camera module stops responding (State shows "Camera not detected"), the board retries on its own every 5 s. The **Live video** card and the **Status** tab also offer **Retry camera** (restarts only the camera driver) and **Restart board** (full reboot; the app reconnects over Bluetooth).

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
| "Camera in use"                          | One viewer at a time; someone else is watching. Wait until they stop |
