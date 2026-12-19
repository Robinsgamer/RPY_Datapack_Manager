//! The panel drawn over the title's world screens: worlds | available | selected, plus buttons.
//! Immediate-mode: layout is recomputed from the window size on every draw and click.
use crate::packs::{DataPacks, Selection, WorldPacks};
use crate::platform::{read_level, write_level, FsReader};
use mod_api::DrawContext;
use std::path::PathBuf;

const ROW: f32 = 12.0;
const BG: u32 = 0xE0_10_10_14;
const EDGE: u32 = 0xFF_55_55_60;
const WHITE: u32 = 0xFF_FF_FF_FF;
const GRAY: u32 = 0xFF_A0_A0_A0;
const YELLOW: u32 = 0xFF_FF_FF_55;
const RED: u32 = 0xFF_FF_55_55;
const GREEN: u32 = 0xFF_55_FF_55;
const HILITE: u32 = 0x60_FF_FF_FF;

#[derive(Clone, Copy, PartialEq)]
enum Side {
    Worlds,
    Available,
    Selected,
}

#[derive(Clone, Copy, PartialEq)]
enum Btn {
    Add,
    Remove,
    Up,
    Down,
    Update,
    Clear,
    Refresh,
    Apply,
    Close,
}
const BUTTONS: [(Btn, &str); 9] = [
    (Btn::Add, "Add"),
    (Btn::Remove, "Remove"),
    (Btn::Up, "Up"),
    (Btn::Down, "Down"),
    (Btn::Update, "Update"),
    (Btn::Clear, "Clear"),
    (Btn::Refresh, "Refresh"),
    (Btn::Apply, "Apply"),
    (Btn::Close, "Close"),
];

struct World {
    folder: String,
    level: PathBuf,
}

pub struct Ui {
    root: PathBuf,
    worlds: Vec<World>,
    world: Option<usize>,
    selection: Option<Selection>,
    picked: Option<(Side, String)>,
    scroll: [f32; 3],
    message: (String, u32),
    pub closed: bool,
}

impl Ui {
    pub fn new(root: PathBuf) -> Self {
        let mut ui = Self {
            root,
            worlds: vec![],
            world: None,
            selection: None,
            picked: None,
            scroll: [0.0; 3],
            message: (String::new(), WHITE),
            closed: false,
        };
        ui.rescan_worlds();
        if ui.worlds.is_empty() {
            ui.say("No worlds found in saves/", YELLOW);
        }
        ui
    }

    fn say(&mut self, text: &str, color: u32) {
        self.message = (text.to_string(), color);
    }

    fn library(&self) -> PathBuf {
        self.root.join("Data pack")
    }

    fn rescan_worlds(&mut self) {
        self.worlds.clear();
        if let Ok(rd) = std::fs::read_dir(self.root.join("saves")) {
            for e in rd.flatten() {
                let level = e.path().join("level.dat");
                if level.is_file() {
                    self.worlds.push(World { folder: e.file_name().to_string_lossy().to_string(), level });
                }
            }
        }
        self.worlds.sort_by_key(|w| w.folder.to_lowercase());
    }

    fn open_world(&mut self, index: usize) {
        self.world = Some(index);
        self.picked = None;
        self.scroll = [self.scroll[0], 0.0, 0.0];
        let w = &self.worlds[index];
        let world_dir = w.level.parent().unwrap().to_path_buf();
        let packs = WorldPacks::new(
            world_dir.join("datapacks"),
            self.root.join("config/rpy_datapack_manager/removed").join(&w.folder),
        );
        let result = read_level(&w.level).and_then(|current| {
            let mut sel = Selection::new(packs.clone(), current);
            let scan = Selection::scan(&FsReader, &self.library(), packs.datapacks(), &packs)?;
            sel.load(scan, true);
            Ok(sel)
        });
        match result {
            Ok(sel) => {
                self.selection = Some(sel);
                self.say("Select a pack, then Add or Remove. Changes apply on Apply.", GRAY);
            }
            Err(e) => {
                self.selection = None;
                self.say(&format!("Could not read this world: {e}"), RED);
            }
        }
    }

    fn refresh(&mut self) {
        let (Some(i), Some(sel)) = (self.world, self.selection.as_mut()) else { return };
        let packs = WorldPacks::new(
            self.worlds[i].level.parent().unwrap().join("datapacks"),
            self.root.join("config/rpy_datapack_manager/removed").join(&self.worlds[i].folder),
        );
        match Selection::scan(&FsReader, &self.root.join("Data pack"), packs.datapacks(), &packs) {
            Ok(scan) => {
                sel.load(scan, false);
                self.say("Refreshed.", GRAY);
            }
            Err(e) => self.say(&format!("Refresh failed: {e}"), RED),
        }
    }

