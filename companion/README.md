# VoiceRead PC companion

Lets a Windows or Linux computer generate the speech for the VoiceRead phone app, using its
processor or graphics card. The phone sends each sentence over your home network, the computer
sends the audio back, and the phone plays and caches it as usual.

It is the speech engine's own server (`tts-server` from qwentts.cpp) with two additions for home
use: a pairing code, and a rule that only local-network devices are answered.

## Start it

**Windows:** unzip, then double-click `voiceread-companion.cmd`.
If Windows asks about the firewall, allow access on **Private networks** only.

**Linux:** unpack, then run `./voiceread-companion.sh`.
For a graphics card you need the Vulkan loader and a driver (on Debian/Ubuntu:
`sudo apt install libvulkan1 mesa-vulkan-drivers`). Without them it runs on the processor.

The first start downloads the speech model (about 2.4 GB). Then it prints:

```
In the phone app: Models -> PC companion
    Address       192.168.1.20:8765
    Pairing code  K7PX9M2QWD
```

## Connect the phone

1. Put the phone on the same network as the computer.
2. In the app open **Models → PC companion**.
3. Type the address and pairing code, tap **Save and test**, then turn the switch on.

Turn the switch off to go back to generating on the phone.

**More than one PC:** run the companion on each one. Every PC shows its own address and pairing
code. In the app tap **Add a PC** for each, then tap the one you want to use. **Check all** shows
which of them are running right now.

## What "local network only" means here

- The server refuses any device whose address is not a home-network address
  (10.x, 172.16-31.x, 192.168.x, or the IPv6 equivalents), even if your router forwards a port to it.
- Every request needs the pairing code. It is created on first start and kept in
  `pairing-code.txt`. Delete that file to get a new one.
- The phone app refuses to connect to anything but a home-network address.
- The connection is plain HTTP. Other devices on the same network could read the book text
  and the voice clip in transit. Use it on a network you trust.

## Options

Set these as environment variables before starting:

| Variable | Meaning | Default |
| --- | --- | --- |
| `VOICEREAD_PORT` | Port to listen on | `8765` |
| `VOICEREAD_MODEL` | `1.7b` (better voice) or `0.6b` (lighter) | `1.7b` |
| `VOICEREAD_QUANT` | `Q8_0` (better) or `Q4_K_M` (smaller) | `Q8_0` |
| `VOICEREAD_DEVICE` | `Vulkan0`, `CPU`, ... | best available |

The server prints which device it chose when it starts. If the graphics card gives trouble, set
`VOICEREAD_DEVICE=CPU`.
