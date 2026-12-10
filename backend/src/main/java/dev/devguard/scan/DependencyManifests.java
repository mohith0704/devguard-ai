package dev.devguard.scan;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

final class DependencyManifests {
    private static final Pattern NPM_NAME = Pattern.compile("(?:@[a-z0-9][a-z0-9._-]*/)?[a-z0-9][a-z0-9._-]*");
    private static final Pattern SEMVER = Pattern.compile(
            "(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)\\.(?:0|[1-9][0-9]*)"
                    + "(?:-[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?(?:\\+[0-9A-Za-z-]+(?:\\.[0-9A-Za-z-]+)*)?");
    private static final Pattern MAVEN_NAME = Pattern.compile("[a-zA-Z0-9_][a-zA-Z0-9_.-]*");
    private static final Pattern MAVEN_VERSION = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_.+-]*");
    private static final ObjectReader NPM_JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(32).maxStringLength(8192).build())
            .build()).readerFor(JsonNode.class).with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private DependencyManifests() {}

    record Coordinate(String ecosystem, String name, String version) implements Comparable<Coordinate> {
        private static final Comparator<Coordinate> ORDER = Comparator.comparing(Coordinate::ecosystem)
                .thenComparing(Coordinate::name).thenComparing(Coordinate::version);

        @Override
        public int compareTo(Coordinate other) {
            return ORDER.compare(this, other);
        }
    }

    record Parsed(List<Coordinate> coordinates, Set<String> gaps) {}

    static Parsed npm(byte[] bytes) {
        try {
            JsonNode root = NPM_JSON.readTree(bytes);
            if (root == null || !root.path("lockfileVersion").isIntegralNumber()
                    || !root.path("lockfileVersion").canConvertToInt()
                    || !Set.of(2, 3).contains(root.path("lockfileVersion").intValue())
                    || !root.path("packages").isObject()) {
                return invalid("UNSUPPORTED_NPM_LOCK");
            }
            var coordinates = new ArrayList<Coordinate>();
            var reasons = new LinkedHashSet<String>();
            root.path("packages").properties().forEach(entry -> {
                if (entry.getKey().isEmpty()) {
                    return;
                }
                var dependency = npmCoordinate(entry.getKey(), entry.getValue());
                if (dependency == null) {
                    reasons.add("UNRESOLVED_NPM_DEPENDENCY");
                } else {
                    coordinates.add(dependency);
                }
            });
            return new Parsed(coordinates, reasons);
        } catch (IOException invalid) {
            return invalid("INVALID_NPM_LOCK");
        }
    }

    private static Coordinate npmCoordinate(String location, JsonNode entry) {
        String marker = "/node_modules/";
        int index = ("/" + location).lastIndexOf(marker);
        if (index < 0 || !entry.isObject() || entry.path("link").asBoolean(false)) {
            return null;
        }
        String name = ("/" + location).substring(index + marker.length());
        String version = entry.path("version").asText("");
        String resolved = entry.path("resolved").asText("");
        // Registry tarballs are never fetched. Git, local and direct tarball inputs are outside the exact registry scope.
        if ((entry.has("name") && !name.equals(entry.path("name").textValue()))
                || !safe(name, NPM_NAME, 214) || !safe(version, SEMVER, 128)
                || !exactPrerelease(version) || (!resolved.isEmpty() && !registryArchive(resolved))) {
            return null;
        }
        return new Coordinate("npm", name, version);
    }

    private static boolean registryArchive(String resolved) {
        try {
            var uri = java.net.URI.create(resolved);
            return "https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null
                    && uri.getRawQuery() == null && uri.getRawFragment() == null
                    && uri.getRawPath().contains("/-/") && uri.getRawPath().endsWith(".tgz");
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private static boolean exactPrerelease(String version) {
        String core = version.split("\\+", 2)[0];
        int start = core.indexOf('-');
        if (start >= 0) {
            for (String identifier : core.substring(start + 1).split("\\.")) {
                if (identifier.length() > 1 && identifier.charAt(0) == '0' && identifier.matches("[0-9]+")) {
                    return false;
                }
            }
        }
        return true;
    }

    static Parsed maven(byte[] bytes) {
        try {
            var factory = DocumentBuilderFactory.newDefaultInstance();
            factory.setNamespaceAware(true);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", "32");
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);
            var builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            builder.setEntityResolver((publicId, systemId) -> { throw new SAXException("External XML disabled"); });
            Element project = builder.parse(new ByteArrayInputStream(bytes)).getDocumentElement();
            if (!"project".equals(project.getLocalName())
                    || (project.getNamespaceURI() != null
                    && !"http://maven.apache.org/POM/4.0.0".equals(project.getNamespaceURI()))) {
                return invalid("INVALID_MAVEN_POM");
            }
            return directMavenDependencies(project);
        } catch (ParserConfigurationException | SAXException | IOException | IllegalArgumentException invalid) {
            return invalid("INVALID_MAVEN_POM");
        }
    }

    private static Parsed directMavenDependencies(Element project) {
        var coordinates = new ArrayList<Coordinate>();
        var reasons = new LinkedHashSet<String>();
        if (project.getElementsByTagNameNS("http://www.w3.org/2001/XInclude", "*").getLength() > 0) {
            reasons.add("UNRESOLVED_MAVEN_MODEL");
        }
        for (String source : List.of("parent", "dependencyManagement", "profiles")) {
            if (!children(project, source).isEmpty()) {
                reasons.add("UNRESOLVED_MAVEN_MODEL");
            }
        }
        for (Element container : children(project, "dependencies")) {
            for (Element dependency : children(container, "dependency")) {
                String group = literal(dependency, "groupId");
                String artifact = literal(dependency, "artifactId");
                String version = literal(dependency, "version");
                // Managed/BOM imports do not describe an installed project dependency.
                if (!safe(group, MAVEN_NAME, 128) || !safe(artifact, MAVEN_NAME, 128)
                        || !safe(version, MAVEN_VERSION, 128)
                        || version.toLowerCase(java.util.Locale.ROOT).endsWith("-snapshot")
                        || Set.of("LATEST", "RELEASE", "SNAPSHOT").contains(version.toUpperCase(java.util.Locale.ROOT))
                        || "import".equals(literal(dependency, "scope"))) {
                    reasons.add("UNRESOLVED_MAVEN_DEPENDENCY");
                } else {
                    coordinates.add(new Coordinate("Maven", group + ":" + artifact, version));
                }
            }
        }
        return new Parsed(coordinates, reasons);
    }

    private static List<Element> children(Element parent, String name) {
        var matches = new ArrayList<Element>();
        for (var child = parent.getFirstChild(); child != null; child = child.getNextSibling()) {
            if (child instanceof Element element && name.equals(element.getLocalName())
                    && java.util.Objects.equals(parent.getNamespaceURI(), element.getNamespaceURI())) {
                matches.add(element);
            }
        }
        return matches;
    }

    private static String literal(Element parent, String name) {
        var matches = children(parent, name);
        if (matches.size() != 1 || matches.get(0).getElementsByTagName("*").getLength() != 0) {
            return "";
        }
        return matches.get(0).getTextContent().strip();
    }

    private static boolean safe(String value, Pattern allowed, int limit) {
        return value.length() <= limit && allowed.matcher(value).matches() && !SecretSignatures.containsSignature(value);
    }

    private static Parsed invalid(String reason) {
        return new Parsed(List.of(), Set.of(reason));
    }
}
