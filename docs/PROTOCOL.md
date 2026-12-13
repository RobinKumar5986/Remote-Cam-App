# RemoteCam Protocol v1

This file is shared by both projects. `EspCamera` (firmware) and `RemoteCam` (Android) must keep identical copies of it. Change both copies together.

## Overview

```
Phone ──BLE──▶ ESP32     setup + discovery (WiFi credentials in, IP/port/token out)
Phone ──TCP──▶ ESP32     control handshake, start/stop, ping (same WiFi network, no server)
ESP32 ──UDP──▶ Phone     JPEG frames, chunked (TCP frames are the fallback)
```

Stage 2 will move the control messages onto MQTT and the video onto a NAT-traversing P2P link. The JSON control messages below are transport-agnostic so they can be reused there.

## 1. BLE (GATT)

The ESP32 advertises as `RemoteCam-XXXX`, where XXXX is the last 2 MAC bytes in hex, with the service UUID below. It always advertises, even after WiFi is set up, so the phone can rediscover its IP at any time.

| Item    | UUID                                   | Properties     |
|---------|----------------------------------------|----------------|
| Service | `7a1e0001-5c3a-4d2b-9f6e-2b8c4a9d1e01` |                |
| Command | `7a1e0002-5c3a-4d2b-9f6e-2b8c4a9d1e01` | write          |
| State   | `7a1e0003-5c3a-4d2b-9f6e-2b8c4a9d1e01` | read, notify   |

The phone requests MTU 247 before writing. All payloads are UTF-8 JSON.

### Commands (phone → ESP32, write to Command)

```json
{"op":"wifi","ssid":"HomeWiFi","pass":"secret"}
{"op":"forget"}
{"op":"refresh"}
{"op":"camera_reset"}
{"op":"reboot"}
```

- `wifi`: the ESP32 tries to join the network. Credentials are saved to NVS only after the connection succeeds.
- `forget`: erases saved credentials and disconnects.
- `refresh`: re-sends the State notification right away.
- `camera_reset`: restarts the camera driver (3 attempts, then falls back to VGA). The board also retries on its own every 5 s while the camera is down; State shows `"camera":"none"` until it recovers.
- `reboot`: restarts the whole board after about 300 ms. The session token changes, so the phone must reconnect.

### State (ESP32 → phone, read / notify)

```json
{"wifi":"connected","ssid":"HomeWiFi","ip":"192.168.1.42","port":5050,"token":"a1b2c3d4","rssi":-58,"stream":"idle","camera":"OV3660","fw":"0.1.0"}
```

| Field    | Values                                               |
|----------|------------------------------------------------------|
| `wifi`   | `idle`, `connecting`, `connected`, `failed`          |
| `stream` | `idle` (no client), `ready` (client authenticated), `streaming` |
| `camera` | sensor name, or `none` if the camera failed to start |
| `token`  | random per boot; required in the TCP `hello`         |

A State notification is sent whenever any field changes.

## 2. TCP stream (port 5050)

### Framing

Every packet in both directions:

```
+--------+----------------------+-----------------+
| type   | length (uint32, BE)  | payload         |
| 1 byte | 4 bytes              | length bytes    |
+--------+----------------------+-----------------+
```

| type   | Name    | Direction    | Payload                                                  |
|--------|---------|--------------|----------------------------------------------------------|
| `0x01` | CONTROL | both         | UTF-8 JSON, max 1024 bytes                                |
| `0x02` | FRAME   | ESP32→phone  | `seq` uint32 BE, `captureMs` uint32 BE, then JPEG bytes |

FRAME packets are only used in TCP mode (fallback).

### Handshake and session

```
phone                                   esp32
  │── {"t":"hello","v":1,"token":"…"} ──▶│   must arrive within 5 s of connect
  │◀── {"t":"welcome","v":1,"camera":"OV3660","res":"vga"} ──│
  │── {"t":"start","res":"vga","fps":15,"q":12} ──▶│
  │◀── {"t":"started","res":"vga","fps":15} ──│
  │◀══ FRAME, FRAME, FRAME … ══│
  │── {"t":"stop"} ──▶│
  │◀── {"t":"stopped"} ──│
  │── {"t":"ping"} ──▶│   every 3 s
  │◀── {"t":"pong"} ──│
  │◀── {"t":"report","fps":14.8,"send":22,"interval":50} ──│   every 1 s while streaming
  │── {"t":"bye"} ──▶│   app closing / backgrounded; ESP32 closes the socket
```

