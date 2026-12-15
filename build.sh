#!/bin/sh
# Builds Spud.app in this folder; "./build.sh install" also copies it to /Applications.
# Needs only the Xcode Command Line Tools.
set -eu
cd "$(dirname "$0")"
swift build -c release --product Spud
APP="Spud.app"
rm -rf "$APP"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"
cp Resources/Spud.icns "$APP/Contents/Resources/Spud.icns"
cp "$(swift build -c release --product Spud --show-bin-path)/Spud" "$APP/Contents/MacOS/Spud"
cat > "$APP/Contents/Info.plist" <<'PLIST'
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
  <key>CFBundleIdentifier</key><string>local.spud</string>
  <key>CFBundleName</key><string>Spud</string>
  <key>CFBundleExecutable</key><string>Spud</string>
  <key>CFBundleIconFile</key><string>Spud</string>
  <key>CFBundlePackageType</key><string>APPL</string>
  <key>CFBundleShortVersionString</key><string>2.0</string>
  <key>CFBundleVersion</key><string>5</string>
  <key>LSMinimumSystemVersion</key><string>14.0</string>
  <key>NSHighResolutionCapable</key><true/>
  <key>NSLocationUsageDescription</key><string>Remembers where your earbuds were last connected, if you turn that on. It stays on this Mac.</string>
  <key>NSLocationWhenInUseUsageDescription</key><string>Remembers where your earbuds were last connected, if you turn that on. It stays on this Mac.</string>
  <key>NSBluetoothAlwaysUsageDescription</key><string>Connects to your SA-TW P10 earbuds to change their settings.</string>
</dict></plist>
PLIST
codesign --force --sign - "$APP"
echo "Built $PWD/$APP"
if [ "${1:-}" = install ]; then
  rm -rf "/Applications/$APP"
  ditto "$APP" "/Applications/$APP"
  echo "Installed /Applications/$APP"
fi
