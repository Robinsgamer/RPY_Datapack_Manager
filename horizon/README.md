# RPY Datapack Manager for Horizon (26.3)

Port of the Fabric mod to a Horizon **native mod** (`.hmod` source package; `.hnmod` is the older name).
Keep data packs in one shared folder (`Data pack/` next to `saves/`) and choose them separately per world.

## Status
- `src/packs/` — pack model, per-world selection, safe file apply (staging, rollback, backups),
  `Data.DataPacks` NBT edit, Java `.properties` manifest compatibility. **Std only, 18 unit tests pass.**
- `src/platform.rs`, `src/ui.rs`, `src/lib.rs` — ZIP/JSON/SHA-256 scanning, gzip `level.dat`, the panel and
  hooks. **Never compiled** (the author had no crate registry or Horizon SDK). Expect compile fixes.

## Build
    cargo install --git https://github.com/horizon-rust/horizon cargo-horizon-mod
    cargo horizon-mod update        # pins [native] horizon/mixins to a build that has an SDK
    cargo horizon-mod build         # target/horizon-mod/rpy_datapack_manager.hmod

The `core` tests need nothing from Horizon; to run them without the SDK, include `src/packs/mod.rs` from a scratch crate.

## Use
Open Singleplayer or Edit World, press **Data Packs (RPY)** (lower left), pick a world, select a pack, Add/Remove,
Up/Down for priority, **Apply**. Changes are written to that world's `level.dat` (backup: `level.dat.rpy_backup`).

## Differences from the Fabric version
- Horizon exposes no "which world is this Edit screen for" API, so the panel has its own world list.
- Create World is not covered (the world has no folder yet): create it, then apply packs.
- No search box, icons or progress bar yet; Apply runs on the UI thread.
- Strings are written as UTF-8 in NBT (Java uses modified UTF-8): identical for normal ids and names.
