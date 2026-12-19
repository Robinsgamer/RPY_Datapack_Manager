//! The parts that need third-party crates: ZIP/JSON/SHA-256 pack reading and gzip `level.dat`.
//! NOT compiled or run by the author (no crate registry in the build sandbox): first thing to
//! check on a real build. Logic mirrors the Fabric mod's `PackScanner` and `LevelDat` line by line.
use crate::packs::nbt;
use crate::packs::{DataPacks, PackInfo, PackReader};
use flate2::{read::GzDecoder, write::GzEncoder, Compression};
use serde_json::Value;
use sha2::{Digest, Sha256};
use std::fs::{self, File};
use std::io::{self, Read, Write};
use std::path::Path;

/// Data pack format of Minecraft Java Edition 26.3.
pub const FORMAT_MAJOR: i64 = 121;
pub const FORMAT_MINOR: i64 = 0;
const MAX_META: usize = 1 << 20;
const MAX_ICON: usize = 2 << 20;
const MAX_ENTRIES: usize = 100_000;
const MAX_BYTES: u64 = 2 << 30;

pub struct FsReader;

impl PackReader for FsReader {
    fn scan(&self, folder: &Path) -> io::Result<Vec<PackInfo>> {
        let mut out = vec![];
        if !folder.is_dir() {
            return Ok(out);
        }
        for entry in fs::read_dir(folder)? {
            let path = entry?.path();
            let name = path.file_name().unwrap().to_string_lossy().to_string();
            if name.starts_with('.') {
                continue;
            }
            if path.is_dir() || name.to_lowercase().ends_with(".zip") {
                out.push(self.read(&path));
            }
        }
        out.sort_by_key(|p| p.file_name.to_lowercase());
        Ok(out)
    }

    fn read(&self, path: &Path) -> PackInfo {
        let mut info = PackInfo {
            path: path.to_path_buf(),
            file_name: path.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_default(),
            ..Default::default()
        };
        let result = (|| -> io::Result<()> {
            if fs::symlink_metadata(path)?.file_type().is_symlink() {
                return Err(err("Symbolic links are not allowed"));
            }
            if path.is_dir() { read_folder(&mut info) } else { read_zip(&mut info) }
        })();
        if let Err(e) = result {
            info.error = Some(e.to_string());
        }
        info
    }
}

fn err(m: &str) -> io::Error {
    io::Error::new(io::ErrorKind::InvalidData, m.to_string())
}
fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

fn check_entry_name(name: &str) -> io::Result<()> {
    let drive = name.len() >= 2 && name.as_bytes()[0].is_ascii_alphabetic() && name.as_bytes()[1] == b':';
    if name.starts_with('/') || name.contains('\\') || name.contains('\0') || drive || name.split('/').any(|p| p == "..") {
        return Err(io::Error::new(io::ErrorKind::InvalidData, format!("Unsafe path in archive: {name}")));
    }
    Ok(())
}

fn read_zip(info: &mut PackInfo) -> io::Result<()> {
    let mut zip = zip::ZipArchive::new(File::open(&info.path)?).map_err(|e| err(&e.to_string()))?;
    if zip.len() > MAX_ENTRIES {
        return Err(err("Archive has too many files"));
    }
    let mut names: Vec<String> = zip.file_names().map(String::from).collect();
    for n in &names {
        check_entry_name(n)?;
    }
    names.sort();
    if !names.iter().any(|n| n == "pack.mcmeta") {
        return Err(err(if names.iter().any(|n| n.ends_with("/pack.mcmeta")) {
            "pack.mcmeta is inside a subfolder; zip the pack's contents, not its folder"
        } else {
            "Missing pack.mcmeta"
        }));
    }
    let (mut digest, mut total) = (Sha256::new(), 0u64);
    for name in names.iter().filter(|n| !n.ends_with('/')) {
        digest.update(format!("{name}\0").as_bytes());
        let mut f = zip.by_name(name).map_err(|e| err(&e.to_string()))?;
        let mut buf = [0u8; 65536];
        loop {
            let n = f.read(&mut buf)?;
            if n == 0 { break; }
            total += n as u64;
            if total > MAX_BYTES { return Err(err("Archive expands to more than 2 GB")); }
            digest.update(&buf[..n]);
        }
    }
    info.hash = hex(&digest.finalize());
    let mut meta = vec![];
    zip.by_name("pack.mcmeta").map_err(|e| err(&e.to_string()))?.take(MAX_META as u64 + 1).read_to_end(&mut meta)?;
    parse_meta(info, &meta)?;
    if let Ok(f) = zip.by_name("pack.png") {
        let mut icon = vec![];
        f.take(MAX_ICON as u64 + 1).read_to_end(&mut icon)?;
        info.icon = (icon.len() <= MAX_ICON).then_some(icon);
    }
    Ok(())
}

