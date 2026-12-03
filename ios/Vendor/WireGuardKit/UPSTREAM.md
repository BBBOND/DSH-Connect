# WireGuardKit

Swift package sources are from [WireGuard Apple revision 2fec12a](https://github.com/WireGuard/wireguard-apple/tree/2fec12a6e1f6e3460b6ee483aa00ad29cddadab1). The MIT license is in `COPYING`.

The package manifest uses Swift tools 5.5 for its iOS 15 and macOS 12 constants. The C umbrella header explicitly imports `sys/types.h` for the Darwin types used by Xcode 27. DSHApp builds the Go bridge with `ios/build-wireguard-go.sh`.

The configuration parser in `ios/VpnShared` uses the same upstream revision and license.
