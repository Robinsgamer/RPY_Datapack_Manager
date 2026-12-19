//! A small NBT tree (uncompressed, big-endian, Java Edition) and the `Data.DataPacks` edit.
//! Every tag outside `Data.DataPacks` round-trips unchanged, including unknown ones.
use super::selection::DataPacks;
use std::io::{self, Error, ErrorKind};

#[derive(Clone, Debug, PartialEq)]
pub enum Tag {
    Byte(i8),
    Short(i16),
    Int(i32),
    Long(i64),
    Float(f32),
    Double(f64),
    ByteArray(Vec<i8>),
    String(String),
    /// Element type id and the elements.
    List(u8, Vec<Tag>),
    /// Insertion-ordered, so the file keeps its tag order.
    Compound(Vec<(String, Tag)>),
    IntArray(Vec<i32>),
    LongArray(Vec<i64>),
}

fn bad(msg: &str) -> Error {
    Error::new(ErrorKind::InvalidData, msg.to_string())
}

struct Reader<'a> {
    b: &'a [u8],
    at: usize,
}
impl<'a> Reader<'a> {
    fn take(&mut self, n: usize) -> io::Result<&'a [u8]> {
        let end = self.at.checked_add(n).filter(|e| *e <= self.b.len()).ok_or_else(|| bad("Unexpected end of level.dat"))?;
        let s = &self.b[self.at..end];
        self.at = end;
        Ok(s)
    }
    fn u8(&mut self) -> io::Result<u8> { Ok(self.take(1)?[0]) }
    fn i16(&mut self) -> io::Result<i16> { Ok(i16::from_be_bytes(self.take(2)?.try_into().unwrap())) }
    fn i32(&mut self) -> io::Result<i32> { Ok(i32::from_be_bytes(self.take(4)?.try_into().unwrap())) }
    fn i64(&mut self) -> io::Result<i64> { Ok(i64::from_be_bytes(self.take(8)?.try_into().unwrap())) }
    fn len(&mut self) -> io::Result<usize> {
        usize::try_from(self.i32()?).map_err(|_| bad("Negative length in level.dat"))
    }
    fn string(&mut self) -> io::Result<String> {
        let n = self.i16()? as u16 as usize;
        // Java "modified UTF-8"; the names and ids we touch are plain, others are kept lossily-safe:
        let raw = self.take(n)?;
        String::from_utf8(raw.to_vec()).map_err(|_| bad("Unsupported text encoding in level.dat"))
    }
    fn tag(&mut self, ty: u8, depth: u32) -> io::Result<Tag> {
        if depth > 512 {
            return Err(bad("level.dat is nested too deeply"));
        }
        Ok(match ty {
            1 => Tag::Byte(self.u8()? as i8),
            2 => Tag::Short(self.i16()?),
            3 => Tag::Int(self.i32()?),
            4 => Tag::Long(self.i64()?),
            5 => Tag::Float(f32::from_bits(self.i32()? as u32)),
            6 => Tag::Double(f64::from_bits(self.i64()? as u64)),
            7 => { let n = self.len()?; Tag::ByteArray(self.take(n)?.iter().map(|b| *b as i8).collect()) }
            8 => Tag::String(self.string()?),
            9 => {
                let et = self.u8()?;
                let n = self.len()?;
                if et == 0 && n > 0 {
                    return Err(bad("Bad list in level.dat"));
                }
                let mut v = Vec::new();
                for _ in 0..n {
                    v.push(self.tag(et, depth + 1)?);
                }
                Tag::List(et, v)
            }
            10 => {
                let mut v = Vec::new();
                loop {
                    let t = self.u8()?;
                    if t == 0 { break; }
                    let name = self.string()?;
                    v.push((name, self.tag(t, depth + 1)?));
                }
                Tag::Compound(v)
            }
            11 => { let n = self.len()?; let mut v = Vec::new(); for _ in 0..n { v.push(self.i32()?); } Tag::IntArray(v) }
            12 => { let n = self.len()?; let mut v = Vec::new(); for _ in 0..n { v.push(self.i64()?); } Tag::LongArray(v) }
            _ => return Err(bad("Unknown tag type in level.dat")),
        })
    }
}

/// Parses a whole file: the root compound's name and contents.
pub fn parse(bytes: &[u8]) -> io::Result<(String, Tag)> {
    let mut r = Reader { b: bytes, at: 0 };
    if r.u8()? != 10 {
        return Err(bad("level.dat does not start with a compound"));
    }
    let name = r.string()?;
    let root = r.tag(10, 0)?;
    Ok((name, root))
}

