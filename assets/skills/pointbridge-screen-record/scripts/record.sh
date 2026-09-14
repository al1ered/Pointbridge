#!/bin/sh
# Unattended screen recording with OBS, one recording at a time, plus a pass that makes a small MP4 to share.
# When OBS is already open (for example streaming the screen to the Pointbridge phone app) the recording starts and
# stops inside it through obs-websocket; OBS is only launched, and only ever quit, when this script started it.
set -eu

usage() {
    cat <<'EOF'
Usage:
  record.sh start [--max SECONDS]     start recording the screen (stops by itself after --max, default 600)
  record.sh stop [encode options]     stop, then print the path of an MP4 ready to share
  record.sh status                    say whether a recording is running and for how long
  record.sh encode FILE [options]     make a shareable MP4 from any video

Encode options:
  --trim START-END    keep only this part: seconds or [hh:]mm:ss, either side may be left out ("5-", "-0:30")
  --width N           scale down to at most N pixels wide (default 1920)
  --fps N             change the frame rate (default: keep it)
  --out PATH          where to write (default: $TMPDIR/pointbridge-captures/recording-<time>.mp4)
  --keep-raw          keep OBS's full-size recording after stop (it is deleted once the copy is verified)
EOF
}

die() { echo "record: $*" >&2; exit 1; }
need() { command -v "$1" >/dev/null 2>&1 || die "$1 is not installed"; }

HERE=$(CDPATH='' cd -- "$(dirname -- "$0")" && pwd)
OBS=${POINTBRIDGE_OBS:-obs}
OBS_NAME=$(basename "$OBS")
LOCK="${TMPDIR:-/tmp}/pointbridge-record.lock"
CAPTURES="${TMPDIR:-/tmp}/pointbridge-captures"

ws() { node "$HERE/obs-ws.mjs" "$@"; }
obs_open() { pgrep -x "$(printf %.15s "$OBS_NAME")" >/dev/null 2>&1; }
alive() { [ -n "$1" ] && kill -0 "$1" 2>/dev/null; }
field() { sed -n "s/.*\"$1\":\\(\"\\([^\"]*\\)\"\\|\\([a-z0-9.]*\\)\\).*/\\2\\3/p"; }
mode() { cat "$LOCK/mode" 2>/dev/null || echo launched; }

