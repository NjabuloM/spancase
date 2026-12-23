package dev.spancase.core.recording;

import static dev.spancase.core.recording.RecordingException.Code.*;

import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Invocation;
import dev.spancase.core.event.Payload;
import dev.spancase.core.event.Payload.*;
import dev.spancase.core.recording.RecordingException.Context;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Scenario permissions. Keys must be explicitly safe. Embedded fields may require an additional
 * category, for example tool arguments in a model response. Paths use dot-separated safe names.
 */
public final class CapturePolicy {
    public enum Category {
        MODEL_REQUEST,
        MODEL_RESPONSE,
        TOOL_ARGUMENTS,
        TOOL_RESULT,
        FAILURE,
        FINAL_OUTPUT
    }

    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.:-]{0,255}");
    private static final Pattern SECRET =
            Pattern.compile(
                    "(?i)\\b(?:bearer|basic)\\s+\\S+|-----BEGIN [^-]*PRIVATE KEY-----|\\b(?:sk-|gh[pousr]_|github_pat_|AKIA)[a-z0-9_-]{8,}"
                            + "|(?:password|passwd|api[ _-]?key|access[ _-]?token|refresh[ _-]?token|secret|authorization|credentials?)[\"']?\\s*[:=]");
    private static final Pattern SECRET_NAME =
            Pattern.compile(
                    "^auth$|password|passwd|authorization|apikey|credential|secret|token|privatekey|cookie|authentication|authheader|accesskey");
    // A string-encoded object bypasses per-field selection. Adapters must supply structured fields.
    private static final Pattern OPAQUE_OBJECT = Pattern.compile("\\{\\s*\"|\\[\\s*\"");
    private static final Context UNKNOWN = new Context("unknown", "unknown", 0);

    private final Set<Category> enabled;
    private final Set<String> safeKeys;
    private final Map<String, Category> embedded;
    private final Set<String> paths;
    private final Map<String, Pattern> rules;

    public static CapturePolicy metadataOnly() {
        return new CapturePolicy(Set.of(), Set.of(), Map.of(), Set.of(), Map.of());
    }

    public CapturePolicy(
            Set<Category> enabled,
            Set<String> safeKeys,
            Map<String, Category> embedded,
            Set<String> redactedPaths,
            Map<String, String> textPatterns) {
        try {
            this.enabled = Set.copyOf(enabled);
            this.safeKeys = Set.copyOf(safeKeys);
            this.embedded = Map.copyOf(embedded);
            this.paths = Set.copyOf(redactedPaths);
            if (!this.safeKeys.containsAll(this.embedded.keySet()))
                throw UNKNOWN.error(CAPTURE_POLICY_ERROR);
            for (String path : paths) {
                for (String part : path.split("\\.", -1))
                    if (part.isBlank()) throw UNKNOWN.error(CAPTURE_POLICY_ERROR);
            }
            var compiled = new TreeMap<String, Pattern>();
            textPatterns.forEach(
                    (id, pattern) -> {
                        if (!safeLabel(id) || pattern.isBlank())
                            throw UNKNOWN.error(CAPTURE_POLICY_ERROR);
                        compiled.put(id, Pattern.compile(pattern));
                    });
            rules = Collections.unmodifiableMap(compiled);
            for (String id : compiled.keySet()) requireLabel(id, UNKNOWN);
        } catch (RuntimeException | StackOverflowError ignored) {
            throw UNKNOWN.error(CAPTURE_POLICY_ERROR);
        }
    }

    public Set<Category> enabled() {
        return enabled;
    }

    List<String> ruleIds() {
        var ids = new TreeSet<>(rules.keySet());
        ids.add("mandatory-v1");
        if (!paths.isEmpty()) ids.add("scenario-path");
        return List.copyOf(ids);
    }

    static boolean safeLabel(String value) {
        return value != null && LABEL.matcher(value).matches() && !SECRET.matcher(value).find();
    }

    private static String normal(String key) {
        return key.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private String blocked(String text) {
        if (SECRET.matcher(text).find()) return "mandatory-v1";
        for (var rule : rules.entrySet()) {
            if (rule.getValue().matcher(text).find()) return rule.getKey();
        }
        return null;
    }

    void requireLabel(String label, Context context) {
        if (label != null && optionalLabel(label) == null)
            throw context.error(CAPTURE_POLICY_ERROR);
    }

    /** Omit optional provider metadata that cannot be represented as a safe event label. */
    public String optionalLabel(String label) {
        try {
            return safeLabel(label) && blocked(label) == null ? label : null;
        } catch (RuntimeException | StackOverflowError ignored) {
            throw UNKNOWN.error(CAPTURE_POLICY_ERROR);
        }
    }

    /** Adapt model names that may be valid payload text but unsuitable as metadata labels. */
    public ExecutionEvent.Model modelTarget(String provider, String name, String inputProfile) {
        String label = name != null && LABEL.matcher(name).matches() ? name : null;
        return filterModel(new ExecutionEvent.Model(provider, label, inputProfile));
    }

    private ExecutionEvent.Model filterModel(ExecutionEvent.Model model) {
        var provider = optionalLabel(model.provider());
        var name = optionalLabel(model.name());
        var profile = optionalLabel(model.inputProfile());
        boolean withheld =
                model.metadataWithheld()
                        || !Objects.equals(provider, model.provider())
                        || !Objects.equals(name, model.name())
                        || !Objects.equals(profile, model.inputProfile());
        return new ExecutionEvent.Model(provider, name, profile, withheld);
    }

    /** Select payloads before an adapter inspects potentially sensitive or lazy values. */
    public boolean captures(ExecutionEvent.Kind kind) {
        return enabled.contains(category(kind));
    }

    /** Apply the same write policy at the boundary before retaining an event in memory. */
    public ExecutionEvent capture(ExecutionEvent event) {
        return apply(event, true, UNKNOWN);
    }

    static Category category(ExecutionEvent.Kind kind) {
        return switch (kind) {
            case MODEL_REQUEST -> Category.MODEL_REQUEST;
            case MODEL_RESPONSE -> Category.MODEL_RESPONSE;
            case TOOL_CALL -> Category.TOOL_ARGUMENTS;
            case TOOL_RESULT -> Category.TOOL_RESULT;
            case TOOL_ERROR, MODEL_ERROR -> Category.FAILURE;
            case FINAL_OUTPUT -> Category.FINAL_OUTPUT;
        };
    }

    ExecutionEvent apply(ExecutionEvent event, boolean writing, Context context) {
        try {
            Invocation invocation = event.invocation();
            requireLabel(event.scenarioId(), context);
            requireLabel(event.executionId(), context);
            requireLabel(event.eventId(), context);
            requireLabel(invocation.id(), context);
            requireLabel(invocation.parentId(), context);
            requireLabel(invocation.operation(), context);
            requireLabel(invocation.occurrenceKey(), context);
            if (event.trace() != null) {
                requireLabel(event.trace().traceId(), context);
                requireLabel(event.trace().spanId(), context);
            }
            var target = event.target();
            if (target instanceof ExecutionEvent.Tool tool) requireLabel(tool.name(), context);
            if (target instanceof ExecutionEvent.Model model) target = filterModel(model);
            Payload payload =
                    writing && !captures(event.kind())
                            ? new Omitted("capture-disabled")
                            : filter(event.payload(), "", writing, 0);
            return new ExecutionEvent(
                    event.scenarioId(),
                    event.executionId(),
                    event.eventId(),
                    event.sequence(),
                    invocation,
                    event.kind(),
                    event.provenance(),
                    target,
                    event.timestamp(),
                    event.duration(),
                    event.trace(),
                    payload);
        } catch (RuntimeException | StackOverflowError ignored) {
            throw context.error(CAPTURE_POLICY_ERROR);
        }
    }

    private Payload filter(Payload payload, String path, boolean writing, int depth) {
        if (depth > 64) throw UNKNOWN.error(CAPTURE_POLICY_ERROR);
        return switch (payload) {
            case Omitted ignored -> new Omitted("capture-disabled");
            case Redacted value -> new Redacted(trustedReason(value.ruleId()));
            case Scalar scalar -> {
                if (!(scalar.value() instanceof String text)) yield scalar;
                // A flattened message has no role. Only an explicit field category can classify it.
                String key = fieldName(path);
                if (messageField(key) && !embedded.containsKey(key))
                    yield new Redacted("mandatory-v1");
                if (OPAQUE_OBJECT.matcher(text).find()) yield new Redacted("mandatory-v1");
                String rule = blocked(text);
                yield rule == null ? scalar : new Redacted(rule);
            }
            case ArrayValue array ->
                    new ArrayValue(
                            array.items().stream()
                                    .map(child -> filter(child, path, writing, depth + 1))
                                    .toList());
            case ObjectValue object -> filterObject(object, path, writing, depth);
        };
    }

    private String trustedReason(String id) {
        return ruleIds().contains(id) || id.equals("unsafe-key") ? id : "withheld";
    }

    private static String fieldName(String path) {
        return path.substring(path.lastIndexOf('.') + 1);
    }

    private static boolean messageField(String key) {
        return switch (normal(key)) {
            case "message", "messages", "history", "messagehistory", "chathistory" -> true;
            default -> false;
        };
    }

    private static Category messageCategory(Payload role) {
        if (!(role instanceof Scalar scalar && scalar.value() instanceof String label)) return null;
        // Never turn an unknown role into a permitted one by stripping punctuation.
        return switch (label.strip().toLowerCase(Locale.ROOT)) {
            case "tool",
                    "function",
                    "toolresult",
                    "tool_result",
                    "tool-result",
                    "toolexecutionresult",
                    "tool_execution_result",
                    "tool-execution-result" ->
                    Category.TOOL_RESULT;
            case "assistant", "ai" -> Category.MODEL_RESPONSE;
            case "user", "system" -> Category.MODEL_REQUEST;
            default -> null;
        };
    }

    private Payload filterObject(ObjectValue object, String path, boolean writing, int depth) {
        Payload role = object.fields().get("role");
        boolean message = role != null || messageField(fieldName(path));
        if (message) {
            Category category = messageCategory(role);
            if (category == null) return new Redacted("mandatory-v1");
            if (writing && !enabled.contains(category)) return new Omitted("capture-disabled");
        }
        var fields = new HashMap<String, Payload>();
        var withheld = new HashSet<String>();
        object.withheld().forEach(id -> withheld.add(trustedReason(id)));
        object.fields()
                .forEach(
                        (key, child) -> {
                            if (!safeKeys.contains(key)
                                    || !safeLabel(key)
                                    || key.contains(".")
                                    || blocked(key) != null
                                    || SECRET_NAME.matcher(normal(key)).find()) {
                                withheld.add("unsafe-key");
                                return;
                            }
                            String field = path.isEmpty() ? key : path + "." + key;
                            if (paths.stream()
                                    .anyMatch(p -> field.equals(p) || field.endsWith("." + p))) {
                                fields.put(key, new Redacted("scenario-path"));
                            } else if (writing && disabled(key)) {
                                fields.put(key, new Omitted("capture-disabled"));
                            } else {
                                fields.put(key, filter(child, field, writing, depth + 1));
                            }
                        });
        // A scenario rule can also remove the classification evidence during filtering.
        if (message && !(fields.get("role") instanceof Scalar)) return new Redacted("mandatory-v1");
        return new ObjectValue(fields, withheld);
    }

    private boolean disabled(String key) {
        if (embedded.containsKey(key) && !enabled.contains(embedded.get(key))) return true;
        Category required =
                switch (normal(key)) {
                    case "arguments",
                            "toolarguments",
                            "toolcalls",
                            "toolrequests",
                            "toolexecutionrequests",
                            "functioncall" ->
                            Category.TOOL_ARGUMENTS;
                    case "toolresult",
                            "toolresults",
                            "tooloutput",
                            "toolresponse",
                            "toolexecutionresult" ->
                            Category.TOOL_RESULT;
                    case "modelrequest", "modelrequests" -> Category.MODEL_REQUEST;
                    case "modelresponse", "modelresponses", "assistant" -> Category.MODEL_RESPONSE;
                    case "failure", "error", "exception" -> Category.FAILURE;
                    case "finaloutput" -> Category.FINAL_OUTPUT;
                    default -> null;
                };
        return required != null && !enabled.contains(required);
    }
}
