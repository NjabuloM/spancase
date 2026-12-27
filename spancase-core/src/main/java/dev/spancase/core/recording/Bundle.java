package dev.spancase.core.recording;

import static dev.spancase.core.recording.Manifest.*;
import static dev.spancase.core.recording.RecordingException.Code.*;
import static java.nio.charset.StandardCharsets.UTF_8;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE_NEW;

import dev.spancase.core.event.EventJson;
import dev.spancase.core.event.ExecutionEvent;
import dev.spancase.core.event.Payload;
import dev.spancase.core.recording.RecordingException.Context;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

final class Bundle {
    private static final String SEAL = "manifest.json";
    private static final String PAYLOADS = "payloads";
    private final Context context;
    private final CapturePolicy policy;

    Bundle(Context context, CapturePolicy policy) {
        this.context = context;
        this.policy = policy;
    }

    void write(
            Path stage,
            String executionId,
            ExecutionEvent.Outcome outcome,
            List<ExecutionEvent> events,
            boolean external,
            Instant created)
            throws IOException {
        List<Reference> references = new ArrayList<>();
        List<Fingerprint> fingerprints = new ArrayList<>();
        Path stream = stage.resolve(STREAM);
        try (var output = Files.newBufferedWriter(stream, UTF_8, CREATE_NEW)) {
            for (int i = 0; i < events.size(); i++) {
                var event = events.get(i);
                var payload = event.payload();
                var location = context.at(i + 1);
                try {
                    boolean complete = payload.availability() == Payload.Availability.CAPTURED;
                    String reference = null;
                    if (external && complete) {
                        if (references.isEmpty()) Files.createDirectory(stage.resolve(PAYLOADS));
                        // Canonical validation also applies to raw UTF-8 text.
                        String json = EventJson.writePayload(payload);
                        boolean text =
                                payload instanceof Payload.Scalar scalar
                                        && scalar.value() instanceof String;
                        reference = PAYLOADS + "/" + (i + 1) + (text ? ".txt" : ".json");
                        String content = text ? (String) ((Payload.Scalar) payload).value() : json;
                        Path path = stage.resolve(reference);
                        Files.writeString(path, content, UTF_8, CREATE_NEW);
                        references.add(
                                new Reference(i + 1, reference, sha(Files.readAllBytes(path))));
                    }
                    if (RequestInputs.comparable(event))
                        fingerprints.add(
                                new Fingerprint(i + 1, RequestInputs.fingerprint(event, Set.of())));
                    output.write(EventJson.write(event, reference));
                    output.write('\n');
                } catch (EventJson.CodecException failure) {
                    throw location.codec(failure);
                } catch (IOException failure) {
                    throw location.error(RECORDING_IO_ERROR);
                }
            }
        }
        var seal =
                new Manifest(
                        "spancase",
                        EventJson.CURRENT_VERSION,
                        context.scenario(),
                        context.recording(),
                        executionId,
                        "spancase-core",
                        producerVersion(),
                        created.toString(),
                        "VALID",
                        outcome,
                        STREAM,
                        events.size(),
                        sha(Files.readAllBytes(stream)),
                        List.of(),
                        "1",
                        policy.enabled().stream().sorted().toList(),
                        policy.ruleIds(),
                        references,
                        fingerprints,
                        fingerprints.isEmpty() ? null : IDENTITY);
        Files.write(stage.resolve(SEAL), seal.encode(), CREATE_NEW);
    }

    // Use the same Maven version in exploded test classes and in a packaged library.
    private static String producerVersion() throws IOException {
        try (var source = Bundle.class.getResourceAsStream("producer-version.txt")) {
            if (source == null) throw new IOException("Missing SpanCase producer version");
            return new String(source.readAllBytes(), UTF_8).strip();
        }
    }

    record Snapshot(Recording recording, String schemaVersion) {}

    Recording read(Path directory) {
        return snapshot(directory).recording();
    }

