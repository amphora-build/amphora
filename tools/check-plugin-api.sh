#!/usr/bin/env bash
# M6-Plugin P2 gate: the :plugin-api public binary API (AIDL + Kotlin) is frozen.
#
#   tools/check-plugin-api.sh              build the release classes jar, verify it matches the frozen ABI (CI)
#   tools/check-plugin-api.sh --update     same, but regenerate tools/plugin-api-surface.sha256 after an
#                                          intentional append-only API change
#   --no-build (or AMPHORA_PLUGIN_API_NO_BUILD=1)
#                                          skip Gradle and read the jar a previous build left behind
#
# Surface definition mirrors tools/check-sdk-api.sh: `javap -public -constants`
# over every public class in :plugin-api's release classes.jar under
# build/amphora/plugin/, excluding internal/ and compiler glue.
set -euo pipefail
export LC_ALL=C

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

FROZEN='tools/plugin-api-surface.sha256'
FROZEN_WIRE='tools/plugin-api-aidl-wire.txt'
AIDL_DIR='plugin-api/src/main/aidl/build/amphora/plugin'
JAR='plugin-api/build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar'
JAR_TASK=':plugin-api:syncReleaseLibJars'

usage() { sed -n '2,9p' "$0"; }

mode=check
force_breaking=no
build="${AMPHORA_PLUGIN_API_NO_BUILD:+no}"
for arg in "$@"; do
    case "$arg" in
        check | --check) mode=check ;;
        --update) mode=update ;;
        --force-breaking) force_breaking=yes ;;
        --no-build) build=no ;;
        -h | --help)
            usage
            exit 0
            ;;
        *)
            echo "check-plugin-api.sh: unknown argument '$arg'" >&2
            usage >&2
            exit 2
            ;;
    esac
done

jdk_tool() {
    if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/$1" ]; then
        printf '%s\n' "$JAVA_HOME/bin/$1"
    elif command -v "$1" >/dev/null 2>&1; then
        command -v "$1"
    else
        echo "check-plugin-api.sh: '$1' not found (need a JDK on PATH or JAVA_HOME)" >&2
        exit 2
    fi
}
JAVAP="$(jdk_tool javap)"
JARTOOL="$(jdk_tool jar)"

sha256_of() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | cut -d ' ' -f 1
    elif command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | cut -d ' ' -f 1
    else
        echo 'check-plugin-api.sh: no SHA-256 tool found (need sha256sum or shasum)' >&2
        exit 2
    fi
}

if [ "$build" != no ]; then
    ./gradlew --quiet --console=plain "$JAR_TASK"
fi
if [ ! -f "$JAR" ]; then
    echo "check-plugin-api.sh: $JAR is missing; run ./gradlew $JAR_TASK or drop --no-build" >&2
    exit 2
fi

module="$("$JARTOOL" tf "$JAR" | sed -n 's|^META-INF/\(.*\)\.kotlin_module$|\1|p' | head -n 1)"
if [ -z "$module" ]; then
    echo "check-plugin-api.sh: $JAR has no META-INF/*.kotlin_module" >&2
    exit 2
fi

