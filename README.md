# Veyro

Veyro is a Windows-to-Meta-Quest wireless display project.

## Local Wi-Fi milestone

The current implementation supports a first local-network screen-sharing flow:

1. Start Pairing in the Windows app. It shows a six-digit code and listens for Quest discovery.
2. Enter that code in Veyro VR. The headset discovers the PC over UDP and sends a pairing request.
3. Approve Headset in the Windows app.
4. Start Sharing on Windows.
5. Select Accept & View in the headset to start the live screen feed.

The Windows sender captures the primary monitor and streams JPEG frames over a local TCP/HTTP connection. The Quest client displays the feed full-screen inside its Android app.

## Requirements

- Windows 10 or Windows 11
- Meta Quest 3 or Quest 3S
- Both devices connected to the same Wi-Fi network
- Allow Veyro through Windows Defender Firewall on private networks if Windows asks

## Current limitations

- Local Wi-Fi only. Internet relay and use away from the same network are not included.
- The MJPEG video path is a functional prototype, not an optimized WebRTC streaming pipeline.
- Computer audio is not included yet.
- The Quest viewer is a full-screen Android app view, not yet a native 3D floating monitor in an OpenXR VR environment.
- One headset client at a time.
- CI build success does not replace testing on the actual Quest headset and Windows PC.
