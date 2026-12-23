package com.source2deploy.analyzerservice.domain.detector;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

/** Static POM subset. Never resolves remote parents, profiles or plugins. */
record MavenPom(String packaging, String javaVersion, boolean springBoot, boolean executablePlugin,
                String coordinate, String parent, String relativePath, List<String> modules,
                List<String> dependencies) {
    private static MavenPom empty(boolean springBoot) {
        return new MavenPom(null, null, springBoot, false, null, null, null, List.of(), List.of());
    }

    private static List<Element> children(Element element, String tag) {
        List<Element> result = new ArrayList<>();
        if (element != null) {
            for (var node = element.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element e && tag.equals(e.getTagName())) result.add(e);
            }
        }
        return result;
    }

    private static Element child(Element element, String tag) {
        return children(element, tag).stream().findFirst().orElse(null);
    }

    private static String text(Element element, String tag) {
        var child = child(element, tag);
        return child == null ? null : child.getTextContent().trim();
    }

    private static String coordinate(Element element, String inheritedGroup) {
        String artifact = text(element, "artifactId");
        if (artifact == null) return null;
        String group = text(element, "groupId");
        if (group == null || "${project.groupId}".equals(group)) group = inheritedGroup;
        return group + ":" + artifact;
    }

    static MavenPom parse(String xml) {
        if (xml == null || xml.isBlank()) {
            return empty(false);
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
            Element project = doc.getDocumentElement();
            Element parent = child(project, "parent");
            String group = firstNonBlank(text(project, "groupId"), text(parent, "groupId"));
            var modules = children(child(project, "modules"), "module").stream()
                    .map(m -> m.getTextContent().trim()).toList();
            var dependencies = children(child(project, "dependencies"), "dependency").stream()
                    .filter(dep -> !"test".equals(text(dep, "scope")))
                    .map(dep -> coordinate(dep, group)).toList();
            String javaVersion = firstNonBlank(
                    firstText(doc, "java.version"),
                    firstText(doc, "maven.compiler.release"),
                    firstText(doc, "maven.compiler.target")
            );
            boolean springBoot = xml.contains("spring-boot-starter");
            return new MavenPom(packaging, javaVersion, springBoot, executablePlugin(doc),
                    coordinate(project, group), coordinate(parent, null), text(parent, "relativePath"),
                    modules, dependencies);
        } catch (Exception ex) {
            return empty(xml.contains("spring-boot-starter"));
        }
    }

    private static String firstText(Document doc, String tagName) {
        NodeList list = doc.getElementsByTagName(tagName);
        if (list.getLength() > 0 && list.item(0) != null) {
            String text = list.item(0).getTextContent();
            if (text != null && !text.isBlank() && !text.trim().startsWith("${")) {
                return text.trim();
            }
        }
        return null;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static boolean executablePlugin(Document doc) {
        NodeList plugins = doc.getElementsByTagName("plugin");
        for (int i = 0; i < plugins.getLength(); i++) {
            var plugin = (org.w3c.dom.Element) plugins.item(i);
            var container = plugin.getParentNode().getParentNode();
            if (container == null || !"build".equals(container.getNodeName())) continue;
            var artifact = plugin.getElementsByTagName("artifactId").item(0);
            if (artifact != null && ("spring-boot-maven-plugin".equals(artifact.getTextContent().trim())
                    || plugin.getElementsByTagName("mainClass").getLength() > 0)) return true;
        }
        return false;
    }
}
