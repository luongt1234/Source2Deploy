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
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Static .NET project file subset (.csproj/.fsproj/.vbproj). Never resolves SDK imports or MSBuild expressions. */
record DotNetProject(
        String sdk,
        String outputType,
        String targetFramework,
        String assemblyName,
        boolean testProject,
        List<String> projectReferences
) {
    private static final Pattern FRAMEWORK_VERSION = Pattern.compile("(?i)net(?:coreapp)?(\\d+\\.\\d+)");
    private static final Set<String> TEST_PACKAGES = Set.of(
            "microsoft.net.test.sdk",
            "xunit",
            "xunit.v3",
            "xunit.runner.visualstudio",
            "nunit",
            "nunit3testadapter",
            "mstest.testframework",
            "mstest.testadapter"
    );

    static DotNetProject empty() {
        return new DotNetProject(null, null, null, null, false, List.of());
    }

    boolean isWeb() {
        return sdk != null && sdk.equalsIgnoreCase("Microsoft.NET.Sdk.Web");
    }

    boolean isWorker() {
        return sdk != null && sdk.equalsIgnoreCase("Microsoft.NET.Sdk.Worker");
    }

    boolean isExecutableOutput() {
        return isWeb() || isWorker()
                || "Exe".equalsIgnoreCase(outputType)
                || "WinExe".equalsIgnoreCase(outputType);
    }

    String runtimeVersion() {
        if (targetFramework == null || targetFramework.isBlank()) return null;
        Matcher m = FRAMEWORK_VERSION.matcher(targetFramework);
        return m.find() ? m.group(1) : null;
    }

    static DotNetProject parse(String xml) {
        if (xml == null || xml.isBlank()) return empty();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);

            Document doc = factory.newDocumentBuilder().parse(new InputSource(new StringReader(xml)));
            Element root = doc.getDocumentElement();
            if (root == null || !"Project".equals(root.getTagName())) return empty();

            String sdk = blankToNull(root.getAttribute("Sdk"));
            if (sdk == null) {
                NodeList sdkNodes = doc.getElementsByTagName("Sdk");
                if (sdkNodes.getLength() > 0 && sdkNodes.item(0) instanceof Element e) {
                    sdk = blankToNull(e.getAttribute("Name"));
                }
            }

            String outputType = firstText(doc, "OutputType");
            String targetFramework = firstNonBlank(firstText(doc, "TargetFramework"), firstText(doc, "TargetFrameworks"));
            String assemblyName = firstText(doc, "AssemblyName");
            boolean isTest = "true".equalsIgnoreCase(firstText(doc, "IsTestProject"));

            NodeList packages = doc.getElementsByTagName("PackageReference");
            for (int i = 0; i < packages.getLength() && !isTest; i++) {
                if (packages.item(i) instanceof Element pkg) {
                    String include = pkg.getAttribute("Include");
                    if (include != null && TEST_PACKAGES.contains(include.trim().toLowerCase(Locale.ROOT))) {
                        isTest = true;
                    }
                }
            }

            List<String> refs = new ArrayList<>();
            NodeList projectRefs = doc.getElementsByTagName("ProjectReference");
            for (int i = 0; i < projectRefs.getLength(); i++) {
                if (projectRefs.item(i) instanceof Element ref) {
                    String include = blankToNull(ref.getAttribute("Include"));
                    if (include != null && !include.contains("$(")) {
                        refs.add(include.replace('\\', '/'));
                    }
                }
            }

            return new DotNetProject(sdk, outputType, targetFramework, assemblyName, isTest, List.copyOf(refs));
        } catch (Exception ex) {
            return empty();
        }
    }

    private static String firstText(Document doc, String tagName) {
        NodeList list = doc.getElementsByTagName(tagName);
        for (int i = 0; i < list.getLength(); i++) {
            String text = list.item(i).getTextContent();
            if (text != null && !text.isBlank() && !text.trim().startsWith("$(")) {
                return text.trim();
            }
        }
        return null;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) return v;
        }
        return null;
    }
}
