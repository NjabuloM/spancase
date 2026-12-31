# ADR-008: Maven publishing identity

**Status:** Accepted

**Date:** 2026-12-31

**Decision owners:** SpanCase maintainers

## Decision

Retain `dev.spancase` for the parent and libraries. It matches the original
[`0.1.0` source release](../releases/0.1.0.md), local installations and
[dependency examples](../../examples/customer-lookup/README.md#use-the-example-in-another-maven-project).
No migration is needed. Keep the Java packages, producer resource path and
historical recordings unchanged.

## Namespace verification

On 2026-12-31 the publisher's signed-in [Central Portal](https://central.sonatype.com/)
Publishing Settings listed `dev.spancase` as **Verified** under the
**Spancase** organisation. This confirms the publisher can access the
namespace. Only this summary is retained in the repository.

The maintainer completed [Sonatype namespace verification](https://central.sonatype.org/register/namespace/)
for `spancase.dev`. Google Public DNS returned four NS records and one TXT
record on 2026-12-31. Website deployment is independent.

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
