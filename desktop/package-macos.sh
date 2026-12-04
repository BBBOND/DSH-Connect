#!/usr/bin/env bash
set -euo pipefail

# Additional arguments are passed to both Cargo builds, for example
# --offline or --config path/to/config.toml.
#
# DSH_MACOS_ARCH 决定产物架构：
#   universal（默认）  同时构建 arm64 与 x86_64，合成通用二进制
#   arm64              只构建 Apple Silicon
#   x86_64             只构建 Intel
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
desktop_target="$root/desktop/target"
cli_target="$root/cli/target"
output="$root/dist"

if [[ "$(uname -s)" != Darwin ]]; then
  printf '%s\n' 'Build the macOS package on a Mac with Xcode installed.' >&2
  exit 1
fi

requested_arch="${DSH_MACOS_ARCH:-universal}"
case "$requested_arch" in
  universal)
    targets=(aarch64-apple-darwin x86_64-apple-darwin)
    arch_label=universal
    expected_arches="arm64 x86_64"
    ;;
  arm64|aarch64)
    targets=(aarch64-apple-darwin)
    arch_label=arm64
    expected_arches=arm64
    ;;
  x86_64|amd64)
    targets=(x86_64-apple-darwin)
    arch_label=x86_64
    expected_arches=x86_64
    ;;
  *)
    printf 'Unsupported DSH_MACOS_ARCH=%s (use universal, arm64 or x86_64)\n' "$requested_arch" >&2
    exit 1
    ;;
esac

version="$(awk -F '"' '/^version[[:space:]]*=/ { print $2; exit }' "$root/desktop/Cargo.toml")"
short_version="${version%%[-+]*}"
if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+([-+][0-9A-Za-z.+-]+)?$ ]]; then
  printf '%s\n' 'Could not read the desktop version from Cargo.toml.' >&2
  exit 1
fi

installed_targets="$(rustup target list --installed)"
for target in "${targets[@]}"; do
  if ! grep -qx "$target" <<<"$installed_targets"; then
    printf 'Missing Rust target %s. Run: rustup target add %s\n' "$target" "$target" >&2
    exit 1
  fi
done

# Match bindgen to the selected Xcode and its macOS SDK.
export LIBCLANG_PATH="$(dirname "$(xcrun --find clang)")/../lib"
for target in "${targets[@]}"; do
  cargo build --locked --release --manifest-path "$root/cli/Cargo.toml" \
    --target "$target" --target-dir "$cli_target" "$@"
  cargo build --locked --release --manifest-path "$root/desktop/Cargo.toml" \
    --target "$target" --target-dir "$desktop_target" "$@"
done

work="$(mktemp -d "${TMPDIR:-/tmp}/dsh-desktop-package.XXXXXX")"
trap 'rm -rf "$work"' EXIT

merge_binaries() {
  local name="$1" target_dir="$2" out="$3"
  local inputs=()
  for target in "${targets[@]}"; do
    inputs+=("$target_dir/$target/release/$name")
  done
  if [[ ${#inputs[@]} -eq 1 ]]; then
    install -m 755 "${inputs[0]}" "$out"
  else
    lipo -create "${inputs[@]}" -output "$out"
  fi
}

merge_binaries dshctl "$cli_target" "$work/dshctl"
merge_binaries dsh-desktop "$desktop_target" "$work/dsh-desktop"

for bin in "$work/dshctl" "$work/dsh-desktop"; do
  arches="$(lipo -archs "$bin" | tr ' ' '\n' | sort | tr '\n' ' ' | sed 's/ $//')"
  if [[ "$arches" != "$expected_arches" ]]; then
    printf 'Unexpected architectures in %s: %s (expected %s)\n' \
      "$(basename "$bin")" "$arches" "$expected_arches" >&2
    exit 1
  fi
done

minimum_macos="$(
  for bin in "$work/dsh-desktop" "$work/dshctl"; do
    for slice in $(lipo -archs "$bin"); do
      xcrun vtool -arch "$slice" -show-build "$bin"
    done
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

volume="DSH Connect"
staging="$work/staging"
contents="$staging/$volume.app/Contents"
mkdir -p "$contents/MacOS" "$contents/Resources" "$output"
install -m 755 "$work/dsh-desktop" "$contents/MacOS/dsh-desktop"
install -m 755 "$work/dshctl" "$contents/MacOS/dshctl"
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
    <key>LSArchitecturePriority</key><array><string>arm64</string><string>x86_64</string></array>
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

name="${volume// /-}-$version-macos-$arch_label.dmg"
if ! hdiutil create -quiet -format UDZO -fs HFS+ -volname "$volume" -srcfolder "$staging" "$work/$name" \
   || ! hdiutil verify -quiet "$work/$name"; then
  rm -f "$work/$name"
  diskutil image create from --format UDZO --volumeName "$volume" "$staging" "$work/$name"
  hdiutil verify -quiet "$work/$name"
fi
mv -f "$work/$name" "$output/$name"
(cd "$output" && shasum -a 256 "$name" > "$name.sha256")
printf '%s\n' "$output/$name" "$output/$name.sha256"