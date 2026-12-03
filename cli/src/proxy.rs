use std::{
    collections::HashSet,
    io::BufReader,
    net::{IpAddr, SocketAddr},
    path::Path,
    sync::{Arc, RwLock},
    time::{Duration, SystemTime, UNIX_EPOCH},
};

use anyhow::{Context, Result, ensure};
use bytes::Bytes;
use http_body_util::{BodyExt, Full, combinators::UnsyncBoxBody};
use hyper::{
    Method, Request, Response, StatusCode, Uri, Version,
    body::Incoming,
    client::conn::http1 as client,
    header::{self, HeaderMap, HeaderName, HeaderValue},
    server::conn::http1 as server,
    service::service_fn,
    upgrade::{self, OnUpgrade},
};
use hyper_util::rt::{TokioIo, TokioTimer};
use ring::hmac;
use subtle::ConstantTimeEq;
use tokio::{
    io::{AsyncRead, AsyncWrite},
    net::TcpStream,
    time,
};
use tokio_rustls::{TlsAcceptor, rustls::ServerConfig};
use url::{Host, Url};

use crate::state::{State, hex};

const COOKIE: &str = "dshctl_session";
const MAX_AGE: u32 = 30 * 24 * 3600;
const CONNECT_TIMEOUT: Duration = Duration::from_secs(10);
type Body = UnsyncBoxBody<Bytes, hyper::Error>;

#[derive(Clone)]
pub struct Proxy {
    state: State,
    urls: Arc<RwLock<Vec<Url>>>,
    upstream: SocketAddr,
    upstream_cookie: Arc<RwLock<HeaderValue>>,
    session_key: Arc<hmac::Key>,
}

impl Proxy {
    pub fn new(
        state: State,
        urls: Vec<Url>,
        upstream: SocketAddr,
        cookie: HeaderValue,
    ) -> Result<Self> {
        validate_origins(&urls)?;
        let session_key = hmac::Key::new(hmac::HMAC_SHA256, &state.session_key()?);
        Ok(Self {
            state,
            urls: Arc::new(RwLock::new(urls)),
            upstream,
            upstream_cookie: Arc::new(RwLock::new(cookie)),
            session_key: Arc::new(session_key),
        })
    }

    pub fn set_urls(&self, urls: Vec<Url>) -> Result<()> {
        validate_origins(&urls)?;
        *self.urls.write().expect("origin lock") = urls;
        Ok(())
    }

    pub async fn refresh_cookie(&self, launch: &Url) {
        loop {
            time::sleep(Duration::from_secs(3600)).await;
            match bootstrap(self.upstream, launch).await {
                Ok(cookie) => *self.upstream_cookie.write().expect("cookie lock") = cookie,
                Err(_) => eprintln!("Could not renew the upstream DSH session; will retry."),
            }
        }
    }

    pub async fn connection<I>(&self, io: I)
    where
        I: AsyncRead + AsyncWrite + Unpin + Send + 'static,
    {
        let _ = server::Builder::new()
            .timer(TokioTimer::new())
            .header_read_timeout(Duration::from_secs(15))
            .serve_connection(
                TokioIo::new(io),
                service_fn(|request| async {
                    Ok::<_, std::convert::Infallible>(self.handle(request).await)
                }),
            )
            .with_upgrades()
            .await;
    }

