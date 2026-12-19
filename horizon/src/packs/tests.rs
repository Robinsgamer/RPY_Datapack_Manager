use super::*;
use std::collections::BTreeMap;
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

/// A reader whose "hash" is the file's text (or the sorted contents of a folder's files), and which
/// reports an error for a pack whose name starts with `bad`.
struct Fake;
impl PackReader for Fake {
    fn read(&self, path: &Path) -> PackInfo {
        let name = path.file_name().unwrap().to_string_lossy().to_string();
        let hash = if path.is_dir() {
            let mut parts: Vec<String> = fs::read_dir(path)
                .unwrap()
                .map(|e| fs::read_to_string(e.unwrap().path()).unwrap())
                .collect();
            parts.sort();
            parts.join("|")
        } else {
            fs::read_to_string(path).unwrap_or_default()
        };
        PackInfo {
            path: path.to_path_buf(),
            file_name: name.clone(),
            hash,
            error: name.starts_with("bad").then(|| "broken".to_string()),
            compatible: true,
            ..Default::default()
        }
    }
    fn scan(&self, dir: &Path) -> io::Result<Vec<PackInfo>> {
        if !dir.is_dir() {
            return Ok(vec![]);
        }
        let mut names: Vec<PathBuf> = fs::read_dir(dir)?
            .map(|e| e.unwrap().path())
            .filter(|p| !p.file_name().unwrap().to_string_lossy().starts_with('.'))
            .collect();
        names.sort();
        Ok(names.iter().map(|p| self.read(p)).collect())
    }
}

struct Env {
    root: PathBuf,
    lib: PathBuf,
    world: PathBuf,
}
fn env(tag: &str) -> Env {
    let root = std::env::temp_dir().join(format!("rpy_core_{tag}_{}", std::process::id()));
    let _ = fs::remove_dir_all(&root);
    let (lib, world) = (root.join("lib"), root.join("world/datapacks"));
    fs::create_dir_all(&lib).unwrap();
    fs::create_dir_all(&world).unwrap();
    Env { root, lib, world }
}
fn sel(e: &Env, current: DataPacks) -> Selection {
    let wp = WorldPacks::new(e.world.clone(), e.root.join("removed"));
    let mut s = Selection::new(wp.clone(), current);
    let scan = Selection::scan(&Fake, &e.lib, &e.world, &wp).unwrap();
    s.load(scan, true);
    s
}
fn ids(v: &[&str]) -> Vec<String> {
    v.iter().map(|s| s.to_string()).collect()
}
fn never() -> bool {
    false
}

#[test]
fn add_copies_pack_and_lists_it_after_builtin_packs() {
    let e = env("add");
    fs::write(e.lib.join("a.zip"), "AAA").unwrap();
    let mut s = sel(&e, DataPacks { enabled: ids(&["vanilla", "fabric"]), disabled: vec![] });
    s.add("a.zip").unwrap();
    let out = s.commit(&Fake, &never).unwrap();
    assert_eq!(out.enabled, ids(&["vanilla", "fabric", "file/a.zip"]));
    assert_eq!(fs::read_to_string(e.world.join("a.zip")).unwrap(), "AAA");
    let manifest = WorldPacks::new(e.world.clone(), e.root.join("removed")).manifest().unwrap();
    assert_eq!(manifest.get("a.zip").map(String::as_str), Some("AAA"));
    assert!(e.lib.join("a.zip").exists(), "shared folder is never touched");
}

#[test]
fn selection_order_is_kept_and_new_packs_go_where_old_file_packs_were() {
    let e = env("order");
    for (n, c) in [("a", "1"), ("b", "2"), ("c", "3")] {
        fs::write(e.lib.join(n), c).unwrap();
    }
    let mut s = sel(&e, DataPacks { enabled: ids(&["vanilla"]), disabled: vec![] });
    s.add("a").unwrap();
    s.add("b").unwrap();
    s.add("c").unwrap();
    s.move_by("c", -2); // c a b
    s.move_by("c", -1); // already first: no-op
    let out = s.commit(&Fake, &never).unwrap();
    assert_eq!(out.enabled, ids(&["vanilla", "file/c", "file/a", "file/b"]));
}

#[test]
fn duplicate_contents_are_refused_and_invalid_packs_report_their_error() {
    let e = env("dup");
    fs::write(e.lib.join("a"), "SAME").unwrap();
    fs::write(e.lib.join("b"), "SAME").unwrap();
    fs::write(e.lib.join("bad1"), "x").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("a").unwrap();
    assert_eq!(s.add("b").unwrap_err(), "Duplicate: same contents as a");
    assert_eq!(s.add("bad1").unwrap_err(), "broken");
    assert!(s.add("missing").is_err());
}

