//! Extraction of pinned `.tar.xz` archives (runtimes and add-ons).
//!
//! The archive is verified against its pinned size and SHA-256 before a single
//! byte is decompressed, so the xz and tar parsers only ever see bytes we built.
//! The tar reader stays strict anyway: plain ustar, directories and regular
//! files only, relative paths. Links are rejected rather than interpreted, which
//! also means nothing written can redirect a later entry outside `dest`.

use std::fs::{self, File, OpenOptions};
use std::io::{self, BufReader, Read, Write};
use std::os::unix::fs::{DirBuilderExt, OpenOptionsExt};
use std::path::Path;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};

use lzma_rust2::XzReader;
use sha2::{Digest, Sha256};
use tar::{Archive, EntryType};

const BUFFER: usize = 256 * 1024;
const REPORT_EVERY: u64 = 1 << 20;
const MAX_PATH: usize = 255;

/// What the recipe pins about an archive.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ArchiveDigest {
    /// Lowercase hex SHA-256 of the whole file.
    pub sha256: String,
    pub size: u64,
}

/// Ceilings on what the archive may write: one that keeps going past what the
/// recipe says is not the archive it pins.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct ExtractLimits {
    pub max_files: u64,
    pub max_bytes: u64,
}

/// Regular files written and their total size.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct ExtractSummary {
    pub files: u64,
    pub bytes: u64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ExtractPhase {
    /// Hashing the archive; `done` counts archive bytes read.
    Verify,
    /// Unpacking; `done` counts compressed archive bytes consumed.
    Extract,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Record)]
pub struct ExtractProgress {
    pub phase: ExtractPhase,
    pub done: u64,
    /// The archive size, for both phases.
    pub total: u64,
}

/// Receives progress on the thread that called [`extract_archive`].
#[uniffi::export(callback_interface)]
pub trait ExtractObserver: Send + Sync {
    fn on_progress(&self, progress: ExtractProgress);
}

/// Cooperative cancellation: any thread may cancel, the extraction notices at
/// its next progress point and removes what it wrote.
#[derive(Debug, Default, uniffi::Object)]
pub struct CancelToken {
    cancelled: AtomicBool,
}

#[uniffi::export]
impl CancelToken {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::default()
    }

    pub fn cancel(&self) {
        self.cancelled.store(true, Ordering::Relaxed);
    }

    pub fn is_cancelled(&self) -> bool {
        self.cancelled.load(Ordering::Relaxed)
    }
}

#[derive(Debug, thiserror::Error, uniffi::Error)]
pub enum ArchiveError {
    #[error("archive is {actual} bytes, the recipe pins {expected}")]
    SizeMismatch { expected: u64, actual: u64 },
    #[error("archive SHA-256 is {actual}, the recipe pins {expected}")]
    DigestMismatch { expected: String, actual: String },
    /// A malformed archive, or an entry the format does not allow.
    #[error("{entry}: {reason}")]
    Rejected { entry: String, reason: String },
    #[error("archive writes more than the recipe says")]
    OverLimit,
    #[error("cancelled")]
    Cancelled,
    #[error("{reason}")]
    Io { reason: String },
}

impl From<io::Error> for ArchiveError {
    fn from(e: io::Error) -> Self {
        Self::Io { reason: e.to_string() }
    }
}

/// Verifies `archive` against `digest`, then extracts it into `dest`, which must
/// not exist yet. Files are read-only and keep their execute bit. On any error,
/// including cancellation, `dest` is removed.
#[uniffi::export]
pub fn extract_archive(
    archive: String,
    dest: String,
    digest: ArchiveDigest,
    limits: ExtractLimits,
    observer: Box<dyn ExtractObserver>,
    cancel: Arc<CancelToken>,
) -> Result<ExtractSummary, ArchiveError> {
    let progress = Progress { observer: observer.as_ref(), cancel: &cancel, total: digest.size };
    let archive = Path::new(&archive);
    verify(archive, &digest, &progress)?;

    let dest = Path::new(&dest);
    fs::DirBuilder::new().mode(0o700).create(dest)?;
    unpack(archive, dest, limits, &progress).inspect_err(|_| {
        let _ = fs::remove_dir_all(dest);
    })
}

struct Progress<'a> {
    observer: &'a dyn ExtractObserver,
    cancel: &'a CancelToken,
    total: u64,
}

impl Progress<'_> {
    fn check(&self) -> Result<(), ArchiveError> {
        if self.cancel.is_cancelled() { Err(ArchiveError::Cancelled) } else { Ok(()) }
    }

    fn report(&self, phase: ExtractPhase, done: u64) -> Result<(), ArchiveError> {
        self.check()?;
        self.observer.on_progress(ExtractProgress { phase, done, total: self.total });
        Ok(())
    }
}

