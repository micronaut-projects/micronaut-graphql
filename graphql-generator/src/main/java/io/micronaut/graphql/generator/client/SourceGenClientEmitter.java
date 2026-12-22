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
package io.micronaut.graphql.generator.client;

import io.micronaut.graphql.generator.client.ClientModel.ComponentModel;
import io.micronaut.graphql.generator.client.ClientModel.ConstantModel;
import io.micronaut.graphql.generator.client.ClientModel.EnumModel;
import io.micronaut.graphql.generator.client.ClientModel.EnumValueModel;
import io.micronaut.graphql.generator.client.ClientModel.RecordModel;
import io.micronaut.graphql.generator.client.ClientModel.TypeRef;
import io.micronaut.sourcegen.JavaPoetSourceGenerator;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.PropertyDef;
import io.micronaut.sourcegen.model.RecordDef;
import io.micronaut.sourcegen.model.TypeDef;

import javax.lang.model.element.Modifier;
import java.io.IOException;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Default {@link ClientEmitter} backed by Micronaut SourceGen ({@link JavaPoetSourceGenerator}).
 *
 * @since 6.0.0
 */
public final class SourceGenClientEmitter implements ClientEmitter {

    private static final String SERDEABLE_ANNOTATION = "io.micronaut.serde.annotation.Serdeable";
    private static final String JSON_PROPERTY_ANNOTATION = "com.fasterxml.jackson.annotation.JsonProperty";
    private static final String JSON_INCLUDE_ANNOTATION = "com.fasterxml.jackson.annotation.JsonInclude";
    private static final String NULLABLE_ANNOTATION = "org.jspecify.annotations.Nullable";
    private static final String NULL_MARKED_ANNOTATION = "org.jspecify.annotations.NullMarked";
    private static final Set<String> LANG_TYPES = Set.of(
        "String", "Object", "Boolean", "Byte", "Short", "Character", "Integer", "Long", "Float", "Double"
    );
    // the characters of a string literal, of up to 3 bytes each in the modified UTF-8 of a class file
    private static final int MAX_LITERAL_CHARS = 65_535 / 3;
    private static final String INDENT = "  ";

    private static final AnnotationDef SERDEABLE_DEF =
        AnnotationDef.builder(ClassTypeDef.of(SERDEABLE_ANNOTATION)).build();
    private static final AnnotationDef NULLABLE_DEF =
        AnnotationDef.builder(ClassTypeDef.of(NULLABLE_ANNOTATION)).build();
    private static final ClassTypeDef INCLUDE_TYPE = ClassTypeDef.of(JSON_INCLUDE_ANNOTATION + "$Include", true);
    private static final AnnotationDef INCLUDE_NON_NULL_DEF =
        AnnotationDef.builder(ClassTypeDef.of(JSON_INCLUDE_ANNOTATION))
            .addMember("value", INCLUDE_TYPE.getStaticField("NON_NULL", INCLUDE_TYPE))
            .build();

    private final JavaPoetSourceGenerator generator = new JavaPoetSourceGenerator();

    /**
     * Creates a new {@link SourceGenClientEmitter}.
     */
    public SourceGenClientEmitter() {
    }

    @Override
    public String name() {
        return ClientGeneratorConfig.DEFAULT_STYLE;
    }

