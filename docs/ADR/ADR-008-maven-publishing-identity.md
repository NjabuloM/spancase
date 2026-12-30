# ADR-008: Maven publishing identity

**Status:** Proposed. Central staging is blocked pending domain and publisher verification.

**Date:** 2026-12-30

**Decision owners:** SpanCase maintainers

## Decision

Retain `dev.spancase` for the parent and libraries. It matches the original
[`0.1.0` source release](../releases/0.1.0.md), local installations and
[dependency examples](../../examples/customer-lookup/README.md#use-the-example-in-another-maven-project).
No migration is needed. Keep the Java packages, producer resource path and
historical recordings unchanged.

The maintainers of [NjabuloM/spancase](https://github.com/NjabuloM/spancase)
coordinate releases. The Central organisation controlling `dev.spancase` and
the intended publisher's access remain unconfirmed. A GitHub namespace would
change consumer coordinates and requires a separate maintainer decision.

## Public checks on 2026-12-30

Google Public DNS returned `NXDOMAIN` for the NS and TXT queries at
`spancase.dev`. Cloudflare also returned `NXDOMAIN` for TXT. Domain control
remains unverified. No authenticated Central Portal status was available.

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

## Complete verification

1. Establish control of `spancase.dev`. In the [Central Portal](https://central.sonatype.com/),
   sign in as the intended publisher and inspect the namespace and organisation.
   Resolve any conflicting claim with Central Support before proceeding.
2. For a new claim, follow [Sonatype's namespace procedure](https://central.sonatype.org/register/namespace/).
   Request `dev.spancase` and add the assigned TXT value at the exact domain
   `spancase.dev`. Confirm the value resolves publicly before requesting
   verification. Website deployment is independent.
3. Confirm **Verified** and the publisher's permission in the owning organisation.
   Update this decision with the public organisation or account name, namespace,
   date and permission confirmation. Keep account screenshots, keys, credentials
   and recovery material out of Git.
4. Run the [coordinate preflight](../releasing.md#check-maven-coordinates) on
   the candidate. It checks the parent, libraries and examples locally.
   Only the parent and three libraries are intended for Central.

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
