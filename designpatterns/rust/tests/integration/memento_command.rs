//! The Command lesson's `History<R>` driving snapshot-based commands on the
//! Memento lesson's `Editor`.
//!
//! Each command saves a memento before it runs, and its undo restores that
//! memento, so no edit needs a hand-written inverse; redo simply runs the
//! command again. `History<R>` from the command module is reused unchanged
//! with `R = Editor`.
//!
//! Author: Animesh Kumar Dubey

use designpatterns::behavioral::command::{Command, CommandError, History};
use designpatterns::behavioral::memento::{Editor, Snapshot};

type Edit = Box<dyn Fn(&mut Editor) -> Result<(), CommandError>>;

struct SnapshotCommand {
    label: String,
    apply: Edit,
    before: Option<Snapshot>,
}

impl Command<Editor> for SnapshotCommand {
    fn execute(&mut self, editor: &mut Editor) -> Result<(), CommandError> {
        let before = editor.save();
        (self.apply)(editor)?;
        // Only keep the memento once the edit really happened.
        self.before = Some(before);
        Ok(())
    }

    fn undo(&mut self, editor: &mut Editor) {
        if let Some(snapshot) = &self.before {
            editor
                .restore(snapshot)
                .expect("the snapshot came from this editor");
        }
    }

    fn label(&self) -> String {
        self.label.clone()
    }
}

fn command(
    label: &str,
    apply: impl Fn(&mut Editor) -> Result<(), CommandError> + 'static,
) -> Box<dyn Command<Editor>> {
    Box::new(SnapshotCommand {
        label: label.to_string(),
        apply: Box::new(apply),
        before: None,
    })
}

fn type_cmd(s: &'static str) -> Box<dyn Command<Editor>> {
    command(&format!("type({s:?})"), move |e| {
        e.type_text(s);
        Ok(())
    })
}

fn move_cmd(pos: usize) -> Box<dyn Command<Editor>> {
    command(&format!("move({pos})"), move |e| {
        e.move_to(pos).map_err(|err| CommandError(err.to_string()))
    })
}

fn backspace_cmd(n: usize) -> Box<dyn Command<Editor>> {
    command(&format!("backspace({n})"), move |e| {
        e.backspace(n);
        Ok(())
    })
}

fn state(e: &Editor) -> (&str, usize) {
    (e.text(), e.cursor())
}

#[test]
fn command_history_undoes_and_redoes_through_snapshots() {
    let mut e = Editor::new();
    let mut h = History::new();
    h.execute(&mut e, type_cmd("world")).unwrap();
    h.execute(&mut e, move_cmd(0)).unwrap();
    h.execute(&mut e, type_cmd("hello ")).unwrap();
    assert_eq!(state(&e), ("hello world", 6));
    h.undo(&mut e);
    assert_eq!(state(&e), ("world", 0));
    h.undo(&mut e);
    assert_eq!(state(&e), ("world", 5));
    assert!(h.redo(&mut e).unwrap());
    assert!(h.redo(&mut e).unwrap());
    assert_eq!(state(&e), ("hello world", 6));
    assert!(!h.redo(&mut e).unwrap());
}

#[test]
fn failed_command_is_not_recorded_and_editor_is_unchanged() {
    let mut e = Editor::new();
    let mut h = History::new();
    h.execute(&mut e, type_cmd("abc")).unwrap();
    assert!(h.execute(&mut e, move_cmd(99)).is_err());
    assert_eq!(state(&e), ("abc", 3));
    h.undo(&mut e);
    assert_eq!(state(&e), ("", 0));
    assert!(
        !h.can_undo(),
        "the failed command must not be on the undo stack"
    );
}

#[test]
fn backspace_past_the_start_is_undone_exactly() {
    let mut e = Editor::new();
    let mut h = History::new();
    h.execute(&mut e, type_cmd("abc")).unwrap();
    h.execute(&mut e, move_cmd(2)).unwrap();
    h.execute(&mut e, backspace_cmd(10)).unwrap();
    assert_eq!(state(&e), ("c", 0));
    h.undo(&mut e);
    assert_eq!(state(&e), ("abc", 2));
}