    async fn handle(&self, mut request: Request<Incoming>) -> Response<Body> {
        let Some(url) = self.request_base(&request) else {
            return reply(StatusCode::FORBIDDEN, "Host or Origin not allowed");
        };
        if request.uri().authority().is_some()
            || !request.uri().path().starts_with('/')
            || matches!(*request.method(), Method::CONNECT | Method::TRACE)
        {
            return reply(StatusCode::BAD_REQUEST, "Invalid request target");
        }

        if request.uri().path() == "/" && request.method() == Method::GET {
            let mut tokens =
                url::form_urlencoded::parse(request.uri().query().unwrap_or_default().as_bytes())
                    .filter(|(name, _)| name == "token");
            if let Some((_, secret)) = tokens.next() {
                if tokens.next().is_none()
                    && let Some(id) = self.state.token_id(&secret)
                {
                    let claims = format!("{id}.{}", now() + u64::from(MAX_AGE));
                    let tag = self.session_tag(&url, &claims);
                    return login(&format!("{claims}.{tag}"), url.scheme() == "https");
                }
                return reply(StatusCode::UNAUTHORIZED, "Invalid device token");
            }
        }

        let Some(token_id) = self.authenticate(request.headers(), &url) else {
            return reply(
                StatusCode::UNAUTHORIZED,
                "Open a DSH URL issued for this device",
            );
        };
        if matches!(request.uri().path(), "/connect" | "/connect/") {
            return reply(StatusCode::NOT_FOUND, "Not found");
        }

        let is_upgrade = request.headers().contains_key(header::UPGRADE);
        if is_upgrade
            && (request.method() != Method::GET
                || !request
                    .headers()
                    .get(header::UPGRADE)
                    .is_some_and(|value| value.as_bytes().eq_ignore_ascii_case(b"websocket"))
                || !listed(request.headers(), &header::CONNECTION, "upgrade"))
        {
            return reply(
                StatusCode::BAD_REQUEST,
                "Only WebSocket upgrades are supported",
            );
        }
        let downstream_upgrade = is_upgrade.then(|| upgrade::on(&mut request));
        let request = self.upstream_request(request, is_upgrade);
        let mut response = match send(self.upstream, request).await {
            Ok(response) => response,
            Err(_) => return reply(StatusCode::BAD_GATEWAY, "DSH Web is unavailable"),
        };

        let upgraded = response.status() == StatusCode::SWITCHING_PROTOCOLS;
        if upgraded {
            let Some(downstream) = downstream_upgrade else {
                return reply(StatusCode::BAD_GATEWAY, "Unexpected upstream upgrade");
            };
            let upstream = upgrade::on(&mut response);
            tokio::spawn(relay_websocket(
                downstream,
                upstream,
                self.clone(),
                token_id,
                url,
            ));
        }
        let headers = response.headers_mut();
        strip_hop_headers(headers, upgraded);
        headers.remove(header::SET_COOKIE);
        headers.insert(
            header::CACHE_CONTROL,
            HeaderValue::from_static("private, no-store"),
        );
        headers.insert(
            header::REFERRER_POLICY,
            HeaderValue::from_static("no-referrer"),
        );
        response.map(|body| body.boxed_unsync())
    }

    fn authenticate(&self, headers: &HeaderMap, url: &Url) -> Option<String> {
        if let Some(bearer) = one_header(headers, &header::AUTHORIZATION).ok()? {
            let (scheme, credential) = bearer.split_once(' ')?;
            if !scheme.eq_ignore_ascii_case("bearer") {
                return None;
            }
            return self.state.token_id(credential).map(str::to_owned);
        }
        let (claims, tag) = session_cookie(headers)?.rsplit_once('.')?;
        let (id, expires) = claims.split_once('.')?;
        if id.len() != 24 || expires.parse::<u64>().ok()? <= now() {
            return None;
        }
        let expected = self.session_tag(url, claims);
        (bool::from(expected.as_bytes().ct_eq(tag.as_bytes())) && self.state.token_exists(id))
            .then(|| id.to_owned())
    }

    fn session_tag(&self, url: &Url, claims: &str) -> String {
        let audience = url.origin().ascii_serialization();
        let message = format!("{audience}\n{claims}");
        hex(hmac::sign(&self.session_key, message.as_bytes()).as_ref())
    }

    fn request_base(&self, request: &Request<Incoming>) -> Option<Url> {
        let host = one_header(request.headers(), &header::HOST).ok()??;
        let origin = one_header(request.headers(), &header::ORIGIN).ok()?;
        self.urls
            .read()
            .expect("origin lock")
            .iter()
            .find(|url| {
                host.eq_ignore_ascii_case(authority(url))
                    && origin.is_none_or(|origin| {
                        origin.eq_ignore_ascii_case(&url.origin().ascii_serialization())
                    })
            })
            .cloned()
    }

    fn upstream_request(&self, request: Request<Incoming>, upgrading: bool) -> Request<Body> {
        let (mut parts, body) = request.into_parts();
        let headers = &mut parts.headers;
        let has_origin = headers.contains_key(header::ORIGIN);
        strip_hop_headers(headers, upgrading);
        let forwarded: Vec<_> = headers
            .keys()
            .filter(|name| {
                name.as_str().starts_with("x-forwarded-")
                    || name.as_str().starts_with("tailscale-")
                    || name.as_str() == "forwarded"
            })
            .cloned()
            .collect();
        for name in forwarded {
            headers.remove(name);
        }
        headers.remove(header::AUTHORIZATION);
        headers.remove(header::COOKIE);
        headers.insert(
            header::HOST,
            self.upstream.to_string().parse().expect("socket authority"),
        );
        if has_origin {
            headers.insert(
                header::ORIGIN,
                format!("http://{}", self.upstream)
                    .parse()
                    .expect("socket origin"),
            );
        }
        headers.insert(
            header::COOKIE,
            self.upstream_cookie.read().expect("cookie lock").clone(),
        );
        parts.version = Version::HTTP_11;
        Request::from_parts(parts, body.boxed_unsync())
    }
}