    @Override
    public Map<String, String> emit(ClientModel model) {
        Map<String, String> files = new TreeMap<>();
        boolean stringShadowed = model.packageTypeNames().contains("String");
        if (model.nullability() == NullabilityMode.JSPECIFY) {
            files.put("package-info.java", packageInfo(model.packageName()));
        }
        for (RecordModel operation : model.operations()) {
            String fqn = model.packageName() + "." + operation.name();
            RecordDef recordDef = buildRecordDef(fqn, operation, model, true);
            String rendered = write(recordDef);
            rendered = qualifyShadowedLangTypes(rendered, operation, model);
            rendered = injectRecordConstants(rendered, operation.constants(), stringShadowed);
            files.put(operation.name() + ".java", rendered);
        }
        for (RecordModel input : model.inputs()) {
            String fqn = model.packageName() + "." + input.name();
            RecordDef recordDef = buildRecordDef(fqn, input, model, true);
            String rendered = write(recordDef);
            rendered = qualifyShadowedLangTypes(rendered, input, model);
            files.put(input.name() + ".java", rendered);
        }
        for (EnumModel enumModel : model.enums()) {
            String fqn = model.packageName() + "." + enumModel.javaName();
            EnumDef enumDef = buildEnumDef(fqn, enumModel, model);
            String rendered = write(enumDef);
            rendered = injectEnumConstantJsonProperties(rendered, enumModel, model.serdeable());
            files.put(enumModel.javaName() + ".java", rendered);
        }
        return files;
    }

    private RecordDef buildRecordDef(String fqn, RecordModel record, ClientModel model, boolean topLevel) {
        RecordDef.RecordDefBuilder builder = RecordDef.builder(fqn)
            .addModifiers(Modifier.PUBLIC);
        if (model.serdeable()) {
            builder.addAnnotation(SERDEABLE_DEF);
        }
        builder.addJavadoc(formatRecordJavadoc(record));
        for (ComponentModel component : record.components()) {
            PropertyDef.PropertyDefBuilder propBuilder = PropertyDef.builder(component.javaName())
                .ofType(toTypeDef(component.type(), model.nullability()));
            if (model.serdeable() && !component.javaName().equals(component.graphQLName())) {
                propBuilder.addAnnotation(AnnotationDef.builder(ClassTypeDef.of(JSON_PROPERTY_ANNOTATION))
                    .addMember("value", component.graphQLName())
                    .build());
            }
            if (model.serdeable() && component.omitNull()) {
                propBuilder.addAnnotation(INCLUDE_NON_NULL_DEF);
            }
            builder.addProperty(propBuilder.build());
        }
        for (RecordModel nested : record.nested()) {
            String nestedFqn = fqn + "$" + nested.name();
            builder.addInnerType(buildRecordDef(nestedFqn, nested, model, false));
        }
        return builder.build();
    }

    private EnumDef buildEnumDef(String fqn, EnumModel enumModel, ClientModel model) {
        EnumDef.EnumDefBuilder builder = EnumDef.builder(fqn)
            .addModifiers(Modifier.PUBLIC);
        if (model.serdeable()) {
            builder.addAnnotation(SERDEABLE_DEF);
        }
        builder.addJavadoc(formatJavadoc(enumModel.javadoc()));
        for (EnumValueModel value : enumModel.values()) {
            EnumDef.EnumConstantDefBuilder constantBuilder = EnumDef.EnumConstantDef.builder(value.javaName());
            if (value.description() != null) {
                constantBuilder.addJavadoc(formatJavadoc(value.description()));
            }
            builder.addEnumConstant(constantBuilder.build());
        }
        return builder.build();
    }

    private TypeDef toTypeDef(TypeRef typeRef, NullabilityMode nullability) {
        return switch (typeRef) {
            case TypeRef.Primitive primitive -> toPrimitive(primitive.name());
            case TypeRef.ClassRef classRef -> {
                ClassTypeDef raw = ClassTypeDef.of(classRef.qualifiedName(), classRef.nested());
                yield classRef.nullable() && nullability == NullabilityMode.JSPECIFY
                    ? raw.annotated(NULLABLE_DEF)
                    : raw;
            }
            case TypeRef.ListRef listRef -> {
                TypeDef element = toTypeDef(listRef.element(), nullability);
                TypeDef parameterized = TypeDef.parameterized(ClassTypeDef.of(List.class), element);
                yield listRef.nullable() && nullability == NullabilityMode.JSPECIFY
                    ? parameterized.annotated(NULLABLE_DEF)
                    : parameterized;
            }
        };
    }

