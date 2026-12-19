//! Platform-independent core: pack model, per-world selection and the file side of applying it.
//! Uses only `std`, so it is unit-tested without the Horizon SDK. Everything that needs a
//! third-party crate (zip, JSON, SHA-256, gzip NBT) sits behind [`PackReader`] / [`level_dat`].
pub mod nbt;
pub mod pack;
pub mod selection;
pub mod world_packs;

pub use pack::{PackInfo, PackReader};
pub use selection::{DataPacks, Scan, Selection, PREFIX};
pub use world_packs::WorldPacks;

#[cfg(test)]
mod tests;
