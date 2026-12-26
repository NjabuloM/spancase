package dev.spancase.core.recording;

import static dev.spancase.core.recording.RecordingException.Code.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

import dev.spancase.core.recording.RecordingException.Context;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/** Shared by all publishers in a scenario. The lock file outlives individual publications. */
final class Publication {
    private static final ConcurrentHashMap<Path, Gate> MUTEXES = new ConcurrentHashMap<>();

    private static final class Gate {
        final ReentrantLock mutex = new ReentrantLock();
        // Count holders and waiters only inside the per-path map computation.
        int users;
    }

    private Publication() {}

    static void publish(Path directory, Path staged, Context context) {
        locked(
                directory,
                context,
                () -> {
                    Path destination = directory.resolve(context.recording());
                    try {
                        Files.readAttributes(
                                destination, BasicFileAttributes.class, NOFOLLOW_LINKS);
                        throw context.error(RECORDING_ID_COLLISION);
                    } catch (NoSuchFileException absent) {
                        // Only a definite absence permits publication, including on providers that
                        // replace.
                    } catch (IOException | SecurityException error) {
                        throw context.error(RECORDING_IO_ERROR);
                    }
                    try {
                        Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE);
                    } catch (AtomicMoveNotSupportedException
                            | UnsupportedOperationException error) {
                        throw context.error(RECORDING_ATOMIC_MOVE_UNSUPPORTED);
                    } catch (FileAlreadyExistsException error) {
                        throw context.error(RECORDING_ID_COLLISION);
                    } catch (IOException | SecurityException error) {
                        throw context.error(RECORDING_IO_ERROR);
                    }
                });
    }

    static void locked(Path directory, Context context, Runnable publish) {
        Gate gate =
                MUTEXES.compute(
                        directory,
                        (key, current) -> {
                            Gate entry = current == null ? new Gate() : current;
                            entry.users++;
                            return entry;
                        });
        gate.mutex.lock();
        try (FileChannel channel =
                        FileChannel.open(
                                directory.resolve(".spancase-publish.lock"),
                                StandardOpenOption.CREATE,
                                StandardOpenOption.WRITE,
                                NOFOLLOW_LINKS);
                FileLock lock = channel.lock()) {
            if (!lock.isValid() || lock.isShared())
                throw context.error(PUBLICATION_LOCK_UNAVAILABLE);
            publish.run();
        } catch (RecordingException error) {
            throw error;
        } catch (IOException | RuntimeException error) {
            throw context.error(PUBLICATION_LOCK_UNAVAILABLE);
        } finally {
            gate.mutex.unlock();
            MUTEXES.compute(directory, (key, current) -> --current.users == 0 ? null : current);
        }
    }
}
