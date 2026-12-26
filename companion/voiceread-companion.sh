#!/usr/bin/env bash
# VoiceRead PC companion (Linux).
# Downloads the speech model on first run, shows the address and pairing code to type into the
# phone app or a browser, and starts the speech server for devices on the local network only.
#
# Optional settings. Put them in settings.txt next to this file (one NAME=value per line), or set
# them as environment variables, which win over the file:
#   VOICEREAD_PAIRING 0 switches the pairing code off: any device on your network can then use this PC  (default 1)
#   VOICEREAD_PORT    port to listen on                      (default 8765)
#   VOICEREAD_MODEL   1.7b (better voice) or 0.6b (lighter)   (default 1.7b)
#   VOICEREAD_QUANT   Q8_0 (better) or Q4_K_M (smaller)       (default Q8_0)
#   VOICEREAD_DEVICE  Vulkan0, CPU, ...                       (default: best available)
#   VOICEREAD_DESIGN  0 turns "Describe a voice" off and skips its 2 GB model   (default 1)
#   VOICEREAD_DESIGN_DEVICE  where a described voice is made   (default CPU; e.g. Vulkan0 if the
#                            graphics card has room for a second model)
#   VOICEREAD_NAME    name phones see when they search for PCs (default: this computer's name)
#   VOICEREAD_DISCOVERY  0 stops answering phones that search the local network   (default 1)
#   VOICEREAD_WEB     0 turns the web reader (the page browsers open) off      (default 1)
#   VOICEREAD_DIRECTOR  0 turns the director off and skips its 2.7 GB model    (default 1)
#   VOICEREAD_DIRECTOR_DEVICE  CPU keeps the director off the graphics card    (default: graphics card)
#   VOICEREAD_DIRECTOR_MODEL   another GGUF language model you have put in the models folder
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"

