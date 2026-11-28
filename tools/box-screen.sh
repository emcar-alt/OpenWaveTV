#!/bin/bash
# Change the system-wide screen size of an Android TV box over adb.
# Every change is undone unless you confirm it. See tools/README.md.
set -u

ADB="${ADB:-adb}"
KEEP_SECONDS="${KEEP_SECONDS:-15}"

usage() {
    cat <<'EOF'
Usage:
  box-screen.sh connect IP[:PORT]   connect to the box over the network
  box-screen.sh show                current size and density
  box-screen.sh sides N             black bar N pixels wide on the left and right
  box-screen.sh topbottom N         black bar N pixels tall on the top and bottom
  box-screen.sh res WIDTHxHEIGHT    change the system resolution (text size follows)
  box-screen.sh reset               back to the box's own settings

Set ADB to the path of adb if it is not on your PATH, and ANDROID_SERIAL if
more than one device is connected.
EOF
}

die() { echo "$*" >&2; exit 1; }
# </dev/null: adb shell would otherwise swallow the answer to "Keep it?"
box() { "$ADB" shell "$@" </dev/null | tr -d '\r'; }

# value of "Physical size: 1920x1080" / "Override density: 300"
field() { printf '%s\n' "$1" | sed -n "s/^$2 $3: //p"; }

read_state() {
    local sizes densities
    sizes=$(box wm size) || die "Could not reach the box. Run: box-screen.sh connect IP"
    densities=$(box wm density)
    PHYS_SIZE=$(field "$sizes" Physical size)
    OLD_SIZE=$(field "$sizes" Override size)
    PHYS_DENSITY=$(field "$densities" Physical density)
    OLD_DENSITY=$(field "$densities" Override density)
    [ -n "$PHYS_SIZE" ] && [ -n "$PHYS_DENSITY" ] || die "Could not reach the box. Run: box-screen.sh connect IP"
    PHYS_W=${PHYS_SIZE%x*}
    PHYS_H=${PHYS_SIZE#*x}
}

restore() {
    box wm size "${OLD_SIZE:-reset}"
    box wm density "${OLD_DENSITY:-reset}"
}

# apply SIZE DENSITY: try it, keep it only on an explicit "y"
apply() {
    local answer=""
    trap 'restore; echo; echo "Undone."; exit 1' INT TERM HUP
    box wm size "$1"
    box wm density "$2"
    echo "Now $1 at density $2. Look at the TV."
    printf 'Keep it? Type y and press Return within %s seconds: ' "$KEEP_SECONDS"
    read -r -t "$KEEP_SECONDS" answer || echo
    trap - INT TERM HUP
    if [ "$answer" = y ] || [ "$answer" = Y ]; then
        echo "Kept. Undo any time with: box-screen.sh reset"
    else
        restore
        echo "Undone."
    fi
}

# bar N LIMIT: N must be a whole number of pixels, at most 15% of that side
bar() {
    case "$1" in ''|*[!0-9]*) die "Give the bar size as a whole number of pixels." ;; esac
    [ "${#1}" -le 4 ] && [ "$((10#$1))" -le "$2" ] || die "Use at most $2 pixels."
}

cmd="${1:-}"
case "$cmd" in
    connect)
        [ -n "${2:-}" ] || die "Give the box's IP address."
        case "$2" in *:*) "$ADB" connect "$2" ;; *) "$ADB" connect "$2:5555" ;; esac
        ;;
    show)
        read_state
        echo "Size:    ${OLD_SIZE:-$PHYS_SIZE}  (box default $PHYS_SIZE)"
        echo "Density: ${OLD_DENSITY:-$PHYS_DENSITY}  (box default $PHYS_DENSITY)"
        ;;
    sides)
        read_state
        bar "${2:-}" $((PHYS_W * 15 / 100))
        apply "$((PHYS_W - 2 * 10#$2))x$PHYS_H" "$PHYS_DENSITY"
        ;;
    topbottom)
        read_state
        bar "${2:-}" $((PHYS_H * 15 / 100))
        apply "${PHYS_W}x$((PHYS_H - 2 * 10#$2))" "$PHYS_DENSITY"
        ;;
    res)
        [[ "${2:-}" =~ ^([1-9][0-9]{2,3})x([1-9][0-9]{2,3})$ ]] || die "Give the resolution as WIDTHxHEIGHT, for example 1600x900."
        w=${BASH_REMATCH[1]}
        h=${BASH_REMATCH[2]}
        [ "$w" -ge 960 ] && [ "$w" -le 3840 ] && [ "$h" -ge 540 ] && [ "$h" -le 2160 ] || die "Stay between 960x540 and 3840x2160."
        read_state
        apply "${w}x$h" $(((PHYS_DENSITY * h + PHYS_H / 2) / PHYS_H))
        ;;
    reset)
        read_state
        box wm size reset
        box wm density reset
        echo "Back to $PHYS_SIZE at density $PHYS_DENSITY."
        ;;
    *)
        usage
        [ -z "$cmd" ] || exit 1
        ;;
esac