#[test]
fn removing_a_managed_pack_moves_it_to_backup_and_forgets_it() {
    let e = env("rm");
    fs::write(e.lib.join("a"), "AAA").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("a").unwrap();
    let first = s.commit(&Fake, &never).unwrap();

    let mut s = sel(&e, first);
    assert_eq!(s.selected, ids(&["a"]));
    s.remove("a");
    let out = s.commit(&Fake, &never).unwrap();
    assert!(!e.world.join("a").exists());
    assert!(out.enabled.is_empty() && out.disabled.is_empty());
    let moved: Vec<_> = fs::read_dir(e.root.join("removed")).unwrap().collect();
    assert_eq!(moved.len(), 1, "one timestamped backup folder");
    let inner = moved[0].as_ref().unwrap().path().join("a");
    assert_eq!(fs::read_to_string(inner).unwrap(), "AAA");
}

#[test]
fn hand_installed_packs_are_disabled_never_moved() {
    let e = env("hand");
    fs::write(e.world.join("mine"), "HAND").unwrap();
    let mut s = sel(&e, DataPacks::default());
    assert_eq!(s.selected, ids(&["mine"]), "an unlisted file in datapacks counts as enabled");
    s.remove("mine");
    let out = s.commit(&Fake, &never).unwrap();
    assert!(e.world.join("mine").exists());
    assert_eq!(out.disabled, ids(&["file/mine"]));
}

#[test]
fn update_replaces_the_worlds_copy_and_backs_up_the_old_one() {
    let e = env("upd");
    fs::write(e.lib.join("a"), "v1").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("a").unwrap();
    let cur = s.commit(&Fake, &never).unwrap();

    fs::write(e.lib.join("a"), "v2").unwrap();
    let mut s = sel(&e, cur);
    assert!(s.update_available("a"));
    assert!(s.toggle_update("a"));
    s.commit(&Fake, &never).unwrap();
    assert_eq!(fs::read_to_string(e.world.join("a")).unwrap(), "v2");
    let b = fs::read_dir(e.root.join("removed")).unwrap().next().unwrap().unwrap().path();
    assert_eq!(fs::read_to_string(b.join("a")).unwrap(), "v1");
}

#[test]
fn without_update_the_worlds_copy_is_left_alone() {
    let e = env("noupd");
    fs::write(e.lib.join("a"), "v1").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("a").unwrap();
    let cur = s.commit(&Fake, &never).unwrap();
    fs::write(e.lib.join("a"), "v2").unwrap();
    let mut s = sel(&e, cur);
    s.commit(&Fake, &never).unwrap();
    assert_eq!(fs::read_to_string(e.world.join("a")).unwrap(), "v1");
}

#[test]
fn a_failure_part_way_changes_nothing() {
    let e = env("fail");
    fs::write(e.lib.join("a"), "AAA").unwrap();
    fs::write(e.lib.join("b"), "BBB").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("a").unwrap();
    s.add("b").unwrap();
    // "b" appears in the world after the scan: the apply must refuse and leave "a" uncopied.
    fs::write(e.world.join("b"), "other").unwrap();
    assert!(s.commit(&Fake, &never).is_err());
    assert!(!e.world.join("a").exists());
    assert_eq!(fs::read_to_string(e.world.join("b")).unwrap(), "other");
    assert!(WorldPacks::new(e.world.clone(), e.root.join("removed")).manifest().unwrap().is_empty());
    let leftovers: Vec<_> = fs::read_dir(&e.world).unwrap().map(|x| x.unwrap().file_name()).collect();
    assert_eq!(leftovers.len(), 1, "no staging folder left behind: {leftovers:?}");
}

#[test]
fn cancel_changes_nothing() {
    let e = env("cancel");
    fs::write(e.lib.join("a"), "AAA").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("a").unwrap();
    let err = s.commit(&Fake, &|| true).unwrap_err();
    assert!(err.to_string().contains("Cancelled"));
    assert!(!e.world.join("a").exists());
}

#[test]
fn folder_packs_are_copied_whole_and_unsafe_names_are_refused() {
    let e = env("dir");
    fs::create_dir_all(e.lib.join("pack")).unwrap();
    fs::write(e.lib.join("pack/x.txt"), "X").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("pack").unwrap();
    s.commit(&Fake, &never).unwrap();
    assert_eq!(fs::read_to_string(e.world.join("pack/x.txt")).unwrap(), "X");

    let wp = WorldPacks::new(e.world.clone(), e.root.join("removed"));
    let evil = PackInfo { file_name: "../evil".into(), path: e.lib.join("pack"), hash: "x".into(), ..Default::default() };
    assert!(wp.apply(&Fake, &[evil], &[], &[], &never).is_err());
}

#[test]
fn warnings_cover_dependencies_and_duplicates() {
    let e = env("warn");
    fs::write(e.lib.join("a"), "SAME").unwrap();
    fs::write(e.lib.join("b"), "SAME").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("a").unwrap();
    s.library[0].requires = ids(&["dep"]);
    let w = s.warnings("a");
    assert!(w.contains(&"Missing dependency: dep".to_string()));
    assert!(w.contains(&"Duplicate of b".to_string()));
}

