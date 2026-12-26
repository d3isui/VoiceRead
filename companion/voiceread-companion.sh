#!/usr/bin/env bash
# VoiceRead PC companion (Linux).
# Downloads the speech model on first run, shows the address and pairing code to type into the
# phone app or a browser, and starts the speech server for devices on the local network only.
#
# Optional settings (environment variables):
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
set -euo pipefail
cd "$(dirname "$(readlink -f "$0")")"

PORT="${VOICEREAD_PORT:-8765}"
MODEL_SIZE="${VOICEREAD_MODEL:-1.7b}"
QUANT="${VOICEREAD_QUANT:-Q8_0}"
DEVICE="${VOICEREAD_DEVICE:-}"
DESIGN="${VOICEREAD_DESIGN:-1}"
DESIGN_DEVICE="${VOICEREAD_DESIGN_DEVICE:-CPU}"
PC_NAME="${VOICEREAD_NAME:-}"
DISCOVERY="${VOICEREAD_DISCOVERY:-1}"
WEB="${VOICEREAD_WEB:-1}"
# the web reader's files come in the "web" folder next to this script
[ -f web/index.html ] || WEB=0

TALKER="qwen-talker-${MODEL_SIZE}-base-${QUANT}.gguf"
CODEC="qwen-tokenizer-12hz-Q8_0.gguf"
# "Describe a voice" uses a separate model, which only exists in the 1.7b size.
DESIGN_TALKER="qwen-talker-1.7b-voicedesign-${QUANT}.gguf"
BASE_URL="https://huggingface.co/Serveurperso/Qwen3-TTS-GGUF/resolve/main"

command -v curl >/dev/null || { echo "curl is needed to download the model. Install it and run this again." >&2; exit 1; }

mkdir -p models
files=("$TALKER" "$CODEC")
[ "$DESIGN" != "0" ] && files+=("$DESIGN_TALKER")
for f in "${files[@]}"; do
    if [ ! -s "models/$f" ]; then
        echo "Downloading $f (one time)..."
        curl -L --fail --retry 3 -C - -o "models/$f.part" "$BASE_URL/$f"
        mv "models/$f.part" "models/$f"
    fi
done

# The pairing code is made once and kept, so the phone only needs it typed in once.
if [ ! -s pairing-code.txt ]; then
    set +o pipefail
    LC_ALL=C tr -dc 'ABCDEFGHJKMNPQRSTUVWXYZ23456789' < /dev/urandom | head -c 10 > pairing-code.txt
    set -o pipefail
    chmod 600 pairing-code.txt
fi
CODE="$(cat pairing-code.txt)"

# The address this computer uses on the local network (no traffic is sent to find it).
# Either tool may be missing, which must not stop the launcher.
LAN_IP="$({ ip -4 route get 1.1.1.1 2>/dev/null || true; } | awk '{for (i = 1; i <= NF; i++) if ($i == "src") { print $(i + 1); exit }}')"
[ -n "$LAN_IP" ] || LAN_IP="$({ hostname -I 2>/dev/null || true; } | awk '{print $1}')"
[ -n "$LAN_IP" ] || LAN_IP="<this computer's address>"

WEB_LINES=""
[ "$WEB" != "0" ] && WEB_LINES="
  In a browser on this network:  http://$LAN_IP:$PORT   (asks for the same pairing code)
  In a browser on this computer: http://localhost:$PORT
"

cat <<BANNER

  VoiceRead PC companion
  ----------------------
  In the phone app: Models -> PC companion
      Address       $LAN_IP:$PORT
      Pairing code  $CODE
$WEB_LINES
  Describe a voice: $([ "$DESIGN" != "0" ] && echo "on" || echo "off")    Found by phones searching this network: $([ "$DISCOVERY" != "0" ] && echo "yes" || echo "no")
  Only devices on your local network are answered. Press Ctrl+C to stop.

BANNER

export TTS_API_KEY="$CODE"
export LD_LIBRARY_PATH="$PWD${LD_LIBRARY_PATH:+:$LD_LIBRARY_PATH}"
args=(--model "models/$TALKER" --codec "models/$CODEC" --host 0.0.0.0 --port "$PORT" --lan-only --lang auto --alias "$TALKER")
[ -n "$DEVICE" ] && args+=(--device "$DEVICE")
[ "$DESIGN" != "0" ] && args+=(--design-model "models/$DESIGN_TALKER" --design-device "$DESIGN_DEVICE")
[ "$DISCOVERY" != "0" ] && args+=(--discovery)
[ -n "$PC_NAME" ] && args+=(--name "$PC_NAME")
[ "$WEB" != "0" ] && args+=(--web-root web)
exec ./tts-server "${args[@]}"