fn one_header<'a>(headers: &'a HeaderMap, name: &HeaderName) -> Result<Option<&'a str>> {
    let mut values = headers.get_all(name).iter();
    let value = values.next().map(HeaderValue::to_str).transpose()?;
    ensure!(values.next().is_none(), "duplicate header");
    Ok(value)
}

fn listed(headers: &HeaderMap, name: &HeaderName, entry: &str) -> bool {
    headers
        .get_all(name)
        .iter()
        .filter_map(|value| value.to_str().ok())
        .flat_map(|value| value.split(','))
        .any(|value| value.trim().eq_ignore_ascii_case(entry))
}

fn strip_hop_headers(headers: &mut HeaderMap, websocket: bool) {
    let nominated: HashSet<HeaderName> = headers
        .get_all(header::CONNECTION)
        .iter()
        .filter_map(|value| value.to_str().ok())
        .flat_map(|value| value.split(','))
        .filter_map(|name| name.trim().parse().ok())
        .collect();
    for name in nominated {
        if name != header::UPGRADE || !websocket {
            headers.remove(name);
        }
    }
    for name in [
        header::CONNECTION,
        header::PROXY_AUTHENTICATE,
        header::PROXY_AUTHORIZATION,
        header::TE,
        header::TRAILER,
        header::TRANSFER_ENCODING,
        HeaderName::from_static("keep-alive"),
        HeaderName::from_static("proxy-connection"),
    ] {
        headers.remove(name);
    }
    if websocket {
        headers.insert(header::CONNECTION, HeaderValue::from_static("upgrade"));
    } else {
        headers.remove(header::UPGRADE);
    }
}

fn session_cookie(headers: &HeaderMap) -> Option<&str> {
    let mut matches = headers
        .get_all(header::COOKIE)
        .iter()
        .filter_map(|header| header.to_str().ok())
        .flat_map(|line| line.split(';'))
        .filter_map(|entry| entry.trim().strip_prefix("dshctl_session="));
    let token = matches.next()?;
    matches.next().is_none().then_some(token)
}

fn now() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs()
}

fn static_body(text: &'static str) -> Body {
    Full::new(Bytes::from_static(text.as_bytes()))
        .map_err(|never| match never {})
        .boxed_unsync()
}

fn reply(status: StatusCode, text: &'static str) -> Response<Body> {
    Response::builder()
        .status(status)
        .header(header::CONTENT_TYPE, "text/plain; charset=utf-8")
        .header(header::CACHE_CONTROL, "no-store")
        .header(header::REFERRER_POLICY, "no-referrer")
        .body(static_body(text))
        .expect("static response")
}

fn login(secret: &str, secure: bool) -> Response<Body> {
    let mut response = reply(StatusCode::SEE_OTHER, "");
    let suffix = if secure { "; Secure" } else { "" };
    let mut cookie = HeaderValue::from_str(&format!(
        "{COOKIE}={secret}; Path=/; HttpOnly; SameSite=Strict; Max-Age={MAX_AGE}{suffix}"
    ))
    .expect("generated token cookie");
    cookie.set_sensitive(true);
    response
        .headers_mut()
        .insert(header::LOCATION, HeaderValue::from_static("./"));
    response.headers_mut().insert(header::SET_COOKIE, cookie);
    response
}

async fn send(address: SocketAddr, request: Request<Body>) -> Result<Response<Incoming>> {
    let dial = async {
        let stream = TcpStream::connect(address).await?;
        let (mut sender, connection) = client::handshake(TokioIo::new(stream)).await?;
        tokio::spawn(async move {
            let _ = connection.with_upgrades().await;
        });
        Ok::<_, anyhow::Error>(sender.send_request(request).await?)
    };
    time::timeout(CONNECT_TIMEOUT, dial)
        .await
        .context("DSH response headers timed out")?
}

pub async fn bootstrap(address: SocketAddr, launch: &Url) -> Result<HeaderValue> {
    let request = Request::get(format!(
        "/?{}",
        launch.query().context("DSH startup token missing")?
    ))
    .header(header::HOST, address.to_string())
    .body(static_body(""))?;
    let response = send(address, request).await?;
    ensure!(
        response.status() == StatusCode::SEE_OTHER,
        "DSH did not accept its startup token"
    );
    let cookie = response
        .headers()
        .get_all(header::SET_COOKIE)
        .iter()
        .find_map(|header| {
            let pair = header.to_str().ok()?.split(';').next()?;
            let (name, value) = pair.split_once('=')?;
            (name.starts_with("dsh-auth-") && !value.is_empty()).then_some(pair)
        })
        .context("DSH did not issue a browser session cookie")?;
    let mut cookie = HeaderValue::from_str(cookie)?;
    cookie.set_sensitive(true);
    Ok(cookie)
}