fn verify(archive: &Path, digest: &ArchiveDigest, progress: &Progress) -> Result<(), ArchiveError> {
    let mut file = File::open(archive)?;
    let actual = file.metadata()?.len();
    if actual != digest.size {
        return Err(ArchiveError::SizeMismatch { expected: digest.size, actual });
    }
    let mut hasher = Sha256::new();
    let mut buffer = vec![0; BUFFER];
    let (mut read, mut reported) = (0u64, 0u64);
    loop {
        let n = file.read(&mut buffer)?;
        if n == 0 {
            break;
        }
        hasher.update(&buffer[..n]);
        read += n as u64;
        if read - reported >= REPORT_EVERY {
            progress.report(ExtractPhase::Verify, read)?;
            reported = read;
        }
    }
    let actual = hex(&hasher.finalize());
    if !actual.eq_ignore_ascii_case(&digest.sha256) {
        return Err(ArchiveError::DigestMismatch { expected: digest.sha256.clone(), actual });
    }
    progress.report(ExtractPhase::Verify, read)
}

fn unpack(
    archive: &Path,
    dest: &Path,
    limits: ExtractLimits,
    progress: &Progress,
) -> Result<ExtractSummary, ArchiveError> {
    let consumed = Counter::default();
    let file = Counting { inner: BufReader::with_capacity(BUFFER, File::open(archive)?), count: &consumed };
    let mut tar = Archive::new(XzReader::new(file, false));
    let mut summary = ExtractSummary { files: 0, bytes: 0 };
    let mut buffer = vec![0; BUFFER];
    let mut since_report = 0u64;

    // Raw entries: GNU long names and pax headers surface as their own entry
    // types instead of being merged into the next entry, so they are rejected.
    for entry in tar.entries()?.raw(true) {
        progress.check()?;
        let mut entry = entry.map_err(|e| rejected("archive", e))?;
        let header = entry.header();
        if header.as_ustar().is_none() && header.as_gnu().is_none() {
            return Err(rejected("archive", "not a ustar header"));
        }
        let kind = header.entry_type();
        let path = normalize(&header.path_bytes(), kind == EntryType::Directory)?;
        let target = dest.join(&path);
        match kind {
            EntryType::Directory => fs::DirBuilder::new().recursive(true).mode(0o700).create(&target)?,
            EntryType::Regular => {
                let size = header.size().map_err(|e| rejected(&path, e))?;
                let executable = header.mode().map_err(|e| rejected(&path, e))? & 0o111 != 0;
                summary.files += 1;
                summary.bytes += size;
                if summary.files > limits.max_files || summary.bytes > limits.max_bytes {
                    return Err(ArchiveError::OverLimit);
                }
                if let Some(parent) = target.parent() {
                    fs::DirBuilder::new().recursive(true).mode(0o700).create(parent)?;
                }
                // Created read-only: the open descriptor still writes, and a
                // duplicate entry fails instead of overwriting the first.
                let mut out = OpenOptions::new()
                    .write(true)
                    .create_new(true)
                    .mode(if executable { 0o500 } else { 0o400 })
                    .open(&target)
                    .map_err(|e| match e.kind() {
                        io::ErrorKind::AlreadyExists => rejected(&path, "duplicate entry"),
                        _ => e.into(),
                    })?;
                loop {
                    let n = entry.read(&mut buffer).map_err(|e| rejected(&path, e))?;
                    if n == 0 {
                        break;
                    }
                    out.write_all(&buffer[..n])?;
                    // Paced by bytes written: runtimes hold long runs that compress to almost nothing.
                    since_report += n as u64;
                    if since_report >= REPORT_EVERY {
                        since_report = 0;
                        progress.report(ExtractPhase::Extract, consumed.get())?;
                    }
                }
            }
            other => return Err(rejected(&path, format!("unsupported entry type {other:?}"))),
        }
    }
    // Read the xz stream to its end so its index and the last block's check are verified.
    io::copy(&mut tar.into_inner(), &mut io::sink()).map_err(|e| rejected("archive", e))?;
    progress.report(ExtractPhase::Extract, consumed.get())?;
    Ok(summary)
}

/// A relative path without empty, `.` or `..` components, backslashes or NULs;
/// a trailing slash only on directories.
fn normalize(raw: &[u8], directory: bool) -> Result<String, ArchiveError> {
    let display = String::from_utf8_lossy(raw);
    let path = std::str::from_utf8(raw).map_err(|_| rejected(&display, "path is not UTF-8"))?;
    let path = if directory { path.strip_suffix('/').unwrap_or(path) } else { path };
    let reason = if path.is_empty() {
        Some("empty path")
    } else if path.len() > MAX_PATH {
        Some("path too long")
    } else if path.starts_with('/') {
        Some("absolute path")
    } else if path.contains(['\\', '\0']) {
        Some("illegal character")
    } else if path.split('/').any(|part| matches!(part, "" | "." | "..")) {
        Some("illegal path component")
    } else {
        None
    };
    match reason {
        Some(reason) => Err(rejected(&display, reason)),
        None => Ok(path.to_owned()),
    }
}