    Snapshot snapshot(Path directory) {
        try {
            if (Files.notExists(directory, NOFOLLOW_LINKS))
                throw context.error(RECORDING_INCOMPLETE);
            if (!Files.isDirectory(directory, NOFOLLOW_LINKS)
                    || !directory.toRealPath().equals(directory))
                throw context.error(RECORDING_INVALID);
            Manifest m =
                    Manifest.decode(
                            utf8(bytes(directory.resolve(SEAL), context), context), context);
            policy.requireLabel(m.executionId(), context);
            byte[] stream = bytes(directory.resolve(STREAM), context);
            if (!sha(stream).equals(m.eventsSha256())) throw context.error(RECORDING_INVALID);
            var refs = new HashMap<Integer, Reference>();
            var expected = new HashSet<String>();
            for (var ref : m.payloads()) {
                String base = PAYLOADS + "/" + ref.event();
                if (ref.event() < 1
                        || ref.event() > m.eventCount()
                        || !digest(ref.sha256())
                        || (!(base + ".txt").equals(ref.path())
                                && !(base + ".json").equals(ref.path()))
                        || refs.put(ref.event(), ref) != null)
                    throw context.error(RECORDING_INVALID);
                expected.add(ref.path().substring(PAYLOADS.length() + 1));
            }
            var hashes = new HashMap<Integer, String>();
            for (var fp : m.requestFingerprints()) {
                if (fp.event() < 1
                        || fp.event() > m.eventCount()
                        || !digest(fp.sha256())
                        || hashes.put(fp.event(), fp.sha256()) != null)
                    throw context.error(RECORDING_INVALID);
            }
            if (!refs.isEmpty()) {
                Path folder = directory.resolve(PAYLOADS);
                Context location = context.at(Collections.min(refs.keySet()));
                if (Files.notExists(folder, NOFOLLOW_LINKS))
                    throw location.error(RECORDING_PAYLOAD_UNAVAILABLE);
                if (!Files.isDirectory(folder, NOFOLLOW_LINKS)
                        || !folder.toRealPath().equals(folder))
                    throw location.error(RECORDING_INVALID);
            }

            List<ExecutionEvent> events = new ArrayList<>();
            Map<Long, String> usable = new HashMap<>();
            int start = 0;
            while (start < stream.length) {
                int number = events.size() + 1;
                var location = context.at(number);
                int end = start;
                while (end < stream.length && stream[end] != '\n') {
                    if (stream[end] == '\r') throw location.error(RECORDING_INVALID);
                    end++;
                }
                if (end == start || end == stream.length) throw location.error(RECORDING_INVALID);
                String line = utf8(ByteBuffer.wrap(stream, start, end - start), location);
                if (line.startsWith("\uFEFF")) throw location.error(RECORDING_INVALID);
                try {
                    var ref = refs.get(number);
                    Payload external = ref == null ? null : payload(directory, ref, location);
                    var raw =
                            EventJson.read(
                                    line,
                                    m.schemaVersion(),
                                    Set.of(),
                                    ref == null ? null : ref.path(),
                                    external);
                    if (!m.enabledCategories().contains(CapturePolicy.category(raw.kind()))
                            && !(raw.payload() instanceof Payload.Omitted))
                        throw location.error(RECORDING_INVALID);
                    events.add(raw);
                } catch (EventJson.CodecException error) {
                    throw location.codec(error);
                }
                start = end + 1;
            }
            if (events.size() != m.eventCount()) throw context.error(RECORDING_INVALID);
            checkEntries(
                    directory,
                    refs.isEmpty() ? Set.of(SEAL, STREAM) : Set.of(SEAL, STREAM, PAYLOADS));
            if (!refs.isEmpty()) checkEntries(directory.resolve(PAYLOADS), expected);
            // Check request/outcome targets before masking could hide conflicting labels.
            EventSequence.validate(events, m.executionId(), context);
            for (int i = 0; i < events.size(); i++) {
                var location = context.at(i + 1);
                var raw = events.get(i);
                var event = policy.apply(raw, false, location);
                events.set(i, event);
                String stored = hashes.get(i + 1);
                if (stored == null) continue;
                if (!RequestInputs.comparable(raw)) throw location.error(RECORDING_INVALID);
                if (!IDENTITY.equals(m.matching())
                        || !RequestInputs.comparable(event)
                        || !event.equals(raw)) continue;
                try {
                    if (!stored.equals(RequestInputs.fingerprint(event, Set.of())))
                        throw location.error(RECORDING_INVALID);
                    usable.put(event.sequence(), stored);
                } catch (EventJson.CodecException error) {
                    throw location.codec(error);
                }
            }
            return new Snapshot(
                    new Recording(
                            m.scenarioId(),
                            m.recordingId(),
                            m.executionId(),
                            m.outcome(),
                            events,
                            usable),
                    m.schemaVersion());
        } catch (RecordingException failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw context.error(RECORDING_INVALID);
        }
    }

    private void checkEntries(Path directory, Set<String> expected) throws IOException {
        try (var entries = Files.newDirectoryStream(directory)) {
            for (Path entry : entries)
                if (!expected.contains(entry.getFileName().toString()))
                    throw context.error(RECORDING_INVALID);
        }
    }

    private static Payload payload(Path directory, Reference ref, Context location) {
        byte[] content = bytes(directory.resolve(ref.path()), location);
        if (!sha(content).equals(ref.sha256())) throw location.error(RECORDING_INVALID);
        String text = utf8(content, location);
        Payload payload;
        if (ref.path().endsWith(".txt")) {
            payload = new Payload.Scalar(text);
            EventJson.writePayload(payload);
        } else {
            payload = EventJson.readPayload(text);
        }
        if (payload.availability() != Payload.Availability.CAPTURED)
            throw location.error(RECORDING_INVALID);
        return payload;
    }

    private static byte[] bytes(Path path, Context location) {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) {
            if (Files.notExists(path, NOFOLLOW_LINKS))
                throw location.error(
                        location.event() == 0
                                ? RECORDING_INCOMPLETE
                                : RECORDING_PAYLOAD_UNAVAILABLE);
            throw location.error(RECORDING_INVALID);
        }
        try (var input = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            return input.readAllBytes();
        } catch (IOException failure) {
            throw location.error(RECORDING_IO_ERROR);
        }
    }

    private static String utf8(byte[] bytes, Context context) {
        return utf8(ByteBuffer.wrap(bytes), context);
    }

    private static String utf8(ByteBuffer bytes, Context context) {
        try {
            return UTF_8.newDecoder().decode(bytes).toString();
        } catch (CharacterCodingException failure) {
            throw context.error(RECORDING_INVALID);
        }
    }
}
