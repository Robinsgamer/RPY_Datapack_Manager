use super::pack::{PackInfo, PackReader};
use super::world_packs::WorldPacks;
use std::collections::{BTreeMap, HashSet};
use std::io;
use std::path::Path;

pub const PREFIX: &str = "file/";

/// The `DataPacks` lists of a world's `level.dat`: enabled (priority order) and disabled ids.
#[derive(Clone, Debug, Default, PartialEq, Eq)]
pub struct DataPacks {
    pub enabled: Vec<String>,
    pub disabled: Vec<String>,
}

pub struct Scan {
    pub library: Vec<PackInfo>,
    pub installed: Vec<PackInfo>,
    pub managed: BTreeMap<String, String>,
}

/// The selection being edited for one world. Nothing touches the disk until [`Selection::commit`].
pub struct Selection {
    world: WorldPacks,
    enabled_ids: Vec<String>,
    disabled_ids: Vec<String>,
    /// Shared library, in scan order.
    pub library: Vec<PackInfo>,
    /// This world's own `datapacks/` folder, in scan order.
    pub installed: Vec<PackInfo>,
    managed: BTreeMap<String, String>,
    /// Selected file names, lowest priority first.
    pub selected: Vec<String>,
    updates: Vec<String>,
}

impl Selection {
    pub fn new(world: WorldPacks, current: DataPacks) -> Self {
        Self {
            world,
            enabled_ids: current.enabled,
            disabled_ids: current.disabled,
            library: vec![],
            installed: vec![],
            managed: BTreeMap::new(),
            selected: vec![],
            updates: vec![],
        }
    }

    pub fn scan(
        reader: &dyn PackReader,
        library_dir: &Path,
        datapacks: &Path,
        world: &WorldPacks,
    ) -> io::Result<Scan> {
        Ok(Scan {
            library: reader.scan(library_dir)?,
            installed: reader.scan(datapacks)?,
            managed: world.manifest()?,
        })
    }

    /// Replaces the scanned lists. `first` also loads the world's current selection.
    pub fn load(&mut self, scan: Scan, first: bool) {
        self.library = scan.library;
        self.installed = scan.installed;
        self.managed = scan.managed;
        if first {
            for id in &self.enabled_ids {
                if let Some(name) = id.strip_prefix(PREFIX) {
                    if self.installed.iter().any(|p| p.file_name == name) {
                        self.selected.push(name.to_string());
                    }
                }
            }
            // Minecraft enables a new file in datapacks on the next load unless it is listed as disabled.
            let names: Vec<String> = self.installed.iter().map(|p| p.file_name.clone()).collect();
            for name in names {
                if !self.selected.contains(&name)
                    && !self.disabled_ids.contains(&format!("{PREFIX}{name}"))
                {
                    self.selected.push(name);
                }
            }
        }
        let keep: Vec<String> = self.selected.iter().filter(|n| self.pack(n).is_some()).cloned().collect();
        self.selected = keep;
        let selected = &self.selected;
        self.updates.retain(|n| selected.contains(n));
    }

    fn installed_pack(&self, name: &str) -> Option<&PackInfo> {
        self.installed.iter().find(|p| p.file_name == name)
    }
    fn library_pack(&self, name: &str) -> Option<&PackInfo> {
        self.library.iter().find(|p| p.file_name == name)
    }

    /// The pack shown for a name: this world's copy if it has one, else the shared one.
    pub fn pack(&self, name: &str) -> Option<&PackInfo> {
        self.installed_pack(name).or_else(|| self.library_pack(name))
    }

    fn all_names(&self) -> Vec<String> {
        let mut names: Vec<String> = self.library.iter().map(|p| p.file_name.clone()).collect();
        for p in &self.installed {
            if !names.contains(&p.file_name) {
                names.push(p.file_name.clone());
            }
        }
        names
    }

    pub fn available(&self) -> Vec<String> {
        self.all_names().into_iter().filter(|n| !self.selected.contains(n)).collect()
    }

    /// `Err(reason)` when the pack cannot be added.
    pub fn add(&mut self, name: &str) -> Result<(), String> {
        let pack = self.pack(name).ok_or("That pack no longer exists. Press Refresh.")?;
        if !pack.valid() {
            return Err(pack.error.clone().unwrap_or_default());
        }
        let hash = pack.hash.clone();
        for other in &self.selected {
            if self.pack(other).map(|p| p.hash == hash).unwrap_or(false) {
                return Err(format!("Duplicate: same contents as {other}"));
            }
        }
        if self.installed_pack(name).is_none() {
            if let Some(own) = self.installed.iter().find(|p| p.hash == hash) {
                return Err(format!("Duplicate: this world already has it as {}", own.file_name));
            }
        }
        self.selected.push(name.to_string());
        Ok(())
    }

