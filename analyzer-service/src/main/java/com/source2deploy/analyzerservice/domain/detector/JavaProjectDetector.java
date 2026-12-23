package com.source2deploy.analyzerservice.domain.detector;

import com.source2deploy.analyzerservice.domain.model.AnalysisSignal;
import com.source2deploy.analyzerservice.domain.model.BuildConfiguration;
import org.w3c.dom.Document;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Signal-based detector for Java / Kotlin (Maven & Gradle) applications.
 */
public class JavaProjectDetector implements ProjectTypeDetector {

    private static final Pattern SERVER_PORT_PROPS = Pattern.compile("(?m)^\\s*server\\.port\\s*[:=]\\s*(\\d+)");
    private static final Pattern SERVER_PORT_YAML = Pattern.compile("(?ms)^server\\s*:.*?^\\s+port\\s*:\\s*[\"']?(\\d+)[\"']?");
    private static final Pattern GRADLE_JAVA_VER = Pattern.compile("(?:JavaLanguageVersion\\.of\\(|sourceCompatibility\\s*=\\s*['\"]?(?:VERSION_)?|jvmToolchain\\()(\\d+)");

    @Override
    public String stackName() {
        return "Java";
    }

    @Override
    public Optional<StackDetection> detect(RepositoryIndex.AppView view) {
        List<AnalysisSignal> signals = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        int score = 0;
        String buildTool = null;
        String runtimeVersion = null;
        boolean springBoot = false;

        // 1. Build / Config signal (+40 max)
        if (view.hasFile("pom.xml")) {
            buildTool = "maven";
            String pomPath = view.toRepoPath("pom.xml");
            signals.add(new AnalysisSignal("CONFIG", "maven_pom", pomPath, 40, "Found pom.xml"));
            score += 40;

            String pomContent = view.readAppFile("pom.xml").orElse("");
            PomInfo pomInfo = parsePomSafely(pomContent);
            if (pomInfo.javaVersion != null) {
                runtimeVersion = pomInfo.javaVersion;
            }
            if (pomInfo.springBoot) {
                springBoot = true;
            }
            boolean aggregatorPom = "pom".equalsIgnoreCase(pomInfo.packaging) && pomInfo.hasModules;
            if (aggregatorPom) {
                signals.add(new AnalysisSignal("MODULE", "maven_aggregator", pomPath, 0,
                        "POM packaging with child modules"));
            }
            if (pomInfo.executablePlugin) {
                signals.add(new AnalysisSignal("CONFIG", "java_packaging_plugin", pomPath, 0,
                        "Executable packaging plugin configured"));
            }
        } else if (view.hasFile("build.gradle") || view.hasFile("build.gradle.kts")) {
            buildTool = "gradle";
            String gradleRel = view.hasFile("build.gradle.kts") ? "build.gradle.kts" : "build.gradle";
            String gradlePath = view.toRepoPath(gradleRel);
            signals.add(new AnalysisSignal("CONFIG", "gradle_build", gradlePath, 40, "Found " + gradleRel));
            score += 40;

            String gradleContent = view.readAppFile(gradleRel).orElse("");
            if (gradleContent.contains("org.springframework.boot")) {
                springBoot = true;
            }
            if (gradleContent.contains("java-library")) {
                signals.add(new AnalysisSignal("MODULE", "java_library", gradlePath, 0, "Gradle java-library plugin"));
            }
            if (springBoot || gradleContent.contains("mainClass")) {
                signals.add(new AnalysisSignal("CONFIG", "java_packaging_plugin", gradlePath, 0,
                        "Gradle application packaging configured"));
            }
            Matcher m = GRADLE_JAVA_VER.matcher(gradleContent);
            if (m.find()) {
                runtimeVersion = m.group(1);
            }
        } else if (view.hasFile("mvnw") || view.hasFile("gradlew")) {
            buildTool = view.hasFile("mvnw") ? "maven" : "gradle";
            String wrapper = view.hasFile("mvnw") ? "mvnw" : "gradlew";
            signals.add(new AnalysisSignal("CONFIG", "java_wrapper", view.toRepoPath(wrapper), 40, "Found " + wrapper));
            score += 40;
        }

        // 2. Structure & source files (+20 max)
        List<String> sourceFiles = view.filesWithExtension(".java", ".kt").stream()
                .filter(file -> !view.isTestSource(file)).toList();
        boolean hasStandardLayout = view.repoRelativeFiles().stream()
                .map(view::toAppRelativePath)
                .anyMatch(p -> p.startsWith("src/main/java/") || p.startsWith("src/main/kotlin/")
                        || p.startsWith("src/main/resources/application."));
        if (hasStandardLayout || !sourceFiles.isEmpty()) {
            String evidence = !sourceFiles.isEmpty() ? sourceFiles.get(0) : view.toRepoPath("src/main");
            signals.add(new AnalysisSignal("STRUCTURE", "java_source_tree", evidence, 20,
                    "Found " + sourceFiles.size() + " Java/Kotlin source file(s)"));
            score += 20;
        }

        // 3. Entry point signal (+40 max)
        String entryEvidence = null;
        String entryDetail = null;
        int inspected = 0;
        for (String src : sourceFiles) {
            if (inspected++ >= 60) {
                break;
            }
            String content = view.readRepoFile(src).orElse("")
                    .replaceAll("(?s)/\\*.*?\\*/|//[^\\r\\n]*", "");
            if (content.contains("@SpringBootApplication")) {
                springBoot = true;
                entryEvidence = src;
                entryDetail = "Found @SpringBootApplication";
                break;
            }
            if (entryEvidence == null && (content.contains("public static void main(") || content.contains("fun main("))) {
                entryEvidence = src;
                entryDetail = "Found main entry point";
            }
        }
        if (entryEvidence != null) {
            signals.add(new AnalysisSignal("ENTRY_POINT", "java_main_entrypoint", entryEvidence, 40, entryDetail));
            score += 40;
        }

        if (score == 0) {
            return Optional.empty();
        }

        // A high stack score does not establish an executable entry point.
        boolean deployable = entryEvidence != null;

        // Extract port from application.yml / application.yaml / application.properties
        Integer detectedPort = detectSpringPort(view, signals);
        int port = detectedPort != null ? detectedPort : 8080;
        if (detectedPort == null) {
            warnings.add("No explicit server.port found; defaulting Java port to 8080");
        }

        if (runtimeVersion == null || runtimeVersion.isBlank()) {
            runtimeVersion = "21";
            warnings.add("Java runtime version not declared; defaulting to 21");
        } else {
            runtimeVersion = normalizeJavaVersion(runtimeVersion);
        }

        String framework = springBoot ? "Spring Boot" : "Java";
        BuildConfiguration buildConfig = buildConfiguration(buildTool, runtimeVersion, port, view);

        return Optional.of(new StackDetection(
                view.appRoot(),
                "Java",
                framework,
                runtimeVersion,
                buildTool != null ? buildTool : "maven",
                port,
                score,
                deployable,
                buildConfig,
                signals,
                warnings
        ));
    }

