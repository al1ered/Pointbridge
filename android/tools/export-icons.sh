#!/usr/bin/env sh
# Regenerates android/app/src/main/res icons from the desktop assets (see ExportIcons.java).
set -eu
cd "$(dirname "$0")/../.."
build=$(mktemp -d)
trap 'rm -rf "$build"' EXIT
javac -d "$build" src/Svg.java android/tools/ExportIcons.java
java -Djava.awt.headless=true -cp "$build" ExportIcons .
