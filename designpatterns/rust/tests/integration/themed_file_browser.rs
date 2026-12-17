//! Composite + abstract factory + observer: a file tree shown as widgets of
//! one theme. A `theme.changed` event on the event bus swaps the factory, so
//! no widget of the old theme survives a switch.
//!
//! Author: Animesh Kumar Dubey

use std::cell::RefCell;
use std::collections::BTreeSet;
use std::rc::Rc;

use designpatterns::behavioral::observer::EventBus;
use designpatterns::creational::abstractfactory::{factory_for, WidgetError, WidgetFactory};
use designpatterns::structural::composite::{Directory, File, Node};

/// Renders the text files of a tree as checkboxes plus an "Open" button.
struct FileBrowser {
    root: Rc<dyn Node>,
    factory: &'static dyn WidgetFactory,
    selected: BTreeSet<String>,
    // A bus handler cannot return an error, so the browser keeps the last one.
    last_error: Option<WidgetError>,
}

impl FileBrowser {
    fn on_theme_changed(&mut self, theme: &str) {
        match factory_for(theme) {
            Ok(f) => {
                self.factory = f;
                self.last_error = None;
            }
            // Keep the old factory: a half-switched UI would mix themes.
            Err(e) => self.last_error = Some(e),
        }
    }

    fn render(&self) -> Vec<String> {
        let open = format!(
            "Open ({} files, {} B)",
            self.root.file_count(),
            self.root.size()
        );
        let mut lines = vec![self.factory.create_button(&open).unwrap().render()];
        for path in self.root.find_by_extension("txt") {
            let ticked = self.selected.contains(&path);
            lines.push(
                self.factory
                    .create_checkbox(&path, ticked)
                    .unwrap()
                    .render(),
            );
        }
        lines
    }
}

fn home() -> Rc<dyn Node> {
    let home = Directory::new("home").unwrap();
    let notes = Directory::new("notes").unwrap();
    notes.add(File::new("todo.txt", 12).unwrap()).unwrap();
    notes.add(File::new("ideas.md", 30).unwrap()).unwrap();
    home.add(notes).unwrap();
    home.add(File::new("plan.txt", 8).unwrap()).unwrap();
    home
}

fn browser_on_bus(theme: &str) -> (Rc<RefCell<FileBrowser>>, EventBus) {
    let browser = Rc::new(RefCell::new(FileBrowser {
        root: home(),
        factory: factory_for(theme).unwrap(),
        selected: BTreeSet::new(),
        last_error: None,
    }));
    let mut bus: EventBus = EventBus::new();
    let handle = Rc::clone(&browser);
    bus.subscribe_with("browser", "theme.changed", move |_, theme: &String| {
        handle.borrow_mut().on_theme_changed(theme)
    });
    (browser, bus)
}

#[test]
fn browser_follows_theme_events() {
    let (browser, mut bus) = browser_on_bus("light");
    browser.borrow_mut().selected.insert("home/plan.txt".into());
    assert_eq!(
        browser.borrow().render(),
        [
            "[Light Button: Open (3 files, 50 B)]",
            "[Light Checkbox: _ home/notes/todo.txt]",
            "[Light Checkbox: x home/plan.txt]"
        ]
    );

    assert_eq!(
        bus.publish("theme.changed", &"Dark".to_string()),
        ["browser:Dark"]
    );
    let lines = browser.borrow().render();
    assert!(lines.iter().all(|l| l.starts_with("[Dark ")), "{lines:?}");
    assert_eq!(lines[2], "[Dark Checkbox: x home/plan.txt]");
}

#[test]
fn unknown_theme_event_keeps_the_old_theme() {
    let (browser, mut bus) = browser_on_bus("dark");
    bus.publish("theme.changed", &"neon".to_string());
    assert_eq!(
        browser.borrow().last_error,
        Some(WidgetError::UnknownTheme("neon".into()))
    );
    assert!(browser.borrow().render()[0].starts_with("[Dark Button"));
}
