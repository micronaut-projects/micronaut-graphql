package io.micronaut.graphql.maven;

import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilderFactory;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * Checks the plugin descriptor that the plugin ships, which Maven configures the goals from, against the mojo
 * classes: Maven sets only the fields that it declares as parameters.
 */
class PluginDescriptorTest {

    @Test
    void theDescriptorDeclaresEachFieldOfEachMojo() throws Exception {
        List<Element> mojos = mojos();
        assertEquals(List.of("validate", "diff", "update-baseline", "generate-client"),
            mojos.stream().map(mojo -> text(mojo, "goal")).toList());
        for (Element mojo : mojos) {
            String goal = text(mojo, "goal");
            Class<?> implementation = Class.forName(text(mojo, "implementation"));
            Map<String, String> parameters = new TreeMap<>();
            for (Element parameter : children(child(mojo, "parameters"), "parameter")) {
                parameters.put(text(parameter, "name"), text(parameter, "type"));
            }
            assertEquals(fieldTypes(implementation), parameters, goal);

            Element configuration = child(mojo, "configuration");
            for (Element parameter : children(child(mojo, "parameters"), "parameter")) {
                if ("false".equals(text(parameter, "editable"))) {
                    // a read-only parameter has nothing to set it but its default value
                    Element value = child(configuration, text(parameter, "name"));
                    assertNotNull(value, goal + ": " + text(parameter, "name"));
                    assertFalse(value.getAttribute("default-value").isBlank(), goal + ": " + text(parameter, "name"));
                }
            }
        }
    }

    @Test
    void generateClientIsGivenItsExecution() throws Exception {
        Element mojo = mojos().stream().filter(m -> "generate-client".equals(text(m, "goal"))).findFirst().orElseThrow();
        Element execution = child(child(mojo, "configuration"), "mojoExecution");
        assertNotNull(execution, "the execution id names the list of the sources an execution generated");
        assertEquals("${mojoExecution}", execution.getAttribute("default-value"));
        assertEquals("org.apache.maven.plugin.MojoExecution", execution.getAttribute("implementation"));
    }

    private static Map<String, String> fieldTypes(Class<?> type) {
        Map<String, String> fields = new TreeMap<>();
        for (Class<?> c = type; c.getPackageName().equals(PluginDescriptorTest.class.getPackageName()); c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    fields.put(field.getName(), field.getType().getName());
                }
            }
        }
        return fields;
    }

    private List<Element> mojos() throws Exception {
        try (InputStream descriptor = getClass().getClassLoader().getResourceAsStream("META-INF/maven/plugin.xml")) {
            assertNotNull(descriptor);
            Document document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(descriptor);
            return children(child(document.getDocumentElement(), "mojos"), "mojo");
        }
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> children = new ArrayList<>();
        NodeList nodes = parent.getChildNodes();
        for (int i = 0; i < nodes.getLength(); i++) {
            Node node = nodes.item(i);
            if (node instanceof Element element && element.getTagName().equals(name)) {
                children.add(element);
            }
        }
        return children;
    }

    private static Element child(Element parent, String name) {
        List<Element> children = children(parent, name);
        return children.isEmpty() ? null : children.get(0);
    }

    private static String text(Element parent, String name) {
        Element child = child(parent, name);
        return child == null ? null : child.getTextContent().strip();
    }
}