# Folders OBS writes recordings to: what the open OBS reports, every profile's output paths, the home and Videos folders.
record_dirs() {
    if [ -n "${POINTBRIDGE_RECORD_DIR:-}" ]; then echo "$POINTBRIDGE_RECORD_DIR"; return; fi
    [ ! -s "$LOCK/directory" ] || cat "$LOCK/directory"
    config="${XDG_CONFIG_HOME:-$HOME/.config}/obs-studio/basic/profiles"
    if [ -d "$config" ]; then
        sed -n 's/^\(RecFilePath\|FilePath\)=//p' "$config"/*/basic.ini 2>/dev/null | sort -u
    fi
    echo "$HOME"
    echo "$HOME/Videos"
}

# The newest video written since the lock's stamp.
newest_recording() {
    record_dirs | while IFS= read -r dir; do
        [ -d "$dir" ] && find "$dir" -maxdepth 1 -type f \( -name '*.mp4' -o -name '*.mkv' -o -name '*.mov' -o -name '*.flv' \) -newer "$LOCK/stamp" -printf '%T@ %p\n' 2>/dev/null
    done | sort -n | tail -n1 | cut -d' ' -f2-
}

# Waits until a file has stopped growing (OBS finishing its index).
settle() {
    last=-1 tries=0
    while [ $tries -lt 100 ]; do
        size=$(wc -c <"$1" 2>/dev/null || echo 0)
        [ "$size" -gt 0 ] && [ "$size" = "$last" ] && return 0
        last=$size tries=$((tries + 1))
        sleep 0.3
    done
}

seconds() {
    case "$1" in
        *:*:*) echo "$1" | awk -F: '{print $1*3600 + $2*60 + $3}' ;;
        *:*) echo "$1" | awk -F: '{print $1*60 + $2}' ;;
        *) echo "$1" ;;
    esac
}

encode() {
    input=$1; shift
    need ffmpeg
    trim="" width=1920 fps="" out=""
    while [ $# -gt 0 ]; do
        case "$1" in
            --trim) trim=${2:?--trim needs START-END}; shift ;;
            --width) width=${2:?--width needs a number}; shift ;;
            --fps) fps=${2:?--fps needs a number}; shift ;;
            --out) out=${2:?--out needs a path}; shift ;;
            --keep-raw) ;;
            *) die "unknown option $1" ;;
        esac
        shift
    done
    [ -s "$input" ] || die "no video at $input"
    if [ -z "$out" ]; then
        mkdir -p "$CAPTURES"
        out="$CAPTURES/recording-$(date +%Y%m%d-%H%M%S).mp4"
    fi
    case "$out" in /*) ;; *) out="$PWD/$out" ;; esac
    mkdir -p "$(dirname "$out")"
    set --
    if [ -n "$trim" ]; then
        from=${trim%%-*} to=${trim#*-}
        [ "$trim" != "$from" ] || die "--trim needs START-END, like 5-20 or 1:05-"
        [ -z "$from" ] || set -- "$@" -ss "$(seconds "$from")"
        [ -z "$to" ] || set -- "$@" -to "$(seconds "$to")"
    fi
    filter="scale='min($width,iw)':-2:flags=lanczos"
    [ -z "$fps" ] || filter="$filter,fps=$fps"
    ffmpeg -hide_banner -loglevel error -y "$@" -i "$input" -an -vf "$filter" \
        -c:v libx264 -preset veryfast -crf 23 -pix_fmt yuv420p -movflags +faststart "$out"
    duration=$(ffprobe -v error -show_entries format=duration -of csv=p=0 "$out" 2>/dev/null || echo 0)
    awk -v d="$duration" 'BEGIN { exit !(d + 0 > 0) }' || die "the encoded video is empty ($out)"
    echo "$out"
}

# Is the recording this lock describes still running?
recording() {
    [ -d "$LOCK" ] || return 1
    if [ "$(mode)" = websocket ]; then
        ws GetRecordStatus 2>/dev/null | grep -q '"outputActive":true'
    else
        alive "$(cat "$LOCK/pid" 2>/dev/null || true)"
    fi
}

command=${1:-}
[ $# -eq 0 ] || shift
case "$command" in
    start)
        max=600
        while [ $# -gt 0 ]; do
            case "$1" in
                --max) max=${2:?--max needs seconds}; shift ;;
                *) die "unknown option $1" ;;
            esac
            shift
        done
        if [ -d "$LOCK" ]; then
            recording && die "a recording is already running (started $(date -d "@$(cat "$LOCK/started")" +%H:%M:%S)); stop it first"
            left=$(newest_recording || true)
            rm -rf "$LOCK"
            [ -z "$left" ] || echo "record: an earlier recording was never collected: $left" >&2
        fi
        mkdir "$LOCK" 2>/dev/null || die "another recording is starting right now"
        token="$$-$(date +%s%N)"
        echo "$token" >"$LOCK/token"
        date +%s >"$LOCK/started"
        touch "$LOCK/stamp"
        sleep 1 # file times have one-second resolution on some filesystems

        if obs_open; then
            # OBS is already open: record inside it and leave it running afterwards.
            need node
            echo websocket >"$LOCK/mode"
            status=$(ws GetRecordStatus) || { rm -rf "$LOCK"; die "OBS is open but can't be controlled: its WebSocket server must be on (OBS: Tools, WebSocket Server Settings)"; }
            if printf '%s' "$status" | grep -q '"outputActive":true'; then
                rm -rf "$LOCK"
                die "OBS is already recording (not a recording started here), so it was left alone"
            fi
            ws GetRecordDirectory 2>/dev/null | field recordDirectory >"$LOCK/directory" || true
            ws StartRecord >/dev/null || { rm -rf "$LOCK"; die "OBS refused to start recording"; }
            # Stop by itself after --max seconds, but only this recording (the lock still holds its token).
            setsid sh -c 'sleep "$1"; [ "$(cat "$2/token" 2>/dev/null)" = "$3" ] && node "$4/obs-ws.mjs" StopRecord >/dev/null 2>&1' \
                _ "$max" "$LOCK" "$token" "$HERE" >/dev/null 2>&1 </dev/null &
            echo $! >"$LOCK/watchdog"
            echo "Recording in the open OBS (stops by itself after ${max}s)"
            exit 0
        fi

        command -v "$OBS" >/dev/null 2>&1 || { rm -rf "$LOCK"; die "OBS is not installed"; }
        echo launched >"$LOCK/mode"
        setsid "$OBS" --startrecording --minimize-to-tray --disable-shutdown-check --disable-updater >"$LOCK/obs.log" 2>&1 </dev/null &
        pid=$!
        echo "$pid" >"$LOCK/pid"
        setsid sh -c 'sleep "$1"; [ "$(cat "/proc/$2/comm" 2>/dev/null)" = "$3" ] && [ "$(cat "$4/token" 2>/dev/null)" = "$5" ] && kill -TERM "$2"' \
            _ "$max" "$pid" "$(printf %.15s "$OBS_NAME")" "$LOCK" "$token" >/dev/null 2>&1 </dev/null &
        echo $! >"$LOCK/watchdog"
        tries=0
        while [ $tries -lt 200 ]; do
            alive "$pid" || { tail -n5 "$LOCK/obs.log" >&2; rm -rf "$LOCK"; die "OBS exited before recording"; }
            file=$(newest_recording || true)
            if [ -n "$file" ]; then echo "Recording to $file (stops by itself after ${max}s)"; exit 0; fi
            tries=$((tries + 1))
            sleep 0.1
        done
        echo "Recording started, but OBS has not created its file yet (log: $LOCK/obs.log)"
        ;;
    stop)
        [ -d "$LOCK" ] || die "no recording is running"
        kill "$(cat "$LOCK/watchdog" 2>/dev/null || echo 0)" 2>/dev/null || true
        raw=""
        if [ "$(mode)" = websocket ]; then
            # Never quit an OBS this script didn't start: just end the recording.
            if stopped=$(ws StopRecord 2>/dev/null); then
                raw=$(printf '%s' "$stopped" | field outputPath)
            fi
        else
            pid=$(cat "$LOCK/pid" 2>/dev/null || true)
            if alive "$pid"; then
                # OBS ignores SIGINT while it sits in the tray; TERM makes it finish the file and quit.
                kill -TERM "$pid" 2>/dev/null || true
                tries=0
                while alive "$pid" && [ $tries -lt 300 ]; do tries=$((tries + 1)); sleep 0.1; done
                alive "$pid" && die "OBS did not quit within 30 seconds (pid $pid)"
            fi
        fi
        [ -n "$raw" ] && [ -f "$raw" ] || raw=$(newest_recording || true)
        [ -n "$raw" ] || { rm -rf "$LOCK"; die "OBS did not leave a recording"; }
        settle "$raw"
        keep=0
        for arg in "$@"; do [ "$arg" != --keep-raw ] || keep=1; done
        shared=$(encode "$raw" "$@") || { echo "record: the full recording is kept at $raw" >&2; rm -rf "$LOCK"; exit 1; }
        if [ $keep = 1 ]; then echo "record: full recording kept at $raw" >&2; else rm -f "$raw"; fi
        rm -rf "$LOCK"
        echo "$shared"
        ;;
    status)
        if recording; then
            echo "Recording for $(( $(date +%s) - $(cat "$LOCK/started") ))s$( [ "$(mode)" = websocket ] && echo " in the open OBS")"
        elif [ -d "$LOCK" ]; then
            echo "The recording ended by itself; run: record.sh stop"
        else
            echo "Not recording"
        fi
        ;;
    encode)
        [ $# -gt 0 ] || die "encode needs a video file"
        encode "$@"
        ;;
    -h|--help|"") usage ;;
    *) usage >&2; exit 2 ;;
esac