    private Integer detectSpringPort(RepositoryIndex.AppView view, List<AnalysisSignal> signals) {
        for (String rel : List.of(
                "src/main/resources/application.properties",
                "src/main/resources/application.yml",
                "src/main/resources/application.yaml")) {
            Optional<String> contentOpt = view.readAppFile(rel);
            if (contentOpt.isEmpty()) {
                continue;
            }
            String content = contentOpt.get();
            Matcher m = rel.endsWith(".properties")
                    ? SERVER_PORT_PROPS.matcher(content)
                    : SERVER_PORT_YAML.matcher(content);
            if (m.find()) {
                int p = Integer.parseInt(m.group(1));
                if (p >= 1 && p <= 65535) {
                    signals.add(new AnalysisSignal("CONFIG", "spring_server_port", view.toRepoPath(rel), 0,
                            "server.port=" + p));
                    return p;
                }
            }
        }
        return null;
    }

    private BuildConfiguration buildConfiguration(String buildTool, String javaVersion, int port, RepositoryIndex.AppView view) {
        if ("gradle".equals(buildTool)) {
            String cmd = view.hasFile("gradlew") ? "./gradlew bootJar -x test" : "gradle bootJar -x test";
            return new BuildConfiguration(
                    "eclipse-temurin:" + javaVersion + "-jre-alpine",
                    cmd,
                    "java -jar build/libs/*.jar",
                    port,
                    Map.of("JAVA_VERSION", javaVersion)
            );
        }
        String cmd = view.hasFile("mvnw") ? "./mvnw -B -DskipTests package" : "mvn -B -DskipTests package";
        return new BuildConfiguration(
                "eclipse-temurin:" + javaVersion + "-jre-alpine",
                cmd,
                "java -jar target/*.jar",
                port,
                Map.of("JAVA_VERSION", javaVersion)
        );
    }

    private String normalizeJavaVersion(String raw) {
        String trimmed = raw.trim();
        if (trimmed.startsWith("1.")) {
            return trimmed.substring(2);
        }
        return trimmed;
    }

    private PomInfo parsePomSafely(String xml) {
        if (xml == null || xml.isBlank()) {
            return new PomInfo(null, null, false, false, false);
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);

            Document doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            String packaging = firstText(doc, "packaging");
            boolean hasModules = doc.getElementsByTagName("module").getLength() > 0;
            String javaVersion = firstNonBlank(
                    firstText(doc, "java.version"),
                    firstText(doc, "maven.compiler.release"),
                    firstText(doc, "maven.compiler.target")
            );
            boolean springBoot = xml.contains("spring-boot-starter");
            return new PomInfo(packaging, javaVersion, hasModules, springBoot, executablePlugin(doc));
        } catch (Exception ex) {
            return new PomInfo(null, null, false, xml.contains("spring-boot-starter"), false);
        }
    }

    private String firstText(Document doc, String tagName) {
        NodeList list = doc.getElementsByTagName(tagName);
        if (list.getLength() > 0 && list.item(0) != null) {
            String text = list.item(0).getTextContent();
            if (text != null && !text.isBlank() && !text.trim().startsWith("${")) {
                return text.trim();
            }
        }
        return null;
    }

    private String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private boolean executablePlugin(Document doc) {
        NodeList plugins = doc.getElementsByTagName("plugin");
        for (int i = 0; i < plugins.getLength(); i++) {
            var plugin = (org.w3c.dom.Element) plugins.item(i);
            if (!"build".equals(plugin.getParentNode().getParentNode().getNodeName())) continue;
            var artifact = plugin.getElementsByTagName("artifactId").item(0);
            if (artifact != null && ("spring-boot-maven-plugin".equals(artifact.getTextContent().trim())
                    || plugin.getElementsByTagName("mainClass").getLength() > 0)) return true;
        }
        return false;
    }

    private record PomInfo(String packaging, String javaVersion, boolean hasModules, boolean springBoot,
                           boolean executablePlugin) {}
}
