/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql.processor;

import io.micronaut.graphql.annotation.GraphQLModule;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.ByteCodeWriterUtils;
import io.micronaut.inject.writer.GeneratedFile;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Writes what a module contributes to the schema: a class in {@value GraphQLModule#PACKAGE},
 * annotated with {@link GraphQLModule}, that the compilations of the modules that depend on it
 * read, and the resources that the runtime reads, all at paths of the module's own.
 *
 * <p>The runtime finds the modules through the service entries of {@link GraphQLModule}, and
 * reads the index of each one in {@value GraphQLModule#RESOURCES}{@code <id>/index}: a line
 * {@code mode <schema-first|code-first>}, a line {@code root <path>} with the classpath path of
 * the module's schema directory, when it has SDL files, a line {@code file <path> <sha-256>} for each SDL file
 * the compilation read, whose copy is in
 * {@code <id>/files/<sha-256>.graphqls}, and a line {@code enum <Enum.VALUE=CONSTANT>} for each enum value.</p>
 *
 * @since 6.0.0
 */
final class ModuleWriter {

    /**
     * The annotation processor option that names the module. By default a module is named by a
     * hash of the names of its {@code @GraphQLApi} classes.
     */
    static final String MODULE_OPTION = "micronaut.graphql.module";

    /**
     * The extension of the copy of an SDL file.
     */
    static final String COPY_EXTENSION = ".graphqls";

    private static final String DEPENDENCY_FIELD = "dependency";

    /**
     * The directory of the schemas that the processor generates, one directory per module: none
     * of them holds the copies of the module's files, which the runtime check of the SDL files
     * on the classpath would take for files added since the compilation.
     */
    private static final String GENERATED_SCHEMAS = "META-INF/micronaut/graphql/generated/";

    /**
     * The largest number of UTF-8 bytes of a constant in a class file is 65535.
     */
    private static final int CHUNK_BYTES = 60_000;

    private ModuleWriter() {
    }

    /**
     * @param context the visitor context
     * @param apis    the names of the module's {@code @GraphQLApi} classes
     * @return the id of the module, which names its class and its resources
     */
    static String id(VisitorContext context, Collection<String> apis) {
        String option = ProcessorOptions.get(context, MODULE_OPTION);
        if (option != null && !option.isBlank()) {
            return id(option);
        }
        return sha256(String.join("\n", new TreeSet<>(apis))).substring(0, 16);
    }

    /**
     * The id of a module named by the {@value #MODULE_OPTION} option: the name, if it has only
     * ASCII letters and digits, and otherwise the name with an underscore for each other
     * character, followed by a digest of the name, so that distinct names, such as
     * {@code books-api} and {@code books.api}, have distinct ids.
     *
     * @param name the name of the module
     * @return its id
     */
    static String id(String name) {
        StringBuilder id = new StringBuilder(name.length() + 9);
        boolean replaced = false;
        for (char c : name.toCharArray()) {
            if (c < 128 && Character.isLetterOrDigit(c)) {
                id.append(c);
            } else {
                id.append('_');
                replaced = true;
            }
        }
        if (replaced) {
            id.append('_').append(sha256(name), 0, 8);
        }
        return id.toString();
    }

    /**
     * @param id the module's id
     * @return the name of the class that describes the module
     */
    static String className(String id) {
        return GraphQLModule.PACKAGE + "." + GraphQLModule.CLASS_PREFIX + id;
    }

    /**
     * Writes the class and the resources of the module.
     *
     * @param context     the visitor context
     * @param id          the module's id
     * @param name        the description of the module, for messages
     * @param mode        how the module defines its schema
     * @param root        the classpath path of the module's schema directory, if it has SDL files
     * @param files       the module's own SDL files, by classpath path
     * @param dependencies the classes that describe the modules it compiled against
     * @param apis        the names of its {@code @GraphQLApi} classes
     * @param bindings    the fields its resolver methods resolve
     * @param enumValues  the enum values its Java enums bind
     * @param originating the module's {@code @GraphQLApi} classes
     */
    static void write(VisitorContext context, String id, String name, SchemaFiles.Mode mode, @Nullable String root, Map<String, String> files,
                      Collection<String> dependencies, Collection<String> apis, Collection<String> bindings, Collection<String> enumValues,
                      Element... originating) {
        String className = className(id);
        ClassDef.ClassDefBuilder builder = ClassDef.builder(className)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .addAnnotation(annotation(name, files, apis, bindings, enumValues));
        // A field of the type of each module that the module compiled against: Gradle then knows that
        // the class depends on them, and compiles the module again when one changes, which no
        // source of the module refers to
        int index = 0;
        for (String dependency : dependencies) {
            builder.addField(FieldDef.builder(DEPENDENCY_FIELD + index++, ClassTypeDef.of(dependency))
                    .addModifiers(Modifier.PRIVATE, Modifier.STATIC)
                    .build());
        }
        ClassDef classDef = builder.build();
        try (OutputStream output = context.visitClass(className, originating)) {
            output.write(ByteCodeWriterUtils.writeByteCode(classDef, context));
        } catch (IOException e) {
            context.fail("Unable to write the class " + className + ": " + e.getMessage(), originating.length > 0 ? originating[0] : null);
            return;
        }
        context.visitServiceDescriptor(GraphQLModule.class.getName(), className, originating.length > 0 ? originating[0] : null);

        String resources = resources(id);
        StringBuilder lines = new StringBuilder("# The GraphQL schema of a module, written by micronaut-graphql-processor\n");
        lines.append("mode ").append(mode.value()).append('\n');
        if (root != null && !files.isEmpty()) {
            // the directory in which the runtime looks for SDL files added since the compilation, "/"
            // for the root of the classpath
            lines.append("root ").append(root.isEmpty() ? "/" : root).append('\n');
        }
        Set<String> copies = new HashSet<>();
        files.forEach((path, content) -> {
            String sha256 = sha256(content);
            lines.append("file ").append(path).append(' ').append(sha256).append('\n');
            // named by its content, rather than its path, whose directories KSP would split at each dot
            if (copies.add(sha256)) {
                write(context, resources + "files/" + sha256 + COPY_EXTENSION, content, originating);
            }
        });
        for (String value : enumValues) {
            lines.append("enum ").append(value).append('\n');
        }
        write(context, resources + "index", lines.toString(), originating);
    }

    /**
     * @return the annotation that describes the module to the compilations of the modules that
     * depend on it
     */
    private static AnnotationDef annotation(String name, Map<String, String> files, Collection<String> apis,
                                            Collection<String> bindings, Collection<String> enumValues) {
        List<Object> chunks = new ArrayList<>();
        List<Object> counts = new ArrayList<>();
        for (String content : files.values()) {
            List<String> parts = chunks(content);
            chunks.addAll(parts);
            counts.add(parts.size());
        }
        AnnotationDef.AnnotationDefBuilder annotation = AnnotationDef.builder(ClassTypeDef.of(GraphQLModule.class))
                .addMember("name", name)
                .addMember("apis", new ArrayList<>(apis));
        if (!files.isEmpty()) {
            annotation.addMember("files", new ArrayList<>(files.keySet()))
                    .addMember("chunks", counts)
                    .addMember("schema", chunks);
        }
        if (!bindings.isEmpty()) {
            annotation.addMember("bindings", new ArrayList<>(bindings));
        }
        if (!enumValues.isEmpty()) {
            annotation.addMember("enumValues", new ArrayList<>(enumValues));
        }
        return annotation.build();
    }

    /**
     * @param id the module's id
     * @return the classpath path of the schema that the processor generates for a code-first
     * module, which the index lists as the module's SDL file
     */
    static String generatedSchema(String id) {
        return GENERATED_SCHEMAS + id + "/schema.graphqls";
    }

    /**
     * Writes a resource of the module.
     *
     * @param context     the visitor context
     * @param path        its classpath path, which starts with {@code META-INF/}
     * @param content     its content
     * @param originating the module's {@code @GraphQLApi} classes
     */
    static void writeResource(VisitorContext context, String path, String content, Element... originating) {
        write(context, path.substring("META-INF/".length()), content, originating);
    }

    /**
     * @param id the module's id
     * @return the path of the module's resources, relative to {@code META-INF}
     */
    static String resources(String id) {
        return GraphQLModule.RESOURCES.substring("META-INF/".length()) + id + "/";
    }

    /**
     * @param content a text
     * @return the hex SHA-256 digest of its UTF-8 bytes
     */
    static String sha256(String content) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Splits a text in parts that a class file can hold as constants, which are at most 65535
     * bytes of modified UTF-8.
     *
     * @param content the text
     * @return the parts
     */
    static List<String> chunks(String content) {
        List<String> chunks = new ArrayList<>();
        int start = 0;
        int bytes = 0;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            int size = c != 0 && c < 0x80 ? 1 : c < 0x800 ? 2 : 3;
            // a surrogate pair is not split, so that each part is a valid string
            if (bytes + size > CHUNK_BYTES && !Character.isLowSurrogate(c)) {
                chunks.add(content.substring(start, i));
                start = i;
                bytes = 0;
            }
            bytes += size;
        }
        if (start < content.length() || chunks.isEmpty()) {
            chunks.add(content.substring(start));
        }
        return chunks;
    }

    private static void write(VisitorContext context, String path, String content, Element... originating) {
        GeneratedFile file = context.visitMetaInfFile(path, originating).orElse(null);
        if (file == null) {
            return;
        }
        // a writer would have the encoding of the sources, and the runtime reads the file as UTF-8
        try (OutputStream output = file.openOutputStream()) {
            output.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            context.fail("Unable to write META-INF/" + path + ": " + e.getMessage(), originating.length > 0 ? originating[0] : null);
        }
    }
}
