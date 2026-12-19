//! RPY Datapack Manager for Horizon (Minecraft 26.3): one shared data pack library, an
//! independent selection for every single-player world.
//!
//! UNVERIFIED DRAFT of the hook glue: `packs/` is unit-tested (std only); this file and
//! `platform.rs` have not been compiled against the Horizon SDK. Hook and event names follow
//! `docs/modding/src/how-to/client/screens.md` and `widget_screen.rs` in horizon-rust/horizon.
mod packs;
mod platform;
mod ui;

use mod_api::{
    ClientHost, Flow, Hooks, Registrar, RegistrationContext, ScreenCharTypedPreEvent,
    ScreenKeyPressedPreEvent, ScreenMouseButtonPressedPreEvent, ScreenMouseScrolledPreEvent,
    ScreenRenderPostEvent, ScreenWidget, ScreenWidgetClickEvent, ScreenWidgetsEvent, Text,
};
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};

/// Title screens that get the "Data Packs (RPY)" button.
const SCREENS: [&str; 2] = ["world_select", "world_edit"];
const BUTTON: &str = "rpy_open";

#[derive(Default)]
pub struct RpyMod {
    instance: OnceLock<PathBuf>,
    ui: Mutex<Option<ui::Ui>>,
}

fn to_path(dir: &mod_api::InstanceDirectory) -> PathBuf {
    match dir {
        #[cfg(unix)]
        mod_api::InstanceDirectory::Unix(bytes) => {
            use std::os::unix::ffi::OsStringExt;
            PathBuf::from(std::ffi::OsString::from_vec(bytes.clone()))
        }
        #[cfg(windows)]
        mod_api::InstanceDirectory::Windows(wide) => {
            use std::os::windows::ffi::OsStringExt;
            PathBuf::from(std::ffi::OsString::from_wide(wide))
        }
        _ => PathBuf::new(),
    }
}

impl RpyMod {
    /// Runs `f` on the open panel; `Flow::Cancel` while it is open so the screen below ignores input.
    fn modal(&self, f: impl FnOnce(&mut ui::Ui)) -> Flow {
        let mut guard = self.ui.lock().unwrap();
        match guard.as_mut() {
            Some(panel) => {
                f(panel);
                if panel.closed {
                    *guard = None;
                }
                Flow::Cancel
            }
            None => Flow::Continue,
        }
    }
}

#[mod_api::horizon_mod]
impl Hooks for RpyMod {
    fn register(&self, _: &mut dyn Registrar, cx: &RegistrationContext) {
        if let Ok(dir) = cx.instance_dir() {
            let _ = self.instance.set(to_path(dir));
        }
    }

    fn screen_widgets(&self, _: &dyn ClientHost, event: &mut ScreenWidgetsEvent<'_>) {
        if SCREENS.contains(&event.screen.id) {
            let [_, _, w, h] = event.screen.rect;
            let _ = w;
            event.widgets.push(ScreenWidget::button(
                BUTTON,
                Text::literal("Data Packs (RPY)"),
                [8.0, h - 28.0, 110.0, 20.0],
            ));
        }
    }

    fn screen_widget_click(&self, _: &dyn ClientHost, event: &mut ScreenWidgetClickEvent<'_>) -> Option<bool> {
        if event.id != BUTTON {
            return None;
        }
        if let Some(root) = self.instance.get() {
            *self.ui.lock().unwrap() = Some(ui::Ui::new(root.clone()));
        }
        Some(true)
    }

    fn screen_render_post(&self, _: &dyn ClientHost, event: &mut ScreenRenderPostEvent<'_>) {
        if !SCREENS.contains(&event.screen.id) {
            return;
        }
        let mouse = event.screen.mouse;
        if let Some(panel) = self.ui.lock().unwrap().as_mut() {
            panel.draw(&mut *event.draw, mouse);
        }
    }

    fn screen_mouse_button_pressed_pre(&self, _: &dyn ClientHost, event: &mut ScreenMouseButtonPressedPreEvent<'_>) -> Flow {
        let (at, size) = (event.screen.mouse, event.screen.rect);
        self.modal(|p| p.click(at, [size[2], size[3]]))
    }

    fn screen_mouse_scrolled_pre(&self, _: &dyn ClientHost, event: &mut ScreenMouseScrolledPreEvent<'_>) -> Flow {
        let (at, dy, size) = (event.screen.mouse, event.scroll[1], event.screen.rect);
        self.modal(|p| p.scroll(at, dy, [size[2], size[3]]))
    }

    fn screen_key_pressed_pre(&self, _: &dyn ClientHost, event: &mut ScreenKeyPressedPreEvent<'_>) -> Flow {
        let key = event.key;
        self.modal(|p| p.key(key))
    }

    fn screen_char_typed_pre(&self, _: &dyn ClientHost, _: &mut ScreenCharTypedPreEvent<'_>) -> Flow {
        self.modal(|_| {})
    }
}
