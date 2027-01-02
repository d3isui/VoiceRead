# VoiceRead PC companion

Lets a Windows or Linux computer generate the speech for the VoiceRead phone app, using its
processor or graphics card. The phone sends each sentence over your home network, the computer
sends the audio back, and the phone plays and caches it as usual.

It also serves a **web reader**: a page any browser on your network can open to add a story and
have this computer read it aloud, with no app to install.

It can also act as the **director**: a language model that reads a book for the phone app and
works out who is speaking each line, so the right voice says it.

It is the speech engine's own server (`tts-server` from qwentts.cpp) with additions for home
use: a pairing code, a rule that only local-network devices are answered, and the web reader.
The director is a second program in the `director` folder (`llama-server` from llama.cpp) that
only this computer can reach; the phone asks for it through the speech server.

## Start it

**Windows:** unzip, then double-click `voiceread-companion.cmd`. The companion starts in the
background and its control page opens in a window of its own.
If Windows asks about the firewall, allow access on **Private networks** only.

**Linux:** unpack, then run `./voiceread-companion.sh --open`. That also puts **VoiceRead
Companion** in your applications menu for next time. To run it in a terminal instead, until
Ctrl+C, leave `--open` off.
For a graphics card you need the Vulkan loader and a driver (on Debian/Ubuntu:
`sudo apt install libvulkan1 mesa-vulkan-drivers`). Without them it runs on the processor.

## The control page

The companion has a page of its own at `http://127.0.0.1:8764`, which is what the shortcut
opens. It shows:

- whether the companion is running, and the progress of the model downloads;
- the **address and pairing code** to type into the phone app;
- a switch for every setting (pairing code, web reader, describe a voice, director, which model,
  graphics card or processor, port). Changes are saved at once and take effect when you press
  **Restart now**;
- **Start**, **Stop**, **Restart** and **Quit**, and the logs.

The page is answered on this computer only. Other devices cannot reach it, and neither can a
web site open in a browser on this computer. Anyone using this computer can open it.

## Start when the PC boots

On the control page, switch on **Start the companion when the PC is switched on**. Your system
asks for an administrator's permission once. From the next boot the companion starts before
anyone signs in, with no window; open the control page from the shortcut whenever you want it.

- **Linux:** it is registered as a systemd service that runs as you, not as root. If no
  password prompt can be shown, the page gives the command to run instead:
  `sudo ./voiceread-companion --install-startup` (and `--remove-startup` to undo it).