    fn apply(&mut self) {
        let (Some(i), Some(sel)) = (self.world, self.selection.as_mut()) else { return };
        let level = self.worlds[i].level.clone();
        let result = sel
            .commit(&FsReader, &|| false)
            .and_then(|new: DataPacks| write_level(&level, &new));
        match result {
            Ok(()) => {
                self.say("Applied. Open the world to load the packs.", GREEN);
                self.open_world(i);
            }
            Err(e) => self.say(&format!("Nothing was applied: {e}"), RED),
        }
    }

    // ---- layout ----

    fn panel(&self, size: [f32; 2]) -> [f32; 4] {
        let (w, h) = (size[0].min(460.0), size[1].min(260.0));
        [((size[0] - w) / 2.0).floor(), ((size[1] - h) / 2.0).floor(), w, h]
    }
    /// The three list boxes and the button row, from the panel rectangle.
    fn columns(&self, p: [f32; 4]) -> [[f32; 4]; 3] {
        let top = p[1] + 24.0;
        let height = p[3] - 24.0 - 56.0;
        let inner = p[2] - 32.0;
        let (a, b) = ((inner * 0.28).floor(), (inner * 0.36).floor());
        let c = inner - a - b;
        [
            [p[0] + 8.0, top, a, height],
            [p[0] + 12.0 + a, top, b, height],
            [p[0] + 16.0 + a + b, top, c, height],
        ]
    }
    fn button_rect(&self, p: [f32; 4], n: usize) -> [f32; 4] {
        let per = (p[2] - 16.0) / BUTTONS.len() as f32;
        [p[0] + 8.0 + per * n as f32, p[1] + p[3] - 24.0, per - 3.0, 18.0]
    }

    fn rows(&self, side: Side) -> Vec<String> {
        match side {
            Side::Worlds => self.worlds.iter().map(|w| w.folder.clone()).collect(),
            Side::Available => self.selection.as_ref().map(|s| s.available()).unwrap_or_default(),
            Side::Selected => self.selection.as_ref().map(|s| {
                let mut v = s.selected.clone();
                v.reverse(); // top row = highest priority
                v
            }).unwrap_or_default(),
        }
    }

    // ---- input ----

    pub fn click(&mut self, at: [f32; 2], size: [f32; 2]) {
        let p = self.panel(size);
        if !inside(p, at) {
            return;
        }
        for (n, (btn, _)) in BUTTONS.iter().enumerate() {
            if inside(self.button_rect(p, n), at) {
                self.press(*btn);
                return;
            }
        }
        for (k, side) in [Side::Worlds, Side::Available, Side::Selected].into_iter().enumerate() {
            let r = self.columns(p)[k];
            if inside(r, at) {
                let index = ((at[1] - r[1] - 2.0 + self.scroll[k]) / ROW).floor();
                if index < 0.0 {
                    return;
                }
                if let Some(name) = self.rows(side).get(index as usize).cloned() {
                    match side {
                        Side::Worlds => self.open_world(index as usize),
                        _ => {
                            self.picked = Some((side, name.clone()));
                            self.explain(&name);
                        }
                    }
                }
                return;
            }
        }
    }

    fn explain(&mut self, name: &str) {
        let Some(sel) = &self.selection else { return };
        let w = sel.warnings(name);
        if let Some(first) = w.first() {
            self.say(&w.join("  |  "), if first.starts_with("Invalid") { RED } else { YELLOW });
        } else if let Some(p) = sel.pack(name) {
            self.say(&p.description.clone(), GRAY);
        }
    }

    fn press(&mut self, btn: Btn) {
        let picked = self.picked.clone();
        let Some(sel) = self.selection.as_mut() else {
            if btn == Btn::Close {
                self.closed = true;
            }
            return;
        };
        match (btn, picked) {
            (Btn::Add, Some((Side::Available, n))) => match sel.add(&n) {
                Ok(()) => self.picked = Some((Side::Selected, n)),
                Err(e) => self.say(&e, YELLOW),
            },
            (Btn::Remove, Some((Side::Selected, n))) => {
                sel.remove(&n);
                self.picked = Some((Side::Available, n));
            }
            (Btn::Up, Some((Side::Selected, n))) => sel.move_by(&n, 1), // list is shown reversed
            (Btn::Down, Some((Side::Selected, n))) => sel.move_by(&n, -1),
            (Btn::Update, Some((Side::Selected, n))) => {
                let on = sel.toggle_update(&n);
                self.say(if on { "This world's copy will be replaced on Apply." } else { "Update off or not available for this pack." }, GRAY);
            }
            (Btn::Clear, _) => sel.clear(),
            (Btn::Refresh, _) => self.refresh(),
            (Btn::Apply, _) => self.apply(),
            (Btn::Close, _) => self.closed = true,
            _ => {}
        }
    }