dump_abi() {
    local classes
    # shellcheck disable=SC2016 # literal `$` in class-name patterns
    classes="$(
        "$JARTOOL" tf "$JAR" |
            grep -E '^build/amphora/plugin/.*\.class$' |
            grep -vE '^build/amphora/plugin/internal/' |
            grep -vE '\$\$serializer\.class$|\$WhenMappings\.class$|\$\$inlined\$|/R(\$[^/]*)?\.class$|/BuildConfig\.class$' |
            sed -e 's/\.class$//' -e 's|/|.|g' |
            sort
    )" || true
    [ -n "$classes" ] || {
        echo "check-plugin-api.sh: no build/amphora/plugin classes in $JAR" >&2
        exit 2
    }
    # shellcheck disable=SC2086 # one javap run over every class name (no spaces in class names)
    "$JAVAP" -public -constants -cp "$JAR" $classes |
        awk -v module="$module" '
            /^Compiled from / { next }
            /^[^ ].*\{$/ {
                keep = ($0 ~ /^public /)
                if (!keep) next
                name = $0
                sub(/^.*(class|interface) /, "", name)
                sub(/[ <{].*$/, "", name)
                header = $0
                sub(/ \{$/, "", header)
                print name "\t0\t" header
                next
            }
            /^}$/ { keep = 0; next }
            keep && /^  / {
                line = $0
                sub(/^ +/, "", line)
                decl = line
                eq = index(decl, " = ")
                paren = index(decl, "(")
                if (eq > 0 && (paren == 0 || eq < paren)) decl = substr(decl, 1, eq - 1)
                else if (paren > 0) decl = substr(decl, 1, paren - 1)
                else sub(/;$/, "", decl)
                member = decl
                sub(/^.* /, "", member)
                sub(/^.*\./, "", member)
                if (member ~ /^access\$/) next
                if (index(line, "SerializationConstructorMarker") > 0) next
                if (index(member "$", "$" module "$") > 0) next
                print name "\t1\t" line
            }
        ' |
        sort |
        awk -F '\t' '
            $2 == 0 { if (open) print "}"; print $3 " {"; open = 1; next }
            { print "  " $3 }
            END { if (open) print "}" }
        '
}

flatten() {
    awk '
        /^[^ }]/ { name = $0; sub(/^.*(class|interface) /, "", name); sub(/[ <{].*$/, "", name); line = $0; sub(/ \{$/, "", line); print name ": " line; next }
        /^  / { line = $0; sub(/^ +/, "", line); print name ": " line }
    ' "$1"
}

dump_aidl_wire() {
    python3 - "$AIDL_DIR" "$JAVAP" "$JAR" <<'PY'
import glob, os, re, subprocess, sys

aidl_dir, javap, jar = sys.argv[1], sys.argv[2], sys.argv[3]
files = sorted(glob.glob(os.path.join(aidl_dir, "*.aidl")))
if not files:
    sys.stderr.write(f"check-plugin-api.sh: no .aidl files in {aidl_dir}\n")
    sys.exit(2)

for path in files:
    with open(path, "r", encoding="utf-8") as fh:
        raw = fh.read()
    # Strip /* ... */ and // ... comments without altering declaration order.
    clean = re.sub(r"/\*.*?\*/", "", raw, flags=re.S)
    clean = re.sub(r"//[^\n]*", "", clean)
    m = re.search(r"\b((?:oneway\s+)?interface|parcelable)\s+([A-Za-z_][A-Za-z0-9_]*)\s*\{(.*)\}", clean, flags=re.S)
    if not m:
        sys.stderr.write(f"check-plugin-api.sh: cannot parse AIDL declaration in {path}\n")
        sys.exit(2)
    kind = " ".join(m.group(1).split())
    name = m.group(2)
    body = m.group(3)
    print(f"{kind} {name} {{")
    idx = 0
    for stmt in body.split(";"):
        norm = " ".join(stmt.split())
        if not norm:
            continue
        idx += 1
        print(f"  #{idx} {norm};")
    print("}")

# Freeze GameSourcePluginService abstract methods so future append-only updates
# never introduce new abstract methods that break existing plugin subclasses.
out = subprocess.check_output(
    [javap, "-protected", "-cp", jar, "build.amphora.plugin.GameSourcePluginService"],
    text=True,
)
abstracts = sorted(
    line.strip()
    for line in out.splitlines()
    if line.startswith("  ") and " abstract " in line
)
print("abstract-methods build.amphora.plugin.GameSourcePluginService {")
for sig in abstracts:
    print(f"  {sig}")
print("}")
PY
}

verify_append_only() {
    local frozen_abi="$1" current_abi="$2" frozen_wire="$3" current_wire="$4"
    python3 - "$frozen_abi" "$current_abi" "$frozen_wire" "$current_wire" <<'PY'
import sys

frozen_abi, current_abi, frozen_wire, current_wire = sys.argv[1:5]
errors = []

def parse_blocks(path):
    blocks = {}
    cur = None
    with open(path, "r", encoding="utf-8") as fh:
        for raw in fh:
            line = raw.rstrip("\n")
            if not line or line.startswith("#") or line.startswith("sha256:"):
                continue
            if not line.startswith(" ") and line.endswith(" {"):
                cur = line[:-2]
                blocks[cur] = []
            elif line == "}":
                cur = None
            elif cur is not None and line.startswith("  "):
                blocks[cur].append(line[2:])
    return blocks

# 1. Public binary ABI must never drop or mutate existing classes/members.
f_abi = parse_blocks(frozen_abi)
c_abi = parse_blocks(current_abi)
for cls, members in f_abi.items():
    if cls not in c_abi:
        errors.append(f"removed public class: {cls}")
        continue
    c_set = set(c_abi[cls])
    for m in members:
        if m not in c_set:
            errors.append(f"removed/changed public member in {cls}: {m}")

# 2. AIDL wire declarations must preserve exact prefix order; GameSourcePluginService
#    must never add new abstract methods.
f_wire = parse_blocks(frozen_wire)
c_wire = parse_blocks(current_wire)
for header, members in f_wire.items():
    if header not in c_wire:
        errors.append(f"removed AIDL wire type: {header}")
        continue
    cur = c_wire[header]
    if header.startswith("abstract-methods "):
        if cur != members:
            errors.append(f"changed abstract methods on {header}: frozen={members} current={cur}")
    else:
        if len(cur) < len(members) or cur[: len(members)] != members:
            errors.append(f"non-append-only AIDL wire change in {header}")
            for i, old in enumerate(members):
                new = cur[i] if i < len(cur) else "<removed>"
                if old != new:
                    errors.append(f"  slot #{i + 1}: frozen='{old}' vs current='{new}'")
                    break

if errors:
    sys.stderr.write("check-plugin-api.sh: breaking Protocol v1.0 change rejected (pass --force-breaking only for a major API bump):\n")
    for e in errors:
        sys.stderr.write(f"  - {e}\n")
    sys.exit(1)
PY
}

tmp="$(mktemp "${TMPDIR:-/tmp}/plugin-api-surface.XXXXXX")"
trap 'rm -f "$tmp" "$tmp".*' EXIT
dump_abi >"$tmp"
dump_aidl_wire >"$tmp.wire"
hash="$(sha256_of "$tmp")"
wire_hash="$(sha256_of "$tmp.wire")"
classes="$(grep -c '^[^ }]' "$tmp" || true)"
members="$(grep -c '^  ' "$tmp" || true)"

if [ "$mode" = update ]; then
    if [ "$force_breaking" != yes ] && [ -f "$FROZEN" ] && [ -f "$FROZEN_WIRE" ]; then
        verify_append_only "$FROZEN" "$tmp" "$FROZEN_WIRE" "$tmp.wire"
    fi
    {
        printf '# :plugin-api public binary API (javap -public -constants), frozen for Protocol v1.0 (M6-Plugin P2). Do not edit by hand.\n'
        printf '# Regenerate after an intentional append-only change: tools/check-plugin-api.sh --update\n'
        printf 'sha256:%s\n' "$hash"
        cat "$tmp"
    } >"$FROZEN"
    {
        printf '# :plugin-api ordered AIDL wire layout & base-class abstract methods, frozen for Protocol v1.0.\n'
        printf '# Transaction codes and structured Parcelable fields are strictly append-only (order matters).\n'
        printf '# Regenerate after an intentional append-only change: tools/check-plugin-api.sh --update\n'
        printf 'sha256:%s\n' "$wire_hash"
        cat "$tmp.wire"
    } >"$FROZEN_WIRE"
    printf 'check-plugin-api.sh: wrote %s (%s classes, %s members, sha256:%s) and %s (sha256:%s)\n' \
        "$FROZEN" "$classes" "$members" "$hash" "$FROZEN_WIRE" "$wire_hash"
    exit 0
fi

if [ ! -f "$FROZEN" ] || [ ! -f "$FROZEN_WIRE" ]; then
    echo "check-plugin-api.sh: $FROZEN or $FROZEN_WIRE is missing; run tools/check-plugin-api.sh --update" >&2
    exit 2
fi
frozen_hash="$(sed -n 's/^sha256://p' "$FROZEN" | head -n 1)"
frozen_wire_hash="$(sed -n 's/^sha256://p' "$FROZEN_WIRE" | head -n 1)"
if [ -z "$frozen_hash" ] || [ -z "$frozen_wire_hash" ]; then
    echo "check-plugin-api.sh: $FROZEN or $FROZEN_WIRE has no 'sha256:' line; regenerate with --update" >&2
    exit 2
fi

if [ "$hash" = "$frozen_hash" ] && [ "$wire_hash" = "$frozen_wire_hash" ]; then
    printf 'check-plugin-api.sh: OK - %s classes, %s members, sha256:%s (wire:%s) matches frozen ABI\n' \
        "$classes" "$members" "$hash" "${wire_hash:0:12}"
    exit 0
fi

if [ "$hash" != "$frozen_hash" ]; then
    sed '1,/^sha256:/d' "$FROZEN" >"$tmp.frozen"
    flatten "$tmp.frozen" >"$tmp.frozen.flat"
    flatten "$tmp" >"$tmp.flat"
    {
        echo 'check-plugin-api.sh: :plugin-api public binary API drifted (M6-Plugin P2)'
        echo "  frozen  sha256:$frozen_hash"
        echo "  current sha256:$hash ($classes classes, $members members)"
        echo '  diff (- frozen / + current):'
        diff -U0 "$tmp.frozen.flat" "$tmp.flat" | grep -E '^[-+][^-+]' || true
    } >&2
fi
if [ "$wire_hash" != "$frozen_wire_hash" ]; then
    sed '1,/^sha256:/d' "$FROZEN_WIRE" >"$tmp.frozen.wire"
    {
        echo 'check-plugin-api.sh: :plugin-api AIDL wire layout or abstract methods drifted'
        echo "  frozen  sha256:$frozen_wire_hash"
        echo "  current sha256:$wire_hash"
        echo '  diff (- frozen / + current):'
        diff -U0 "$tmp.frozen.wire" "$tmp.wire" | grep -E '^[-+][^-+]' || true
    } >&2
fi
echo '  If this change is intentional (append-only per doc 17 §3.2), run: tools/check-plugin-api.sh --update' >&2
exit 1
