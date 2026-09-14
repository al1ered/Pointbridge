#!/usr/bin/env sh
# Installs a Pointbridge launcher for the current user, pointing at this checkout.
# The file is named after the window's app id (pointbridge) so the desktop can match windows to it.
set -eu
root=$(cd "$(dirname "$0")/.." && pwd)
apps="${XDG_DATA_HOME:-$HOME/.local/share}/applications"
mkdir -p "$apps"
sed "s|@ROOT@|$root|g" "$root/packaging/pointbridge.desktop.in" > "$apps/pointbridge.desktop"
chmod 644 "$apps/pointbridge.desktop"
command -v update-desktop-database >/dev/null 2>&1 && update-desktop-database "$apps" >/dev/null 2>&1 || true
echo "Installed $apps/pointbridge.desktop"
