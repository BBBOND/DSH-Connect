#!/usr/bin/env bash
set -euo pipefail

# Additional arguments are passed to both Cargo builds, for example
# --offline or --config path/to/config.toml.
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
desktop_target="$root/desktop/target"
cli_target="$root/cli/target"
output="$root/dist"

if [[ "$(uname -s)" != Darwin ]]; then
  printf '%s\n' 'Build the macOS package on a Mac with Xcode installed.' >&2
  exit 1
fi

version="$(awk -F '"' '/^version[[:space:]]*=/ { print $2; exit }' "$root/desktop/Cargo.toml")"
short_version="${version%%[-+]*}"
if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+([-+][0-9A-Za-z.+-]+)?$ ]]; then
  printf '%s\n' 'Could not read the desktop version from Cargo.toml.' >&2
  exit 1
fi

# Match bindgen to the selected Xcode and its macOS SDK.
export LIBCLANG_PATH="$(dirname "$(xcrun --find clang)")/../lib"
cargo build --locked --release --manifest-path "$root/cli/Cargo.toml" --target-dir "$cli_target" "$@"
cargo build --locked --release --manifest-path "$root/desktop/Cargo.toml" --target-dir "$desktop_target" "$@"

desktop_bin="$desktop_target/release/dsh-desktop"
cli_bin="$cli_target/release/dshctl"
arch="$(lipo -archs "$desktop_bin")"
if [[ "$arch" != "$(lipo -archs "$cli_bin")" ]] || [[ "$arch" != arm64 && "$arch" != x86_64 ]]; then
  printf '%s\n' 'The Release executables must have the same native Mac architecture.' >&2
  exit 1
fi

minimum_macos="$(
  for bin in "$desktop_bin" "$cli_bin"; do
    xcrun vtool -show-build "$bin"
  done | awk '
    /minos/ {
      split($2, version, ".");
      value = version[1] * 1000000 + version[2] * 1000 + version[3];
      if (value > maximum) {
        maximum = value;
        result = $2;
      }
    }
    END { print result }
  '
)"
if [[ -z "$minimum_macos" ]]; then
  printf '%s\n' 'Could not read the deployment target from the Release executables.' >&2
  exit 1
fi

work="$(mktemp -d "${TMPDIR:-/tmp}/dsh-desktop-package.XXXXXX")"
trap 'rm -rf "$work"' EXIT
volume="DSH Connect"
staging="$work/staging"
contents="$staging/$volume.app/Contents"
mkdir -p "$contents/MacOS" "$contents/Resources" "$output"
install -m 755 "$desktop_bin" "$contents/MacOS/dsh-desktop"
install -m 755 "$cli_bin" "$contents/MacOS/dshctl"
ln -s /Applications "$staging/Applications"

source_icon="$root/ios/DSHApp/Resources/Assets.xcassets/AppIcon.appiconset/AppIcon-1024.png"
iconset="$work/AppIcon.iconset"
mkdir "$iconset"
for size in 16 32 128 256 512; do
  sips -z "$size" "$size" "$source_icon" --out "$iconset/icon_${size}x${size}.png" >/dev/null
  double=$((size * 2))
  sips -z "$double" "$double" "$source_icon" --out "$iconset/icon_${size}x${size}@2x.png" >/dev/null
done
iconutil -c icns "$iconset" -o "$contents/Resources/AppIcon.icns"

cat >"$contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "https://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDisplayName</key><string>$volume</string>
    <key>CFBundleExecutable</key><string>dsh-desktop</string>
    <key>CFBundleIconFile</key><string>AppIcon</string>
    <key>CFBundleIdentifier</key><string>com.bbbond.dsh-desktop</string>
    <key>CFBundleInfoDictionaryVersion</key><string>6.0</string>
    <key>CFBundleDevelopmentRegion</key><string>en</string>
    <key>CFBundleLocalizations</key><array><string>en</string><string>zh-Hans</string></array>
    <key>CFBundleName</key><string>$volume</string>
    <key>CFBundlePackageType</key><string>APPL</string>
    <key>CFBundleShortVersionString</key><string>$short_version</string>
    <key>CFBundleVersion</key><string>1</string>
    <key>LSMinimumSystemVersion</key><string>$minimum_macos</string>
    <key>NSHighResolutionCapable</key><true/>
    <key>NSLocalNetworkUsageDescription</key><string>Connect to your DSH Web service.</string>
    <key>NSAppTransportSecurity</key>
    <dict>
        <key>NSAllowsLocalNetworking</key><true/>
      <key>NSAllowsArbitraryLoadsInWebContent</key><true/>
    </dict>
</dict>
</plist>
PLIST
plutil -lint "$contents/Info.plist"

identity="${DSH_CODE_SIGN_IDENTITY:--}"
sign_flags=(--force --sign "$identity")
if [[ "$identity" == - ]]; then
  sign_flags+=(--timestamp=none)
else
  sign_flags+=(--options runtime --timestamp)
fi
codesign "${sign_flags[@]}" "$contents/MacOS/dshctl"
codesign "${sign_flags[@]}" "$staging/$volume.app"
codesign --verify --deep --strict "$staging/$volume.app"

name="${volume// /-}-$version-macos-$arch.dmg"
if ! hdiutil create -quiet -format UDZO -fs HFS+ -volname "$volume" -srcfolder "$staging" "$work/$name" \
   || ! hdiutil verify -quiet "$work/$name"; then
  rm -f "$work/$name"
  diskutil image create from --format UDZO --volumeName "$volume" "$staging" "$work/$name"
  hdiutil verify -quiet "$work/$name"
fi
mv -f "$work/$name" "$output/$name"
(cd "$output" && shasum -a 256 "$name" > "$name.sha256")
printf '%s\n' "$output/$name" "$output/$name.sha256"
