import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.jar.JarFile;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import javax.xml.xpath.XPathNodes;
import org.xml.sax.InputSource;

/** Check the effective reactor before staging or the installed libraries after clean install. */
class CheckArtifacts {
    // Independent of the POMs under test. A namespace change needs a maintainer decision (ADR-008).
    private static final String GROUP = "dev.spancase";
    private static final String PARENT = "spancase-parent";
    private static final List<String> LIBRARIES =
            List.of("spancase-core", "spancase-langchain4j", "spancase-junit-jupiter");

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("--coordinates")) {
            checkCoordinates(Path.of(args[1]));
            return;
        }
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
        for (var module : LIBRARIES) {
            var path = Path.of(module, "target", module + "-" + version + ".jar");
            var installed = repository.resolve(GROUP.replace('.', '/'))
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
                var metadata = "META-INF/maven/" + GROUP + "/" + module + "/pom.properties";
                coordinates.load(new ByteArrayInputStream(read(jar, metadata)));
                require(GROUP.equals(coordinates.getProperty("groupId"))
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
                System.out.println("Verified " + GROUP + ":" + module + ":" + version);
            }
        }
    }

    private static void checkCoordinates(Path effectivePom) throws Exception {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var reactor = factory.newDocumentBuilder().parse(effectivePom.toFile());
        var xpath = XPathFactory.newInstance().newXPath();
        var projects = xpath.evaluateExpression("/projects/project", reactor, XPathNodes.class);
        var seen = new HashSet<String>();
        for (var project : projects) {
            String id = xpath.evaluate("artifactId", project);
            if (id.isBlank() || !seen.add(id)) {
                throw new IllegalStateException("Missing or duplicate reactor artifactId: " + id);
            }
            checkGroup(id, xpath.evaluate("groupId", project));
            if (!id.equals(PARENT)) {
                require(PARENT.equals(xpath.evaluate("parent/artifactId", project)), effectivePom, id + " parent");
                checkGroup(id + " parent", xpath.evaluate("parent/groupId", project));
            }
            var dependencies = xpath.evaluateExpression(
                    "dependencies/dependency | dependencyManagement/dependencies/dependency",
                    project, XPathNodes.class);
            for (var dependency : dependencies) {
                String artifact = xpath.evaluate("artifactId", dependency);
                if (LIBRARIES.contains(artifact)) {
                    checkGroup(id + " dependency " + artifact, xpath.evaluate("groupId", dependency));
                }
            }
            System.out.println("Checked " + GROUP + ":" + id + ":" + xpath.evaluate("version", project));
        }
        var modules = xpath.evaluateExpression("/projects/project/modules/module", reactor, XPathNodes.class);
        if (!seen.contains(PARENT) || !seen.containsAll(LIBRARIES) || seen.size() != modules.size() + 1) {
            throw new IllegalStateException("Expected the full SpanCase reactor in " + effectivePom);
        }
    }

    private static void checkGroup(String location, String group) {
        if (!GROUP.equals(group)) {
            throw new IllegalStateException(location + " groupId: expected " + GROUP + ", found " + group);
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