    pub fn scroll(&mut self, at: [f32; 2], dy: f32, size: [f32; 2]) {
        let p = self.panel(size);
        for (k, side) in [Side::Worlds, Side::Available, Side::Selected].into_iter().enumerate() {
            let r = self.columns(p)[k];
            if inside(r, at) {
                let max = (self.rows(side).len() as f32 * ROW - r[3] + 4.0).max(0.0);
                self.scroll[k] = (self.scroll[k] - dy * ROW * 2.0).clamp(0.0, max);
            }
        }
    }

    pub fn key(&mut self, key: &str) {
        if key == "key.keyboard.escape" {
            self.closed = true;
        }
    }

    // ---- drawing ----

    pub fn draw(&mut self, d: &mut dyn DrawContext, mouse: [f32; 2]) {
        let size = d.size();
        d.fill([0.0, 0.0, size[0], size[1]], 0x90_00_00_00);
        let p = self.panel(size);
        d.fill(p, EDGE);
        d.fill([p[0] + 1.0, p[1] + 1.0, p[2] - 2.0, p[3] - 2.0], BG);
        d.text("RPY Datapack Manager", [p[0] + 8.0, p[1] + 6.0], WHITE, true);
        let titles = ["Worlds", "Available", "Selected (top = first)"];
        for (k, side) in [Side::Worlds, Side::Available, Side::Selected].into_iter().enumerate() {
            let r = self.columns(p)[k];
            d.text(titles[k], [r[0], r[1] - 10.0], GRAY, false);
            d.fill([r[0] - 1.0, r[1] - 1.0, r[2] + 2.0, r[3] + 2.0], EDGE);
            d.fill(r, 0xFF_00_00_00);
            for (i, name) in self.rows(side).iter().enumerate() {
                let y = r[1] + 2.0 + i as f32 * ROW - self.scroll[k];
                if y - 1.0 < r[1] || y - 1.0 + ROW > r[1] + r[3] {
                    continue; // only rows that fit fully inside the box
                }
                let chosen = match side {
                    Side::Worlds => self.world == Some(i),
                    _ => self.picked == Some((side, name.clone())),
                };
                if chosen {
                    d.fill([r[0], y - 1.0, r[2], ROW], HILITE);
                }
                let color = match (side, &self.selection) {
                    (Side::Worlds, _) => WHITE,
                    (_, Some(sel)) => match sel.warnings(name).first() {
                        Some(w) if w.starts_with("Invalid") => RED,
                        Some(_) => YELLOW,
                        None => WHITE,
                    },
                    _ => WHITE,
                };
                d.text(name, [r[0] + 3.0, y], color, false);
            }
        }
        for (n, (btn, label)) in BUTTONS.iter().enumerate() {
            let r = self.button_rect(p, n);
            let on = self.enabled(*btn);
            let hot = on && inside(r, mouse);
            d.fill(r, if hot { 0xFF_6C_6C_9C } else if on { 0xFF_3C_3C_4C } else { 0xFF_22_22_26 });
            d.text(label, [r[0] + 3.0, r[1] + 5.0], if on { WHITE } else { GRAY }, false);
        }
        d.text(&self.message.0, [p[0] + 8.0, p[1] + p[3] - 40.0], self.message.1, false);
    }

    fn enabled(&self, b: Btn) -> bool {
        let sel = self.selection.is_some();
        match b {
            Btn::Close => true,
            Btn::Add => matches!(self.picked, Some((Side::Available, _))),
            Btn::Remove | Btn::Up | Btn::Down | Btn::Update => matches!(self.picked, Some((Side::Selected, _))),
            Btn::Clear | Btn::Refresh | Btn::Apply => sel,
        }
    }
}

pub fn inside(r: [f32; 4], p: [f32; 2]) -> bool {
    p[0] >= r[0] && p[0] < r[0] + r[2] && p[1] >= r[1] && p[1] < r[1] + r[3]
}

/// The "Data Packs (RPY)" button on the world screens: lower left, like the Fabric mod's.
pub fn open_button(size: [f32; 2]) -> [f32; 4] {
    [8.0, size[1] - 28.0, 110.0, 20.0]
}

pub fn draw_open_button(d: &mut dyn DrawContext, size: [f32; 2], mouse: [f32; 2]) {
    let r = open_button(size);
    d.fill([r[0] - 1.0, r[1] - 1.0, r[2] + 2.0, r[3] + 2.0], EDGE);
    d.fill(r, if inside(r, mouse) { 0xFF_6C_6C_9C } else { 0xFF_3C_3C_4C });
    d.text("Data Packs (RPY)", [r[0] + 8.0, r[1] + 6.0], WHITE, true);
}
