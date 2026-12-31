# ADR-008: Maven publishing identity

**Status:** Proposed. Namespace verified. Publisher access still needs confirmation.

**Date:** 2026-12-30

**Decision owners:** SpanCase maintainers

## Decision

Retain `dev.spancase` for the parent and libraries. It matches the original
[`0.1.0` source release](../releases/0.1.0.md), local installations and
[dependency examples](../../examples/customer-lookup/README.md#use-the-example-in-another-maven-project).
No migration is needed. Keep the Java packages, producer resource path and
historical recordings unchanged.

## Namespace verification

On 2026-12-31 the [SpanCase maintainer](https://github.com/NjabuloM/spancase)
reported completing [Sonatype namespace verification](https://central.sonatype.org/register/namespace/)
for `dev.spancase` using `spancase.dev`. Google Public DNS returned four
NS records and one TXT record for the domain that day. This supersedes
the negative DNS responses on 2026-12-30. The Portal confirmation is the
evidence of domain control. Website deployment is independent.

The controlling Central account or organisation and the intended publisher's
access still need confirmation. Keep staging blocked until both are recorded.

## Public checks on 2026-12-31

Under `https://repo.maven.apache.org/maven2/dev/spancase/<artifactId>/` we
checked `maven-metadata.xml` and `0.2.0/<artifactId>-0.2.0.pom`. A control request for
the [Maven 3.9.11 POM](https://repo.maven.apache.org/maven2/org/apache/maven/maven/3.9.11/maven-3.9.11.pom)
returned HTTP 200.

| Intended coordinate | Release metadata | Proposed 0.2.0 POM |
| --- | --- | --- |
| `dev.spancase:spancase-parent` | HTTP 404 | HTTP 404 |
| `dev.spancase:spancase-core` | HTTP 404 | HTTP 404 |
| `dev.spancase:spancase-langchain4j` | HTTP 404 | HTTP 404 |
| `dev.spancase:spancase-junit-jupiter` | HTTP 404 | HTTP 404 |

No release was visible at those paths. Public results cannot establish
namespace ownership or reveal unpublished deployments. Recheck all four
coordinates and the Portal before staging. Stop on unresolved ownership,
conflicting deployments, an occupied version or an inconclusive check.

## Before staging

1. Sign in to the [Central Portal](https://central.sonatype.com/) as the intended
   publisher. Check the controlling organisation, verified status, publishing
   access and any pending deployments. Resolve conflicting claims with Central
   Support. Keep screenshots, keys, credentials and recovery material out of Git.
2. Repeat the public inventory for the proposed version and run the
   [coordinate preflight](../releasing.md#check-maven-coordinates) on the
   candidate. It checks the parent, libraries and examples locally. Only
   the parent and three libraries are intended for Central.

## Maintain access

- Assign responsibility for domain renewal, keep the registrar billing and
  recovery contacts current and review expiry before each release.
- Protect registrar, DNS, sign-in provider and Central access with MFA where
  available. Store recovery codes privately. Recover the sign-in account
  first, then have an authorised administrator restore namespace access.
  Escalate loss of administrator access to Central Support.
- On departure, transfer administrative responsibility before removing access.
  Review [organisation and namespace permissions](https://central.sonatype.org/publish/publish-portal-organizations/),
  remove the departing publisher's access, revoke or rotate affected tokens
  and review release environment permissions. Confirm the remaining publisher
  can still access the verified namespace.
