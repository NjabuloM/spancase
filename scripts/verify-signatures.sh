#!/usr/bin/env bash
# Verify a Maven repository (or extracted bundle) independently of the signing agent.
set -euo pipefail
umask 077
export LC_ALL=C

fail() { echo "Signature check failed: $1" >&2; exit 1; }

[[ $# == 2 || ( $# == 5 && $3 == --rehearsal ) ]] ||
    fail 'usage: verify-signatures.sh VERSION REPOSITORY [--rehearsal PRIMARY_FINGERPRINT PUBLIC_KEYS]'
version=$1
group=$2/dev/spancase
[[ $version =~ ^[0-9][0-9A-Za-z._-]*$ && ${version^^} != *SNAPSHOT* ]] || fail 'expected a release version'

# Replace only after independent keyserver verification and review (docs/signing.md).
# Never take the production trust anchor from the build or its environment.
readonly approved=UNPROVISIONED
expected=$approved
mode=production
if [[ $# == 5 ]]; then
    mode=rehearsal
    expected=$4
fi
[[ $expected =~ ^[0-9A-F]{40}$ ]] || fail "no approved $mode primary fingerprint"

home=$(mktemp -d)
cleanup() {
    gpgconf --homedir "$home" --kill all 2>/dev/null || true
    rm -rf -- "$home"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
gpg=(gpg --no-options --homedir "$home" --batch --no-auto-key-retrieve)
if [[ $mode == production ]]; then
    "${gpg[@]}" --keyserver hkps://keyserver.ubuntu.com --recv-keys "$expected" 2>/dev/null ||
        fail 'cannot retrieve approved public key'
else
    "${gpg[@]}" --import "$5" 2>/dev/null || fail 'cannot import rehearsal public keys'
fi

verify() {
    local file=$1 sig=$1.asc status primary
    [[ -f $file && ! -L $file ]] || fail "missing primary file $file"
    [[ -f $sig && ! -L $sig ]] || fail "missing signature $sig"
    awk '{sub(/\r$/, "")}
         NR == 1 && $0 == "-----BEGIN PGP SIGNATURE-----" {start=1}
         /^-----BEGIN / {blocks++}
         END {exit !(start && blocks == 1 && $0 == "-----END PGP SIGNATURE-----")}' "$sig" ||
        fail "invalid ASCII armour $sig"
    status=$("${gpg[@]}" --status-fd 1 --verify "$sig" "$file" 2>/dev/null) ||
        fail "invalid signature $sig"
    # GnuPG DETAILS: VALIDSIG field 3 is the actual signer, field 12 its primary.
    # Require GOODSIG too. Expired/revoked keys can still yield VALIDSIG.
    primary=$(awk '
        $1 == "[GNUPG:]" && $2 == "GOODSIG" {good++}
        $1 == "[GNUPG:]" && $2 == "VALIDSIG" {valid++; key=$12; type=$11}
        END {if (good != 1 || valid != 1 || type != "00") exit 1; print key}
    ' <<< "$status") || fail "invalid signature status $sig"
    [[ $primary == "$expected" ]] || fail "wrong signer $sig"
}

for module in spancase-parent spancase-core spancase-langchain4j spancase-junit-jupiter; do
    stem="$group/$module/$version/$module-$version"
    verify "$stem.pom"
    if [[ $module != spancase-parent ]]; then
        verify "$stem.jar"
        verify "$stem-sources.jar"
        verify "$stem-javadoc.jar"
    fi
done
count=$(find "$group" -name '*.asc' -print | wc -l)
[[ $count -eq 13 ]] || fail 'unexpected signature inventory'
echo "Verified 13 $mode signatures for $version against primary fingerprint $expected"
