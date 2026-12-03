use std::{
    net::{IpAddr, Ipv4Addr, SocketAddr},
    sync::Arc,
};

use gpui::{Bounds, IntoElement, Styled, canvas, fill, point, px, rgb, size};
use qrcode::{Color, QrCode};
use url::{Host, Url};

pub fn is_network_address(address: &str) -> bool {
    let Ok(url) = Url::parse(address) else {
        return false;
    };
    if !matches!(url.scheme(), "http" | "https")
        || url.port() == Some(0)
        || !url.username().is_empty()
        || url.password().is_some()
        || url.path() != "/"
        || url.query().is_some()
        || url.fragment().is_some()
    {
        return false;
    }
    url.host().is_some_and(|host| match host {
        Host::Domain(domain) => {
            let domain = domain.trim_end_matches('.');
            !domain.is_empty()
                && !domain.contains('*')
                && domain != "localhost"
                && !domain.ends_with(".localhost")
        }
        Host::Ipv4(address) => network_ip(address.into()),
        Host::Ipv6(address) => network_ip(address.to_canonical()),
    })
}

fn network_ip(address: IpAddr) -> bool {
    !address.is_unspecified() && !address.is_multicast() && !address.is_loopback()
}

pub fn supports_listener(listener: SocketAddr) -> bool {
    listener.ip() == Ipv4Addr::UNSPECIFIED && listener.port() != 0
}

#[cfg(test)]
mod tests {
    use super::{is_network_address, supports_listener};

    #[test]
    fn excludes_loopback_and_invalid_network_addresses() {
        for address in [
            "http://127.0.0.1:8048/",
            "https://localhost./",
            "https://gateway.localhost/",
            "https://127.0.0.2:8443/",
            "https://[::1]:8443/",
            "https://[::ffff:127.0.0.1]/",
        ] {
            assert!(!is_network_address(address), "{address}");
        }
        assert!(is_network_address("https://pc.example.ts.net:8443/"));
        assert!(is_network_address("http://192.168.1.5/"));
        for address in [
            "https://0.0.0.0/",
            "ftp://192.168.1.5/",
            "https://example.test/?token=test",
        ] {
            assert!(!is_network_address(address), "{address}");
        }
    }

    #[test]
    fn phone_pairing_requires_an_actual_ipv4_wildcard_listener() {
        assert!(supports_listener("0.0.0.0:8048".parse().unwrap()));
        for listener in [
            "127.0.0.1:8048",
            "192.168.1.5:8048",
            "[::]:8048",
            "0.0.0.0:0",
        ] {
            assert!(!supports_listener(listener.parse().unwrap()), "{listener}");
        }
    }
}

pub fn qr_image(matrix: Arc<QrCode>) -> impl IntoElement {
    const QUIET_ZONE: usize = 4;
    let modules = matrix.width() + 2 * QUIET_ZONE;
    let module = px((240 / modules).max(1) as f32);
    let side = module * modules as f32;

    canvas(
        |_, _, _| (),
        move |bounds, (), window, _| {
            window.paint_quad(fill(bounds, rgb(0xffffff)));
            for y in 0..matrix.width() {
                for x in 0..matrix.width() {
                    if matrix[(x, y)] == Color::Dark {
                        let origin = bounds.origin
                            + point(
                                module * (x + QUIET_ZONE) as f32,
                                module * (y + QUIET_ZONE) as f32,
                            );
                        window.paint_quad(fill(
                            Bounds {
                                origin,
                                size: size(module, module),
                            },
                            rgb(0x000000),
                        ));
                    }
                }
            }
        },
    )
    .size(side)
    .flex_shrink_0()
}
