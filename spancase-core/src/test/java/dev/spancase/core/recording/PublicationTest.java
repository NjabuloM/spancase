package dev.spancase.core.recording;

import static dev.spancase.core.event.ExecutionEvent.Outcome.SUCCEEDED;
import static dev.spancase.core.recording.RecordingException.Code.*;
import static dev.spancase.core.recording.RecordingStore.Storage.EXTERNAL;
import static dev.spancase.core.recording.RecordingStoreTest.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PublicationTest {
    @Test
    void danglingDestinationAndSymlinkedPayloadAreNeverFollowed() throws Exception {
        var directory = Files.createDirectories(root.resolve("demo/recordings"));
        Path link = directory.resolve("same");
        try {
            Files.createSymbolicLink(link, root.resolve("missing"));
        } catch (FileSystemException unavailable) {
            org.junit.jupiter.api.Assumptions.assumeFalse(
                    System.getProperty("os.name").startsWith("Windows"),
                    "Creating symbolic links requires a Windows privilege or developer mode");
            throw unavailable;
        }
        assertEquals(RECORDING_ID_COLLISION.name(), publish(root, "a"));
        assertTrue(Files.isSymbolicLink(link));
        Files.delete(link);
        assertEquals("a", publish(root, "a"));
        Path payload = directory.resolve("same/payloads/2.txt");
        Path outside = Files.move(payload, root.resolve("outside"));
        Files.createSymbolicLink(payload, outside);
        fails(RECORDING_INVALID, () -> store(root).load("same"));
    }

    @TempDir Path root;

    private static String publish(Path root, String run) {
        try {
            return store(root).record("same", run, SUCCEEDED, pair(run), EXTERNAL).executionId();
        } catch (RecordingException failure) {
            return failure.code().name();
        }
    }

    private void checkWinner(String first, String second) throws Exception {
        var candidate = store(root).load("same");
        String winner = candidate.executionId();
        assertTrue(Set.of("a", "b").contains(winner));
        assertEquals(Set.of(winner, RECORDING_ID_COLLISION.name()), Set.of(first, second));
        assertEquals(pair(winner), candidate.events());
        try (var entries = Files.list(root.resolve("demo/recordings"))) {
            assertEquals(
                    List.of(".spancase-publish.lock", "same"),
                    entries.map(p -> p.getFileName().toString()).sorted().toList());
        }
    }

    @Test
    void threadsPublishOneIntactCandidate() throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var a =
                    pool.submit(
                            () -> {
                                start.await();
                                return publish(root, "a");
                            });
            var b =
                    pool.submit(
                            () -> {
                                start.await();
                                return publish(root.resolve("."), "b");
                            });
            checkWinner(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS));
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]);
        String run = args[1];
        Files.createFile(root.resolve(run + ".ready"));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!Files.exists(root.resolve("go"))) {
            if (System.nanoTime() > deadline) throw new TimeoutException();
            Thread.sleep(10);
        }
        Files.writeString(root.resolve(run + ".result"), publish(root, run));
    }

    private Process worker(String run) throws Exception {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath =
                System.getProperty(
                        "surefire.test.class.path", System.getProperty("java.class.path"));
        return new ProcessBuilder(
                        java,
                        "-cp",
                        classpath,
                        PublicationTest.class.getName(),
                        root.toString(),
                        run)
                .inheritIO()
                .start();
    }

    @Test
    void separateJvmsPublishOneIntactCandidate() throws Exception {
        var a = worker("a");
        var b = worker("b");
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!Files.exists(root.resolve("a.ready"))
                    || !Files.exists(root.resolve("b.ready"))) {
                assertTrue(a.isAlive() && b.isAlive() && System.nanoTime() < deadline);
                Thread.sleep(10);
            }
            Files.createFile(root.resolve("go"));
            for (var child : List.of(a, b)) {
                assertTrue(child.waitFor(45, TimeUnit.SECONDS));
                assertEquals(0, child.exitValue());
            }
            checkWinner(
                    Files.readString(root.resolve("a.result")),
                    Files.readString(root.resolve("b.result")));
        } finally {
            a.destroyForcibly();
            b.destroyForcibly();
        }
    }

    @Test
    void unavailableLockAbortsBeforeCollisionCheck() throws Exception {
        var directory = Files.createDirectories(root.resolve("demo/recordings"));
        Files.createDirectory(directory.resolve(".spancase-publish.lock"));
        var existing = Files.writeString(directory.resolve("same"), "preserve");
        assertEquals(PUBLICATION_LOCK_UNAVAILABLE.name(), publish(root, "a"));
        assertEquals("preserve", Files.readString(existing));
    }

    @Test
    void existingEmptyDirectoryIsNeverReplaced() throws Exception {
        var destination = Files.createDirectories(root.resolve("demo/recordings/same"));
        assertEquals(RECORDING_ID_COLLISION.name(), publish(root, "a"));
        try (var entries = Files.list(destination)) {
            assertEquals(0, entries.count());
        }
    }

    @Test
    void unavailableAtomicMoveHasNoCopyFallback() throws Exception {
        var directory = Files.createDirectories(root.resolve("demo/recordings")).toRealPath();
        try (var zip =
                FileSystems.newFileSystem(root.resolve("archive.zip"), Map.of("create", "true"))) {
            var staged = Files.createDirectory(zip.getPath("/stage"));
            fails(
                    RECORDING_ATOMIC_MOVE_UNSUPPORTED,
                    () ->
                            Publication.publish(
                                    directory,
                                    staged,
                                    new RecordingException.Context("demo", "same", 0)));
            assertTrue(Files.isDirectory(staged));
            assertFalse(Files.exists(directory.resolve("same")));
        }
    }

    @Test
    void gitCheckoutsRetainEventAndPayloadBytes() throws Exception {
        var repo = Files.createDirectory(root.resolve("repo"));
        Files.copy(Path.of("..", ".gitattributes"), repo.resolve(".gitattributes"));
        var saved = store(repo).record("same", "run", SUCCEEDED, pair("run"), EXTERNAL);
        git(repo, "init", "--quiet");
        git(
                repo,
                "-c",
                "core.autocrlf=false",
                "add",
                "--",
                ".gitattributes",
                "demo/recordings/same");
        for (String setting : List.of("true", "false")) {
            var checkout = root.resolve(setting);
            git(
                    repo,
                    "-c",
                    "core.autocrlf=" + setting,
                    "checkout-index",
                    "--all",
                    "--prefix=" + checkout.toString().replace('\\', '/') + "/");
            assertEquals(saved, store(checkout).load("same"));
            for (String file : List.of("events.jsonl", "payloads/1.json", "payloads/2.txt")) {
                String path = "demo/recordings/same/" + file;
                assertEquals(-1, Files.mismatch(repo.resolve(path), checkout.resolve(path)));
            }
        }
    }

    private static void git(Path root, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-C", root.toString()));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).redirectErrorStream(true).start();
        assertTrue(process.waitFor(30, TimeUnit.SECONDS));
        assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes()));
    }
}
