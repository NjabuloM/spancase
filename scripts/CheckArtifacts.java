import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import javax.xml.xpath.XPathNodes;
import org.w3c.dom.Document;

/** Check reactor coordinates, installed binaries, or the 13 primary files of a Central candidate. */
class CheckArtifacts {
    // Independent of the POMs under test. A namespace change needs a maintainer decision (ADR-008).
    private static final String GROUP = "dev.spancase";
    private static final String PARENT = "spancase-parent";
    private static final Map<String, String> API = Map.of(
            "spancase-core", "dev/spancase/core/contract/Contracts",
            "spancase-langchain4j", "dev/spancase/langchain4j/LangChain4jCapture",
            "spancase-junit-jupiter", "dev/spancase/junit/jupiter/SpanCaseExtension");
    private static final List<String> LIBRARIES = API.keySet().stream().sorted().toList();

    public static void main(String[] args) throws Exception {
        if (args.length == 2 && args[0].equals("--coordinates")) {
            checkCoordinates(Path.of(args[1]));
            return;
        }
        boolean release = args.length == 2 && args[0].equals("--release");
        String version = XPathFactory.newInstance().newXPath()
                .evaluate("/project/version", parse(Path.of("pom.xml"))).strip();
        if (release) {
            if (!version.equals(args[1]) || !version.matches("[0-9][0-9A-Za-z._-]*")
                    || version.toUpperCase(Locale.ROOT).contains("SNAPSHOT")
                    || System.getProperty("maven.repo.local", "").isBlank()) {
                throw new IllegalArgumentException("Use --release <non-snapshot version> matching pom.xml"
                        + " with -Dmaven.repo.local=<isolated repository>");
            }
        } else if (version.isBlank() || args.length > 1 || (args.length == 1 && !version.equals(args[0]))) {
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
            checkInstalled(path, installed);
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
        if (release) checkRelease(repository.toAbsolutePath(), version);
    }

    // The release check runs against an isolated repository after clean install.
    private static void checkRelease(Path repository, String version) throws Exception {
        var group = repository.resolve(GROUP.replace('.', '/'));
        var expected = new HashSet<Path>();
        var poms = new LinkedHashMap<String, Path>();
        for (var module : Stream.concat(Stream.of(PARENT), LIBRARIES.stream()).toList()) {
            var dir = group.resolve(module).resolve(version);
            var stem = module + "-" + version;
            var pom = dir.resolve(stem + ".pom");
            expected.add(pom);
            poms.put(module, pom);
            checkInstalled(module.equals(PARENT) ? Path.of("pom.xml") : Path.of(module, "pom.xml"), pom);
            if (module.equals(PARENT)) continue;

            for (String suffix : List.of(".jar", "-sources.jar", "-javadoc.jar")) {
                var installed = dir.resolve(stem + suffix);
                expected.add(installed);
                var built = Path.of(module, "target", installed.getFileName().toString());
                if (!suffix.equals(".jar")) checkInstalled(built, installed);
                checkContents(module, installed, suffix);
            }
        }
        try (var files = Files.walk(group)) {
            files.filter(Files::isRegularFile)
                    .filter(p -> p.toString().endsWith(".pom") || p.toString().endsWith(".jar"))
                    .forEach(p -> require(expected.contains(p), p, "release inventory entry"));
        }
        for (var entry : poms.entrySet()) {
            checkPublishedPom(repository, entry.getKey(), version, entry.getValue());
        }
        System.out.println("Verified " + expected.size() + " primary files for " + GROUP + ":" + version);
    }

    private static void checkInstalled(Path built, Path installed) throws IOException {
        if (!Files.isRegularFile(installed)) throw new IllegalStateException("Missing installed file " + installed);
        if (!Files.isRegularFile(built)) throw new IllegalStateException("Missing build output " + built);
        long mismatch = Files.mismatch(built, installed);
        if (mismatch != -1) {
            throw new IllegalStateException(built + " differs from " + installed + " at byte " + mismatch);
        }
    }

    private static Set<String> productionSources(Path root) throws IOException {
        var names = new TreeSet<String>();
        try (var files = Files.walk(root)) {
            files.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".java"))
                    .forEach(file -> names.add(root.relativize(file).toString().replace('\\', '/')));
        }
        return names;
    }

    private static boolean matchesFile(JarFile jar, String name, Path root) throws IOException {
        var file = root.resolve(name);
        return Files.isRegularFile(file) && Files.size(file) > 0
                && Arrays.equals(Files.readAllBytes(file), read(jar, name));
    }

    private static void checkJavadoc(JarFile jar, Path path, String api) throws IOException {
        int split = api.lastIndexOf('/') + 1;
        String type = api.substring(split);
        String summary = api.substring(0, split) + "package-summary.html";
        String index = new String(read(jar, "index.html"), StandardCharsets.UTF_8);
        // JDK 21 lists packages on the overview or redirects straight to a single package.
        require(index.contains("<title>") && index.contains("<html")
                && index.contains("<a href=\"" + summary + "\""), path, "index.html link to " + summary);
        if (index.contains("index-redirect-page")) {
            require(index.contains("rel=\"canonical\" href=\"" + summary + "\"")
                    && index.contains("window.location.replace('" + summary + "')")
                    && index.contains("content=\"0;" + summary + "\""), path, "index.html redirect to " + summary);
        }
        String packagePage = new String(read(jar, summary), StandardCharsets.UTF_8);
        require(packagePage.contains("<a href=\"" + type + ".html\""), path, summary + " link to " + type);
        String classes = new String(read(jar, "allclasses-index.html"), StandardCharsets.UTF_8);
        require(classes.contains("<a href=\"" + api + ".html\""), path, "class index link to " + type);
        String page = new String(read(jar, api + ".html"), StandardCharsets.UTF_8);
        require(page.contains("<title>" + type + " ") && page.contains(">public ")
                && page.contains("class=\"type-signature\""), path, api + ".html");
    }

    static void checkContents(String module, Path path, String suffix) throws IOException {
        String api = API.get(module);
        String metadata = "META-INF/maven/" + GROUP + "/" + module + "/";
        var sources = Path.of(module, "src/main/java");
        Set<String> missingSources = suffix.equals("-sources.jar") ? productionSources(sources) : Set.of();
        var docs = Path.of(module, "target/reports/apidocs");
        var entries = new HashSet<String>();
        try (var jar = new JarFile(path.toFile())) {
            if (suffix.equals("-javadoc.jar")) checkJavadoc(jar, path, api);
            for (var entry : jar.stream().filter(e -> !e.isDirectory()).toList()) {
                String name = entry.getName();
                require(entries.add(name) && !name.contains("..") && !name.contains("\\")
                        && !name.startsWith("/") && !name.contains(":"), path, "archive entry " + name);
                if (name.equals("META-INF/MANIFEST.MF") || name.equals(metadata + "pom.properties")
                        || name.equals(metadata + "pom.xml")) continue;
                boolean allowed = switch (suffix) {
                    case "-sources.jar" -> missingSources.remove(name) && matchesFile(jar, name, sources);
                    case "-javadoc.jar" -> !name.contains("recordings/")
                            && (name.equals("element-list") || name.matches("legal/[A-Z_]+")
                                    || name.matches(".+\\.(html|js|css|png|svg|md)"))
                            && matchesFile(jar, name, docs);
                    default -> name.equals("META-INF/LICENSE") || name.equals("META-INF/NOTICE")
                            || (name.startsWith("dev/spancase/") && name.endsWith(".class")
                                    && Files.isRegularFile(Path.of(module, "target/classes").resolve(name)))
                            || (module.equals("spancase-core")
                                    && name.equals("dev/spancase/core/recording/producer-version.txt"));
                };
                require(allowed, path, "archive contents: " + name);
            }
            if (suffix.equals("-sources.jar")) {
                if (!missingSources.isEmpty()) throw new IllegalStateException(path + " lacks " + missingSources);
                require(entries.contains(api + ".java"), path, api + ".java");
            } else if (suffix.equals(".jar")) {
                require(read(jar, api + ".class").length > 0, path, api + ".class");
            }
        }
        System.out.println("Inspected " + path.getFileName() + " for " + api);
    }

    private static void checkPublishedPom(Path repository, String module, String version, Path pom)
            throws Exception {
        var raw = parse(pom);
        var xpath = XPathFactory.newInstance().newXPath();
        boolean parent = module.equals(PARENT);
        require(module.equals(xpath.evaluate("/project/artifactId", raw)), pom, "artifactId");
        for (var field : List.of("groupId", "version")) {
            var value = xpath.evaluate("/project/" + field, raw);
            String expected = field.equals("groupId") ? GROUP : version;
            require(expected.equals(value) || (!parent && value.isEmpty()), pom, field);
        }
        if (parent) {
            require(xpath.evaluate("/project/parent", raw).isBlank(), pom, "parent");
        } else {
            require(PARENT.equals(xpath.evaluate("/project/parent/artifactId", raw))
                    && GROUP.equals(xpath.evaluate("/project/parent/groupId", raw))
                    && version.equals(xpath.evaluate("/project/parent/version", raw))
                    && xpath.evaluate("/project/parent/relativePath", raw).isEmpty(), pom, "parent reference");
        }

        var model = effectivePom(repository, module, pom);
        String projectUrl = "https://github.com/NjabuloM/spancase";
        var metadata = Map.ofEntries(
                Map.entry("groupId", GROUP),
                Map.entry("artifactId", module),
                Map.entry("version", version),
                Map.entry("url", projectUrl),
                Map.entry("licenses/license/name", "Apache License, Version 2.0"),
                Map.entry("licenses/license/url", "https://www.apache.org/licenses/LICENSE-2.0"),
                Map.entry("developers/developer/url", projectUrl + "/graphs/contributors"),
                Map.entry("scm/url", projectUrl),
                Map.entry("scm/connection", "scm:git:" + projectUrl + ".git"),
                Map.entry("scm/developerConnection", "scm:git:ssh://git@github.com/NjabuloM/spancase.git"),
                Map.entry("scm/tag", "v" + version));
        for (var field : metadata.entrySet()) {
            require(field.getValue().equals(xpath.evaluate("/project/" + field.getKey(), model)),
                    pom, field.getKey());
        }
        String packaging = xpath.evaluate("/project/packaging", model);
        require(parent ? packaging.equals("pom") : packaging.isEmpty() || packaging.equals("jar"),
                pom, "packaging");
        for (String key : List.of("name", "description", "developers/developer/name", "developers/developer/id")) {
            var value = xpath.evaluate("/project/" + key, model);
            require(!value.isBlank() && !value.contains("${"), pom, key);
        }
        String dependencies =
                "/project/dependencies/dependency | /project/dependencyManagement/dependencies/dependency";
        for (var dependency : xpath.evaluateExpression(dependencies, model, XPathNodes.class)) {
            String id = xpath.evaluate("artifactId", dependency);
            for (var key : List.of("groupId", "artifactId", "version")) {
                String value = xpath.evaluate(key, dependency);
                require(!value.isBlank() && !value.contains("${")
                        && !value.toUpperCase(Locale.ROOT).endsWith("-SNAPSHOT"),
                        pom, id + " dependency " + key);
            }
            if (LIBRARIES.contains(id) || GROUP.equals(xpath.evaluate("groupId", dependency))) {
                require(LIBRARIES.contains(id) && GROUP.equals(xpath.evaluate("groupId", dependency))
                        && version.equals(xpath.evaluate("version", dependency)), pom, id + " dependency");
            }
        }
        System.out.println("Resolved " + pom.getFileName() + " with tag v" + version);
    }

    // Resolve the installed POM offline, outside the reactor. The checkout must not
    // be able to supply a missing parent or inherited project metadata.
    private static Document effectivePom(Path repository, String module, Path pom) throws Exception {
        var output = Path.of("target", "release-check", module + ".xml").toAbsolutePath();
        Files.createDirectories(output.getParent());
        Files.deleteIfExists(output);
        var wrapper = System.getProperty("os.name").startsWith("Windows") ? "mvnw.cmd" : "mvnw";
        var process = new ProcessBuilder(Path.of(wrapper).toAbsolutePath().toString(),
                "-B", "-q", "-o", "-N", "-Dmaven.repo.local=" + repository, "-f", pom.toString(),
                "org.apache.maven.plugins:maven-help-plugin:3.6.0:effective-pom", "-Doutput=" + output)
                .inheritIO().start();
        require(process.waitFor() == 0 && Files.isRegularFile(output), pom, "offline model resolution");
        return parse(output);
    }

    private static Document parse(Path pom) throws Exception {
        var factory = DocumentBuilderFactory.newDefaultInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        return factory.newDocumentBuilder().parse(pom.toFile());
    }

    private static void checkCoordinates(Path effectivePom) throws Exception {
        var reactor = parse(effectivePom);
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
