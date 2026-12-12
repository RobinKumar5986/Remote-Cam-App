# AI context — RemoteCam (Android)

Read this first. It covers what you need to work on this repo without exploring everything.

## What this is

A Kotlin / Jetpack Compose Android app (`com.kgjr.remotecam`) that controls an ESP32-S3 + OV3660 camera running the **EspCamera** firmware (a separate PlatformIO repo at `~/Desktop/Esp32/EspCamera`).

- **Stage 1 (current):** BLE provisioning and discovery, then a direct TCP stream on the same WiFi network.
- **Stage 2 (planned):** MQTT for start/stop signaling and a NAT-traversing P2P video link (likely WebRTC: STUN, with TURN as a fallback), so it works from anywhere with no server cost. Keep the control layer transport-agnostic.

## Source of truth

- `docs/PROTOCOL.md` is the wire contract. The firmware has an identical copy. **Change both copies and both codebases together.**
- `core/protocol/RemoteCamProtocol.kt` mirrors it in code (UUIDs, packet types, message builders). Don't scatter protocol strings elsewhere.

## Architecture

```
MainActivity ── permissions + Bluetooth enable ── RemoteCamScreen(viewModel)
RemoteCamViewModel (AndroidViewModel, one per app)
  ├─ BleScanner         Flow<ScannedDevice>, filtered by service UUID, 15 s scan window
  ├─ BleDeviceClient    GATT; all ops serialized via Mutex + CompletableDeferred (one in flight, 5 s timeout)
  │                     exposes link: StateFlow<BleLink>, deviceState: StateFlow<DeviceState?>
  ├─ PhoneWifiProvider  current SSID (NetworkCallback FLAG_INCLUDE_LOCATION_INFO on 31+, WifiManager below)
  └─ StreamClient       TCP session on Dispatchers.IO; status: StateFlow<StreamStatus>, frame: StateFlow<Bitmap?>
UI state: RemoteCamUiState (immutable data class), updated with _ui.update { }.
```

- No DI framework, no navigation library. Screen content is chosen from state (`selected == null` → find pane, otherwise camera pane).
- The video frame is a separate StateFlow, so 15 fps updates don't recompose the control panel.
- A BLE drop keeps the last DeviceState, so an active TCP stream keeps running. Only a token change or WiFi loss closes it.
- `StreamClient` reconnects automatically while the user wants video (`Reconnecting` status, backoff of 1–5 s, at most 8 attempts; the counter resets after a 10 s stable session). `auth`/`busy` errors are fatal.
- Video path: network threads, then `UdpFrameAssembler` (v2 header with captureMs, XOR FEC recovery), then `VideoPipeline.submit()`. The pipeline is an adaptive jitter buffer: it estimates base transit (min over 10 s) and jitter (p95 over 5 s), and shows each frame at captureMs + base + bufferDelay, with bufferDelay bounded by `LatencyMode`. It decodes at display time into a 4-bitmap pool and publishes `LinkStats` every second.
- `AdaptiveQuality` (receiver-side ABR) consumes `LinkStats`, including the camera's `report` (senderFps, senderSendMs, senderIntervalMs). The link is bad when there is loss, delivery (received/sent) is below 0.75, jitter is high, or the sender is busy sending (send ≥ 90 % of the interval). Low fps with full delivery counts as a camera limit and is ignored. It walks `QualityLadder.steps` (down after 2 bad seconds, up after 8 good ones, at most one resolution change per 10 s, 4 s settle) and toggles FEC (group 5).
- Rendering: `frame` is collected inside `PreviewPane` only, and `CameraActions` is `remember`ed, so new frames don't recompose the control panel. The ViewModel's `onLinkStats` pushes the returned `StreamSettings` with `start` to whichever client is active.
- Video arrives over UDP (`UdpFrameAssembler` reassembles chunks and drops incomplete frames). `StreamClient.tick` falls back to TCP frames if no UDP frame arrives within 3 s. Logcat `stats[udp|tcp]` lines include the dropped-frame count.
- Quality: `QualityChoice` (Auto or a fixed `QualityLevel`) and `LatencyMode` are persisted in `ViewerSettingsStore`. `PictureSettings` drive `EnhancedFrame`: a ColorMatrix for contrast/brightness/saturation/warmth (all APIs), plus one AGSL RuntimeShader pass (API 33+, gated by `isGpuEnhanceSupported`; each stage is skipped when its slider is 0) doing a bilateral denoise, then CAS sharpening, then wide-radius detail, then a shadow gamma lift. Shader sample offsets are in source pixels (`radius` = upscale factor). `PicturePreset` holds the named presets; editing a slider sets `Custom`. Holding the preview passes `enhance = false` for an A/B view. `ViewerSettingsStore` persists the profile, preset and sliders; `resetAllSettings` clears it and restores Balanced + Natural.
- `WifiLowLatencyLock` (WIFI_MODE_FULL_LOW_LATENCY) is held while video is wanted. Phone-side WiFi power save otherwise delays TCP round trips.
- Stream logs use the Logcat tag `RemoteCam/Stream` (per-second fps, KB/frame, decode ms, frame gaps).
- The TCP connection is opened lazily on **Start video** (`connect(..., startWith = settings)`). It is closed when the BLE state shows the token changed (camera rebooted) or the WiFi isn't connected.

## Remote link (stage 2 proof of concept)

