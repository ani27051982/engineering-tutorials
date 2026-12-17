//! # Decorator
//!
//! A coffee order is a base drink wrapped in any number of add-ons. Each
//! add-on *is* a [`Beverage`] and *holds* a `Box<dyn Beverage>`, adding its own
//! price and name to whatever it wraps. Add-ons stack in any order and any
//! number of times (double whip is just two `Whip` layers).
//!
//! The menu matches `designpatterns/fixtures/regression/decorator.json`:
//! espresso 200, house blend 150, milk 50, sugar 20, whip 70 (cents).
//!
//! Author: Animesh Kumar Dubey

use std::fmt;

/// Price of an espresso, in cents.
pub const ESPRESSO_CENTS: u32 = 200;
/// Price of a house blend, in cents.
pub const HOUSE_BLEND_CENTS: u32 = 150;
/// Price of milk, in cents.
pub const MILK_CENTS: u32 = 50;
/// Price of sugar, in cents.
pub const SUGAR_CENTS: u32 = 20;
/// Price of whipped cream, in cents.
pub const WHIP_CENTS: u32 = 70;

/// Anything that can be sold as a drink: a base or a decorated base.
pub trait Beverage {
    /// Total price in cents, including every wrapped layer.
    fn cost_cents(&self) -> u32;
    /// Names of every layer, base first, joined with `", "`.
    fn description(&self) -> String;
}

/// A shot of espresso (base drink).
#[derive(Debug, Default, Clone, Copy)]
pub struct Espresso;

/// The house filter coffee (base drink).
#[derive(Debug, Default, Clone, Copy)]
pub struct HouseBlend;

impl Beverage for Espresso {
    fn cost_cents(&self) -> u32 {
        ESPRESSO_CENTS
    }
    fn description(&self) -> String {
        "Espresso".to_string()
    }
}

impl Beverage for HouseBlend {
    fn cost_cents(&self) -> u32 {
        HOUSE_BLEND_CENTS
    }
    fn description(&self) -> String {
        "House Blend".to_string()
    }
}

/// Generates one decorator struct. All three add-ons have the same shape
/// (wrap, add a price, append a name), so a macro keeps them identical
/// instead of three copies that could drift apart.
macro_rules! addon {
    ($(#[$doc:meta])* $name:ident, $label:expr, $cents:expr) => {
        $(#[$doc])*
        pub struct $name {
            inner: Box<dyn Beverage>,
        }

        impl $name {
            /// Wraps `inner`, adding this add-on on top.
            pub fn new(inner: Box<dyn Beverage>) -> Self {
                $name { inner }
            }
        }

        impl Beverage for $name {
            fn cost_cents(&self) -> u32 {
                self.inner.cost_cents() + $cents
            }
            fn description(&self) -> String {
                format!("{}, {}", self.inner.description(), $label)
            }
        }

        impl fmt::Debug for $name {
            fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
                write!(f, "{}({})", stringify!($name), self.inner.description())
            }
        }
    };
}

addon!(
    /// Adds steamed milk (+50 cents).
    Milk,
    "Milk",
    MILK_CENTS
);
addon!(
    /// Adds sugar (+20 cents).
    Sugar,
    "Sugar",
    SUGAR_CENTS
);
addon!(
    /// Adds whipped cream (+70 cents).
    Whip,
    "Whip",
    WHIP_CENTS
);

/// A menu name that [`order`] does not recognise.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum MenuError {
    /// Not a base drink on the menu.
    UnknownBase(String),
    /// Not an add-on on the menu.
    UnknownAddon(String),
}

impl fmt::Display for MenuError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            MenuError::UnknownBase(b) => write!(f, "unknown base drink: {b}"),
            MenuError::UnknownAddon(a) => write!(f, "unknown add-on: {a}"),
        }
    }
}

impl std::error::Error for MenuError {}

/// Builds a decorated drink from menu keys (the keys used in the fixture:
/// `espresso`, `house_blend`, `milk`, `sugar`, `whip`). Add-ons are applied
/// in the given order, so the description lists them in that order.
///
/// ```
/// use designpatterns::structural::decorator::order;
/// let drink = order("house_blend", &["milk", "sugar", "whip"]).unwrap();
/// assert_eq!(drink.cost_cents(), 290);
/// assert_eq!(drink.description(), "House Blend, Milk, Sugar, Whip");
/// ```
///
/// # Errors
/// [`MenuError`] if any key is not on the menu.
pub fn order(base: &str, addons: &[&str]) -> Result<Box<dyn Beverage>, MenuError> {
    let mut drink: Box<dyn Beverage> = match base {
        "espresso" => Box::new(Espresso),
        "house_blend" => Box::new(HouseBlend),
        other => return Err(MenuError::UnknownBase(other.to_string())),
    };
    for &addon in addons {
        // Each step moves the current drink *inside* a new layer.
        drink = match addon {
            "milk" => Box::new(Milk::new(drink)),
            "sugar" => Box::new(Sugar::new(drink)),
            "whip" => Box::new(Whip::new(drink)),
            other => return Err(MenuError::UnknownAddon(other.to_string())),
        };
    }
    Ok(drink)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn plain_bases() {
        assert_eq!(Espresso.cost_cents(), 200);
        assert_eq!(HouseBlend.description(), "House Blend");
    }

    #[test]
    fn decorators_wrap_by_hand() {
        let drink = Whip::new(Box::new(Milk::new(Box::new(Espresso))));
        assert_eq!(drink.cost_cents(), 200 + 50 + 70);
        assert_eq!(drink.description(), "Espresso, Milk, Whip");
    }

    #[test]
    fn same_addon_can_repeat() {
        let drink = order("espresso", &["whip", "whip"]).unwrap();
        assert_eq!(drink.cost_cents(), 340);
        assert_eq!(drink.description(), "Espresso, Whip, Whip");
    }

    #[test]
    fn order_of_addons_changes_description_not_price() {
        let a = order("house_blend", &["sugar", "milk"]).unwrap();
        let b = order("house_blend", &["milk", "sugar"]).unwrap();
        assert_eq!(a.cost_cents(), b.cost_cents());
        assert_eq!(a.description(), "House Blend, Sugar, Milk");
    }

    #[test]
    fn unknown_menu_items_are_errors() {
        assert_eq!(
            order("latte", &[]).err(),
            Some(MenuError::UnknownBase("latte".into()))
        );
        assert_eq!(
            order("espresso", &["milk", "caramel"]).err(),
            Some(MenuError::UnknownAddon("caramel".into()))
        );
    }

    #[test]
    fn debug_shows_the_wrapped_drink() {
        let drink = Milk::new(Box::new(Espresso));
        assert_eq!(format!("{drink:?}"), "Milk(Espresso)");
    }
}
