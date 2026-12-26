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

The first start downloads the models (about 4.4 GB: 2.4 GB for speech, 2 GB for "Describe a
voice"). Then it prints:

```
In the phone app: Models -> PC companion
    Address       192.168.1.20:8765
    Pairing code  K7PX9M2QWD
```

## Connect the phone

1. Put the phone on the same network as the computer.
2. In the app open **Models → PC companion** and tap **Find PCs**. Tap **Add** next to this
   computer. (Or tap **Add a PC** and type the address yourself.)
3. Type the pairing code, tap **Save and test**, then turn the switch on.

Turn the switch off to go back to generating on the phone.

**More than one PC:** run the companion on each one. Every PC shows its own address and pairing
code. In the app tap **Add a PC** for each, then tap the one you want to use. **Check all** shows
which of them are running right now.

**Updating from an older companion folder:** copy the `models` folder and `pairing-code.txt` from
the old folder into the new one before starting, so nothing is downloaded twice and the phone
stays paired.

## Describe a voice

In the app's **Voices** tab, **Describe a voice** asks this computer to invent a voice from a
preset ("Woman · American", "Man · British", ...) or from your own description. The computer
loads a second model for that one request and releases it afterwards, so it uses no memory the
rest of the time. By default the voice is made on the processor, which takes around half a
minute to a couple of minutes; that way it never competes with the speech model for graphics
memory. If your graphics card has room for both, set `VOICEREAD_DESIGN_DEVICE=Vulkan0`.

The result is saved on the phone as an ordinary voice. After that it works with every engine,
including the phone's own, without this computer.

## What "local network only" means here

- The server refuses any device whose address is not a home-network address
  (10.x, 172.16-31.x, 192.168.x, or the IPv6 equivalents), even if your router forwards a port to it.
- Every request needs the pairing code. It is created on first start and kept in
  `pairing-code.txt`. Delete that file to get a new one.
- The phone app refuses to connect to anything but a home-network address.
- **Find PCs** works by the phone broadcasting one small question on the network it is on.
  This computer answers only local addresses, with its name, port and model names. The pairing
  code is never part of that exchange. Set `VOICEREAD_DISCOVERY=0` to stay silent.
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
| `VOICEREAD_DESIGN` | `0` turns "Describe a voice" off and skips its 2 GB model | `1` |
| `VOICEREAD_DESIGN_DEVICE` | Where a described voice is made | `CPU` |
| `VOICEREAD_NAME` | Name phones see when they search | computer's name |
| `VOICEREAD_DISCOVERY` | `0` stops answering phones that search the network | `1` |

The server prints which device it chose when it starts. If the graphics card gives trouble, set
`VOICEREAD_DEVICE=CPU`.
