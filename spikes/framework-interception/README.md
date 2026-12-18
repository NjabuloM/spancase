# Framework interception spike

This disposable Java 21 spike checks whether SpanCase can sit at framework-neutral model and tool boundaries without a provider API key. It uses LangChain4j 1.25.0 and Spring AI 2.1.1, the stable versions listed by the official project documentation when this spike was created.

The experiment is deliberately small:

1. Decorate each framework's low-level chat model to capture a request/response pair and switch between delegate and recorded responses.
2. Put tool execution behind a named callback so the same seam can capture live results or substitute recorded results.
3. Return a recorded tool-call response during replay and check whether framework-generated IDs need rewriting.

This is a feasibility spike, not a production adapter. It uses the low-level model APIs so replay controls model substitution and the tool loop. [RESULTS.md](RESULTS.md) records the findings and limitations.

## Run

Requires Java 21 and Maven 3.9+:

```powershell
mvn -q compile exec:java
```

No model provider or external service is used. All model responses and tool results are deterministic in-process fakes.