fn put_str(out: &mut Vec<u8>, s: &str) {
    out.extend((s.len() as u16).to_be_bytes());
    out.extend(s.as_bytes());
}
fn put(out: &mut Vec<u8>, t: &Tag) {
    match t {
        Tag::Byte(v) => out.push(*v as u8),
        Tag::Short(v) => out.extend(v.to_be_bytes()),
        Tag::Int(v) => out.extend(v.to_be_bytes()),
        Tag::Long(v) => out.extend(v.to_be_bytes()),
        Tag::Float(v) => out.extend(v.to_bits().to_be_bytes()),
        Tag::Double(v) => out.extend(v.to_bits().to_be_bytes()),
        Tag::ByteArray(v) => { out.extend((v.len() as i32).to_be_bytes()); out.extend(v.iter().map(|b| *b as u8)); }
        Tag::String(s) => put_str(out, s),
        Tag::List(et, v) => {
            out.push(*et);
            out.extend((v.len() as i32).to_be_bytes());
            for e in v { put(out, e); }
        }
        Tag::Compound(v) => {
            for (k, e) in v {
                out.push(id(e));
                put_str(out, k);
                put(out, e);
            }
            out.push(0);
        }
        Tag::IntArray(v) => { out.extend((v.len() as i32).to_be_bytes()); for x in v { out.extend(x.to_be_bytes()); } }
        Tag::LongArray(v) => { out.extend((v.len() as i32).to_be_bytes()); for x in v { out.extend(x.to_be_bytes()); } }
    }
}
fn id(t: &Tag) -> u8 {
    match t {
        Tag::Byte(_) => 1, Tag::Short(_) => 2, Tag::Int(_) => 3, Tag::Long(_) => 4, Tag::Float(_) => 5,
        Tag::Double(_) => 6, Tag::ByteArray(_) => 7, Tag::String(_) => 8, Tag::List(..) => 9,
        Tag::Compound(_) => 10, Tag::IntArray(_) => 11, Tag::LongArray(_) => 12,
    }
}

pub fn write(name: &str, root: &Tag) -> Vec<u8> {
    let mut out = vec![10];
    put_str(&mut out, name);
    put(&mut out, root);
    out
}

fn child<'a>(c: &'a mut Tag, key: &str, create: bool) -> io::Result<&'a mut Tag> {
    let Tag::Compound(items) = c else { return Err(bad("Expected a compound in level.dat")) };
    if let Some(i) = items.iter().position(|(k, _)| k == key) {
        return Ok(&mut items[i].1);
    }
    if !create {
        return Err(bad("level.dat has no Data tag"));
    }
    items.push((key.to_string(), Tag::Compound(vec![])));
    Ok(&mut items.last_mut().unwrap().1)
}

fn strings(t: Option<&Tag>) -> Vec<String> {
    match t {
        Some(Tag::List(_, v)) => v.iter().filter_map(|e| if let Tag::String(s) = e { Some(s.clone()) } else { None }).collect(),
        _ => vec![],
    }
}

/// Reads `Data.DataPacks`. An empty enabled list reads as `["vanilla"]`, like the Java mod.
pub fn read_data_packs(root: &mut Tag) -> io::Result<DataPacks> {
    let data = child(root, "Data", false)?;
    let packs = child(data, "DataPacks", true)?;
    let Tag::Compound(items) = packs else { unreachable!() };
    let get = |k: &str| items.iter().find(|(n, _)| n == k).map(|(_, t)| t);
    let mut enabled = strings(get("Enabled"));
    if enabled.is_empty() {
        enabled.push("vanilla".into());
    }
    Ok(DataPacks { enabled, disabled: strings(get("Disabled")) })
}

/// Replaces `Data.DataPacks.Enabled` and `.Disabled`; all other tags are left as they were.
pub fn write_data_packs(root: &mut Tag, value: &DataPacks) -> io::Result<()> {
    let data = child(root, "Data", false)?;
    let packs = child(data, "DataPacks", true)?;
    let Tag::Compound(items) = packs else { unreachable!() };
    let list = |v: &[String]| Tag::List(8, v.iter().cloned().map(Tag::String).collect());
    for (key, v) in [("Enabled", &value.enabled), ("Disabled", &value.disabled)] {
        match items.iter().position(|(k, _)| k == key) {
            Some(i) => items[i].1 = list(v),
            None => items.push((key.to_string(), list(v))),
        }
    }
    Ok(())
}