- `start` may include `"udp": <port>`, the phone's local UDP port. Frames are then sent over UDP to the phone's IP on that port, and `started` answers with `"transport":"udp"`. Without `udp`, frames use TCP FRAME packets and `"transport":"tcp"`.
- If no complete UDP frame arrives within 3 s of `started`, the phone sends `start` again without `udp` to fall back to TCP.
- `start` fields are all optional. `res` is one of `qqvga` (160×120), `hqvga` (240×176), `qvga` (320×240), `hvga` (480×320), `vga` (640×480), `svga` (800×600), `hd` (1280×720) or `fhd` (1920×1080); the default is `vga`. `fec` is the FEC group size (0 = off). `fps` is 1–30 (default 15). `q` is JPEG quality 10–40, where lower is better quality (default 15).
- `report` is the camera's sender report: frames actually sent per second, average send time per frame (ms), and the target frame interval (ms). The phone's Auto quality compares it with what arrived, to tell network loss from a slow sensor.
- The ESP32 closes the socket if nothing arrives for 10 s.
- `bye`, or a clean socket close, is an explicit end: the ESP32 turns Bluetooth back on immediately. After a send failure it keeps fast-WiFi mode for 20 s so the phone can reconnect.
- One client at a time. A second client gets `{"t":"error","code":"busy"}` and is closed.

## 3. UDP video (ESP32 → phone), v2

Each JPEG is split into data chunks of at most 1400 bytes. Every datagram has a 17-byte header:

```
+------+----------------+---------------+---------------+------------------+-------------------+---------+
| type | frameId u32 BE | index u16 BE  | count u16 BE  | frameSize u32 BE | captureMs u32 BE  | payload |
+------+----------------+---------------+---------------+------------------+-------------------+---------+
  1 B        4 B              2 B             2 B              4 B                4 B           ≤1400 B
```

| type   | Meaning |
|--------|---------|
| `0x03` | Data chunk. `index` = chunk number; its bytes start at `index * 1400` of the JPEG |
| `0x04` | FEC parity. `index` = group number; payload (1400 B) = XOR of the group's data chunks, zero-padded |

- `count` is always the number of data chunks. `captureMs` is the camera's `millis()` when the frame was captured. The phone's jitter buffer uses it to pace playout.
- **FEC:** when `start` has `"fec": G` (1–10, 0 = off), the camera sends one parity chunk after every G data chunks (and after the last one). If exactly one data chunk of a group is lost, the phone rebuilds it by XOR-ing the parity with the group's other chunks. `started` echoes `"fec"`.
- Chunks are sent in bursts of 8 with a 0.4 ms pause, so big frames don't overflow the AP or the phone's socket.
- The phone shows a frame once all `count` data chunks are present (received or recovered). Older incomplete frames are dropped, never waited for.
- `frameId` restarts at 0 on every `started`.

### Errors (ESP32 → phone)

```json
{"t":"error","code":"auth"}      wrong token or version, socket closed
{"t":"error","code":"busy"}      another client is connected, socket closed
{"t":"error","code":"camera"}    camera not available or capture failed
{"t":"error","code":"bad_request"}
```

## 4. Remote link (stage 2 proof of concept)

Lets the phone reach the camera over the internet without a server for video. For now the addresses are exchanged over BLE (phone next to the camera); MQTT will replace exactly that step later.

### BLE additions

| Item | UUID | Properties |
|------|------|------------|
| P2P info | `7a1e0004-5c3a-4d2b-9f6e-2b8c4a9d1e01` | read, notify |

```json
{"pub":"49.37.12.8:41022","nat":"cone","p2p":"idle"}
```

- `pub`: the camera's public address for its UDP port 5051, as seen by STUN (`stun.l.google.com:19302`, `stun.cloudflare.com:3478`). It's refreshed every 15 s, which also keeps the NAT mapping open.
- `nat`: `cone` when both STUN servers see the same port (punchable), `symmetric` when they differ (direct link unlikely), and `unknown` otherwise.
- `p2p`: `idle`, `punching`, `connected` or `streaming`.

Commands:

```json
{"op":"p2p","ip":"<phone public ip>","port":<phone public port>}
{"op":"p2p_stop"}
```

### UDP packets (camera port 5051 ↔ phone's STUN-discovered socket)

| First byte | Name    | Payload |
|------------|---------|---------|
| `0x10`     | PUNCH   | session token (ASCII). Sent by both sides every 200 ms until the other side's packet arrives, then every 5 s as a keepalive |
| `0x01`     | CONTROL | UTF-8 JSON: the same `hello`/`welcome`/`start`/`started`/`stop`/`stopped`/`ping`/`pong`/`bye`/`error` messages as TCP |
| `0x03`     | CHUNK   | the same video chunk format as section 3 (`started` answers `"transport":"p2p"`) |

STUN responses arrive on the same socket and are told apart by the magic cookie `21 12 A4 42` at bytes 4–7.

### Sequence