    private static TypeDef.Primitive toPrimitive(String name) {
        return switch (name) {
            case "boolean" -> TypeDef.Primitive.BOOLEAN;
            case "byte" -> TypeDef.Primitive.BYTE;
            case "short" -> TypeDef.Primitive.SHORT;
            case "char" -> TypeDef.Primitive.CHAR;
            case "int" -> TypeDef.Primitive.INT;
            case "long" -> TypeDef.Primitive.LONG;
            case "float" -> TypeDef.Primitive.FLOAT;
            case "double" -> TypeDef.Primitive.DOUBLE;
            default -> throw new IllegalArgumentException("Unsupported primitive type: " + name);
        };
    }

    private String write(ObjectDef objectDef) {
        StringWriter writer = new StringWriter();
        try {
            generator.write(objectDef, writer);
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to emit source for " + objectDef.getSimpleName(), e);
        }
        return writer.toString();
    }

    private static String packageInfo(String packageName) {
        return "@NullMarked\npackage " + packageName + ";\n\nimport " + NULL_MARKED_ANNOTATION + ";\n";
    }

    /**
     * Inserts {@code public static final String} constants immediately inside the top-level record body.
     *
     * <p>TODO: replace with {@code RecordDef.RecordDefBuilder#addField} once Micronaut SourceGen supports
     * static fields on {@code RecordDef} (not present in 2.2.4).</p>
     */
    private static String injectRecordConstants(String rendered, List<ConstantModel> constants, boolean stringShadowed) {
        if (constants.isEmpty()) {
            return rendered;
        }
        int braceIndex = findTopLevelRecordOpeningBrace(rendered);
        if (braceIndex < 0) {
            return rendered;
        }
        String stringType = stringShadowed ? "java.lang.String" : "String";
        StringBuilder block = new StringBuilder();
        for (ConstantModel constant : constants) {
            block.append('\n');
            appendJavadoc(block, INDENT, constant.javadoc());
            block.append(INDENT)
                .append("public static final ")
                .append(stringType)
                .append(' ')
                .append(constant.name())
                .append(" = ")
                .append(constantValue(constant.value()))
                .append(";\n");
        }
        int afterBrace = braceIndex + 1;
        // Skip a single trailing newline after '{' if JavaPoet emitted one so formatting stays tidy
        if (afterBrace < rendered.length() && rendered.charAt(afterBrace) == '\n') {
            return rendered.substring(0, afterBrace + 1) + block + rendered.substring(afterBrace + 1);
        }
        return rendered.substring(0, afterBrace) + "\n" + block + rendered.substring(afterBrace);
    }

