import java.io.IOException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Exercise the content checks on damaged copies of real JDK 21 release archives. */
class TestArtifactContents {
    private static final String SOURCE = "dev/spancase/core/contract/ContractResult.java";
    private static final String SUMMARY = "dev/spancase/junit/jupiter/package-summary.html";

    public static void main(String[] args) throws IOException {
        String version = args[0];
        var sources = new Archive("spancase-core", version, "-sources.jar");
        sources.reject(SOURCE, Files::delete, SOURCE);
        sources.reject(SOURCE, file -> Files.writeString(file, ""), SOURCE);
        var test = Path.of("spancase-core/src/test/java/dev/spancase/core/contract/ContractsTest.java");
        sources.reject(SOURCE, file -> Files.write(file, Files.readAllBytes(test)), SOURCE);

        var docs = new Archive("spancase-junit-jupiter", version, "-javadoc.jar");
        docs.reject(SUMMARY, Files::delete, SUMMARY);
        docs.reject("index.html", file -> breakLink(file, "window.location.replace('" + SUMMARY),
                "index.html redirect");
        docs.reject("index.html", file -> breakLink(file, "<a href=\"" + SUMMARY), "index.html link");
        docs.reject(SUMMARY, file -> breakLink(file, "href=\"SpanCaseExtension.html"), SUMMARY + " link");
        docs.reject("stylesheet.css", file -> Files.writeString(file, "/* replaced */"), "stylesheet.css");

        var overview = new Archive("spancase-core", version, "-javadoc.jar");
        overview.reject("index.html", file -> breakLink(file,
                "href=\"dev/spancase/core/contract/package-summary.html"), "index.html link");
    }

    private static void breakLink(Path file, String target) throws IOException {
        String original = Files.readString(file);
        if (!original.contains(target)) throw new AssertionError("Missing test link " + target);
        Files.writeString(file, original.replace(target, target + ".missing"));
    }

    @FunctionalInterface
    interface Change {
        void apply(Path file) throws IOException;
    }

    record Archive(String module, String version, String suffix) {
        void reject(String entry, Change change, String expected) throws IOException {
            var original = Path.of(module, "target", module + "-" + version + suffix);
            var copy = Files.createTempFile("spancase-", suffix);
            try {
                Files.copy(original, copy, StandardCopyOption.REPLACE_EXISTING);
                try (var archive = FileSystems.newFileSystem(copy)) {
                    change.apply(archive.getPath(entry));
                }
                try {
                    CheckArtifacts.checkContents(module, copy, suffix);
                } catch (IllegalStateException failure) {
                    if (!failure.getMessage().contains(expected)) throw failure;
                    System.out.println("Rejected " + module + " change to " + entry + " (" + expected + ")");
                    return;
                }
                throw new AssertionError("Accepted damaged " + original + " entry " + entry);
            } finally {
                Files.deleteIfExists(copy);
            }
        }
    }
}
