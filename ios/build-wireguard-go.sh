#!/bin/sh
set -eu

export PATH="/opt/homebrew/bin:/usr/local/bin:$PATH"
bridge="${SRCROOT}/Vendor/WireGuardKit/Sources/WireGuardKitGo"
if [ ! -f "$bridge/go.mod" ]; then
    echo "error: WireGuardKit checkout missing at $bridge" >&2
    exit 1
fi

command -v go >/dev/null || { echo "error: Install Go to build the WireGuard tunnel." >&2; exit 1; }
output="${BUILT_PRODUCTS_DIR}/libwg-go.a"
work="${TARGET_TEMP_DIR}/wireguard-go"
mkdir -p "$work" "${BUILT_PRODUCTS_DIR}"
sdk=$(xcrun --sdk "$PLATFORM_NAME" --show-sdk-path)
cc=$(xcrun --sdk "$PLATFORM_NAME" --find clang)
target_suffix=""
if [ "$PLATFORM_NAME" = iphonesimulator ]; then
    target_suffix="-simulator"
fi

cd "$bridge"
for arch in $ARCHS; do
    case "$arch" in
        arm64) goarch=arm64 ;;
        x86_64) goarch=amd64 ;;
        *) echo "error: Unsupported iOS architecture $arch" >&2; exit 1 ;;
    esac
    flags="-isysroot $sdk -target $arch-apple-ios${IPHONEOS_DEPLOYMENT_TARGET}$target_suffix"
    CGO_ENABLED=1 GOOS=ios GOARCH="$goarch" CC="$cc" CGO_CFLAGS="$flags" CGO_LDFLAGS="$flags" \
        go build -mod=readonly -trimpath -buildmode=c-archive -o "$work/libwg-go-$arch.a"
done
set --
for arch in $ARCHS; do
    set -- "$@" "$work/libwg-go-$arch.a"
done
xcrun lipo -create "$@" -output "$output"
