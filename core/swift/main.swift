// Swift 6 smoke test of the UniFFI bindings: extract, reject, cancel.
import Foundation

let args = CommandLine.arguments
let (archive, dest, sha256) = (args[1], args[2], args[3])
let size = UInt64(args[4])!
let digest = ArchiveDigest(sha256: sha256, size: size)
let limits = ExtractLimits(maxFiles: 100, maxBytes: 1 << 20)

final class Recorder: ExtractObserver, @unchecked Sendable {
    var seen: [ExtractProgress] = []
    func onProgress(progress: ExtractProgress) { seen.append(progress) }
}

let recorder = Recorder()
let summary = try extractArchive(
    archive: archive, dest: dest, digest: digest, limits: limits, observer: recorder, cancel: CancelToken())
precondition(summary.files == 2, "files: \(summary.files)")
let loader = try String(contentsOfFile: dest + "/bin/wine", encoding: .utf8)
precondition(loader == "loader\n")
precondition(recorder.seen.last == ExtractProgress(phase: .extract, done: size, total: size))

do {
    let wrong = ArchiveDigest(sha256: String(repeating: "0", count: 64), size: size)
    _ = try extractArchive(
        archive: archive, dest: dest + "-bad", digest: wrong, limits: limits, observer: recorder, cancel: CancelToken())
    preconditionFailure("digest mismatch not reported")
} catch ArchiveError.DigestMismatch {}

let token = CancelToken()
token.cancel()
do {
    _ = try extractArchive(
        archive: archive, dest: dest + "-cancelled", digest: digest, limits: limits, observer: recorder, cancel: token)
    preconditionFailure("cancellation not reported")
} catch ArchiveError.Cancelled {}
precondition(!FileManager.default.fileExists(atPath: dest + "-cancelled"))

print("swift smoke ok: \(summary.files) files, \(summary.bytes) bytes")