fn rejected(entry: &str, reason: impl ToString) -> ArchiveError {
    ArchiveError::Rejected { entry: entry.to_owned(), reason: reason.to_string() }
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{b:02x}")).collect()
}

#[derive(Default)]
struct Counter(std::cell::Cell<u64>);

impl Counter {
    fn get(&self) -> u64 {
        self.0.get()
    }
}

/// Counts compressed bytes as the xz decoder pulls them.
struct Counting<'a, R> {
    inner: R,
    count: &'a Counter,
}

impl<R: Read> Read for Counting<'_, R> {
    fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
        let n = self.inner.read(buf)?;
        self.count.0.set(self.count.0.get() + n as u64);
        Ok(n)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::os::unix::fs::PermissionsExt;
    use std::path::PathBuf;
    use std::sync::Mutex;
    use tar::{Builder, Header};

    enum Item<'a> {
        Dir(&'a str),
        File(&'a str, u32, &'a [u8]),
        /// A header written as-is, bypassing tar's own path checks.
        Raw(&'a str, EntryType),
    }

    fn header(path: &str, kind: EntryType, mode: u32, size: u64) -> Header {
        let mut h = Header::new_ustar();
        let name = &mut h.as_old_mut().name;
        name[..path.len()].copy_from_slice(path.as_bytes());
        h.set_entry_type(kind);
        h.set_mode(mode);
        h.set_size(size);
        h.set_cksum();
        h
    }

    fn tar_xz(items: &[Item]) -> Vec<u8> {
        let mut tar = Builder::new(Vec::new());
        for item in items {
            match *item {
                Item::Dir(p) => tar.append(&header(p, EntryType::Directory, 0o755, 0), io::empty()).unwrap(),
                Item::File(p, mode, data) => {
                    tar.append(&header(p, EntryType::Regular, mode, data.len() as u64), data).unwrap()
                }
                Item::Raw(p, kind) => tar.append(&header(p, kind, 0o644, 0), io::empty()).unwrap(),
            }
        }
        let tar = tar.into_inner().unwrap();
        let mut xz = lzma_rust2::XzWriter::new(Vec::new(), lzma_rust2::XzOptions::default()).unwrap();
        xz.write_all(&tar).unwrap();
        xz.finish().unwrap()
    }

    #[derive(Default)]
    struct Recorder {
        seen: Mutex<Vec<ExtractProgress>>,
        cancel_at_extract: Option<Arc<CancelToken>>,
    }

    impl ExtractObserver for Arc<Recorder> {
        fn on_progress(&self, progress: ExtractProgress) {
            if progress.phase == ExtractPhase::Extract
                && let Some(token) = &self.cancel_at_extract
            {
                token.cancel();
            }
            self.seen.lock().unwrap().push(progress);
        }
    }

    struct Case {
        _dir: tempfile::TempDir,
        archive: PathBuf,
        dest: PathBuf,
        digest: ArchiveDigest,
    }

    fn case(bytes: &[u8]) -> Case {
        let dir = tempfile::tempdir().unwrap();
        let archive = dir.path().join("a.tar.xz");
        fs::write(&archive, bytes).unwrap();
        let digest = ArchiveDigest { sha256: hex(&Sha256::digest(bytes)), size: bytes.len() as u64 };
        let dest = dir.path().join("out");
        Case { _dir: dir, archive, dest, digest }
    }

    const ROOMY: ExtractLimits = ExtractLimits { max_files: 100, max_bytes: 1 << 20 };

    fn run(
        c: &Case,
        digest: ArchiveDigest,
        limits: ExtractLimits,
        recorder: Arc<Recorder>,
        token: Arc<CancelToken>,
    ) -> Result<ExtractSummary, ArchiveError> {
        extract_archive(
            c.archive.to_string_lossy().into_owned(),
            c.dest.to_string_lossy().into_owned(),
            digest,
            limits,
            Box::new(recorder),
            token,
        )
    }

    fn extract(c: &Case) -> Result<ExtractSummary, ArchiveError> {
        run(c, c.digest.clone(), ROOMY, Arc::default(), CancelToken::new())
    }

    fn mode(path: &Path) -> u32 {
        fs::metadata(path).unwrap().permissions().mode() & 0o777
    }

    #[test]
    fn extracts_read_only_tree_keeping_execute_bit() {
        let c = case(&tar_xz(&[
            Item::Dir("bin/"),
            Item::File("bin/wine", 0o755, b"ELF"),
            Item::File("lib/wine/ntdll.dll", 0o644, b"MZ!!"),
        ]));
        let recorder = Arc::new(Recorder::default());
        let summary = run(&c, c.digest.clone(), ROOMY, recorder.clone(), CancelToken::new()).unwrap();

        assert_eq!(summary, ExtractSummary { files: 2, bytes: 7 });
        assert_eq!(fs::read(c.dest.join("lib/wine/ntdll.dll")).unwrap(), b"MZ!!");
        assert_eq!(mode(&c.dest.join("bin/wine")), 0o500);
        assert_eq!(mode(&c.dest.join("lib/wine/ntdll.dll")), 0o400);
        let seen = recorder.seen.lock().unwrap();
        let total = c.digest.size;
        assert_eq!(seen.first(), Some(&ExtractProgress { phase: ExtractPhase::Verify, done: total, total }));
        assert_eq!(seen.last(), Some(&ExtractProgress { phase: ExtractPhase::Extract, done: total, total }));
    }

    #[test]
    fn rejects_wrong_digest_or_size_before_creating_dest() {
        let c = case(&tar_xz(&[Item::File("a", 0o644, b"x")]));
        let wrong_hash = ArchiveDigest { sha256: "0".repeat(64), ..c.digest.clone() };
        assert!(matches!(
            run(&c, wrong_hash, ROOMY, Arc::default(), CancelToken::new()),
            Err(ArchiveError::DigestMismatch { .. })
        ));
        let wrong_size = ArchiveDigest { size: c.digest.size + 1, ..c.digest.clone() };
        assert!(matches!(
            run(&c, wrong_size, ROOMY, Arc::default(), CancelToken::new()),
            Err(ArchiveError::SizeMismatch { .. })
        ));
        assert!(!c.dest.exists());
    }

    #[test]
    fn rejects_unsafe_entries_and_removes_dest() {
        let cases: &[&[Item]] = &[
            &[Item::File("../escape", 0o644, b"x")],
            &[Item::File("/etc/passwd", 0o644, b"x")],
            &[Item::File("a/./b", 0o644, b"x")],
            &[Item::File("a\\b", 0o644, b"x")],
            &[Item::Dir("bin/"), Item::Raw("bin/link", EntryType::Symlink)],
            &[Item::Raw("hard", EntryType::Link)],
            &[Item::Raw("././@LongLink", EntryType::GNULongName)],
            &[Item::Raw("pax", EntryType::XHeader)],
            &[Item::File("dup", 0o644, b"1"), Item::File("dup", 0o644, b"2")],
        ];
        for items in cases {
            let c = case(&tar_xz(items));
            let result = extract(&c);
            assert!(matches!(result, Err(ArchiveError::Rejected { .. })), "{result:?}");
            assert!(!c.dest.exists());
        }
    }

    #[test]
    fn stops_at_limits() {
        let c = case(&tar_xz(&[Item::File("a", 0o644, b"12"), Item::File("b", 0o644, b"34")]));
        let one_file = ExtractLimits { max_files: 1, max_bytes: 100 };
        assert!(matches!(
            run(&c, c.digest.clone(), one_file, Arc::default(), CancelToken::new()),
            Err(ArchiveError::OverLimit)
        ));
        let three_bytes = ExtractLimits { max_files: 10, max_bytes: 3 };
        assert!(matches!(
            run(&c, c.digest.clone(), three_bytes, Arc::default(), CancelToken::new()),
            Err(ArchiveError::OverLimit)
        ));
        assert!(!c.dest.exists());
    }

    #[test]
    fn cancellation_removes_partial_output() {
        let c = case(&tar_xz(&[Item::File("a", 0o644, b"x")]));
        let token = CancelToken::new();
        token.cancel();
        assert!(matches!(run(&c, c.digest.clone(), ROOMY, Arc::default(), token), Err(ArchiveError::Cancelled)));
        assert!(!c.dest.exists());

        let token = CancelToken::new();
        let recorder = Arc::new(Recorder { cancel_at_extract: Some(token.clone()), ..Recorder::default() });
        let data = vec![7u8; 3 << 20];
        let c = case(&tar_xz(&[Item::File("big", 0o644, &data), Item::File("next", 0o644, b"x")]));
        let roomy = ExtractLimits { max_files: 10, max_bytes: 8 << 20 };
        assert!(matches!(run(&c, c.digest.clone(), roomy, recorder, token), Err(ArchiveError::Cancelled)));
        assert!(!c.dest.exists());
    }

    #[test]
    fn refuses_existing_dest() {
        let c = case(&tar_xz(&[Item::File("a", 0o644, b"x")]));
        fs::create_dir(&c.dest).unwrap();
        assert!(matches!(extract(&c), Err(ArchiveError::Io { .. })));
        assert!(c.dest.exists());
    }
}