1. The camera keeps its STUN mapping fresh and publishes `pub`/`nat` over BLE.
2. The phone opens a UDP socket (bound to mobile data if requested) and runs STUN to get its own public address.
3. The phone writes `{"op":"p2p",...}` over BLE. The camera starts punching towards the phone, and the phone starts punching towards the camera's `pub`.
4. When either side receives a valid PUNCH, it adopts that packet's source address as the peer. The phone then sends `hello` (resent every 1 s until `welcome`), then `start`.
5. Video chunks flow camera → phone. The phone pings every 3 s. The camera closes the link after 60 s without a heartbeat (§6); the phone gives up after 12 s without any packet.

Only one viewer can use the camera at a time. A LAN stream and a remote stream reject each other with `busy`, and a second local client gets `busy` on connect. While a remote phone is connected, a link request from a different phone is ignored (the app checks the camera's `stream` and `p2p` state first and says the camera is in use). Over the broker, `p2p_stop` only cancels a link that hasn't connected yet; a connected phone ends its session with `bye`.

## 5. Cloud signaling (MQTT) and pairing

Replaces the Bluetooth address swap when the phone is away. Only small JSON crosses the broker; video stays on the direct UDP link from §4.

### Who holds what
| Where | Holds |
|---|---|
| Camera firmware (`include/secrets.h`, gitignored) | Broker host, the camera's own login, the shared app login, the broker CA |
| Camera flash (NVS, created on first boot) | 16-byte random pairing key |
| Phone (saved per camera after pairing) | Broker host, shared app login, camera ID, pairing key |
| App APK | Nothing secret |

### Pairing (Bluetooth, once per phone)
- BLE characteristic `7a1e0005` (read) returns the camera profile:
  `{"v":1,"id":"RemoteCam-6E8C","host":"…","port":8883,"user":"<app user>","pass":"<app pass>","key":"<32 hex>"}`
- It is only served for 10 minutes after power-on. Otherwise it returns `{"err":"closed"}`, or `{"err":"no_cloud"}` when the firmware has no broker login.
- The BLE state carries `"pair": true|false` so the app can show whether the window is open.
- BLE command `{"op":"unpair"}` replaces the key. Every saved phone must pair again.

### Topics (`<id>` = BLE name)
| Topic | Direction | Retained | Payload |
|---|---|---|---|
| `remotecam/<id>/online` | camera → phone | yes | `"1"` on connect, `"0"` as Last Will |
| `remotecam/<id>/state` | camera → phone | yes | BLE State without `token`, plus `nonce` |
| `remotecam/<id>/p2p` | camera → phone | yes | `pub`, `nat`, `p2p` |
| `remotecam/<id>/cmd` | phone → camera | no | signed envelope (below) |

### Signed commands
Every phone shares one app login, so the broker can't tell owners apart. The camera only obeys commands signed with its pairing key:

```json
{"cmd":"{\"op\":\"p2p\",\"ip\":\"1.2.3.4\",\"port\":5000}","seq":"1765612345678","sig":"<hex>"}
```

- `sig = HMAC-SHA256(key, nonce + "|" + seq + "|" + cmd)`. `nonce` comes from the camera's cloud state and is new every boot.
- `seq` must increase. Replays are dropped.
- `wifi`, `forget` and `unpair` are refused over MQTT.

### Session password
For a cloud-started link, the punch/hello token is `HMAC-SHA256(key, "link|" + nonce + "|" + seq)`, first 16 hex characters. Both sides derive it; it never crosses the broker. A Bluetooth-started link still uses the LAN session token.

### Remote sequence
1. Phone connects with the saved login and subscribes to `online`, `state`, `p2p`.
2. Phone runs STUN, then publishes a signed `p2p` command with its public address.
3. Camera verifies it and punches using the derived token. From there it is §4: `hello`, `start`, video.

### One viewer at a time, and session ownership
- The camera's P2P info carries `"sid"`: the first 8 hex chars of SHA-256 of the current session's link token. Phones compare it with their own session to tell "my leftover session" from "someone else is watching".
- A `p2p` command may include `"replaces": "<sid>"`. While a session is live, the camera only accepts a new link from the same token or one naming the live session's `sid`; any other phone is ignored.
- The phone always says `bye` (3 copies) when it closes or gives up. If it vanishes, the camera frees the slot after the 60 s heartbeat.

### Stall recovery (app)
- If nothing arrives for 3 s, the app re-sends a punch and `hello` every second to re-open the NAT mapping.
- After 20 s of silence it closes the link (with `bye`) and shows an error; Start video reconnects cleanly.

## 6. Heartbeat

- The app sends `{"t":"ping"}` every 3 s on the control channel (TCP for LAN, UDP for P2P). The camera answers `pong`.
- Any control message counts as a heartbeat. If the camera hears nothing for 60 s (`kHeartbeatTimeoutMs`), it sends `{"t":"closed","reason":"heartbeat","after":60}`, stops streaming and drops the link.
- The app treats `closed` as final (no auto-reconnect) and shows the reason in the video area.
