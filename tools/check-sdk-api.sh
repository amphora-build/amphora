#!/usr/bin/env bash
# M4 gate G1: the :sdk public binary API is frozen at build.amphora:amphora-sdk:0.2.0.
#
#   tools/check-sdk-api.sh              build the release classes jar, verify it matches the frozen ABI (CI)
#   tools/check-sdk-api.sh --update     same, but regenerate tools/sdk-api-surface.sha256 after an
#                                       intentional public API change
#   --no-build (or AMPHORA_SDK_API_NO_BUILD=1)
#                                       skip Gradle and read the jar a previous build left behind
#
# Surface definition: `javap -public -constants` over every class that ships in
# the AAR's classes.jar (:sdk:syncReleaseLibJars) under build/amphora/sdk/, except
# build/amphora/sdk/internal/. That is the bytecode callers link against: data
# class constructors, getters, componentN and copy, `$default` bridges for
# default arguments, enum entries, sealed subclasses, companions, constant
# values and full generic parameter/return types. Bodies never appear, so an
# `= impl` change does not move the hash.
#
# Not caller ABI, so dropped: classes javap does not report as public (lambdas,
# continuations), `$WhenMappings`, `$$inlined$` copies, kotlinx.serialization
# glue (`$$serializer`, SerializationConstructorMarker constructors), Compose's
# `$stable` field, `access$` synthetic accessors and members Kotlin mangles as
# `internal` (`name$<module>`). Kotlin `internal` classes and top-level
# functions outside internal/ compile to unmangled JVM-public bytecode that
# javap cannot tell apart, so they stay in the dump: a conservative
# over-approximation, never a miss.
#
# The frozen file stores the sha256 of the dump followed by the dump itself:
# classes in LC_ALL=C order, members sorted within each class, so moving
# declarations or editing KDoc does not change the hash. On drift the two dumps
# are diffed as `<class>: <member>` lines.
set -euo pipefail
export LC_ALL=C

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

FROZEN='tools/sdk-api-surface.sha256'
JAR='sdk/build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar'
JAR_TASK=':sdk:syncReleaseLibJars'

usage() { sed -n '2,9p' "$0"; }

mode=check
build="${AMPHORA_SDK_API_NO_BUILD:+no}"
for arg in "$@"; do
    case "$arg" in
        check | --check) mode=check ;;
        --update) mode=update ;;
        --no-build) build=no ;;
        -h | --help)
            usage
            exit 0
            ;;
        *)
            echo "check-sdk-api.sh: unknown argument '$arg'" >&2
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
        echo "check-sdk-api.sh: '$1' not found (need a JDK on PATH or JAVA_HOME)" >&2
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
        echo 'check-sdk-api.sh: no SHA-256 tool found (need sha256sum or shasum)' >&2
        exit 2
    fi
}

if [ "$build" != no ]; then
    ./gradlew --quiet --console=plain "$JAR_TASK"
fi
if [ ! -f "$JAR" ]; then
    echo "check-sdk-api.sh: $JAR is missing; run ./gradlew $JAR_TASK or drop --no-build" >&2
    exit 2
fi

# Kotlin mangles `internal` members as `name$<module>`; the module is named by
# the jar's META-INF/<module>.kotlin_module.
module="$("$JARTOOL" tf "$JAR" | sed -n 's|^META-INF/\(.*\)\.kotlin_module$|\1|p' | head -n 1)"
if [ -z "$module" ]; then
    echo "check-sdk-api.sh: $JAR has no META-INF/*.kotlin_module" >&2
    exit 2
fi

# Prints the normalized ABI dump: one javap-style block per public class.
dump_abi() {
    local classes
    # shellcheck disable=SC2016 # literal `$` in class-name patterns
    classes="$(
        "$JARTOOL" tf "$JAR" |
            grep -E '^build/amphora/sdk/.*\.class$' |
            grep -vE '^build/amphora/sdk/internal/' |
            grep -vE '\$\$serializer\.class$|\$WhenMappings\.class$|\$\$inlined\$|ComposableSingletons\$|/R(\$[^/]*)?\.class$|/BuildConfig\.class$' |
            sed -e 's/\.class$//' -e 's|/|.|g' |
            sort
    )" || true
    [ -n "$classes" ] || {
        echo "check-sdk-api.sh: no build/amphora/sdk classes in $JAR" >&2
        exit 2
    }
    # shellcheck disable=SC2086 # one javap run over every class name (no spaces in class names)
    "$JAVAP" -public -constants -cp "$JAR" $classes |
        awk -v module="$module" '
            # Header: "public final class a.b.C<T> extends ... {"; javap also
            # prints non-public classes, whose members it hides: skip those.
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
                if (member == "$stable" || member ~ /^access\$/) next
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

# A block dump as "<class>: <line>" lines, so a diff names the class of every change.
flatten() {
    awk '
        /^[^ }]/ { name = $0; sub(/^.*(class|interface) /, "", name); sub(/[ <{].*$/, "", name); line = $0; sub(/ \{$/, "", line); print name ": " line; next }
        /^  / { line = $0; sub(/^ +/, "", line); print name ": " line }
    ' "$1"
}

tmp="$(mktemp "${TMPDIR:-/tmp}/sdk-api-surface.XXXXXX")"
trap 'rm -f "$tmp" "$tmp".*' EXIT
dump_abi >"$tmp"
hash="$(sha256_of "$tmp")"
classes="$(grep -c '^[^ }]' "$tmp" || true)"
members="$(grep -c '^  ' "$tmp" || true)"

if [ "$mode" = update ]; then
    {
        printf '# :sdk public binary API (javap -public -constants), frozen at 0.2.0 (M4 gate G1). Do not edit by hand.\n'
        printf '# Regenerate after an intentional change: tools/check-sdk-api.sh --update\n'
        printf 'sha256:%s\n' "$hash"
        cat "$tmp"
    } >"$FROZEN"
    printf 'check-sdk-api.sh: wrote %s (%s classes, %s members, sha256:%s)\n' \
        "$FROZEN" "$classes" "$members" "$hash"
    exit 0
fi

if [ ! -f "$FROZEN" ]; then
    echo "check-sdk-api.sh: $FROZEN is missing; run tools/check-sdk-api.sh --update" >&2
    exit 2
fi
frozen_hash="$(sed -n 's/^sha256://p' "$FROZEN" | head -n 1)"
if [ -z "$frozen_hash" ]; then
    echo "check-sdk-api.sh: $FROZEN has no 'sha256:' line; regenerate with --update" >&2
    exit 2
fi

if [ "$hash" = "$frozen_hash" ]; then
    printf 'check-sdk-api.sh: OK - %s classes, %s members, sha256:%s matches %s\n' \
        "$classes" "$members" "$hash" "$FROZEN"
    exit 0
fi

sed '1,/^sha256:/d' "$FROZEN" >"$tmp.frozen"
flatten "$tmp.frozen" >"$tmp.frozen.flat"
flatten "$tmp" >"$tmp.flat"
{
    echo 'check-sdk-api.sh: :sdk public binary API drifted (gate G1)'
    echo "  frozen  sha256:$frozen_hash"
    echo "  current sha256:$hash ($classes classes, $members members)"
    echo '  diff (- frozen / + current):'
    diff -U0 "$tmp.frozen.flat" "$tmp.flat" | grep -E '^[-+][^-+]' || true
    echo '  If this change is intentional, run: tools/check-sdk-api.sh --update'
} >&2
exit 1
