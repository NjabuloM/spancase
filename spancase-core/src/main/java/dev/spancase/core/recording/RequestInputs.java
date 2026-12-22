package dev.spancase.core.recording;

import static java.nio.charset.StandardCharsets.UTF_8;

import dev.spancase.core.event.EventJson;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Payload;
import dev.spancase.core.event.Payload.*;
import java.util.*;

/** Canonical comparison inputs. Never transform the payload retained for reconstruction. */
final class RequestInputs {
    private RequestInputs() {}

    static boolean comparable(ExecutionEvent event) {
        return event.kind() == ExecutionEvent.Kind.MODEL_REQUEST
                && !((ExecutionEvent.Model) event.target()).metadataWithheld()
                && event.payload().availability() == Availability.CAPTURED;
    }

    static String fingerprint(ExecutionEvent event, Set<String> paths) {
        if (!comparable(event)) throw new IllegalArgumentException("Incomplete model request");
        var model = (ExecutionEvent.Model) event.target();
        // Frame independently encoded components to preserve the payload's full nesting budget.
        String tuple =
                "["
                        + EventJson.writePayload(new Scalar(model.inputProfile()))
                        + ","
                        + EventJson.writePayload(new Scalar(model.provider()))
                        + ","
                        + EventJson.writePayload(new Scalar(model.name()))
                        + ","
                        + canonical(event.payload(), paths)
                        + "]";
        return Manifest.sha(tuple.getBytes(UTF_8));
    }

    static String canonical(Payload payload, Set<String> paths) {
        if (payload.availability() != Availability.CAPTURED)
            throw new IllegalArgumentException("Incomplete comparison input");
        return EventJson.writePayload(paths.isEmpty() ? payload : normalize(payload, "", paths));
    }

    private static Payload normalize(Payload payload, String path, Set<String> paths) {
        if (payload instanceof Scalar && paths.contains(path)) return new Scalar(null);
        if (payload instanceof ObjectValue object) {
            var fields = new HashMap<String, Payload>();
            object.fields()
                    .forEach(
                            (key, child) ->
                                    fields.put(key, normalize(child, path + "/" + key, paths)));
            return new ObjectValue(fields, Set.of());
        }
        if (payload instanceof ArrayValue array) {
            var items = new ArrayList<Payload>();
            for (Payload child : array.items())
                items.add(normalize(child, path + "/" + items.size(), paths));
            return new ArrayValue(items);
        }
        return payload;
    }
}
