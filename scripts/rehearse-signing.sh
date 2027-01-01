#!/usr/bin/env bash
# Run from a disposable release-version checkout. Never supply real credentials.
set -euo pipefail
umask 077
export LC_ALL=C
[[ $# == 2 && -d $2 && ! -e $2/dev/spancase ]] ||
    { echo 'Usage: rehearse-signing.sh VERSION ISOLATED_REPOSITORY (without dev/spancase)' >&2; exit 1; }
version=$1
repo=$(cd "$2" && pwd -P)
if command -v cygpath >/dev/null; then
    # Git Bash launches native Java, which in turn launches Git's MSYS GnuPG.
    export MSYS2_ENV_CONV_EXCL=GNUPGHOME
    repo=$(cygpath -am "$repo")
fi
local_repo="-Dmaven.repo.local=$repo"
maven=(./mvnw -B -ntp "$local_repo" -Pcentral-release)
modules=:spancase-parent,:spancase-core,:spancase-langchain4j,:spancase-junit-jupiter
work=$(mktemp -d)
export GNUPGHOME="$work/signer"
cleanup() {
    gpgconf --kill all 2>/dev/null || true
    rm -rf -- "$work"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
mkdir "$GNUPGHOME"
unset MAVEN_GPG_PASSPHRASE MAVEN_GPG_KEY

expect_failure() {
    local reason=$1
    shift
    if "$@" > "$work/failure.log" 2>&1 || ! grep -Fq "$reason" "$work/failure.log"; then
        echo "Expected failure containing '$reason'" >&2
        exit 1
    fi
    echo "Rejected as expected: $reason"
}

export SPANCASE_SIGNING_PURPOSE=rehearsal
# No access to a default signer, even if one exists outside this temporary home.
expect_failure 'maven-gpg-plugin:' env SPANCASE_SIGNING_FINGERPRINT=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA \
    "${maven[@]}" -N clean verify

# A certification-only primary tests verification of a bound signing subkey.
generate() {
    gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 0 "$@" <<< ''
}
generate --quick-gen-key 'SpanCase rehearsal <rehearsal@example.invalid>' rsa2048 cert 1d
fingerprint=$(gpg --batch --with-colons --list-keys | awk -F: '$1=="fpr" {print $10}')
generate --quick-add-key "$fingerprint" rsa2048 sign 1d
export SPANCASE_SIGNING_FINGERPRINT="$fingerprint"
expect_failure 'SPANCASE_SIGNING_PURPOSE' env SPANCASE_SIGNING_PURPOSE=production "${maven[@]}" -N validate

"${maven[@]}" org.apache.maven.plugins:maven-help-plugin:3.6.0:effective-pom -Doutput=target/effective-pom.xml
java scripts/CheckArtifacts.java --coordinates target/effective-pom.xml
"${maven[@]}" -pl "$modules" clean install
java "$local_repo" scripts/CheckArtifacts.java --release "$version"

# Include the second public key so a good signature from the wrong primary is tested.
generate --quick-gen-key 'Other signer <other@example.invalid>' rsa2048 sign 1d
gpg --batch --export > "$work/public.gpg"
verify=(bash scripts/verify-signatures.sh "$version")
rehearsal=(--rehearsal "$fingerprint" "$work/public.gpg")
"${verify[@]}" "$repo" "${rehearsal[@]}"
expect_failure 'no approved production primary fingerprint' "${verify[@]}" "$repo"

# Only mutate copies. Check each rejection independently.
mkdir "$work/copy"
cp -R "$repo/dev" "$work/copy/"
check=("${verify[@]}" "$work/copy" "${rehearsal[@]}")
parent="$work/copy/dev/spancase/spancase-parent/$version/spancase-parent-$version.pom"
sources="$work/copy/dev/spancase/spancase-core/$version/spancase-core-$version-sources.jar"
cp "$parent" "$work/original"
printf '!' | dd of="$parent" bs=1 count=1 conv=notrunc 2>/dev/null
expect_failure "invalid signature $parent.asc" "${check[@]}"
mv "$work/original" "$parent"
mv "$sources.asc" "$work/original.asc"
expect_failure "missing signature $sources.asc" "${check[@]}"
mv "$work/original.asc" "$sources.asc"
gpg --batch --yes --local-user other@example.invalid --armor --detach-sign "$parent"
expect_failure "wrong signer $parent.asc" "${check[@]}"
