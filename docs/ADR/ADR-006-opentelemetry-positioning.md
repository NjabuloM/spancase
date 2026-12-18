# ADR-006: OpenTelemetry's Role in SpanCase

**Status:** Accepted  
**Date:** 2026-12-18  
**Decision owners:** SpanCase maintainers

## Context

SpanCase is a Java-first agent testing framework providing deterministic replay, behavioural contracts and regression analysis.

OpenTelemetry was initially considered a central architectural characteristic of the project.

However, SpanCase's primary capabilities require explicit control over model and tool interactions, including:

- Capturing model requests and responses.
- Capturing tool invocations and results.
- Replacing live interactions with recorded responses.
- Evaluating execution behaviour against contracts.
- Comparing new executions against approved baselines.

OpenTelemetry provides observability and trace correlation capabilities but does not inherently provide these testing and interaction-substitution mechanisms.

Making OpenTelemetry a required foundation would introduce an unnecessary dependency for developers who want to use SpanCase purely as a testing framework.

## Decision

OpenTelemetry is an optional interoperability integration, not a required product foundation.

SpanCase will maintain:

1. An independent execution event model.
2. An independent recording and replay format.
3. Framework-level model and tool interception mechanisms.
4. Independent behavioural contract and comparison engines.

The core framework must operate without an OpenTelemetry SDK, collector or observability backend.

OpenTelemetry integration may subsequently provide:

- Trace and span correlation.
- Observability interoperability.
- Export of relevant execution metadata.
- Compatibility with existing distributed tracing infrastructure.
- Optional consumption of existing agent instrumentation.

OpenTelemetry-specific classes must not be introduced into the core domain model.

Optional correlation metadata may be preserved using framework-neutral representations.

## Consequences

### Positive consequences

- SpanCase remains usable without observability infrastructure.
- Core testing semantics are independent of OpenTelemetry.
- Framework adapters remain responsible for authoritative interaction capture and replay substitution.
- Additional observability integrations can be developed independently.
- The project maintains a clearer separation between testing and observability responsibilities.

### Negative consequences

- SpanCase must maintain its own execution event model and recording format.
- Some trace correlation capabilities may need additional integration work.
- Framework adapters must explicitly capture interactions rather than relying exclusively on existing telemetry.
- The project cannot assume that arbitrary OpenTelemetry instrumentation provides sufficient information for deterministic replay.

### Architectural constraints

- `spancase-core` must not depend on OpenTelemetry libraries.
- Recording and replay must work without an OpenTelemetry SDK or collector.
- OpenTelemetry must not be the authoritative storage mechanism for recordings.
- OpenTelemetry spans must not be assumed to provide complete model and tool interaction payloads.
- Framework-level interception remains the authoritative source of replayable interactions.

## Alternatives considered

### Option A: OpenTelemetry as a required foundation

Use OpenTelemetry spans and semantic conventions as the primary execution model and recording mechanism.

Rejected because observability instrumentation does not inherently provide the interaction substitution required for replay, and would unnecessarily couple the testing framework to an observability dependency.

### Option B: OpenTelemetry as an optional interoperability integration

Maintain an independent testing and recording model while supporting optional OpenTelemetry interoperability.

Accepted because it preserves the testing framework's independence while allowing integration with existing enterprise observability infrastructure.

### Option C: No OpenTelemetry integration

Avoid OpenTelemetry entirely and maintain an isolated testing and execution model.

Rejected because trace correlation and compatibility with existing observability infrastructure offer meaningful value to enterprise engineering teams.

## Decision summary

SpanCase is an agent testing framework, not an OpenTelemetry-based observability product.

OpenTelemetry complements SpanCase but does not define or underpin its core testing capabilities.