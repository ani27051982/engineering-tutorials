//! # Abstract Factory
//!
//! A UI widget kit with two themes. A [`WidgetFactory`] creates a whole
//! *family* of matching products, a [`Button`] and a [`Checkbox`]:
//! [`LightThemeFactory`] makes only light widgets and [`DarkThemeFactory`]
//! only dark ones. The client, [`LoginDialog`], receives one factory and
//! builds every widget through it, so it can never put a light button next to
//! a dark checkbox.
//!
//! Renderings are plain text and match
//! `designpatterns/fixtures/regression/abstractfactory.json`:
//! `[Light Button: OK]`, `[Dark Checkbox: x Remember me]` (`x` ticked, `_` not).
//!
//! ```
//! use designpatterns::creational::abstractfactory::{factory_for, LoginDialog};
//! let dialog = LoginDialog::new(factory_for("  Dark ").unwrap()).unwrap();
//! assert_eq!(
//!     dialog.render(),
//!     ["[Dark Checkbox: _ Remember me]", "[Dark Button: Log in]", "[Dark Button: Cancel]"]
//! );
//! ```
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Why a factory lookup or a widget creation failed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum WidgetError {
    /// [`factory_for`] got a name that is not a known theme (or is blank).
    UnknownTheme(String),
    /// A widget label was empty or only whitespace.
    BlankLabel,
}

impl fmt::Display for WidgetError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            WidgetError::UnknownTheme(name) => {
                write!(f, "unknown theme {name:?}; known: {}", themes().join(", "))
            }
            WidgetError::BlankLabel => write!(f, "a widget label must not be blank"),
        }
    }
}

impl std::error::Error for WidgetError {}

/// Abstract product A.
pub trait Button {
    /// `"light"` or `"dark"`.
    fn theme(&self) -> &'static str;
    /// The label exactly as given.
    fn label(&self) -> &str;
    /// For example `[Light Button: OK]`.
    fn render(&self) -> String;
}

/// Abstract product B.
pub trait Checkbox {
    /// `"light"` or `"dark"`.
    fn theme(&self) -> &'static str;
    /// The label exactly as given.
    fn label(&self) -> &str;
    /// Whether the box is ticked.
    fn is_checked(&self) -> bool;
    /// Flips the ticked state.
    fn toggle(&mut self);
    /// For example `[Dark Checkbox: x Remember me]`.
    fn render(&self) -> String;
}

/// The abstract factory: one creation method per product. Every product a
/// factory returns belongs to the factory's theme.
pub trait WidgetFactory {
    /// The theme of every product this factory makes.
    fn theme(&self) -> &'static str;
    /// A button of this theme.
    ///
    /// # Errors
    /// [`WidgetError::BlankLabel`] for an empty or whitespace-only label.
    fn create_button(&self, label: &str) -> Result<Box<dyn Button>, WidgetError>;
    /// A checkbox of this theme.
    ///
    /// # Errors
    /// [`WidgetError::BlankLabel`] for an empty or whitespace-only label.
    fn create_checkbox(&self, label: &str, checked: bool)
        -> Result<Box<dyn Checkbox>, WidgetError>;
}

/// Labels are kept verbatim (what the caller passed is what the user sees);
/// only one that would render as nothing is refused.
fn check_label(label: &str) -> Result<String, WidgetError> {
    if label.trim().is_empty() {
        Err(WidgetError::BlankLabel)
    } else {
        Ok(label.to_string())
    }
}

