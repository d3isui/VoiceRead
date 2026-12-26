#!/usr/bin/env bash
# VoiceRead PC companion (Linux). The companion is the program next to this file; this only starts it.
#
#   ./voiceread-companion.sh            run here, in this terminal, until Ctrl+C
#   ./voiceread-companion.sh --open     open the control page in its own window (starts the companion in the
#                                       background if it is not running, and adds it to your applications menu)
#   ./voiceread-companion.sh --help     the other options, including starting when the PC boots
#
# Settings are on the control page and in settings.txt.
exec "$(dirname "$(readlink -f "$0")")/voiceread-companion" "$@"