    pub fn remove(&mut self, name: &str) {
        self.selected.retain(|n| n != name);
        self.updates.retain(|n| n != name);
    }

    pub fn clear(&mut self) {
        self.selected.clear();
        self.updates.clear();
    }

    pub fn move_by(&mut self, name: &str, step: isize) {
        let Some(from) = self.selected.iter().position(|n| n == name) else { return };
        let to = from as isize + step;
        if to >= 0 && (to as usize) < self.selected.len() {
            let item = self.selected.remove(from);
            self.selected.insert(to as usize, item);
        }
    }

    pub fn update_available(&self, name: &str) -> bool {
        match (self.managed.get(name), self.installed_pack(name), self.library_pack(name)) {
            (Some(old), Some(_), Some(shared)) => shared.valid() && shared.hash != *old,
            _ => false,
        }
    }

    /// Toggles "replace this world's copy with the shared one"; returns the new state.
    pub fn toggle_update(&mut self, name: &str) -> bool {
        if self.update_available(name) && self.selected.iter().any(|n| n == name) {
            if let Some(i) = self.updates.iter().position(|n| n == name) {
                self.updates.remove(i);
            } else {
                self.updates.push(name.to_string());
            }
        }
        self.updates.iter().any(|n| n == name)
    }

    pub fn warnings(&self, name: &str) -> Vec<String> {
        let mut out = vec![];
        let Some(pack) = self.pack(name) else { return out };
        if !pack.valid() {
            out.push(format!("Invalid: {}", pack.error.clone().unwrap_or_default()));
            return out;
        }
        if !pack.compatible {
            out.push(pack.compatibility.clone());
        }
        for required in &pack.requires {
            if !self.selected.contains(required) {
                out.push(format!("Missing dependency: {required}"));
            }
        }
        for other in self.all_names() {
            if other != name && self.pack(&other).map(|p| p.hash == pack.hash).unwrap_or(false) {
                out.push(format!("Duplicate of {other}"));
            }
        }
        if let Some(shared) = self.library_pack(name) {
            if self.installed_pack(name).is_some() && shared.valid() && shared.hash != pack.hash {
                out.push(if self.managed.contains_key(name) {
                    "The shared copy differs from this world's copy".into()
                } else {
                    "A different file with this name is in the shared folder".into()
                });
            }
        }
        if !pack.features.is_empty() {
            out.push(format!("Experimental features: {}", pack.features.join(", ")));
        }
        out
    }

    /// Applies the file changes and returns the new enabled/disabled id lists. Built-in and mod
    /// packs keep their positions; only `file/` packs change.
    pub fn commit(&mut self, reader: &dyn PackReader, cancelled: &dyn Fn() -> bool) -> io::Result<DataPacks> {
        let mut add = vec![];
        let mut update = vec![];
        let mut remove = vec![];
        for name in &self.selected {
            if self.installed_pack(name).is_none() {
                if let Some(p) = self.library_pack(name) {
                    add.push(p.clone());
                }
            } else if self.updates.contains(name) {
                if let Some(p) = self.library_pack(name) {
                    update.push(p.clone());
                }
            }
        }
        for p in &self.installed {
            if !self.selected.contains(&p.file_name) && self.managed.contains_key(&p.file_name) {
                remove.push(p.file_name.clone());
            }
        }
        self.world.apply(reader, &add, &update, &remove, cancelled)?;

        let mut enabled = vec![];
        let mut insert_at: Option<usize> = None;
        for id in &self.enabled_ids {
            if !id.starts_with(PREFIX) {
                enabled.push(id.clone());
            } else if insert_at.is_none() {
                insert_at = Some(enabled.len());
            }
        }
        let at = insert_at.unwrap_or(enabled.len());
        let ours: Vec<String> = self.selected.iter().map(|n| format!("{PREFIX}{n}")).collect();
        enabled.splice(at..at, ours);

        let mut disabled = self.disabled_ids.clone();
        let selected: HashSet<String> = self.selected.iter().map(|n| format!("{PREFIX}{n}")).collect();
        disabled.retain(|d| !selected.contains(d));
        for p in &self.installed {
            if !self.selected.contains(&p.file_name) {
                let id = format!("{PREFIX}{}", p.file_name);
                if remove.contains(&p.file_name) {
                    disabled.retain(|d| *d != id);
                } else if !disabled.contains(&id) {
                    disabled.push(id);
                }
            }
        }
        Ok(DataPacks { enabled, disabled })
    }
}
