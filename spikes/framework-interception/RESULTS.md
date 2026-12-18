# SPAN-2: Framework interception results

**Status:** Feasibility demonstrated  
**Scope:** Java 21, LangChain4j 1.25.0, Spring AI 2.1.1  
**Run:** `mvn -q compile exec:java`

The executable spike uses in-process fake models and tools. It needs no model-provider credentials, network calls at runtime, Spring application context or external tool service. The dependency versions are pinned in `pom.xml`.

## Findings

### LangChain4j

- A `ChatModel` decorator can intercept `doChat(ChatRequest)` and either delegate to a model or return a recorded `ChatResponse`.
- An AI Service can receive tools through `ToolProvider`; its `ToolExecutor` is a direct seam for capturing arguments/results and substituting recorded results.
- The live run and replay both pass through the AI Service tool loop. Replay returns the recorded model response and tool result and does not invoke the live tool.
- `ToolExecutionRequest.id()` is available to the `ToolExecutor`.

### Spring AI

- A `ChatModel` decorator can intercept `call(Prompt)` and either delegate or return a recorded `ChatResponse`.
- `ToolCallback` provides a direct seam for capturing or substituting a tool result.
- With the low-level `ChatModel` API, the application owns the tool loop. Spring AI 2.x `ChatModel` returns tool-call requests; it does not execute them itself. A `ChatClient` uses `ToolCallingAdvisor` to manage that loop, so an adapter targeting `ChatClient` would need to intercept or replace its callback/tool-execution boundary as well.
- `ToolCallback.call(String)` receives arguments, but not the provider tool-call ID. The call ID is present on `AssistantMessage.ToolCall`. A Spring adapter must correlate the callback execution with its parent model response through the tool loop or execution manager; the callback alone is insufficient for that correlation.

## Tool-call IDs and replay

No ID rewrite was needed in the demonstrated replay path. Both adapters returned the recorded model response object, which retained the original tool-call ID (`provider-call-7` for LangChain4j and `spring-call-9` for Spring AI), then supplied the recorded tool result. Both runs completed with the expected answer and without calling the live model/tool during replay.

This does **not** make provider IDs suitable as SpanCase interaction identities. They are carried through the framework conversation and should be preserved when reconstructing it, but SpanCase should assign its own logical invocation identity. In particular, Spring AI's callback boundary does not expose the provider ID, so correlation must be maintained outside the callback.

## Architectural conclusion

The proposed core boundary can be represented in both frameworks without framework-specific types in the core:

```text
framework model decorator -> framework-neutral model exchange recorder/replayer
framework tool executor/callback -> framework-neutral tool exchange recorder/replayer
```

Framework adapters need different plumbing for tool-call correlation. LangChain4j supplies the ID to `ToolExecutor`; Spring AI requires correlation through the enclosing loop or tool manager. This is an adapter concern and does not require a core recording model tied to either framework.

## Limits of this spike

- Exchanges are kept in memory; no JSONL serialization, persistence, canonical matching or schema evolution is tested.
- The demonstration covers one sequential, non-streaming tool call and a final response.
- The Spring AI sample uses the low-level `ChatModel` path and calls the callback from a small caller-owned loop. It does not instrument `ChatClient`/`ToolCallingAdvisor` internals.
- No real provider adapter, retries, failures, parallel tools, memory, or framework-generated follow-up prompt behavior is exercised.

These limits leave event identity/matching and the durable recording format for SPAN-3/4/7 rather than treating this prototype as production design evidence.

## References

- [LangChain4j tool calling](https://docs.langchain4j.dev/tutorials/tools/)
- [Spring AI ChatModel tool calling](https://docs.spring.io/spring-ai/reference/tools/chatmodel.html)
- [Spring AI tool calling loop](https://docs.spring.io/spring-ai/reference/tools/loop.html)
