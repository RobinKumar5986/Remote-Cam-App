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
```

- `wifi`: the ESP32 tries to join the network. Credentials are saved to NVS only after the connection succeeds.
- `forget`: erases saved credentials and disconnects.
- `refresh`: re-sends the State notification right away.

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
| `0x02` | FRAME   | ESP32→phone  | `seq` uint32 BE, `timestampMs` uint32 BE, then JPEG bytes |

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
  │── {"t":"bye"} ──▶│   app closing / backgrounded; ESP32 closes the socket
```

- `start` may include `"udp": <port>`, the phone's local UDP port. Frames are then sent over UDP to the phone's IP on that port, and `started` answers with `"transport":"udp"`. Without `udp`, frames use TCP FRAME packets and `"transport":"tcp"`.
- If no complete UDP frame arrives within 3 s of `started`, the phone sends `start` again without `udp` to fall back to TCP.
- `start` fields are all optional. `res` is one of `qvga`, `vga`, `svga`, `hd` (default `vga`). `fps` is 1–30 (default 15). `q` is JPEG quality 10–40, where lower is better quality (default 15).
- The ESP32 closes the socket if nothing arrives for 10 s.
- `bye`, or a clean socket close, is an explicit end: the ESP32 turns Bluetooth back on immediately. After an idle timeout or a send failure it keeps fast-WiFi mode for 20 s so the phone can reconnect.
- One client at a time. A second client gets `{"t":"error","code":"busy"}` and is closed.

## 3. UDP video (ESP32 → phone)

Each JPEG is split into chunks of at most 1400 bytes. Every datagram:

```
+------+-----------------+----------------+----------------+-------------------+-----------+
| 0x03 | frameId u32 BE  | index u16 BE   | count u16 BE   | frameSize u32 BE  | chunk     |
+------+-----------------+----------------+----------------+-------------------+-----------+
  1 B        4 B              2 B              2 B               4 B            ≤1400 B
```

- The chunk at `index` starts at byte `index * 1400` of the JPEG.
- The phone shows a frame once all `count` chunks have arrived. Incomplete older frames are dropped, never waited for.
- `frameId` restarts at 0 on every `started`.

### Errors (ESP32 → phone)

```json
{"t":"error","code":"auth"}      wrong token or version, socket closed
{"t":"error","code":"busy"}      another client is connected, socket closed
{"t":"error","code":"camera"}    camera not available or capture failed
{"t":"error","code":"bad_request"}
```
