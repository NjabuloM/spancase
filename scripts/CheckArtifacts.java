import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarFile;
import javax.xml.xpath.XPathFactory;
import org.xml.sax.InputSource;

/** Run from the repository root with JDK 21 after Maven clean install. */
class CheckArtifacts {
    public static void main(String[] args) throws Exception {
        String version;
        try (var pom = Files.newInputStream(Path.of("pom.xml"))) {
            version = XPathFactory.newInstance()
                    .newXPath()
                    .evaluate("/*[local-name()='project']/*[local-name()='version']", new InputSource(pom))
                    .strip();
        }
        if (version.isBlank() || args.length > 1 || (args.length == 1 && !version.equals(args[0]))) {
            throw new IllegalStateException("Check the release version in pom.xml (" + version + ")");
        }
        var defaultRepo = Path.of(System.getProperty("user.home"), ".m2", "repository");
        var repository = Path.of(System.getProperty("maven.repo.local", defaultRepo.toString()));
        for (var module : List.of("spancase-core", "spancase-langchain4j", "spancase-junit-jupiter")) {
            var path = Path.of(module, "target", module + "-" + version + ".jar");
            var installed = repository.resolve("dev/spancase")
                    .resolve(module)
                    .resolve(version)
                    .resolve(path.getFileName());
            if (!Files.isRegularFile(installed)) {
                throw new IllegalStateException("Missing installed JAR " + installed);
            }
            long mismatch = Files.mismatch(path, installed);
            if (mismatch != -1) {
                throw new IllegalStateException(path + " differs from " + installed + " at byte " + mismatch);
            }
            try (var jar = new JarFile(path.toFile())) {
                var attributes = jar.getManifest().getMainAttributes();
                require(version.equals(attributes.getValue("Implementation-Version")), path, "Implementation-Version");
                var coordinates = new Properties();
                var metadata = "META-INF/maven/dev.spancase/" + module + "/pom.properties";
                coordinates.load(new ByteArrayInputStream(read(jar, metadata)));
                require("dev.spancase".equals(coordinates.getProperty("groupId"))
                        && module.equals(coordinates.getProperty("artifactId"))
                        && version.equals(coordinates.getProperty("version")), path, "Maven coordinates");
                for (var file : List.of("LICENSE", "NOTICE")) {
                    var original = Files.readAllBytes(Path.of(file));
                    require(original.length > 0 && Arrays.equals(original, read(jar, "META-INF/" + file)), path, file);
                }
                if (module.equals("spancase-core")) {
                    var producer = read(jar, "dev/spancase/core/recording/producer-version.txt");
                    require(version.equals(new String(producer, StandardCharsets.UTF_8).strip()),
                            path, "producer version");
                }
                System.out.println("Verified dev.spancase:" + module + ":" + version);
            }
        }
    }

    private static byte[] read(JarFile jar, String name) throws IOException {
        var entry = jar.getJarEntry(name);
        if (entry == null) throw new IllegalStateException(jar.getName() + " lacks " + name);
        try (var stream = jar.getInputStream(entry)) {
            return stream.readAllBytes();
        }
    }

    private static void require(boolean valid, Path jar, String field) {
        if (!valid) throw new IllegalStateException(jar + " has incorrect " + field);
    }
}