/// Generates one concrete family: its button, its checkbox and its factory.
/// The families differ only in their theme, so a macro keeps them identical
/// instead of two hand-written copies that could drift apart.
macro_rules! family {
    ($factory:ident, $button:ident, $checkbox:ident, $theme:literal, $title:literal) => {
        #[doc = concat!("The ", $theme, " theme's button.")]
        #[derive(Debug, Clone, PartialEq, Eq)]
        pub struct $button {
            label: String,
        }

        impl Button for $button {
            fn theme(&self) -> &'static str {
                $theme
            }
            fn label(&self) -> &str {
                &self.label
            }
            fn render(&self) -> String {
                format!("[{} Button: {}]", $title, self.label)
            }
        }

        #[doc = concat!("The ", $theme, " theme's checkbox.")]
        #[derive(Debug, Clone, PartialEq, Eq)]
        pub struct $checkbox {
            label: String,
            checked: bool,
        }

        impl Checkbox for $checkbox {
            fn theme(&self) -> &'static str {
                $theme
            }
            fn label(&self) -> &str {
                &self.label
            }
            fn is_checked(&self) -> bool {
                self.checked
            }
            fn toggle(&mut self) {
                self.checked = !self.checked;
            }
            fn render(&self) -> String {
                let mark = if self.checked { "x" } else { "_" };
                format!("[{} Checkbox: {} {}]", $title, mark, self.label)
            }
        }

        #[doc = concat!("Makes only ", $theme, " widgets.")]
        #[derive(Debug, Default, Clone, Copy, PartialEq, Eq)]
        pub struct $factory;

        impl WidgetFactory for $factory {
            fn theme(&self) -> &'static str {
                $theme
            }
            fn create_button(&self, label: &str) -> Result<Box<dyn Button>, WidgetError> {
                Ok(Box::new($button {
                    label: check_label(label)?,
                }))
            }
            fn create_checkbox(
                &self,
                label: &str,
                checked: bool,
            ) -> Result<Box<dyn Checkbox>, WidgetError> {
                Ok(Box::new($checkbox {
                    label: check_label(label)?,
                    checked,
                }))
            }
        }
    };
}

family!(
    LightThemeFactory,
    LightButton,
    LightCheckbox,
    "light",
    "Light"
);
family!(DarkThemeFactory, DarkButton, DarkCheckbox, "dark", "Dark");

// The factories hold no state, so one shared instance of each is enough.
static LIGHT: LightThemeFactory = LightThemeFactory;
static DARK: DarkThemeFactory = DarkThemeFactory;

/// The known theme names, sorted: `["dark", "light"]`.
pub fn themes() -> Vec<&'static str> {
    vec!["dark", "light"]
}

/// The factory for a theme name, trimmed and compared case-insensitively
/// (`"  Dark "` works). This is the one place where a configuration string
/// becomes a concrete family.
///
/// # Errors
/// [`WidgetError::UnknownTheme`] for an unknown or blank name. Falling back to
/// a default would hide configuration typos.
pub fn factory_for(theme: &str) -> Result<&'static dyn WidgetFactory, WidgetError> {
    match theme.trim().to_lowercase().as_str() {
        "light" => Ok(&LIGHT),
        "dark" => Ok(&DARK),
        _ => Err(WidgetError::UnknownTheme(theme.to_string())),
    }
}

/// The client. It knows only the traits, never a concrete widget type, so
/// all of its widgets share one theme.
pub struct LoginDialog {
    theme: &'static str,
    remember: Box<dyn Checkbox>,
    log_in: Box<dyn Button>,
    cancel: Box<dyn Button>,
}

impl fmt::Debug for LoginDialog {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.debug_struct("LoginDialog")
            .field("theme", &self.theme)
            .field("lines", &self.render())
            .finish()
    }
}

impl LoginDialog {
    /// Builds the dialog's widgets through `factory`.
    ///
    /// # Errors
    /// Whatever the factory returns for the dialog's fixed labels (the two
    /// built-in factories never fail for them).
    pub fn new(factory: &dyn WidgetFactory) -> Result<Self, WidgetError> {
        Ok(LoginDialog {
            theme: factory.theme(),
            remember: factory.create_checkbox("Remember me", false)?,
            log_in: factory.create_button("Log in")?,
            cancel: factory.create_button("Cancel")?,
        })
    }