#[test]
fn reads_properties_written_by_the_java_mod() {
    let e = env("props");
    let java = "#Data packs copied by RPY Datapack Manager\n#Sat Dec 12 18:00:00 UTC 2026\nmy\\ pack.zip=abc123\nplain=ff\n\\u00e9t\\u00e9.zip=00\n";
    fs::write(e.world.join(".rpy_datapacks.properties"), java).unwrap();
    let m: BTreeMap<String, String> = WorldPacks::new(e.world.clone(), e.root.clone()).manifest().unwrap();
    assert_eq!(m.get("my pack.zip").map(String::as_str), Some("abc123"));
    assert_eq!(m.get("plain").map(String::as_str), Some("ff"));
    assert_eq!(m.get("été.zip").map(String::as_str), Some("00"));
}

#[test]
fn manifest_round_trips_awkward_names() {
    let e = env("rt");
    fs::write(e.lib.join("a b=c#d.zip"), "Q").unwrap();
    let mut s = sel(&e, DataPacks::default());
    s.add("a b=c#d.zip").unwrap();
    s.commit(&Fake, &never).unwrap();
    let m = WorldPacks::new(e.world.clone(), e.root.clone()).manifest().unwrap();
    assert_eq!(m.get("a b=c#d.zip").map(String::as_str), Some("Q"));
}

mod nbt_tests {
    use crate::packs::nbt::*;
    use crate::packs::DataPacks;

    fn sample() -> Tag {
        Tag::Compound(vec![(
            "Data".into(),
            Tag::Compound(vec![
                ("LevelName".into(), Tag::String("My World".into())),
                ("Time".into(), Tag::Long(-5)),
                ("Odd".into(), Tag::List(5, vec![Tag::Float(1.5), Tag::Float(-2.0)])),
                ("Arr".into(), Tag::IntArray(vec![1, -2, 3])),
                (
                    "DataPacks".into(),
                    Tag::Compound(vec![
                        ("Enabled".into(), Tag::List(8, vec![Tag::String("vanilla".into())])),
                        ("Disabled".into(), Tag::List(8, vec![])),
                    ]),
                ),
                ("After".into(), Tag::Byte(7)),
            ]),
        )])
    }

    #[test]
    fn round_trips_every_tag_kind_byte_for_byte() {
        let root = sample();
        let bytes = write("", &root);
        let (name, back) = parse(&bytes).unwrap();
        assert_eq!((name.as_str(), &back), ("", &root));
        assert_eq!(write("", &back), bytes);
    }

    #[test]
    fn matches_a_hand_assembled_file() {
        // compound "" { string "k" = "v" }
        let expected: Vec<u8> = vec![10, 0, 0, 8, 0, 1, b'k', 0, 1, b'v', 0];
        let root = Tag::Compound(vec![("k".into(), Tag::String("v".into()))]);
        assert_eq!(write("", &root), expected);
    }

    #[test]
    fn edit_changes_only_the_data_pack_lists() {
        let mut root = sample();
        let new = DataPacks {
            enabled: vec!["vanilla".into(), "file/a.zip".into()],
            disabled: vec!["file/b".into()],
        };
        write_data_packs(&mut root, &new).unwrap();
        assert_eq!(read_data_packs(&mut root).unwrap(), new);
        let mut expected = sample();
        write_data_packs(&mut expected, &new).unwrap();
        assert_eq!(root, expected);
        // everything else untouched
        let Tag::Compound(top) = &root else { panic!() };
        let Tag::Compound(data) = &top[0].1 else { panic!() };
        assert_eq!(data[0].1, Tag::String("My World".into()));
        assert_eq!(data[1].1, Tag::Long(-5));
        assert_eq!(data[5].1, Tag::Byte(7));
    }

    #[test]
    fn missing_lists_are_created_and_empty_enabled_reads_as_vanilla() {
        let mut root = Tag::Compound(vec![("Data".into(), Tag::Compound(vec![]))]);
        assert_eq!(read_data_packs(&mut root).unwrap().enabled, vec!["vanilla".to_string()]);
        write_data_packs(&mut root, &DataPacks { enabled: vec!["x".into()], disabled: vec![] }).unwrap();
        assert_eq!(read_data_packs(&mut root).unwrap().enabled, vec!["x".to_string()]);
    }

    #[test]
    fn truncated_or_wrong_files_are_errors_not_panics() {
        let bytes = write("", &sample());
        for cut in [0, 1, 5, bytes.len() / 2, bytes.len() - 1] {
            assert!(parse(&bytes[..cut]).is_err(), "cut {cut}");
        }
        assert!(parse(&[9, 0, 0]).is_err());
        let mut no_data = Tag::Compound(vec![]);
        assert!(read_data_packs(&mut no_data).is_err());
    }
}
