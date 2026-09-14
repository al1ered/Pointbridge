#!/usr/bin/env sh
set -eu
cd "$(dirname "$0")"
mkdir -p out
javac -cp 'lib/*' -d out src/*.java
# AWT needs this when using Xwayland under a non-reparenting compositor.
case "${XDG_CURRENT_DESKTOP:-}:${XDG_SESSION_TYPE:-}" in
    *niri*|*wayland*) export _JAVA_AWT_WM_NONREPARENTING=1 ;;
esac
# Settings → Graphics → NVIDIA: render on the discrete GPU through PRIME offload. Pointbridge would relaunch itself with
# this environment anyway (GpuChoice); setting it here saves the second start.
data="${POINTBRIDGE_DATA:-}"
if [ -z "$data" ]; then
    choice="${XDG_CONFIG_HOME:-$HOME/.config}/pointbridge/data-folder"
    if [ -r "$choice" ]; then data=$(head -n 1 "$choice"); fi
    [ -n "$data" ] || data="${XDG_DATA_HOME:-$HOME/.local/share}/pointbridge/projects"
fi
vendor=/usr/share/glvnd/egl_vendor.d/10_nvidia.json
[ -f "$vendor" ] || vendor=/etc/glvnd/egl_vendor.d/10_nvidia.json
if [ -z "${POINTBRIDGE_DEMO:-}" ] && [ -f "$vendor" ] && [ -d /proc/driver/nvidia ] && grep -qx 'gpu=nvidia' "$data/ui.properties" 2>/dev/null; then
    export __NV_PRIME_RENDER_OFFLOAD=1 __EGL_VENDOR_LIBRARY_FILENAMES="$vendor" __GLX_VENDOR_LIBRARY_NAME=nvidia __VK_LAYER_NV_optimus=NVIDIA_only POINTBRIDGE_GPU_CHILD=1
fi
exec java --enable-native-access=ALL-UNNAMED -cp 'out:lib/*' Main "$@"