fn walk(dir: &Path, root: &Path, out: &mut Vec<String>) -> io::Result<()> {
    for e in fs::read_dir(dir)? {
        let p = e?.path();
        let m = fs::symlink_metadata(&p)?;
        if m.file_type().is_symlink() {
            return Err(err("Pack contains a symbolic link"));
        }
        if out.len() > MAX_ENTRIES {
            return Err(err("Folder has too many files"));
        }
        if m.is_dir() {
            walk(&p, root, out)?;
        } else if m.is_file() {
            out.push(p.strip_prefix(root).unwrap().to_string_lossy().replace('\\', "/"));
        }
    }
    Ok(())
}

fn read_folder(info: &mut PackInfo) -> io::Result<()> {
    let meta_path = info.path.join("pack.mcmeta");
    if !fs::symlink_metadata(&meta_path).map(|m| m.is_file()).unwrap_or(false) {
        return Err(err("Missing pack.mcmeta"));
    }
    let mut names = vec![];
    walk(&info.path, &info.path, &mut names)?;
    names.sort();
    let (mut digest, mut total) = (Sha256::new(), 0u64);
    for name in &names {
        digest.update(format!("{name}\0").as_bytes());
        let mut f = File::open(info.path.join(name))?;
        let mut buf = [0u8; 65536];
        loop {
            let n = f.read(&mut buf)?;
            if n == 0 { break; }
            total += n as u64;
            if total > MAX_BYTES { return Err(err("Folder is larger than 2 GB")); }
            digest.update(&buf[..n]);
        }
    }
    info.hash = hex(&digest.finalize());
    let mut meta = vec![];
    File::open(&meta_path)?.take(MAX_META as u64 + 1).read_to_end(&mut meta)?;
    parse_meta(info, &meta)?;
    let icon = info.path.join("pack.png");
    if icon.is_file() && fs::metadata(&icon)?.len() <= MAX_ICON as u64 {
        info.icon = Some(fs::read(icon)?);
    }
    Ok(())
}

fn parse_meta(info: &mut PackInfo, bytes: &[u8]) -> io::Result<()> {
    if bytes.len() > MAX_META {
        return Err(err("pack.mcmeta is too large"));
    }
    let text = String::from_utf8_lossy(bytes);
    let root: Value = serde_json::from_str(text.trim_start_matches('\u{feff}'))
        .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, format!("Damaged pack or metadata: {e}")))?;
    let pack = root.get("pack").filter(|p| p.is_object()).ok_or_else(|| err("pack.mcmeta has no \"pack\" section"))?;
    let desc = pack.get("description").ok_or_else(|| err("pack.mcmeta has no description"))?;
    info.description = plain_text(desc);
    read_compat(info, pack)?;
    if let Some(list) = root.pointer("/features/enabled").and_then(Value::as_array) {
        info.features.extend(list.iter().filter_map(|f| f.as_str().map(String::from)));
    }
    if let Some(list) = root.pointer("/rpy_datapack_manager/requires").and_then(Value::as_array) {
        info.requires.extend(list.iter().filter_map(|f| f.as_str().map(String::from)));
    }
    Ok(())
}