async fn relay_websocket(
    downstream: OnUpgrade,
    upstream: OnUpgrade,
    proxy: Proxy,
    token_id: String,
    origin: Url,
) {
    let handshake = async { tokio::try_join!(downstream, upstream) };
    let Ok(Ok((downstream, upstream))) = time::timeout(CONNECT_TIMEOUT, handshake).await else {
        return;
    };
    let mut downstream = TokioIo::new(downstream);
    let mut upstream = TokioIo::new(upstream);
    let forwarding = tokio::io::copy_bidirectional(&mut downstream, &mut upstream);
    tokio::pin!(forwarding);
    let mut check = time::interval(Duration::from_secs(2));
    loop {
        tokio::select! {
            _ = &mut forwarding => break,
            _ = check.tick() => {
                if !proxy.state.token_exists(&token_id)
                    || !proxy.urls.read().expect("origin lock").contains(&origin)
                {
                    break;
                }
            }
        }
    }
}

pub fn authority(url: &Url) -> &str {
    &url[url::Position::BeforeHost..url::Position::AfterPort]
}

pub fn public_base(value: &str) -> Result<Url> {
    let url = Url::parse(value).context("parse public URL")?;
    ensure!(
        matches!(url.scheme(), "http" | "https")
            && url.host().is_some_and(|host| match host {
                Host::Domain(domain) => !domain.contains('*'),
                Host::Ipv4(address) => concrete_ip(address.into()),
                Host::Ipv6(address) => concrete_ip(address.to_canonical()),
            })
            && url.port() != Some(0)
            && url.username().is_empty()
            && url.password().is_none()
            && url.path() == "/"
            && url.query().is_none()
            && url.fragment().is_none(),
        "public URL must be a concrete HTTP or HTTPS origin with no path, query, fragment, or credentials",
    );
    let _: Uri = url.as_str().parse().context("invalid HTTP authority")?;
    Ok(url)
}

fn concrete_ip(address: IpAddr) -> bool {
    !address.is_unspecified() && !address.is_multicast()
}

pub fn validate_origins(urls: &[Url]) -> Result<()> {
    for (index, url) in urls.iter().enumerate() {
        ensure!(
            !urls[..index].iter().any(|other| {
                authority(other).eq_ignore_ascii_case(authority(url))
                    && other.scheme() != url.scheme()
            }),
            "HTTP and HTTPS cannot share gateway authority {}",
            authority(url)
        );
    }
    Ok(())
}

pub fn tls_acceptor(cert: &Path, key: &Path) -> Result<TlsAcceptor> {
    let certs = rustls_pemfile::certs(&mut BufReader::new(std::fs::File::open(cert)?))
        .collect::<Result<Vec<_>, _>>()?;
    let key = rustls_pemfile::private_key(&mut BufReader::new(std::fs::File::open(key)?))?
        .context("TLS private key is missing")?;
    Ok(TlsAcceptor::from(Arc::new(
        ServerConfig::builder()
            .with_no_client_auth()
            .with_single_cert(certs, key)?,
    )))
}

#[cfg(test)]
mod tests {
    use super::{public_base, validate_origins};

    #[test]
    fn external_address_is_a_concrete_http_origin() {
        assert_eq!(
            public_base("http://GATEWAY.example:80").unwrap().as_str(),
            "http://gateway.example/"
        );
        assert!(public_base("https://10.0.0.2:8443/").is_ok());
        for url in [
            "http://*.example/",
            "http://0.0.0.0:8048/",
            "http://[::]:8048/",
            "http://[ff02::1]/",
            "http://gateway.example:0/",
            "http://gateway.example/path",
            "http://gateway.example/?x=1",
            "http://gateway.example/#anchor",
            "http://user@gateway.example/",
            "ftp://gateway.example/",
        ] {
            assert!(public_base(url).is_err(), "{url}");
        }
    }

    #[test]
    fn gateway_authorities_cannot_use_two_schemes() {
        let http = public_base("http://gateway.example:80/").unwrap();
        let https = public_base("https://gateway.example:443/").unwrap();
        let other_port = public_base("https://gateway.example:8443/").unwrap();
        assert!(validate_origins(&[http.clone(), https]).is_err());
        assert!(validate_origins(&[http.clone(), http, other_port]).is_ok());
    }
}