    private static int findTopLevelRecordOpeningBrace(String rendered) {
        Matcher matcher = Pattern.compile("(?m)^public record\\b").matcher(rendered);
        if (!matcher.find()) {
            return -1;
        }
        int parenDepth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = matcher.start(); i < rendered.length(); i++) {
            char c = rendered.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '(') {
                parenDepth++;
            } else if (c == ')') {
                parenDepth--;
            } else if (c == '{' && parenDepth == 0) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Inserts {@code @com.fasterxml.jackson.annotation.JsonProperty("...")} directly before escaped enum
     * constants when {@code @Serdeable} is enabled.
     *
     * <p>TODO: replace with {@code EnumDef.EnumConstantDefBuilder#addAnnotation} once Micronaut SourceGen
     * supports annotations on {@code EnumConstantDef} (not present in 2.2.4).</p>
     */
    private static String injectEnumConstantJsonProperties(String rendered, EnumModel enumModel, boolean serdeable) {
        if (!serdeable) {
            return rendered;
        }
        List<EnumValueModel> escaped = enumModel.values().stream()
            .filter(value -> !value.javaName().equals(value.graphQLName()))
            .toList();
        if (escaped.isEmpty()) {
            return rendered;
        }
        String result = rendered;
        for (EnumValueModel value : escaped) {
            Pattern pattern = Pattern.compile("(?m)^(\\s+)" + Pattern.quote(value.javaName()) + "(?=[,;/\\s]*$)");
            Matcher matcher = pattern.matcher(result);
            if (matcher.find()) {
                String indent = matcher.group(1);
                String annotation = indent + "@" + JSON_PROPERTY_ANNOTATION + "(" + literal(value.graphQLName()) + ")\n";
                result = result.substring(0, matcher.start()) + annotation + result.substring(matcher.start());
            }
        }
        return result;
    }

    /**
     * Qualifies bare {@code java.lang.*} type tokens when a sibling generated type in the same package
     * or a nested record in the same compilation unit shadows that simple name (JavaPoet omits
     * {@code java.lang.} when the sibling type is not itself referenced in the same file, or writes a
     * bare {@code Long} next to a nested {@code record Long}).
     */
    private static String qualifyShadowedLangTypes(String source, RecordModel root, ClientModel model) {
        String result = source;
        java.util.Set<String> refs = new java.util.HashSet<>();
        collectReferencedTypes(root, refs);
        java.util.Set<String> nestedNames = new java.util.HashSet<>();
        collectNestedNames(root, nestedNames);
        for (String langType : LANG_TYPES) {
            String langFqn = "java.lang." + langType;
            String pkgFqn = model.packageName() + "." + langType;
            boolean shadowedByNested = nestedNames.contains(langType);
            boolean shadowedBySibling = model.packageTypeNames().contains(langType) && !refs.contains(pkgFqn);
            if (!refs.contains(langFqn) || (!shadowedByNested && !shadowedBySibling)) {
                continue;
            }
            int bodyStart = result.indexOf("\npublic record ");
            if (bodyStart < 0) {
                continue;
            }
            String header = result.substring(0, bodyStart);
            String body = result.substring(bodyStart);
            Pattern pattern = Pattern.compile("(?<![\\w$.])" + Pattern.quote(langType) + "(?![\\w$])");
            String updatedBody = replaceShadowedOutsideStringsAndComments(body, pattern, langFqn);
            if (!updatedBody.equals(body)) {
                header = header.replace("import " + langFqn + ";\n", "");
                result = header + updatedBody;
            }
        }
        return result;
    }

    private static void collectNestedNames(RecordModel record, Set<String> names) {
        for (RecordModel nested : record.nested()) {
            names.add(nested.name());
            collectNestedNames(nested, names);
        }
    }

    private static void collectReferencedTypes(RecordModel record, Set<String> refs) {
        for (ComponentModel component : record.components()) {
            collectReferencedTypes(component.type(), refs);
        }
        for (RecordModel nested : record.nested()) {
            collectReferencedTypes(nested, refs);
        }
    }

    private static void collectReferencedTypes(TypeRef typeRef, Set<String> refs) {
        switch (typeRef) {
            case TypeRef.ClassRef classRef -> refs.add(classRef.qualifiedName());
            case TypeRef.ListRef listRef -> collectReferencedTypes(listRef.element(), refs);
            case TypeRef.Primitive ignored -> { }
        }
    }

    private static String replaceShadowedOutsideStringsAndComments(String text, Pattern pattern, String replacement) {
        StringBuilder out = new StringBuilder(text.length());
        int i = 0;
        int n = text.length();
        int codeStart = 0;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '"' || (c == '/' && i + 1 < n && (text.charAt(i + 1) == '/' || text.charAt(i + 1) == '*'))) {
                if (i > codeStart) {
                    appendQualifiedSegment(out, text, codeStart, i, pattern, replacement);
                }
                if (c == '"') {
                    int start = i++;
                    while (i < n) {
                        char sc = text.charAt(i++);
                        if (sc == '\\' && i < n) {
                            i++;
                        } else if (sc == '"') {
                            break;
                        }
                    }
                    out.append(text, start, i);
                } else if (text.charAt(i + 1) == '/') {
                    int start = i;
                    int nl = text.indexOf('\n', i);
                    i = nl < 0 ? n : nl + 1;
                    out.append(text, start, i);
                } else {
                    int start = i;
                    int end = text.indexOf("*/", i + 2);
                    i = end < 0 ? n : end + 2;
                    out.append(text, start, i);
                }
                codeStart = i;
            } else {
                i++;
            }
        }
        if (n > codeStart) {
            appendQualifiedSegment(out, text, codeStart, n, pattern, replacement);
        }
        return out.toString();
    }

    private static void appendQualifiedSegment(StringBuilder out, String fullText, int start, int end,
                                               Pattern pattern, String replacement) {
        String segment = fullText.substring(start, end);
        Matcher matcher = pattern.matcher(segment);
        int last = 0;
        while (matcher.find()) {
            int absStart = start + matcher.start();
            int absEnd = start + matcher.end();
            out.append(segment, last, matcher.start());
            if (!isBareTypePosition(fullText, absStart, absEnd)) {
                out.append(matcher.group());
            } else {
                String prefix = nullableAnnotationBefore(out);
                if (prefix != null) {
                    int pkgEnd = replacement.lastIndexOf('.') + 1;
                    String pkg = replacement.substring(0, pkgEnd);
                    String simple = replacement.substring(pkgEnd);
                    int removeStart = out.length() - prefix.length();
                    out.delete(removeStart, out.length());
                    out.append(pkg).append(prefix).append(simple);
                } else {
                    out.append(replacement);
                }
            }
            last = matcher.end();
        }
        out.append(segment, last, segment.length());
    }

    private static @org.jspecify.annotations.Nullable String nullableAnnotationBefore(StringBuilder out) {
        int end = out.length();
        int p = end - 1;
        while (p >= 0 && Character.isWhitespace(out.charAt(p))) {
            p--;
        }
        int annEnd = p + 1;
        for (String ann : List.of("@org.jspecify.annotations.Nullable", "@Nullable")) {
            if (annEnd >= ann.length() && out.substring(annEnd - ann.length(), annEnd).equals(ann)) {
                int before = annEnd - ann.length() - 1;
                while (before >= 0 && Character.isWhitespace(out.charAt(before))) {
                    before--;
                }
                if (before < 0 || out.charAt(before) != '.') {
                    return out.substring(annEnd - ann.length(), end);
                }
            }
        }
        return null;
    }

    private static boolean isBareTypePosition(String text, int start, int end) {
        // Forward check: a type token is followed by '>' (generic arg) or a component name identifier
        int f = end;
        while (f < text.length() && Character.isWhitespace(text.charAt(f))) {
            f++;
        }
        if (f >= text.length()) {
            return false;
        }
        char next = text.charAt(f);
        if (next != '>' && !Character.isJavaIdentifierStart(next)) {
            return false;
        }
        // Backward check: skip already-qualified types, record declarations, and Outer.@Nullable Inner
        int p = skipWhitespaceBack(text, start);
        if (p < 0) {
            return false;
        }
        if (text.charAt(p) == '.') {
            return false;
        }
        if (endsWithWordAt(text, p + 1, "record")) {
            return false;
        }
        int nullableEnd = p + 1;
        String shortAnn = "@Nullable";
        String longAnn = "@org.jspecify.annotations.Nullable";
        if (nullableEnd >= shortAnn.length() && text.regionMatches(nullableEnd - shortAnn.length(), shortAnn, 0, shortAnn.length())) {
            int beforeAnn = skipWhitespaceBack(text, nullableEnd - shortAnn.length());
            if (beforeAnn >= 0 && text.charAt(beforeAnn) == '.') {
                return false;
            }
        }
        if (nullableEnd >= longAnn.length() && text.regionMatches(nullableEnd - longAnn.length(), longAnn, 0, longAnn.length())) {
            int beforeAnn = skipWhitespaceBack(text, nullableEnd - longAnn.length());
            if (beforeAnn >= 0 && text.charAt(beforeAnn) == '.') {
                return false;
            }
        }
        return true;
    }

    private static int skipWhitespaceBack(String text, int endExclusive) {
        int p = endExclusive - 1;
        while (p >= 0 && Character.isWhitespace(text.charAt(p))) {
            p--;
        }
        return p;
    }

    private static boolean endsWithWordAt(String text, int endExclusive, String word) {
        int start = endExclusive - word.length();
        if (start < 0 || !text.regionMatches(start, word, 0, word.length())) {
            return false;
        }
        return start == 0 || !Character.isJavaIdentifierPart(text.charAt(start - 1));
    }

    private static String formatRecordJavadoc(RecordModel record) {
        StringBuilder sb = new StringBuilder(escapeForJavaPoet(escapeJavadoc(record.javadoc())));
        if (!record.components().isEmpty()) {
            sb.append("\n\n");
            for (int i = 0; i < record.components().size(); i++) {
                ComponentModel component = record.components().get(i);
                String desc = component.description() == null
                    ? "The {@code " + component.graphQLName() + "} field."
                    : component.description();
                String[] lines = escapeJavadoc(desc).split("\\R", -1);
                sb.append("@param ").append(component.javaName()).append(' ').append(escapeForJavaPoet(lines[0]));
                for (int j = 1; j < lines.length; j++) {
                    sb.append("\n       ").append(escapeForJavaPoet(lines[j]));
                }
                if (i < record.components().size() - 1) {
                    sb.append('\n');
                }
            }
        }
        return sb.toString();
    }

    private static String formatJavadoc(String text) {
        return escapeForJavaPoet(escapeJavadoc(text));
    }

    private static void appendJavadoc(StringBuilder sb, String indent, String text) {
        sb.append(indent).append("/**\n");
        for (String line : escapeJavadoc(text).split("\\R", -1)) {
            sb.append((indent + " * " + line).stripTrailing()).append('\n');
        }
        sb.append(indent).append(" */\n");
    }

    private static String escapeForJavaPoet(String text) {
        // JavaPoet treats '$' as a format specifier in addJavadoc(String, Object...)
        return text.replace("$", "$$");
    }

    private static String escapeJavadoc(String text) {
        // keep the {@code ...} tags the generator writes, escape everything that comes from the schema
        StringBuilder sb = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            if (text.startsWith("{@code ", i)) {
                int end = text.indexOf('}', i);
                if (end > 0) {
                    sb.append("{@code ").append(escapeHtml(text.substring(i + 7, end))).append('}');
                    i = end + 1;
                    continue;
                }
            }
            sb.append(escapeHtml(String.valueOf(text.charAt(i))));
            i++;
        }
        return sb.toString().replace("*/", "*&#47;");
    }

    private static String escapeHtml(String text) {
        return text.replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("@", "&#64;")
            .replace("\\", "&#92;")
            .replace("{", "&#123;")
            .replace("}", "&#125;");
    }

    /**
     * Returns the expression of a string constant: a literal, or the literal chunks of a long string joined
     * with {@link String#concat} in a balanced tree so that each chunk fits the class-file constant-pool limit.
     */
    private static String constantValue(String value) {
        List<String> chunks = new ArrayList<>();
        for (int start = 0; start < value.length() || start == 0; start += MAX_LITERAL_CHARS) {
            chunks.add(literal(value.substring(start, Math.min(value.length(), start + MAX_LITERAL_CHARS))));
        }
        return joined(chunks);
    }

    private static String joined(List<String> chunks) {
        if (chunks.size() == 1) {
            return chunks.get(0);
        }
        int middle = (chunks.size() + 1) / 2;
        return joined(chunks.subList(0, middle)) + ".concat(" + joined(chunks.subList(middle, chunks.size())) + ")";
    }

    private static String literal(String value) {
        StringBuilder sb = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20 || c > 0x7e) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.append('"').toString();
    }
}
