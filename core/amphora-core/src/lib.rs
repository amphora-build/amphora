//! Cross-platform control plane shared by the Amphora hosts (D20, 12 §3.8).
//!
//! Everything here is synchronous and holds no global state: hosts call in from
//! their own background threads, and callbacks run on the calling thread.

uniffi::setup_scaffolding!();

mod archive;

pub use archive::{
    ArchiveDigest, ArchiveError, CancelToken, ExtractLimits, ExtractObserver, ExtractPhase, ExtractProgress,
    ExtractSummary, extract_archive,
};