# settings.txt: lines such as VOICEREAD_PAIRING=0. Only names starting VOICEREAD_ are read, nothing in
# the file is run, and a setting already given in the environment is left alone.
if [ -f settings.txt ]; then
    while IFS= read -r line || [ -n "$line" ]; do
        line="${line%$'\r'}"
        if [[ "$line" =~ ^[[:space:]]*(VOICEREAD_[A-Z_]+)[[:space:]]*=[[:space:]]*([^[:space:]].*)$ ]]; then
            name="${BASH_REMATCH[1]}"
            value="${BASH_REMATCH[2]}"
            value="${value%"${value##*[![:space:]]}"}"
            if [ -z "${!name:-}" ]; then export "$name=$value"; fi
        fi
    done < settings.txt
fi

PORT="${VOICEREAD_PORT:-8765}"
MODEL_SIZE="${VOICEREAD_MODEL:-1.7b}"
QUANT="${VOICEREAD_QUANT:-Q8_0}"
DEVICE="${VOICEREAD_DEVICE:-}"
DESIGN="${VOICEREAD_DESIGN:-1}"
DESIGN_DEVICE="${VOICEREAD_DESIGN_DEVICE:-CPU}"
PC_NAME="${VOICEREAD_NAME:-}"
DISCOVERY="${VOICEREAD_DISCOVERY:-1}"
WEB="${VOICEREAD_WEB:-1}"
PAIRING="${VOICEREAD_PAIRING:-1}"
DIRECTOR="${VOICEREAD_DIRECTOR:-1}"
DIRECTOR_DEVICE="${VOICEREAD_DIRECTOR_DEVICE:-}"
# The director: a language model that works out who is speaking each line of a book for the phone app.
# It is a second program (llama.cpp's llama-server, in the "director" folder) that only this computer can reach.
DEFAULT_DIRECTOR_MODEL="Qwen3.5-4B-Q4_K_M.gguf"
DIRECTOR_MODEL="${VOICEREAD_DIRECTOR_MODEL:-$DEFAULT_DIRECTOR_MODEL}"
DIRECTOR_URL="https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/resolve/main"
[ -x director/llama-server ] || DIRECTOR=0
# the web reader's files come in the "web" folder next to this script
[ -f web/index.html ] || WEB=0

TALKER="qwen-talker-${MODEL_SIZE}-base-${QUANT}.gguf"
CODEC="qwen-tokenizer-12hz-Q8_0.gguf"
# "Describe a voice" uses a separate model, which only exists in the 1.7b size.
DESIGN_TALKER="qwen-talker-1.7b-voicedesign-${QUANT}.gguf"
BASE_URL="https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/resolve/main"

command -v curl >/dev/null || { echo "curl is needed to download the model. Install it and run this again." >&2; exit 1; }

mkdir -p models
# each entry: file name, then where it comes from
files=("$TALKER|$BASE_URL" "$CODEC|$BASE_URL")
[ "$DESIGN" != "0" ] && files+=("$DESIGN_TALKER|$BASE_URL")
if [ "$DIRECTOR" != "0" ]; then
    if [ "$DIRECTOR_MODEL" = "$DEFAULT_DIRECTOR_MODEL" ]; then
        files+=("$DIRECTOR_MODEL|$DIRECTOR_URL")
    elif [ ! -s "models/$DIRECTOR_MODEL" ]; then
        echo "The director is off: models/$DIRECTOR_MODEL (VOICEREAD_DIRECTOR_MODEL) is not there." >&2
        DIRECTOR=0
    fi
fi
for entry in "${files[@]}"; do
    f="${entry%%|*}"
    from="${entry#*|}"
    if [ ! -s "models/$f" ]; then
        echo "Downloading $f (one time)..."
        curl -L --fail --retry 3 -C - -o "models/$f.part" "$from/$f"
        mv "models/$f.part" "models/$f"
    fi
done

# The pairing code is made once and kept, so the phone only needs it typed in once.
# With VOICEREAD_PAIRING=0 none is asked for (a code made earlier is kept for when it is switched back on).
CODE=""
if [ "$PAIRING" != "0" ]; then
    if [ ! -s pairing-code.txt ]; then
        set +o pipefail
        LC_ALL=C tr -dc 'ABCDEFGHJKMNPQRSTUVWXYZ23456789' < /dev/urandom | head -c 10 > pairing-code.txt
        set -o pipefail
        chmod 600 pairing-code.txt
    fi
    CODE="$(cat pairing-code.txt)"
fi
CODE_SHOWN="${CODE:-off (any device on this network can use this PC)}"
BROWSER_NOTE="$([ -n "$CODE" ] && echo "   (asks for the same pairing code)" || true)"

# The address this computer uses on the local network (no traffic is sent to find it).
# Either tool may be missing, which must not stop the launcher.
LAN_IP="$({ ip -4 route get 1.1.1.1 2>/dev/null || true; } | awk '{for (i = 1; i <= NF; i++) if ($i == "src") { print $(i + 1); exit }}')"
[ -n "$LAN_IP" ] || LAN_IP="$({ hostname -I 2>/dev/null || true; } | awk '{print $1}')"
[ -n "$LAN_IP" ] || LAN_IP="<this computer's address>"

WEB_LINES=""
[ "$WEB" != "0" ] && WEB_LINES="
  In a browser on this network:  http://$LAN_IP:$PORT$BROWSER_NOTE
  In a browser on this computer: http://localhost:$PORT
"

cat <<BANNER

  VoiceRead PC companion
  ----------------------
  In the phone app: Models -> PC companion
      Address       $LAN_IP:$PORT
      Pairing code  $CODE_SHOWN
$WEB_LINES
  Describe a voice: $([ "$DESIGN" != "0" ] && echo "on" || echo "off")    Director (who is speaking): $([ "$DIRECTOR" != "0" ] && echo "on" || echo "off")
  Found by phones searching this network: $([ "$DISCOVERY" != "0" ] && echo "yes" || echo "no")
  Only devices on your local network are answered. Press Ctrl+C to stop.

BANNER

# an empty key means no pairing code is asked for
export TTS_API_KEY="$CODE"
export LD_LIBRARY_PATH="$PWD${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
args=(--model "models/$TALKER" --codec "models/$CODEC" --host 0.0.0.0 --port "$PORT" --lan-only --lang auto --alias "$TALKER")
[ -n "$DEVICE" ] && args+=(--device "$DEVICE")
[ "$DESIGN" != "0" ] && args+=(--design-model "models/$DESIGN_TALKER" --design-device "$DESIGN_DEVICE")
[ "$DISCOVERY" != "0" ] && args+=(--discovery)
[ -n "$PC_NAME" ] && args+=(--name "$PC_NAME")
[ "$WEB" != "0" ] && args+=(--web-root web)

if [ "$DIRECTOR" != "0" ]; then
    DIRECTOR_PORT=$((PORT + 1))
    # a key made for this run only: the director answers the speech server and nothing else
    set +o pipefail
    DIRECTOR_KEY="$(LC_ALL=C tr -dc 'A-Za-z0-9' < /dev/urandom | head -c 32)"
    set -o pipefail
    # a director left over from an earlier run of this folder would still hold the port
    pkill -f "^$PWD/director/llama-server " 2>/dev/null || true
    dargs=(-m "models/$DIRECTOR_MODEL" --host 127.0.0.1 --port "$DIRECTOR_PORT" -c 8192 -np 1 --reasoning off
           --no-ui --offline --sleep-idle-seconds 300 --log-file director.log)
    [ "$DIRECTOR_DEVICE" = "CPU" ] && dargs+=(--device none)
    # its own libraries only: the speech server's are a different version of the same names
    LLAMA_API_KEY="$DIRECTOR_KEY" LD_LIBRARY_PATH="$PWD/director" "$PWD/director/llama-server" "${dargs[@]}" > /dev/null 2>&1 &
    DIRECTOR_PID=$!
    trap 'kill "$DIRECTOR_PID" 2>/dev/null || true' EXIT
    export TTS_DIRECTOR_KEY="$DIRECTOR_KEY"
    args+=(--director-port "$DIRECTOR_PORT")
fi

# not "exec": the director is stopped when this script ends
./tts-server "${args[@]}"
