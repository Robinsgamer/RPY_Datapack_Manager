use super::pack::{PackInfo, PackReader};
use std::collections::BTreeMap;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

pub const MANIFEST: &str = ".rpy_datapacks.properties";

/// The file side of one world's selection. "Managed" packs are copies this mod made; they are
/// listed in a manifest inside the world's `datapacks/` folder. Nothing is ever deleted except this
/// mod's own unfinished staging copies: removed or replaced copies go to the backup folder.
#[derive(Clone, Debug)]
pub struct WorldPacks {
    datapacks: PathBuf,
    backups: PathBuf,
}

impl WorldPacks {
    pub fn new(datapacks: PathBuf, backups: PathBuf) -> Self {
        Self { datapacks, backups }
    }

    pub fn datapacks(&self) -> &Path {
        &self.datapacks
    }

    /// File name -> content hash the pack had when this mod copied it. Reads Java `.properties`
    /// files, so manifests written by the Fabric version keep working.
    pub fn manifest(&self) -> io::Result<BTreeMap<String, String>> {
        let file = self.datapacks.join(MANIFEST);
        if !file.is_file() {
            return Ok(BTreeMap::new());
        }
        Ok(parse_properties(&fs::read_to_string(file)?))
    }

    fn save(&self, manifest: &BTreeMap<String, String>) -> io::Result<()> {
        let mut text = String::from("#Data packs copied by RPY Datapack Manager\n");
        for (k, v) in manifest {
            text.push_str(&format!("{}={}\n", escape(k, true), escape(v, false)));
        }
        let temp = self.datapacks.join(format!("{MANIFEST}.tmp"));
        fs::write(&temp, text)?;
        fs::rename(temp, self.datapacks.join(MANIFEST))
    }

    /// Copies `add`, replaces `update`, moves managed `remove` packs to the backup folder.
    /// Either everything happens or nothing does. Names in `remove` that this mod did not copy
    /// are left where they are.
    pub fn apply(
        &self,
        reader: &dyn PackReader,
        add: &[PackInfo],
        update: &[PackInfo],
        remove: &[String],
        cancelled: &dyn Fn() -> bool,
    ) -> io::Result<()> {
        fs::create_dir_all(&self.datapacks)?;
        let mut manifest = self.manifest()?;
        let incoming: Vec<&PackInfo> = add.iter().chain(update.iter()).collect();
        for p in &incoming {
            if let Some(e) = &p.error {
                return Err(other(format!("{}: {e}", p.file_name)));
            }
            check_name(&p.file_name)?;
        }
        for p in add {
            if fs::symlink_metadata(self.datapacks.join(&p.file_name)).is_ok() {
                return Err(other(format!("{} already exists in this world", p.file_name)));
            }
        }
        for p in update {
            if !manifest.contains_key(&p.file_name) {
                return Err(other(format!(
                    "{} was not installed by this mod, so it will not be replaced",
                    p.file_name
                )));
            }
        }

        let staging = self.datapacks.join(format!(".rpy_staging_{}", nanos()));
        fs::create_dir(&staging)?;
        let mut moves: Vec<(PathBuf, PathBuf)> = vec![];
        let result = (|| -> io::Result<()> {
            for p in &incoming {
                check_cancelled(cancelled)?;
                let copy = staging.join(&p.file_name);
                copy_tree(&p.path, &copy, cancelled)?;
                let check = reader.read(&copy);
                if !check.valid() || check.hash != p.hash {
                    return Err(other(format!("{} changed while it was being copied; press Refresh", p.file_name)));
                }
            }
            check_cancelled(cancelled)?;

            let backup = self.backups.join(millis().to_string());
            let mut outgoing: Vec<String> = remove.to_vec();
            outgoing.extend(update.iter().map(|p| p.file_name.clone()));
            for name in &outgoing {
                check_name(name)?;
                let current = self.datapacks.join(name);
                if manifest.contains_key(name) && current.exists() {
                    fs::create_dir_all(&backup)?;
                    relocate(&current, &backup.join(name))?;
                    moves.push((current, backup.join(name)));
                }
            }
            for p in &incoming {
                let (from, to) = (staging.join(&p.file_name), self.datapacks.join(&p.file_name));
                relocate(&from, &to)?;
                moves.push((from, to));
            }
            for name in remove {
                manifest.remove(name);
            }
            for p in &incoming {
                manifest.insert(p.file_name.clone(), p.hash.clone());
            }
            self.save(&manifest)
        })();
        if result.is_err() {
            for (from, to) in moves.iter().rev() {
                let _ = relocate(to, from); // best effort roll-back
            }
        }
        let _ = delete_tree(&staging); // a leftover folder starts with a dot and holds only copies
        result
    }
}

