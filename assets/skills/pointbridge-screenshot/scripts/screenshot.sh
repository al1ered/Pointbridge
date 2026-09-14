#!/bin/sh
# Takes a screenshot on this PC (niri or another wlroots Wayland compositor) and prints the PNG's path.
set -eu

usage() {
    cat <<'EOF'
Usage: screenshot.sh [target] [options]

Targets (default: every monitor):
  --output NAME       one monitor (names: --list)
  --window MATCH      one window, also when it is on another workspace (niri): a window id, or text
                      matched against the app id, then the title (case-insensitive)
  --pointbridge       the Pointbridge window
  --focused           the focused window
  --region "X,Y WxH"  a rectangle in logical screen pixels
  --select            let the person at the PC drag a rectangle (slurp)

Options:
  --fullscreen        make the window fullscreen first, restore it afterwards (window targets)
  --width N           scale down to at most N pixels wide
  --out PATH          where to write (default: $TMPDIR/pointbridge-captures/screenshot-<time>.png)
  --list              list windows and monitors, then exit
EOF
}

die() { echo "screenshot: $*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1 || die "$1 is not installed"; }

target=screen match="" region="" width="" out="" fullscreen=0
while [ $# -gt 0 ]; do
    case "$1" in
        --output) target=output; match=${2:?--output needs a name}; shift ;;
        --window) target=window; match=${2:?--window needs an id or text}; shift ;;
        --pointbridge) target=window; match=pointbridge ;;
        --focused) target=focused ;;
        --region) target=region; region=${2:?--region needs \"X,Y WxH\"}; shift ;;
        --select) target=select ;;
        --fullscreen) fullscreen=1 ;;
        --width) width=${2:?--width needs a number}; shift ;;
        --out) out=${2:?--out needs a path}; shift ;;
        --list) target=list ;;
        -h|--help) usage; exit 0 ;;
        *) usage >&2; exit 2 ;;
    esac
    shift
done

[ -n "${WAYLAND_DISPLAY:-}" ] || die "no Wayland session here (WAYLAND_DISPLAY is unset)"
niri=0
if command -v niri >/dev/null 2>&1 && [ -n "${NIRI_SOCKET:-}" ]; then niri=1; fi

if [ "$target" = list ]; then
    if [ $niri = 1 ]; then
        need jq
        echo "Windows (id, workspace, app id, title):"
        niri msg --json windows | jq -r '.[] | "  \(.id)\t\(.workspace_id)\t\(.app_id)\t\(.title)"'
        echo "Monitors:"
        niri msg --json outputs | jq -r 'to_entries[] | "  \(.key)\t\(.value.logical.width)x\(.value.logical.height) at scale \(.value.logical.scale)"'
    else
        echo "Window listing needs niri; monitors are listed by: wlr-randr" >&2
    fi
    exit 0
fi

if [ -z "$out" ]; then
    dir="${TMPDIR:-/tmp}/pointbridge-captures"
    mkdir -p "$dir"
    out="$dir/screenshot-$(date +%Y%m%d-%H%M%S).png"
fi
case "$out" in /*) ;; *) out="$PWD/$out" ;; esac
mkdir -p "$(dirname "$out")"

# Wait until a file exists and has stopped growing.
settle() {
    tries=0 last=-1
    while [ $tries -lt 50 ]; do
        if [ -s "$1" ]; then
            size=$(wc -c <"$1")
            [ "$size" = "$last" ] && return 0
            last=$size
        fi
        tries=$((tries + 1))
        sleep 0.1
    done
    [ -s "$1" ]
}

# niri's window screenshot also replaces the clipboard, so keep what was copied and put it back.
clip_type="" clip_file=""
clip_save() {
    command -v wl-paste >/dev/null 2>&1 || return 0
    types=$(timeout 3 wl-paste --list-types 2>/dev/null) || types=""
    [ -n "$types" ] || { clip_type=none; return 0; }
    clip_type=$(printf '%s\n' "$types" | grep -m1 -x 'text/plain;charset=utf-8' || printf '%s\n' "$types" | head -n1)
    clip_file=$(mktemp)
    timeout 3 wl-paste --no-newline --type "$clip_type" >"$clip_file" 2>/dev/null || clip_type=""
}
clip_restore() {
    command -v wl-copy >/dev/null 2>&1 || return 0
    case "$clip_type" in
        "") ;;
        none) wl-copy --clear 2>/dev/null || true ;;
        *) wl-copy --type "$clip_type" <"$clip_file" 2>/dev/null || true ;;
    esac
    [ -z "$clip_file" ] || rm -f "$clip_file"
}

window_id() {
    need jq
    niri msg --json windows | jq -r --arg m "$1" '
        ($m | ascii_downcase) as $q
        | (map(select((.id | tostring) == $m))
           + map(select((.app_id // "" | ascii_downcase) == $q))
           + map(select((.app_id // "" | ascii_downcase) | contains($q)))
           + map(select((.title // "" | ascii_downcase) | contains($q))))
        | first | .id // empty'
}

# True when the window already covers its monitor (niri reports no fullscreen flag).
covers_monitor() {
    niri msg --json windows | jq -e --argjson id "$1" --argjson o "$(niri msg --json outputs)" '
        (.[] | select(.id == $id) | .layout.window_size) as $s
        | [$o[] | .logical | select(($s[0] - .width | fabs) <= 2 and ($s[1] - .height | fabs) <= 2)] | length > 0' >/dev/null
}

case "$target" in
    screen) need grim; grim "$out" ;;
    output) need grim; grim -o "$match" "$out" ;;
    region) need grim; grim -g "$region" "$out" ;;
    select) need grim; need slurp; grim -g "$(slurp)" "$out" ;;
    window|focused)
        [ $niri = 1 ] || die "window screenshots need niri; use --region or --output instead"
        if [ "$target" = focused ]; then
            need jq
            id=$(niri msg --json focused-window | jq -r '.id // empty')
        else
            id=$(window_id "$match")
        fi
        [ -n "$id" ] || die "no window matches \"$match\" (see --list)"
        toggled=0
        if [ $fullscreen = 1 ] && ! covers_monitor "$id"; then
            niri msg action fullscreen-window --id "$id" >/dev/null
            toggled=1
            sleep 0.8
        fi
        clip_save
        rm -f "$out"
        status=0
        niri msg action screenshot-window --id "$id" --path "$out" >/dev/null || status=$?
        [ $status -ne 0 ] || settle "$out" || status=1
        clip_restore
        [ $toggled = 0 ] || niri msg action fullscreen-window --id "$id" >/dev/null || true
        [ $status -eq 0 ] || die "niri could not capture window $id"
        ;;
esac

[ -s "$out" ] || die "nothing was written"
if [ -n "$width" ]; then
    need ffmpeg
    scaled="${out%.png}.scaled.png"
    ffmpeg -hide_banner -loglevel error -y -i "$out" -vf "scale='min($width,iw)':-1:flags=lanczos" "$scaled"
    mv "$scaled" "$out"
fi
echo "$out"
