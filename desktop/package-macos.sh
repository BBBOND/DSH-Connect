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
if [[ ! "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]]; then
  printf 'Public macOS packages require a stable X.Y.Z desktop version (got %s).\n' "$version" >&2
  exit 1
fi
# 单调递增的 CFBundleVersion：major*1_000_000 + minor*1_000 + patch。
IFS=. read -r major minor patch <<<"$short_version"
if (( 10#$minor >= 1000 || 10#$patch >= 1000 )); then
  printf 'CFBundleVersion encoding requires minor and patch < 1000 (got %s).\n' "$short_version" >&2
  exit 1
fi
bundle_version=$((10#$major * 1000000 + 10#$minor * 1000 + 10#$patch))
if (( bundle_version <= 0 || bundle_version > 4294967295 )); then
  printf 'Out-of-range CFBundleVersion derived from %s\n' "$version" >&2
  exit 1
fi

# 可选：把发行构建固定的 Developer ID Team 编译进应用，运行时用于校验候选与
# 嵌套 dshctl 的签名身份（见 desktop/src/self_install.rs 的 DSH_EXPECTED_TEAM_ID）。
expected_team="${DSH_EXPECTED_TEAM_ID:-}"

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
  DSH_EXPECTED_TEAM_ID="$expected_team" cargo build --locked --release --manifest-path "$root/desktop/Cargo.toml" \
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
    <key>CFBundleVersion</key><string>$bundle_version</string>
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
  if [[ -z "$expected_team" ]]; then
    printf '%s\n' 'DSH_EXPECTED_TEAM_ID is required when building with a Developer ID identity.' >&2
    exit 1
  fi
fi
codesign "${sign_flags[@]}" "$contents/MacOS/dshctl"
codesign "${sign_flags[@]}" "$staging/$volume.app"
codesign --verify --deep --strict "$staging/$volume.app"
if [[ "$identity" != - ]]; then
  actual_team="$(codesign -dv --verbose=4 "$staging/$volume.app" 2>&1 | awk -F= '/^TeamIdentifier=/{print $2; exit}')"
  if [[ "$actual_team" != "$expected_team" ]]; then
    printf 'Signed app team %s does not match DSH_EXPECTED_TEAM_ID=%s\n' "$actual_team" "$expected_team" >&2
    exit 1
  fi
  if ! codesign -d -r- --verbose=2 "$staging/$volume.app" 2>&1 | grep -Fq "subject.OU] = \"$expected_team\""; then
    printf '%s\n' 'Signed app designated requirement does not bind the expected team.' >&2
    exit 1
  fi
fi

notarized=0
if [[ "$identity" != - ]]; then
  if [[ -n "${DSH_NOTARY_PROFILE:-}" ]]; then
    app_zip="$work/DSH-Connect-$version-macos-$arch_label.zip"
    ditto -c -k --keepParent "$staging/$volume.app" "$app_zip"
    xcrun notarytool submit "$app_zip" --keychain-profile "$DSH_NOTARY_PROFILE" --wait
    xcrun stapler staple "$staging/$volume.app"
    xcrun stapler validate "$staging/$volume.app"
    spctl --assess --type execute --verbose=2 "$staging/$volume.app"
    notarized=1
  elif [[ "${DSH_SKIP_NOTARIZATION:-}" == 1 ]]; then
    printf '%s\n' 'warning: DSH_SKIP_NOTARIZATION=1 — building an unnotarized local package; do not publish it.' >&2
  else
    printf '%s\n' 'DSH_NOTARY_PROFILE is required for a Developer ID release package. Set DSH_SKIP_NOTARIZATION=1 only for local debugging.' >&2
    exit 1
  fi
else
  printf '%s\n' 'warning: ad hoc signing (DSH_CODE_SIGN_IDENTITY unset); Developer ID + notarization are required for public releases.' >&2
fi

name="${volume// /-}-$version-macos-$arch_label.dmg"
if ! hdiutil create -quiet -format UDZO -fs HFS+ -volname "$volume" -srcfolder "$staging" "$work/$name" \
   || ! hdiutil verify -quiet "$work/$name"; then
  rm -f "$work/$name"
  diskutil image create from --format UDZO --volumeName "$volume" "$staging" "$work/$name"
  hdiutil verify -quiet "$work/$name"
fi

if [[ "$notarized" == 1 ]]; then
  xcrun notarytool submit "$work/$name" --keychain-profile "$DSH_NOTARY_PROFILE" --wait
  xcrun stapler staple "$work/$name"
  xcrun stapler validate "$work/$name"
  spctl --assess --type open --context context:primary-signature --verbose=2 "$work/$name"
fi

# 校验最终 DMG 内的完整 .app、两架构二进制与签名（只读挂载，用完卸载）。
verify_mount="$work/verify-mount"
mkdir -p "$verify_mount"
mounted=0
cleanup_verify() {
  if [[ "$mounted" == 1 ]]; then
    hdiutil detach -quiet "$verify_mount" >/dev/null 2>&1 || true
  fi
  rm -rf "$work"
}
trap cleanup_verify EXIT
hdiutil attach -quiet -readonly -nobrowse -noautoopen -mountpoint "$verify_mount" "$work/$name"
mounted=1
for bin in "$verify_mount/$volume.app/Contents/MacOS/dsh-desktop" "$verify_mount/$volume.app/Contents/MacOS/dshctl"; do
  if [[ ! -f "$bin" ]]; then
    printf 'Disk image is missing %s\n' "$bin" >&2
    exit 1
  fi
  arches="$(lipo -archs "$bin" | tr ' ' '\n' | sort | tr '\n' ' ' | sed 's/ $//')"
  if [[ "$arches" != "$expected_arches" ]]; then
    printf 'Unexpected architectures in disk image %s: %s (expected %s)\n' \
      "$(basename "$bin")" "$arches" "$expected_arches" >&2
    exit 1
  fi
done
codesign --verify --deep --strict "$verify_mount/$volume.app"
if [[ "$notarized" == 1 ]]; then
  xcrun stapler validate "$verify_mount/$volume.app"
  spctl --assess --type execute --verbose=2 "$verify_mount/$volume.app"
fi
hdiutil detach -quiet "$verify_mount"
mounted=0
trap 'rm -rf "$work"' EXIT

mv -f "$work/$name" "$output/$name"
(cd "$output" && shasum -a 256 "$name" > "$name.sha256" && shasum -a 256 -c "$name.sha256")
printf '%s\n' "$output/$name" "$output/$name.sha256"
