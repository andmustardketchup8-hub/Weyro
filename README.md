# Veyro

Veyro casts the live view from a Meta Quest headset to a Windows PC.

## Local Wi-Fi casting

1. Start Pairing in Veyro for Windows. The PC displays a six-digit code.
2. Enter the code in Veyro VR on the Quest.
3. Approve the headset request in the Windows app.
4. Press Start Receiving in the Windows app.
5. In Veyro VR, press Start Casting Headset View and approve the Android/Meta screen-capture permission prompt.
6. Veyro sends the headset compositor view to the PC. The Windows app displays the live frames. The capture service is designed to continue while the user returns to a VR app.

The Windows app is a receiver. It does not capture the Windows desktop and send it to the headset. Quest video capture uses Meta Horizon OS MediaProjection with user consent, and frame transport currently uses JPEG over the local network.

## Requirements

- Windows 10 or Windows 11
- Meta Quest 3 or Quest 3S
- Both devices connected to the same Wi-Fi network
- Allow Veyro through Windows Defender Firewall on private networks if Windows asks
- Approve the system screen-capture permission on the headset

## Current limitations

- Local Wi-Fi only. Internet relay and remote-network use are not included.
- Video is a functional MJPEG/JPEG frame prototype, not an optimized WebRTC pipeline; frame rate and image quality need device testing.
- Headset audio is not yet transmitted, although the Meta MediaProjection API supports audio capture with a separate AudioPlaybackCapture implementation.
- The Windows app shows a 2D preview window. A separate 3D/spatial viewer is not part of this version.
- One headset client at a time.
- CI build success does not replace testing on Quest 3/3S hardware, including confirming that the capture service remains active while another immersive app is foregrounded.