- `data/p2p/RemoteStreamClient`: `prepare(useMobileData)` opens a UDP socket (bound to cellular via `CellularNetwork` if asked) and runs `StunClient.discover`. Then `connect(cameraHost, cameraPort, token)` punches (0x10 + token), sends `hello` until `welcome`, then `start`. Video arrives as 0x03 chunks into its own `UdpFrameAssembler` + `FrameDecoder`.
- The ViewModel's `connectRemote()` is the signaling step: it sends `RemoteCamProtocol.Ble.p2p(ip, port)` over BLE. Swap this call for MQTT later and nothing else changes.
- `ui.stream`, `frame` and `fps` come from the remote client while its status isn't `Idle`, and otherwise from the LAN `StreamClient`. Start/stop and profile changes are routed to whichever is active.
- The camera's P2P info comes from BLE characteristic `7a1e0004` as `P2pInfo`.

## Remote access (pairing + MQTT)

- No secrets in the APK. `BleDeviceClient.readProfile()` reads characteristic `7a1e0005`; `CameraProfile.parse` turns it into a `SavedCamera` (id, BLE address, broker, app login, pairing key), stored by `CameraStore` (SharedPreferences JSON).
- Pairing runs automatically when BLE becomes Ready (`pairWithCamera`). Status is `PairingStatus`; the window is 10 min after camera boot.
- `data/cloud/CloudSignaling` (Paho `MqttAsyncClient`, TLS, auto-reconnect) watches `remotecam/<id>/{online,state,p2p}`. `send()` wraps commands in `{"cmd","seq","sig"}` with HMAC-SHA256(key, nonce|seq|cmd); `linkToken(seq)` derives the P2P token.
- `SignalVia` (Auto/Bluetooth/Internet) picks the address-exchange route; `RemoteCamUiState.signalRoute` resolves it. A Bluetooth route uses the LAN session token; an Internet route uses the derived link token.
- `remoteOnly` mode (`openCamera(saved)`) shows a camera without BLE. Cloud state has no `token`, so `canShowCamera` accepts `isOnline` there.

## App lifecycle

- `MainActivity.onStop` (unless it's a config change) calls `onAppBackground()`: sends TCP `bye`, closes the stream, disconnects GATT, and returns the UI to the find screen. The current device is remembered as `pausedDevice`.
- `onStart` / permission grant calls `onAppForeground()`, which is idempotent. It reconnects in this order: `pausedDevice`, a RemoteCam already connected at the system level (`BleScanner.connectedCameras()`), then a scan that auto-selects the last used device (saved in `ViewerSettingsStore` when BLE reaches Ready).
- **Disconnect** (`leaveDevice`) turns off auto-connect for the session. `onCleared` sends `bye` (blocking, 300 ms max) and releases everything.
- If the process is killed, the OS closes the socket. The ESP32 sees a clean close and resumes BLE; the phone's BLE stack drops the GATT link.

## Constraints and gotchas

- BLE APIs have API-33 split signatures (`writeCharacteristic`, `writeDescriptor`, `onCharacteristicRead/Changed`). Both paths are implemented. Keep them in sync.
- Request MTU 247 before writing commands. JSON payloads exceed the default 20 bytes.
- Android can't read saved WiFi passwords. Only the SSID is pre-filled.
- The ESP32 is 2.4 GHz only. The UI warns when the phone is on 5 GHz.
- Landscape only (`sensorLandscape` in the manifest).
- Dependency versions are pinned to work with AGP 9.0.1 / compileSdk 36: core-ktx 1.17.0, lifecycle 2.9.4, activity-compose 1.11.0. Newer AndroidX releases (core 1.19+, lifecycle 2.11+, activity 1.13+) need AGP 9.1 + compileSdk 37.

## UI rules

- **Colours:** only from `ui/theme/RcColors` (Midnight Iris). Surfaces step `Background → Surface → SurfaceRaised (cards) → SurfaceHigh (inputs/tiles)`. Text uses `TextPrimary/Secondary/Muted`, the accent is `Accent` / `AccentContainer` / `AccentText`, and status uses the `Tone` enum. Never use dynamic colour or raw hex in screens.
- **Spacing and shapes:** only from `ui/theme/Dimens.kt` (`Space.xs…xl`, `Radius.sm…xl/pill`, `Sizes`).
- **Components:** build screens from `ui/components/Components.kt` (RcCard, PrimaryButton, SecondaryButton, QuietButton, RcTextField(trailing), StatusChip, OverlayPill, InfoRow, Notice(Tone), SegmentedTabs, ChoiceGrid, SettingSlider, Hint, SectionLabel). Add new shared pieces there, not inline.
- **Structure:** `CameraPane` holds the header, `VideoCard` and the tabs. Each tab is its own file (`StatusTab`, `RemoteTab`, `QualityTab`, `PictureTab`). Preview overlays live only in `PreviewPane`'s `TopBar` and `StatsBar`.
- Copy is short, plain, and action-oriented.

## Code rules

- Minimal, clean code. **Comments only where something is non-obvious.** No narrating comments.
- Keep layering: `core` (pure models/protocol) ← `data` (Android I/O) ← `ui` (ViewModel + Compose). UI never touches Bluetooth or sockets directly.
- New features get their own file in the matching package. Don't grow MainActivity.

## Common tasks

- **New BLE command:** a builder in `RemoteCamProtocol.Ble`, a ViewModel function that calls `ble.send(...)`, firmware `handleBleCommand`, and both PROTOCOL.md copies.
- **New TCP control message:** `RemoteCamProtocol.Tcp`, `StreamClient.handleControl`, firmware `StreamServer::handleControl`, and both PROTOCOL.md copies.
- **Tune quality or latency:** the ladder is in `QualityLadder` and the buffer bounds in `LatencyMode` (`core/model/ViewerSettings.kt`). ABR thresholds are in `AdaptiveQuality`. Firmware limits are in `config.h` (fps ≤ 30, q 10–40, FEC group ≤ 10).
