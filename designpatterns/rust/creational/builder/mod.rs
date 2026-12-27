//! # Builder
//!
//! [`HttpRequest`] has one required field (the URL) and many optional ones.
//! Instead of a constructor with eight parameters, callers chain small,
//! named steps on an [`HttpRequestBuilder`] and finish with
//! [`HttpRequestBuilder::build`], which validates the whole request at once.
//!
//! Rust idiom: builder methods take `self` by value and return `Self`, so a
//! chain moves one builder through every step without cloning, and `build`
//! returns a `Result` instead of panicking on bad input.
//!
//! Author: Animesh Kumar Dubey

use std::fmt;
use std::time::Duration;

/// HTTP request methods supported by the tutorial.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum Method {
    /// Read a resource (the default). Must not carry a body.
    #[default]
    Get,
    /// Create a resource.
    Post,
    /// Replace a resource.
    Put,
    /// Partially update a resource.
    Patch,
    /// Delete a resource.
    Delete,
}

impl Method {
    /// The method name as it appears on the wire, e.g. `"GET"`.
    pub fn as_str(self) -> &'static str {
        match self {
            Method::Get => "GET",
            Method::Post => "POST",
            Method::Put => "PUT",
            Method::Patch => "PATCH",
            Method::Delete => "DELETE",
        }
    }
}

impl fmt::Display for Method {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(self.as_str())
    }
}

/// Why [`HttpRequestBuilder::build`] refused to build a request.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BuildError {
    /// No URL was given; it is the one required field.
    MissingUrl,
    /// The URL does not start with `http://` or `https://`.
    InvalidUrl(String),
    /// A body was set on a method that must not have one (GET).
    BodyNotAllowed(Method),
    /// The timeout was zero, which would make every request fail at once.
    ZeroTimeout,
}

impl fmt::Display for BuildError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            BuildError::MissingUrl => write!(f, "url is required"),
            BuildError::InvalidUrl(url) => {
                write!(f, "url must start with http:// or https://: {url}")
            }
            BuildError::BodyNotAllowed(m) => write!(f, "{m} requests cannot have a body"),
            BuildError::ZeroTimeout => write!(f, "timeout must be greater than zero"),
        }
    }
}

impl std::error::Error for BuildError {}

/// An immutable, validated HTTP request. Only [`HttpRequestBuilder`] can make one,
/// so every `HttpRequest` in the program is known to be valid.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpRequest {
    method: Method,
    url: String,
    headers: Vec<(String, String)>,
    query: Vec<(String, String)>,
    body: Option<String>,
    timeout: Duration,
}

impl HttpRequest {
    /// Default timeout when the builder is not given one.
    pub const DEFAULT_TIMEOUT: Duration = Duration::from_secs(30);

    /// Starts a new builder. Same as [`HttpRequestBuilder::new`].
    pub fn builder() -> HttpRequestBuilder {
        HttpRequestBuilder::new()
    }

    /// The request method.
    pub fn method(&self) -> Method {
        self.method
    }

    /// The URL without the query string.
    pub fn url(&self) -> &str {
        &self.url
    }

    /// Headers in the order they were added.
    pub fn headers(&self) -> &[(String, String)] {
        &self.headers
    }

    /// Value of the first header named `name` (case-insensitive, as in HTTP).
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|(k, _)| k.eq_ignore_ascii_case(name))
            .map(|(_, v)| v.as_str())
    }

    /// Query parameters in the order they were added.
    pub fn query(&self) -> &[(String, String)] {
        &self.query
    }

    /// The body, if any.
    pub fn body(&self) -> Option<&str> {
        self.body.as_deref()
    }

    /// How long the client should wait for a response.
    pub fn timeout(&self) -> Duration {
        self.timeout
    }

    /// The URL with the query string (`?a=1&b=2`), before any `#fragment`.
    /// Values are not percent-encoded; a real client must encode them.
    pub fn full_url(&self) -> String {
        if self.query.is_empty() {
            return self.url.clone();
        }
        let pairs: Vec<String> = self.query.iter().map(|(k, v)| format!("{k}={v}")).collect();
        // A client never sends what follows '#', so the query goes in front of it.
        let hash = self.url.find('#').unwrap_or(self.url.len());
        let (base, fragment) = self.url.split_at(hash);
        let sep = if base.contains('?') { '&' } else { '?' };
        format!("{base}{sep}{}{fragment}", pairs.join("&"))
    }
}

/// Step-by-step builder for [`HttpRequest`].
///
/// ```
/// use designpatterns::creational::builder::{HttpRequest, Method};
/// use std::time::Duration;
///
/// let req = HttpRequest::builder()
///     .method(Method::Post)
///     .url("https://api.example.com/orders")
///     .header("Content-Type", "application/json")
///     .query("dry_run", "true")
///     .body(r#"{"sku":"A1"}"#)
///     .timeout(Duration::from_secs(5))
///     .build()
///     .unwrap();
/// assert_eq!(req.full_url(), "https://api.example.com/orders?dry_run=true");
/// ```
#[derive(Debug, Clone, Default)]
pub struct HttpRequestBuilder {
    method: Method,
    url: Option<String>,
    headers: Vec<(String, String)>,
    query: Vec<(String, String)>,
    body: Option<String>,
    timeout: Option<Duration>,
}