/// `[major, minor]` from a number or `[major, minor]` array.
fn format(v: &Value, default_minor: i64) -> Option<(i64, i64)> {
    match v {
        Value::Array(a) => Some((a.first()?.as_i64()?, a.get(1).and_then(Value::as_i64).unwrap_or(default_minor))),
        _ => Some((v.as_i64()?, default_minor)),
    }
}

fn read_compat(info: &mut PackInfo, pack: &Value) -> io::Result<()> {
    let bad = || err("pack.mcmeta has an unreadable pack format");
    let (min, max) = if pack.get("min_format").is_some() && pack.get("max_format").is_some() {
        (format(&pack["min_format"], 0).ok_or_else(bad)?, format(&pack["max_format"], i64::from(i32::MAX)).ok_or_else(bad)?)
    } else if let Some(r) = pack.get("supported_formats") {
        let (lo, hi) = match r {
            Value::Array(a) => (a.first().and_then(Value::as_i64), a.get(1).and_then(Value::as_i64)),
            Value::Object(o) => (o.get("min_inclusive").and_then(Value::as_i64), o.get("max_inclusive").and_then(Value::as_i64)),
            n => (n.as_i64(), n.as_i64()),
        };
        ((lo.ok_or_else(bad)?, 0), (hi.ok_or_else(bad)?, i64::from(i32::MAX)))
    } else if let Some(only) = pack.get("pack_format").and_then(Value::as_i64) {
        ((only, 0), (only, i64::from(i32::MAX)))
    } else {
        return Err(err("pack.mcmeta declares no pack format"));
    };
    let here = (FORMAT_MAJOR, FORMAT_MINOR);
    info.compatible = true;
    if here > max {
        info.compatible = false;
        info.compatibility = format!("Made for an older version (format up to {})", max.0);
    } else if here < min {
        info.compatible = false;
        info.compatibility = format!("Made for a newer version (format {}+)", min.0);
    } else {
        info.compatibility = "Compatible with 26.3".into();
    }
    Ok(())
}

/// Text of a JSON text component without formatting codes.
fn plain_text(v: &Value) -> String {
    match v {
        Value::String(s) => strip_codes(s),
        Value::Array(a) => a.iter().map(plain_text).collect(),
        Value::Object(o) => {
            let mut out = String::new();
            if let Some(t) = o.get("text") {
                out += &plain_text(t);
            } else if let Some(t) = o.get("translate").and_then(Value::as_str) {
                out += t;
            }
            if let Some(x) = o.get("extra") {
                out += &plain_text(x);
            }
            out
        }
        _ => String::new(),
    }
}
fn strip_codes(s: &str) -> String {
    let mut out = String::new();
    let mut it = s.chars();
    while let Some(c) = it.next() {
        if c == '\u{a7}' { it.next(); } else { out.push(c); }
    }
    out
}

// ---- level.dat (gzip NBT) ----

fn load(path: &Path) -> io::Result<(String, nbt::Tag)> {
    let mut raw = vec![];
    GzDecoder::new(File::open(path)?).read_to_end(&mut raw)?;
    nbt::parse(&raw)
}

pub fn read_level(path: &Path) -> io::Result<DataPacks> {
    nbt::read_data_packs(&mut load(path)?.1)
}

/// Rewrites only `Data.DataPacks`. Writes a temp file, keeps `level.dat.rpy_backup`, then swaps.
/// Call only while the world is not running.
pub fn write_level(path: &Path, value: &DataPacks) -> io::Result<()> {
    let (root_name, mut root) = load(path)?;
    nbt::write_data_packs(&mut root, value)?;
    let mut gz = GzEncoder::new(vec![], Compression::default());
    gz.write_all(&nbt::write(&root_name, &root))?;
    let bytes = gz.finish()?;
    let name = path.file_name().unwrap().to_string_lossy().to_string();
    let temp = path.with_file_name(format!("{name}.rpy_tmp"));
    fs::write(&temp, bytes)?;
    fs::copy(path, path.with_file_name(format!("{name}.rpy_backup")))?;
    fs::rename(&temp, path)
}
