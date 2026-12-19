use std::io;
use std::path::{Path, PathBuf};

/// What the scanner learned about one pack file or folder.
#[derive(Clone, Debug, Default)]
pub struct PackInfo {
    pub path: PathBuf,
    pub file_name: String,
    pub description: String,
    pub icon: Option<Vec<u8>>,
    /// SHA-256 (hex) of the pack contents. Opaque to the core.
    pub hash: String,
    pub error: Option<String>,
    pub compatible: bool,
    pub compatibility: String,
    pub requires: Vec<String>,
    pub features: Vec<String>,
}

impl PackInfo {
    pub fn valid(&self) -> bool {
        self.error.is_none()
    }
}

/// Reads packs. Implemented by the platform layer (zip + JSON + SHA-256).
pub trait PackReader {
    /// Reads one pack. Never fails: a bad pack comes back with `error` set.
    fn read(&self, path: &Path) -> PackInfo;
    /// Reads every pack directly inside `dir`, sorted by file name. A missing folder is empty.
    fn scan(&self, dir: &Path) -> io::Result<Vec<PackInfo>>;
}
