# Release signing and credential controls

**Production signing and publication are blocked.** The [verified Maven namespace](ADR/ADR-008-maven-publishing-identity.md) establishes publishing access. Signing identity approval is a separate decision. Only the [disposable rehearsal](releasing.md#rehearse-central-signing) is enabled.

| Public record | Status |
| --- | --- |
| Release identity and custodian | Awaiting maintainer approval |
| Full OpenPGP primary fingerprint | Unprovisioned |
| Signing subkey fingerprint and expiry dates (UTC) | Pending for both primary and subkey |
| Key service | Proposed `hkps://keyserver.ubuntu.com`, pending approval |
| Independent verifier and verification date | Pending |

## What the rehearsal proves

The [Maven GPG Plugin](https://maven.apache.org/plugins/maven-gpg-plugin/sign-mojo.html) runs at `verify` after classifier attachment. Only the parent and three libraries opt in. The profile requires a release version, `SPANCASE_SIGNING_PURPOSE=rehearsal`, a dedicated `GNUPGHOME` and a full primary fingerprint. Deployment is skipped. Ordinary builds and example tests need no secrets.

The [verifier](../scripts/verify-signatures.sh) checks the exact 13 detached signatures using GnuPG's machine-readable status in a new keyring. It checks the primary fingerprint even when a signing subkey made the signature. The rehearsal includes an unrelated public key so the wrong-signer test exercises that comparison. Only rehearsal mode accepts caller-supplied public keys and a fingerprint. Its output cannot authorise staging.

The two-argument production check must currently fail, even with a valid rehearsal repository and the test fingerprint in the environment.

```bash
bash scripts/verify-signatures.sh "$version" "$repo"
```

## Approve a production identity

1. Assign a release custodian and independent verifier. Agree on the exact public name, contact details suitable for permanent publication, expiry policy and a [Central-supported key service](https://central.sonatype.org/publish/requirements/gpg/). Keep the certification key offline. Use a dedicated expiring signing subkey. Store encrypted backups and a revocation certificate separately offline and test recovery in isolation.
2. Record both full fingerprints and expiry dates from the custodian over an authenticated channel. Obtain explicit approval for the public identity, full fingerprint, expiry and service before distributing the public certificate. Never send test certificates or private material to a key service.
3. Have the independent verifier retrieve the approved public certificate on a separate clean machine. Use the approved service and full primary fingerprint. Compare the identity, primary and signing subkey fingerprints, signing capability, validity and expiry with the approved record. Verify a fresh signed challenge supplied by the custodian. Stop on any mismatch, revocation, expiry or lookup failure.

```bash
(
  set -eu
  umask 077
  GNUPGHOME=$(mktemp -d)
  export GNUPGHOME
  trap 'gpgconf --kill all || true; rm -rf -- "$GNUPGHOME"' EXIT
  trap 'exit 1' HUP INT TERM
  gpg --batch --keyserver "$approved_service" --recv-keys "$approved_primary"
  gpg --with-subkey-fingerprint --list-keys "$approved_primary"
  gpg --batch --no-auto-key-retrieve --status-fd 1 --verify challenge.asc challenge
)
```

4. In a reviewed change, complete the public record, pin the independently checked primary fingerprint and service in the verifier, and require the same identity for production signing. Replace the temporary production lock tests with checks that real signatures pass and disposable signatures fail. Keep the production check independent of build inputs. Never derive its trust anchor from a release bundle, a workflow parameter or a Maven property. Publication still requires the later staging and publication approvals.

## Protected contexts required before staging

These are provisioning requirements. The current workflows request neither credential. Use separate [GitHub environments](https://docs.github.com/en/actions/reference/workflows-and-actions/deployments-and-environments) restricted to the reviewed release branch. Require independent reviewers, prevent self-approval and disable bypass. Verify those rules before adding secrets. Keep both sets of secrets out of repository and organisation scopes.

| Proposed environment | Owner | Permitted material and use |
| --- | --- | --- |
| `central-signing` | Signing custodian | Only the protected signing subkey and its unlock material for the signing step. No Portal credentials. |
| `central-upload` | Authorised Spancase publisher | Only the expiring [Portal token](https://central.sonatype.org/publish/generate-portal-token/) username and password for the upload step. No signing key. Treat the token as publication authority even for manual staging. |

- Record named owners, issuance, expiry and scheduled renewal dates in the private credential register. Arrange renewal reminders before expiry and review access after maintainer changes. Leave both contexts empty until their controls are verified.
- Use isolated ephemeral runners. Qualify code and run tests before unlocking signing material. Keep PRs, forks, documentation, example tests and rehearsals outside protected contexts. Require a reviewed commit and manual approvals. Only a checked bundle and its digest may cross to upload.
- Use a fresh private directory outside the checkout, Maven repository and caches. Import the signing subkey via standard input and prime a dedicated agent. Keep `bestPractices` enabled. Never pass secrets as arguments, log environment variables, enable tracing or run Maven in debug mode. Stop the agent and remove temporary files on success, failure or cancellation. Destroy the runner after forced termination.
- Inspect sanitised logs and allowlist evidence explicitly. Never archive a workspace, keyring, settings file, local repository, passphrase, recovery code, private key, token or derived authorisation header. Rehearsals have no evidence upload.

## Rotation and exposure

Before expiry, renew or replace the signing subkey using the offline primary. Redistribute the updated public certificate and repeat independent verification. For a new primary, repeat the full approval and pin review. Preserve historical public fingerprints and validity dates. Replace the Portal token separately, verify the new access and revoke the old token.

On suspected exposure, halt signing and staging, cancel affected runs and review any deployments before retrying. Revoke the affected subkey or primary using offline recovery material and distribute the revocation. Revoke exposed tokens in the Portal immediately, rotate affected credentials and remove compromised access. Secure incident records, restrict exposed logs and artifacts, identify affected releases and notify consumers. Resume only after independent verification of replacements and a clean rehearsal.
