# Intercom Test — WebRTC Audio + Video over LAN

A minimal working scaffold for testing a peer-to-peer intercom on Android. Two
phones (or tablets) on the same WiFi can call each other, with audio and video,
fully offline. No STUN/TURN, no internet required.

## Architecture

```
   ┌──────────────┐                 ┌──────────────┐
   │  Android A   │                 │  Android B   │
   │ (kitchen)    │◀──── media ────▶│ (livingroom) │
   └──────┬───────┘   peer-to-peer  └──────┬───────┘
          │                                │
          │       ┌───────────────┐        │
          └──────▶│  Signaling    │◀───────┘
            WS    │  Server       │   WS
                  │  (Node.js)    │
                  └───────────────┘
```

- **Signaling server** (Node.js + ws): sits on your hub/PC. Only relays SDP
  offers/answers, ICE candidates, and a presence list. Tiny — about 80 lines.
- **Android app** (Kotlin + libwebrtc + OkHttp): handles capture, encoding,
  peer connection, and UI. Once the SDP exchange is done, audio and video flow
  device-to-device — the server is no longer in the path.

## Project layout

```
intercom-test/
├── server/             Node.js signaling server
│   ├── package.json
│   └── server.js
├── android/            Android Studio project
│   ├── settings.gradle
│   ├── build.gradle
│   ├── gradle.properties
│   └── app/
│       ├── build.gradle
│       └── src/main/
│           ├── AndroidManifest.xml
│           ├── java/com/example/intercom/
│           │   ├── MainActivity.kt
│           │   ├── CallActivity.kt
│           │   ├── SignalingClient.kt
│           │   └── WebRTCClient.kt
│           └── res/
│               ├── layout/activity_main.xml
│               ├── layout/activity_call.xml
│               └── values/strings.xml
└── README.md
```

## 1. Run the signaling server

On your laptop or hub, on the same WiFi as your Android devices:

```bash
cd server
npm install
npm start
```

You should see:

```
Signaling server listening on 0.0.0.0:8080
```

Find your machine's LAN IP — `ipconfig` (Windows) or `ifconfig`/`ip a` (Linux/Mac).
Example: `192.168.1.10`. The Android devices will connect to
`ws://192.168.1.10:8080`.

## 2. Open the Android project

1. Open Android Studio → **Open** → select the `android/` folder.
2. Let Gradle sync. The first sync downloads the WebRTC library
   (`io.github.webrtc-sdk:android` — a community-maintained drop-in for the
   deprecated `org.webrtc:google-webrtc` artifact).
3. Connect a real Android device (the emulator works for one side, but
   camera/mic on the emulator is awkward — use real devices for real testing).

> **Important:** Use `minSdk 24` (Android 7.0) or higher. Two real devices on
> the same WiFi network are the easiest way to test.

## 3. Test a call

On both devices:

1. Enter the **server URL** (e.g. `ws://192.168.1.10:8080`).
2. Enter a **username** (e.g. `kitchen` and `livingroom`).
3. Tap **Connect**. Each device should appear in the other's user list.
4. On one device, **tap the other device's name** in the list.
5. The other device shows an **Incoming call** dialog. Tap **Answer**.
6. Audio + video starts flowing.

Mute, camera-off, and hang-up are on the call screen.

### Emulator caveat

If running the app on the emulator and the server on the same machine, use
`ws://10.0.2.2:8080` (special alias for the host loopback). For real devices
you must use the host's actual LAN IP.

## How offline works

The `RTCConfiguration` is created with **an empty ICE server list**:

```kotlin
val rtcConfig = PeerConnection.RTCConfiguration(emptyList())
```

This means peers use only **host candidates** — their actual LAN IPs. As long
as both devices are on the same subnet, they connect directly. No STUN, no
TURN, no internet needed. Latency is typically 50–150ms over WiFi.

## What's deliberately not in this scaffold

This is a test scaffold. For your production intercom, you'll want to add:

- **mDNS/NSD discovery** so devices find each other and the hub without
  hardcoded IPs. Android has `android.net.nsd.NsdManager` built in.
- **Foreground service + high-priority notifications** for incoming calls when
  the app is backgrounded — otherwise Doze mode kills the WebSocket.
- **`ConnectionService` integration** so calls show up in the system telecom
  UI with a proper full-screen ringer.
- **Reconnection logic** in `SignalingClient` (this version doesn't auto-reconnect).
- **Hardware AEC** via `AcousticEchoCanceler` if you'll run on speakers — the
  default WebRTC software AEC is decent but tablet speakers in a kitchen will
  benefit from hardware AEC where available.
- **Group calls** require an SFU (Mediasoup or Janus on the hub). Mesh works
  for 2–3 devices; beyond that you need an SFU.
- **Call ringtone** and proper UI states (ringing, dialing, connecting, ended).

## Signaling protocol (in case you want to extend it)

Client → server:

```json
{ "type": "register", "username": "kitchen" }
{ "type": "offer",         "to": "livingroom", "sdp": "..." }
{ "type": "answer",        "to": "kitchen",    "sdp": "..." }
{ "type": "ice-candidate", "to": "kitchen",    "sdpMid": "0", "sdpMLineIndex": 0, "candidate": "..." }
{ "type": "bye",           "to": "kitchen" }
{ "type": "reject",        "to": "kitchen" }
```

Server → client:

```json
{ "type": "registered", "username": "kitchen" }
{ "type": "users", "users": ["kitchen", "livingroom"] }
{ "type": "error", "message": "Username already taken" }
// All relayed messages get "from" added by the server.
```
