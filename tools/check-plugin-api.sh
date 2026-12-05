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
JAR='plugin-api/build/intermediates/aar_main_jar/release/syncReleaseLibJars/classes.jar'
JAR_TASK=':plugin-api:syncReleaseLibJars'

usage() { sed -n '2,9p' "$0"; }

mode=check
build="${AMPHORA_PLUGIN_API_NO_BUILD:+no}"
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

tmp="$(mktemp "${TMPDIR:-/tmp}/plugin-api-surface.XXXXXX")"
trap 'rm -f "$tmp" "$tmp".*' EXIT
dump_abi >"$tmp"
hash="$(sha256_of "$tmp")"
classes="$(grep -c '^[^ }]' "$tmp" || true)"
members="$(grep -c '^  ' "$tmp" || true)"

if [ "$mode" = update ]; then
    {
        printf '# :plugin-api public binary API (javap -public -constants), frozen for Protocol v1.0 (M6-Plugin P2). Do not edit by hand.\n'
        printf '# Regenerate after an intentional append-only change: tools/check-plugin-api.sh --update\n'
        printf 'sha256:%s\n' "$hash"
        cat "$tmp"
    } >"$FROZEN"
    printf 'check-plugin-api.sh: wrote %s (%s classes, %s members, sha256:%s)\n' \
        "$FROZEN" "$classes" "$members" "$hash"
    exit 0
fi

if [ ! -f "$FROZEN" ]; then
    echo "check-plugin-api.sh: $FROZEN is missing; run tools/check-plugin-api.sh --update" >&2
    exit 2
fi
frozen_hash="$(sed -n 's/^sha256://p' "$FROZEN" | head -n 1)"
if [ -z "$frozen_hash" ]; then
    echo "check-plugin-api.sh: $FROZEN has no 'sha256:' line; regenerate with --update" >&2
    exit 2
fi

if [ "$hash" = "$frozen_hash" ]; then
    printf 'check-plugin-api.sh: OK - %s classes, %s members, sha256:%s matches %s\n' \
        "$classes" "$members" "$hash" "$FROZEN"
    exit 0
fi

sed '1,/^sha256:/d' "$FROZEN" >"$tmp.frozen"
flatten "$tmp.frozen" >"$tmp.frozen.flat"
flatten "$tmp" >"$tmp.flat"
{
    echo 'check-plugin-api.sh: :plugin-api public binary API drifted (M6-Plugin P2)'
    echo "  frozen  sha256:$frozen_hash"
    echo "  current sha256:$hash ($classes classes, $members members)"
    echo '  diff (- frozen / + current):'
    diff -U0 "$tmp.frozen.flat" "$tmp.flat" | grep -E '^[-+][^-+]' || true
    echo '  If this change is intentional (append-only per doc 17 §3.2), run: tools/check-plugin-api.sh --update'
} >&2
exit 1