    /// The theme of the factory the dialog was built with.
    pub fn theme(&self) -> &'static str {
        self.theme
    }

    /// Flips the "Remember me" checkbox.
    pub fn toggle_remember(&mut self) {
        self.remember.toggle();
    }

    /// The checkbox, the "Log in" button and the "Cancel" button, in order.
    pub fn render(&self) -> Vec<String> {
        vec![
            self.remember.render(),
            self.log_in.render(),
            self.cancel.render(),
        ]
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_factory_makes_one_family() {
        for theme in themes() {
            let f = factory_for(theme).unwrap();
            let b = f.create_button("OK").unwrap();
            let c = f.create_checkbox("Remember me", true).unwrap();
            assert_eq!((f.theme(), b.theme(), c.theme()), (theme, theme, theme));
        }
    }

    #[test]
    fn rendering_and_toggle() {
        let b = LightThemeFactory.create_button("OK").unwrap();
        assert_eq!(b.render(), "[Light Button: OK]");
        let mut c = DarkThemeFactory
            .create_checkbox("Remember me", true)
            .unwrap();
        assert_eq!(c.render(), "[Dark Checkbox: x Remember me]");
        c.toggle();
        assert!(!c.is_checked());
        assert_eq!(c.render(), "[Dark Checkbox: _ Remember me]");
    }

    #[test]
    fn labels_are_verbatim_but_not_blank() {
        let b = DarkThemeFactory.create_button(" Go ").unwrap();
        assert_eq!(b.label(), " Go ");
        assert_eq!(b.render(), "[Dark Button:  Go ]");
        for label in ["", "   ", "\t"] {
            assert_eq!(
                LightThemeFactory.create_button(label).err(),
                Some(WidgetError::BlankLabel)
            );
            assert!(DarkThemeFactory.create_checkbox(label, false).is_err());
        }
    }

    #[test]
    fn factory_for_trims_and_ignores_case() {
        for name in ["Dark", "  dark ", "DARK"] {
            assert_eq!(factory_for(name).unwrap().theme(), "dark");
        }
        assert_eq!(factory_for("Light").unwrap().theme(), "light");
    }

    #[test]
    fn unknown_or_blank_theme_is_an_error() {
        for name in ["blue", "", "   ", "lightdark"] {
            assert_eq!(
                factory_for(name).err(),
                Some(WidgetError::UnknownTheme(name.to_string()))
            );
        }
        let message = factory_for("neon").err().unwrap().to_string();
        assert!(message.contains("dark, light"), "{message}");
    }

    #[test]
    fn themes_are_sorted() {
        assert_eq!(themes(), ["dark", "light"]);
    }

    #[test]
    fn login_dialog_uses_one_family() {
        let mut d = LoginDialog::new(&LightThemeFactory).unwrap();
        assert_eq!(d.theme(), "light");
        assert_eq!(
            d.render(),
            [
                "[Light Checkbox: _ Remember me]",
                "[Light Button: Log in]",
                "[Light Button: Cancel]"
            ]
        );
        d.toggle_remember();
        assert_eq!(d.render()[0], "[Light Checkbox: x Remember me]");
    }

    /// A factory that rejects every button, to show that the dialog passes a
    /// factory's error on instead of hiding it.
    struct Rejecting;
    impl WidgetFactory for Rejecting {
        fn theme(&self) -> &'static str {
            "light"
        }
        fn create_button(&self, _: &str) -> Result<Box<dyn Button>, WidgetError> {
            Err(WidgetError::BlankLabel)
        }
        fn create_checkbox(&self, l: &str, c: bool) -> Result<Box<dyn Checkbox>, WidgetError> {
            LightThemeFactory.create_checkbox(l, c)
        }
    }

    #[test]
    fn login_dialog_passes_factory_errors_on() {
        assert_eq!(
            LoginDialog::new(&Rejecting).err(),
            Some(WidgetError::BlankLabel)
        );
    }
}
