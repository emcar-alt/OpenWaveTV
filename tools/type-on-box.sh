#!/bin/bash
# Type on the Mac keyboard into whatever field is selected on the box.
# Nothing typed is shown or saved. Usage: type-on-box.sh [IP[:PORT]]
set -u

ADB="${ADB:-adb}"
if ! command -v "$ADB" >/dev/null; then
    echo "adb not found. Set ADB to its full path." >&2
    exit 1
fi
if [ -n "${1:-}" ]; then
    case "$1" in *:*) target=$1 ;; *) target="$1:5555" ;; esac
    "$ADB" connect "$target" </dev/null
    export ANDROID_SERIAL="$target"
fi

echo "Select a field on the TV. Each line you enter is typed there, then the next field is selected."
echo "Press Return on an empty line to finish."
quote="'"
escaped="'\\''"
while IFS= read -r -s -p "Text (hidden): " text; do
    echo
    [ -n "$text" ] || break
    text=${text// /%s} # "input text" reads %s as a space
    # quoted for the shell on the box, so symbols arrive as typed
    "$ADB" shell "input text '${text//$quote/$escaped}'" </dev/null || exit 1
    "$ADB" shell input keyevent KEYCODE_TAB </dev/null || exit 1
done
