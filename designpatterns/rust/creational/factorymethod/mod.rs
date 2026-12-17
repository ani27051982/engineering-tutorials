//! # Factory Method
//!
//! Callers ask a [`NotificationFactory`] for "a notifier for channel X" and get
//! back a `Box<dyn Notifier>`. They never name `EmailNotifier` or
//! `SmsNotifier`, so adding a channel does not touch calling code.
//!
//! In Rust the "factory method" is usually a function that returns a trait
//! object (`Box<dyn Trait>`) or an `impl Trait`. Here the factory keeps a
//! registry of constructor functions, so new channels can be plugged in at run
//! time with [`NotificationFactory::register`] (open for extension, closed for
//! modification).
//!
//! Author: Animesh Kumar Dubey

use std::collections::BTreeMap;
use std::fmt;

/// Something that can deliver a message to a recipient.
pub trait Notifier {
    /// The channel name this notifier serves, e.g. `"email"`.
    fn channel(&self) -> &'static str;

    /// Delivers `message` to `to` and returns a human-readable receipt.
    /// The tutorial notifiers do no I/O; they only format the receipt.
    fn send(&self, to: &str, message: &str) -> String;
}

/// Sends e-mail.
#[derive(Debug, Default, Clone, Copy)]
pub struct EmailNotifier;

/// Sends text messages.
#[derive(Debug, Default, Clone, Copy)]
pub struct SmsNotifier;

/// Sends mobile push notifications.
#[derive(Debug, Default, Clone, Copy)]
pub struct PushNotifier;

impl Notifier for EmailNotifier {
    fn channel(&self) -> &'static str {
        "email"
    }

    fn send(&self, to: &str, message: &str) -> String {
        format!("[EMAIL] to={to} message={message}")
    }
}

impl Notifier for SmsNotifier {
    fn channel(&self) -> &'static str {
        "sms"
    }

    fn send(&self, to: &str, message: &str) -> String {
        format!("[SMS] to={to} message={message}")
    }
}

impl Notifier for PushNotifier {
    fn channel(&self) -> &'static str {
        "push"
    }

    fn send(&self, to: &str, message: &str) -> String {
        format!("[PUSH] to={to} message={message}")
    }
}

/// Error returned when the factory does not know a channel.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum FactoryError {
    /// No constructor is registered under this channel name.
    UnknownChannel(String),
}

impl fmt::Display for FactoryError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            FactoryError::UnknownChannel(name) => {
                write!(f, "unknown notification channel: {name:?}")
            }
        }
    }
}

impl std::error::Error for FactoryError {}

/// A constructor stored in the registry. A plain `fn` pointer (not a closure)
/// is enough because notifiers need no captured state.
pub type NotifierConstructor = fn() -> Box<dyn Notifier>;

/// Creates notifiers by channel name.
///
/// ```
/// use designpatterns::creational::factorymethod::NotificationFactory;
/// let factory = NotificationFactory::new();
/// let notifier = factory.create("sms").unwrap();
/// assert_eq!(notifier.send("+15550100", "hi"), "[SMS] to=+15550100 message=hi");
/// assert!(factory.create("pigeon").is_err());
/// ```
pub struct NotificationFactory {
    // BTreeMap keeps `channels()` sorted, which makes output deterministic.
    constructors: BTreeMap<String, NotifierConstructor>,
}

impl fmt::Debug for NotificationFactory {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("NotificationFactory")
            .field("channels", &self.channels())
            .finish()
    }
}

impl Default for NotificationFactory {
    fn default() -> Self {
        Self::new()
    }
}

impl NotificationFactory {
    /// A factory that knows the three built-in channels: email, sms and push.
    pub fn new() -> Self {
        let mut factory = NotificationFactory {
            constructors: BTreeMap::new(),
        };
        factory.register("email", || Box::new(EmailNotifier));
        factory.register("sms", || Box::new(SmsNotifier));
        factory.register("push", || Box::new(PushNotifier));
        factory
    }

    /// Adds (or replaces) the constructor for `channel`. Names are stored in
    /// lower case so that lookups are case-insensitive.
    pub fn register(&mut self, channel: &str, constructor: NotifierConstructor) {
        self.constructors
            .insert(channel.trim().to_ascii_lowercase(), constructor);
    }

    /// The factory method: builds a notifier for `channel`
    /// (case-insensitive, surrounding spaces ignored).
    ///
    /// # Errors
    /// [`FactoryError::UnknownChannel`] if nothing is registered under that name.
    pub fn create(&self, channel: &str) -> Result<Box<dyn Notifier>, FactoryError> {
        let key = channel.trim().to_ascii_lowercase();
        self.constructors
            .get(&key)
            .map(|construct| construct())
            .ok_or_else(|| FactoryError::UnknownChannel(channel.to_string()))
    }

    /// Registered channel names in alphabetical order.
    pub fn channels(&self) -> Vec<String> {
        self.constructors.keys().cloned().collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn creates_each_builtin_channel() {
        let factory = NotificationFactory::new();
        for channel in ["email", "sms", "push"] {
            let notifier = factory.create(channel).expect("built-in channel");
            assert_eq!(notifier.channel(), channel);
        }
    }

    #[test]
    fn each_notifier_formats_its_receipt() {
        let factory = NotificationFactory::new();
        let send = |c: &str| factory.create(c).unwrap().send("bob", "hello");
        assert_eq!(send("email"), "[EMAIL] to=bob message=hello");
        assert_eq!(send("sms"), "[SMS] to=bob message=hello");
        assert_eq!(send("push"), "[PUSH] to=bob message=hello");
    }

    #[test]
    fn lookup_is_case_insensitive_and_trims() {
        let factory = NotificationFactory::new();
        assert_eq!(factory.create("  EMAIL ").unwrap().channel(), "email");
    }

    #[test]
    fn unknown_channel_is_an_error() {
        let factory = NotificationFactory::new();
        let err = factory.create("fax").err().expect("fax is unknown");
        assert_eq!(err, FactoryError::UnknownChannel("fax".into()));
        assert!(err.to_string().contains("fax"));
        assert!(factory.create("").is_err());
    }

    #[test]
    fn new_channels_can_be_registered() {
        #[derive(Debug)]
        struct Slack;
        impl Notifier for Slack {
            fn channel(&self) -> &'static str {
                "slack"
            }
            fn send(&self, to: &str, message: &str) -> String {
                format!("[SLACK] #{to} {message}")
            }
        }
        let mut factory = NotificationFactory::new();
        factory.register("Slack", || Box::new(Slack));
        assert_eq!(factory.channels(), vec!["email", "push", "slack", "sms"]);
        assert_eq!(
            factory.create("slack").unwrap().send("ops", "up"),
            "[SLACK] #ops up"
        );
    }
}
