# Veyro

Veyro is a PC-to-Meta-Quest screen streaming project. The planned system has a Windows sender and an Android/Quest viewer, with six-digit pairing, explicit sharing consent, video and audio streaming, and a floating monitor experience.

## Target devices
- Meta Quest 3S and Meta Quest 3
- Windows 10 and Windows 11

## Development status
This repository is the starting point for the Veyro implementation. A working release requires both sender and headset clients, a signaling/pairing path, and end-to-end testing on real hardware. Do not treat a successful CI compile as proof that streaming works on a headset.

## Initial milestone
Build the project structure and CI pipelines first. The first usable milestone should support pairing and low-latency video on the same Wi-Fi network; internet relay and computer audio can follow once the local path is verified.