fn other(msg: String) -> io::Error {
    io::Error::new(io::ErrorKind::Other, msg)
}
fn check_name(name: &str) -> io::Result<()> {
    if name.is_empty() || name.starts_with('.') || name.contains('/') || name.contains('\\') {
        return Err(other(format!("Unsafe pack file name: {name}")));
    }
    Ok(())
}
fn check_cancelled(c: &dyn Fn() -> bool) -> io::Result<()> {
    if c() { Err(other("Cancelled; nothing was changed".into())) } else { Ok(()) }
}
fn nanos() -> u128 {
    SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos()).unwrap_or(0)
}
fn millis() -> u128 {
    nanos() / 1_000_000
}

/// Moves a file or folder; falls back to copy + delete across drives. Refuses to overwrite.
fn relocate(from: &Path, to: &Path) -> io::Result<()> {
    if fs::symlink_metadata(to).is_ok() {
        return Err(io::Error::new(io::ErrorKind::AlreadyExists, to.display().to_string()));
    }
    if fs::rename(from, to).is_ok() {
        return Ok(());
    }
    copy_tree(from, to, &|| false)?;
    delete_tree(from)
}

/// Copies a file or folder tree. Symlinks are refused.
fn copy_tree(from: &Path, to: &Path, cancelled: &dyn Fn() -> bool) -> io::Result<()> {
    check_cancelled(cancelled)?;
    let meta = fs::symlink_metadata(from)?;
    if meta.file_type().is_symlink() {
        return Err(other("Pack contains a symbolic link".into()));
    }
    if meta.is_dir() {
        fs::create_dir(to)?;
        for entry in fs::read_dir(from)? {
            let entry = entry?;
            copy_tree(&entry.path(), &to.join(entry.file_name()), cancelled)?;
        }
    } else {
        fs::copy(from, to)?;
    }
    Ok(())
}

fn delete_tree(root: &Path) -> io::Result<()> {
    if fs::symlink_metadata(root)?.is_dir() {
        fs::remove_dir_all(root)
    } else {
        fs::remove_file(root)
    }
}

// ---- minimal java.util.Properties reader/writer ----

fn parse_properties(text: &str) -> BTreeMap<String, String> {
    let mut out = BTreeMap::new();
    for line in text.lines() {
        let line = line.trim_start();
        if line.is_empty() || line.starts_with('#') || line.starts_with('!') {
            continue;
        }
        let (mut key, mut value) = (String::new(), String::new());
        let mut chars = line.chars().peekable();
        while let Some(c) = chars.next() {
            match c {
                '\\' => unescape_next(&mut chars, &mut key),
                '=' | ':' => break,
                c if c.is_whitespace() => {
                    while matches!(chars.peek(), Some(c) if c.is_whitespace()) {
                        chars.next();
                    }
                    if matches!(chars.peek(), Some('=') | Some(':')) {
                        chars.next();
                    }
                    break;
                }
                c => key.push(c),
            }
        }
        while matches!(chars.peek(), Some(c) if c.is_whitespace()) {
            chars.next();
        }
        while let Some(c) = chars.next() {
            if c == '\\' {
                unescape_next(&mut chars, &mut value);
            } else {
                value.push(c);
            }
        }
        out.insert(key, value);
    }
    out
}

fn unescape_next(chars: &mut std::iter::Peekable<std::str::Chars<'_>>, out: &mut String) {
    match chars.next() {
        Some('t') => out.push('\t'),
        Some('n') => out.push('\n'),
        Some('u') => {
            let hex: String = (0..4).filter_map(|_| chars.next()).collect();
            if let Some(c) = u32::from_str_radix(&hex, 16).ok().and_then(char::from_u32) {
                out.push(c);
            }
        }
        Some(o) => out.push(o),
        None => {}
    }
}

fn escape(s: &str, key: bool) -> String {
    let mut out = String::new();
    for (i, c) in s.chars().enumerate() {
        match c {
            '\\' | '=' | ':' | '#' | '!' => {
                out.push('\\');
                out.push(c);
            }
            ' ' if key || i == 0 => out.push_str("\\ "),
            '\t' => out.push_str("\\t"),
            '\n' => out.push_str("\\n"),
            c => out.push(c),
        }
    }
    out
}
