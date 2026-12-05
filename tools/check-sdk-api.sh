#!/usr/bin/env bash
# M4 gate G1: the :sdk public API surface is frozen at app.amphora:amphora-sdk:0.2.0.
#
#   tools/check-sdk-api.sh           verify the surface still matches the frozen hash (CI)
#   tools/check-sdk-api.sh --update  regenerate tools/sdk-api-surface.sha256 after an
#                                    intentional public API change
#
# Surface definition (same counting rule as docs/research/16-SDK-PUBLIC-API-AUDIT.md
# section 2): every explicit `public` declaration signature line in
# sdk/src/main/kotlin/app/amphora/sdk/, excluding internal/; the module compiles
# with -Xexplicit-api=strict so every public declaration carries the keyword.
# Each entry is `<file path>:<trimmed signature line>`; entries are sorted in
# LC_ALL=C order, so moving declarations or adding KDoc does not change the hash.
# The frozen file stores the sha256 of that listing followed by the listing
# itself: the hash is what is compared, the listing is what is diffed on failure.
set -euo pipefail
export LC_ALL=C

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

SDK_DIR='sdk/src/main/kotlin/app/amphora/sdk'
FROZEN='tools/sdk-api-surface.sha256'
PUBLIC_DECL_RE='^[[:space:]]*(@[A-Za-z0-9_]+[[:space:]]+)*public([[:space:]]|$)'

list_surface() {
    find "$SDK_DIR" -path '*/internal' -prune -o -type f -name '*.kt' -print |
        sort |
        while IFS= read -r f; do
            grep -hE "$PUBLIC_DECL_RE" "$f" |
                sed -e 's/^[[:space:]]*//' -e 's/[[:space:]]*$//' -e "s|^|$f:|" || true
        done | sort
}

sha256_of() {
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$1" | cut -d ' ' -f 1
    elif command -v shasum >/dev/null 2>&1; then
        shasum -a 256 "$1" | cut -d ' ' -f 1
    elif command -v python3 >/dev/null 2>&1; then
        python3 -c 'import hashlib, sys; print(hashlib.sha256(open(sys.argv[1], "rb").read()).hexdigest())' "$1"
    else
        echo 'check-sdk-api.sh: no SHA-256 tool found (need sha256sum, shasum or python3)' >&2
        exit 2
    fi
}

case "${1:-check}" in
    check | --check) ;;
    --update)
        tmp="$(mktemp "${TMPDIR:-/tmp}/sdk-api-surface.XXXXXX")"
        trap 'rm -f "$tmp"' EXIT
        list_surface >"$tmp"
        hash="$(sha256_of "$tmp")"
        count="$(wc -l <"$tmp" | tr -d ' ')"
        {
            printf '# :sdk public API surface, frozen at 0.2.0 (M4 gate G1). Do not edit by hand.\n'
            printf '# Regenerate after an intentional change: tools/check-sdk-api.sh --update\n'
            printf 'sha256:%s\n' "$hash"
            cat "$tmp"
        } >"$FROZEN"
        printf 'check-sdk-api.sh: wrote %s (%s declarations, sha256:%s)\n' "$FROZEN" "$count" "$hash"
        exit 0
        ;;
    -h | --help)
        sed -n '2,11p' "$0"
        exit 0
        ;;
    *)
        echo "check-sdk-api.sh: unknown argument '$1' (use --update or no argument)" >&2
        exit 2
        ;;
esac

if [ ! -f "$FROZEN" ]; then
    echo "check-sdk-api.sh: $FROZEN is missing; run tools/check-sdk-api.sh --update" >&2
    exit 2
fi

frozen_hash="$(sed -n 's/^sha256://p' "$FROZEN" | head -n 1)"
if [ -z "$frozen_hash" ]; then
    echo "check-sdk-api.sh: $FROZEN has no 'sha256:' line; regenerate with --update" >&2
    exit 2
fi

tmp="$(mktemp "${TMPDIR:-/tmp}/sdk-api-surface.XXXXXX")"
trap 'rm -f "$tmp"' EXIT
list_surface >"$tmp"
hash="$(sha256_of "$tmp")"
count="$(wc -l <"$tmp" | tr -d ' ')"

if [ "$hash" = "$frozen_hash" ]; then
    printf 'check-sdk-api.sh: OK - %s public declarations, sha256:%s matches %s\n' \
        "$count" "$hash" "$FROZEN"
    exit 0
fi

frozen_listing="$(mktemp "${TMPDIR:-/tmp}/sdk-api-surface-frozen.XXXXXX")"
trap 'rm -f "$tmp" "$frozen_listing"' EXIT
sed '1,/^sha256:/d' "$FROZEN" >"$frozen_listing"
{
    echo 'check-sdk-api.sh: :sdk public API surface drifted (gate G1)'
    echo "  frozen  sha256:$frozen_hash"
    echo "  current sha256:$hash ($count declarations)"
    echo '  diff (- frozen / + current):'
    diff -u "$frozen_listing" "$tmp" | tail -n +3 || true
    echo '  If this change is intentional, run: tools/check-sdk-api.sh --update'
} >&2
exit 1