- **Windows:** it is registered as a startup task that runs as you, without storing your
  password, and the speech server is let through Windows Firewall on private networks (nobody
  is there at boot to answer the firewall's question). From an administrator terminal:
  `voiceread-companion.exe --install-startup` and `--remove-startup`.
- It belongs to this folder. After moving to a newer companion folder, switch it on again there.

The first start downloads the models (about 7.2 GB: 2.4 GB for speech, 2 GB for "Describe a
voice", 2.7 GB for the director); the control page shows how far each file is. Then the
control page shows the address and pairing code, and a terminal start prints:

```
In the phone app: Models -> PC companion
    Address       192.168.1.20:8765
    Pairing code  K7PX9M2QWD

In a browser on this network:  http://192.168.1.20:8765   (asks for the same pairing code)
In a browser on this computer: http://localhost:8765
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

**Updating from an older companion folder:** copy the `models` folder, `pairing-code.txt` and
`settings.txt` from the old folder into the new one before starting, so nothing is downloaded
twice, the phone stays paired and your settings are kept.

## Switching the pairing code off

On the control page, switch off **Ask for a pairing code** and press **Restart now**. (Or open
`settings.txt` in the companion folder, remove the `#` in front of `VOICEREAD_PAIRING=0`, and
start the companion again.) The page then shows the pairing code as off.

With the code off:

- Every device on your home network can use this PC for speech, voices and the director, and
  anyone on the network can open the web reader. That includes guests on your Wi-Fi and any
  other gadget on the network.
- In the phone app, leave the pairing code empty when you add the PC. A PC found with **Find
  PCs** says that it asks for none. The web reader opens straight away.
- Devices outside your network are still refused.
- Web sites are still refused. Without this, any web page open in a browser on your network
  could quietly use the PC, including speaking in a voice you have saved. So when a browser
  says a request comes from another site's page, or the page reached this PC under a name that
  is not a local one, the request is turned away.

Put the `#` back to switch the code on again; the code you had before is kept.

## Read in a browser

Open the address the companion prints (for example `http://192.168.1.20:8765`) in a browser on a
laptop, tablet or phone on the same network, and type the pairing code once.

- **Add a story:** choose an EPUB, a saved web page (HTML) or a text file, drop a file on the
  page, or paste text. For AO3, open the work, choose **Download → HTML**, and pick that file;
  the page shows its tags and details. To update a work in progress, download it again and pick
  the new file: the story is updated and your place is kept.
- **Listen:** press Play. The sentence being read is highlighted, and clicking any sentence
  starts from there. Speed, voice and chapter are in the bar at the bottom. Space plays and
  pauses; the arrow keys step a sentence.
- **Voices:** make one from a description (presets included) or from a 5 to 30 second clip of
  someone speaking. Recording with the microphone only works when the page is opened on the
  companion computer itself, at `http://localhost:8765`, because browsers allow the microphone
  only there or on encrypted sites.
- **Pronunciation fixes** are under Settings.

Things to know:

- Stories, voices and your place are kept **in that browser**, on that device. They are not
  stored on this computer and do not follow you to another browser or to the phone app.
- The page needs this computer running to speak. It does not save audio for offline listening;
  the phone app does that.
- The page never fetches anything from the internet. It cannot import from an AO3 link; use a
  downloaded file.
- Copy-protected EPUBs (most shop-bought ones) cannot be read.
- Set `VOICEREAD_WEB=0` to switch the web reader off.

## Describe a voice

In the app's **Voices** tab, **Describe a voice** asks this computer to invent a voice from a
preset ("Woman · American", "Man · British", ...) or from your own description. The computer
loads a second model for that one request and releases it afterwards, so it uses no memory the
rest of the time. By default the voice is made on the processor, which takes around half a
minute to a couple of minutes; that way it never competes with the speech model for graphics
memory. If your graphics card has room for both, set `VOICEREAD_DESIGN_DEVICE=Vulkan0`.

The result is saved on the phone as an ordinary voice. After that it works with every engine,
including the phone's own, without this computer.

## The director

The phone app's fast scan finds speakers from patterns such as "said Anna" and otherwise guesses
by turn. The director reads each scene instead, so it can follow a long exchange with no "said",
tell who is being spoken *to* from who is speaking, and notice when quotation marks are around
words nobody says.

In the app, open a book's **Characters** screen, choose **PC director**, and tap **Read this book
on (your PC)**. The phone sends the book to this computer a passage at a time and keeps the
answers, so the PC is needed only for this one pass; listening afterwards works anywhere, with
any speech engine. Characters the fast scan missed are added to the list. A stopped run carries
on where it left off, and your own corrections to a line always win.

### Voices from the book

On the same screen, **Voices from the book** goes one step further. For each character with a
voice of their own, the director is shown what the book says about them (sentences such as "her
voice was thin and papery", their age, a few of their lines) and decides how they should sound.
This computer's "Describe a voice" model then makes that voice, and the phone saves it in its
voice library, assigned to the character. If the director has not read the whole book yet, it
does that first.

A voice made this way is an ordinary voice on the phone: a short clip and its words. It works
with the PC's speech and with the phone's own engines, and the PC is not needed again to use it.
Tap the description under a character to see the words of the book the director went by, to
change the description, or to have the voice made again; no two takes are identical.

Where a book says nothing about how someone sounds, the director goes by their age and the way
they talk, and says so. It needs both the director and "Describe a voice" switched on here.

Things to know:

- Speech a book prints IN CAPITALS without quotation marks, as some books do for one character,
  counts as speech: the phone gives it to whoever the book says speaks that way, and the director
  is asked about those lines like any others.
- Once the director has read a whole book, the line counts on the Characters screen are its
  counts, not the phone's first guess.
- Someone the book calls by what they are ("said the Dean") is a character like any other, and
  a person called by name inside the words ("No, Anna.") is taken as spoken to, not speaking.
- How often it is right has been measured on samples of eight older novels in which people have
  marked every speaker: 94.5% of quotations on four novels the rules were written with and 85.6%
  on four others, where the phone's fast scan alone got 73.9% and 62.8%. A book with long
  exchanges and few "said" will do worse than one that names its speakers.
- After an update that changes how speakers are worked out, have the director read the book
  again (**Read the book again**) to get the benefit. A book's list of characters is made when
  the book is added; the director adds the ones it finds missing.
- It needs **Voices** set to 2 or more in the app; with one voice everything is read by the
  narrator and there is nothing to direct.
- By default it runs on the graphics card and needs an estimated 3 to 4 GB of its memory while
  it works. It lets go of that memory after five minutes without a request. If the card is small or shared
  with other things, set `VOICEREAD_DIRECTOR_DEVICE=CPU`: slower (minutes per chapter), but it
  stays out of the way.
- It is a small language model and it makes mistakes. It never changes the text of a book, only
  whose voice says a line.
- It uses the port after the main one (8766 by default) on this computer only. Its log is
  `director.log`.
- Set `VOICEREAD_DIRECTOR=0` to switch it off and skip its download. To try a different model,
  put a GGUF file in `models` and name it in `VOICEREAD_DIRECTOR_MODEL`.

## Hand a whole book to the PC

With the PC companion chosen as the engine, a book's **Contents** sheet in the app has **Hand the
book to the PC** under "Offline listening". The phone sends this PC the lines of the book it does not
have audio for yet, and the voices they use. The PC then makes the book by itself: the app can be
closed and the phone can leave the house. Open the book again on the same network and the app
collects whatever is finished into the phone's own saved audio, where it plays anywhere. When the
last line is collected, the app deletes the job here.

What to know:

- The job is kept in the `jobs` folder next to the companion: the book's words, the voice clips and
  the audio (about 170 MB per hour of speech). It stays there until the phone has collected it or
  you press **Cancel PC job** in the app. A job nobody collects is deleted after 30 days. Deleting
  the `jobs` folder while the companion is closed removes everything.
- A job is reached like everything else here: from this local network only, with the pairing code
  when it is on. On top of that each job has a long random id that only the phone that made it
  holds, and there is no way to ask the PC for a list of jobs.
- Closing the companion or restarting the PC does not lose the job. It carries on from the line it
  was at the next time the companion runs.
- If someone reads along with this PC as the engine while a book is being made, the reader goes
  first and the book waits between lines.
- The PC holds 16 jobs at most, and stops a job when the disk has less than 1 GB free.

## What "local network only" means here

- The server refuses any device whose address is not a home-network address
  (10.x, 172.16-31.x, 192.168.x, or the IPv6 equivalents), even if your router forwards a port to it.
- Every request for speech or voices needs the pairing code, unless you have switched it off
  (see "Switching the pairing code off"). It is created on first start and kept in
  `pairing-code.txt`. Delete that file to get a new one.
- The director program listens on this computer alone (127.0.0.1) and wants a key that the
  launcher makes afresh on every start and hands only to the speech server. Phones reach it only
  through the speech server, which asks for the pairing code first.
- The web reader's own files (the page, its script and style) are given to any local device
  without the code, so the page can load and ask for it. Nothing else in this folder is served.
  A browser keeps the code you type until you choose **Forget the pairing code** in the page's Settings.
- The phone app refuses to connect to anything but a home-network address.
- **Find PCs** works by the phone broadcasting one small question on the network it is on.
  This computer answers only local addresses, with its name, port and model names. The pairing
  code is never part of that exchange. Set `VOICEREAD_DISCOVERY=0` to stay silent.
- The connection is plain HTTP. Other devices on the same network could read the book text
  and the voice clip in transit. Use it on a network you trust.

## Options

The control page has a switch for each of these. They are kept in `settings.txt` in the
companion folder, which you can also edit by hand (remove the `#` in front of a line), or set as
environment variables before starting; an environment variable wins over the file.

| Variable | Meaning | Default |
| --- | --- | --- |
| `VOICEREAD_PAIRING` | `0` switches the pairing code off (see above) | `1` |
| `VOICEREAD_PANEL_PORT` | Port of the control page, on this computer only | `8764` |
| `VOICEREAD_PORT` | Port to listen on | `8765` |
| `VOICEREAD_MODEL` | `1.7b` (better voice) or `0.6b` (lighter) | `1.7b` |
| `VOICEREAD_QUANT` | `Q8_0` (better) or `Q4_K_M` (smaller) | `Q8_0` |
| `VOICEREAD_DEVICE` | `Vulkan0`, `CPU`, ... | best available |
| `VOICEREAD_DESIGN` | `0` turns "Describe a voice" off and skips its 2 GB model | `1` |
| `VOICEREAD_DESIGN_DEVICE` | Where a described voice is made | `CPU` |
| `VOICEREAD_NAME` | Name phones see when they search | computer's name |
| `VOICEREAD_DISCOVERY` | `0` stops answering phones that search the network | `1` |
| `VOICEREAD_WEB` | `0` turns the web reader off | `1` |
| `VOICEREAD_DIRECTOR` | `0` turns the director off and skips its 2.7 GB model | `1` |
| `VOICEREAD_DIRECTOR_DEVICE` | `CPU` keeps the director off the graphics card | graphics card |
| `VOICEREAD_DIRECTOR_MODEL` | Another GGUF language model placed in `models` | `Qwen3.5-4B-Q4_K_M.gguf` |

The server prints which device it chose when it starts. If the graphics card gives trouble, set
`VOICEREAD_DEVICE=CPU`.