impl HttpRequestBuilder {
    /// An empty builder: method GET, no URL yet, default timeout.
    pub fn new() -> Self {
        Self::default()
    }

    /// Sets the method (default [`Method::Get`]).
    pub fn method(mut self, method: Method) -> Self {
        self.method = method;
        self
    }

    /// Sets the URL (required). Calling it again replaces the earlier URL.
    pub fn url(mut self, url: impl Into<String>) -> Self {
        self.url = Some(url.into());
        self
    }

    /// Adds a header. Repeated names are kept, as HTTP allows.
    pub fn header(mut self, name: impl Into<String>, value: impl Into<String>) -> Self {
        self.headers.push((name.into(), value.into()));
        self
    }

    /// Adds a query parameter.
    pub fn query(mut self, key: impl Into<String>, value: impl Into<String>) -> Self {
        self.query.push((key.into(), value.into()));
        self
    }

    /// Sets the body.
    pub fn body(mut self, body: impl Into<String>) -> Self {
        self.body = Some(body.into());
        self
    }

    /// Sets the timeout (default [`HttpRequest::DEFAULT_TIMEOUT`]).
    pub fn timeout(mut self, timeout: Duration) -> Self {
        self.timeout = Some(timeout);
        self
    }

    /// Validates everything and produces the request.
    ///
    /// Validation happens here, not in each setter, because some rules span
    /// several fields (a body is fine on POST but not on GET) and the setters
    /// may be called in any order.
    ///
    /// # Errors
    /// See [`BuildError`]: missing or non-HTTP URL, a body on GET, a zero timeout.
    pub fn build(self) -> Result<HttpRequest, BuildError> {
        let url = match self.url {
            Some(u) if !u.trim().is_empty() => u,
            _ => return Err(BuildError::MissingUrl),
        };
        if !(url.starts_with("http://") || url.starts_with("https://")) {
            return Err(BuildError::InvalidUrl(url));
        }
        if self.method == Method::Get && self.body.is_some() {
            return Err(BuildError::BodyNotAllowed(self.method));
        }
        let timeout = self.timeout.unwrap_or(HttpRequest::DEFAULT_TIMEOUT);
        if timeout.is_zero() {
            return Err(BuildError::ZeroTimeout);
        }
        Ok(HttpRequest {
            method: self.method,
            url,
            headers: self.headers,
            query: self.query,
            body: self.body,
            timeout,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn minimal_request_uses_defaults() {
        let req = HttpRequest::builder()
            .url("http://localhost/")
            .build()
            .unwrap();
        assert_eq!(req.method(), Method::Get);
        assert_eq!(req.timeout(), HttpRequest::DEFAULT_TIMEOUT);
        assert!(req.headers().is_empty());
        assert_eq!(req.body(), None);
        assert_eq!(req.full_url(), "http://localhost/");
    }

    #[test]
    fn full_request_keeps_every_field() {
        let req = HttpRequest::builder()
            .method(Method::Put)
            .url("https://x.test/items/1")
            .header("Accept", "application/json")
            .header("X-Trace", "abc")
            .query("a", "1")
            .query("b", "2")
            .body("{}")
            .timeout(Duration::from_millis(250))
            .build()
            .unwrap();
        assert_eq!(req.method().as_str(), "PUT");
        assert_eq!(req.header("accept"), Some("application/json"));
        assert_eq!(req.header("missing"), None);
        assert_eq!(req.full_url(), "https://x.test/items/1?a=1&b=2");
        assert_eq!(req.body(), Some("{}"));
        assert_eq!(req.timeout(), Duration::from_millis(250));
    }

    #[test]
    fn missing_url_is_an_error() {
        assert_eq!(HttpRequest::builder().build(), Err(BuildError::MissingUrl));
        assert_eq!(
            HttpRequest::builder().url("   ").build(),
            Err(BuildError::MissingUrl)
        );
    }

    #[test]
    fn query_goes_before_the_fragment() {
        let req = HttpRequest::builder()
            .url("http://a/#top?x")
            .query("y", "2")
            .build()
            .unwrap();
        assert_eq!(req.full_url(), "http://a/?y=2#top?x");
    }

    #[test]
    fn body_on_get_is_an_error() {
        let err = HttpRequest::builder()
            .url("http://a/")
            .body("x")
            .build()
            .unwrap_err();
        assert_eq!(err, BuildError::BodyNotAllowed(Method::Get));
        assert_eq!(err.to_string(), "GET requests cannot have a body");
    }

    #[test]
    fn non_http_url_and_zero_timeout_are_errors() {
        assert!(matches!(
            HttpRequest::builder().url("ftp://a").build(),
            Err(BuildError::InvalidUrl(_))
        ));
        assert_eq!(
            HttpRequest::builder()
                .url("http://a")
                .timeout(Duration::ZERO)
                .build(),
            Err(BuildError::ZeroTimeout)
        );
    }

    #[test]
    fn query_is_appended_with_ampersand_when_url_has_one() {
        let req = HttpRequest::builder()
            .url("http://a/?x=1")
            .query("y", "2")
            .build()
            .unwrap();
        assert_eq!(req.full_url(), "http://a/?x=1&y=2");
    }
}
