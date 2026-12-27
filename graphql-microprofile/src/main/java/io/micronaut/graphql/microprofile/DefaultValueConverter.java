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
package io.micronaut.graphql.microprofile;

import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.annotation.GraphQLScalar;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.TypedElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Converts MicroProfile GraphQL {@code @DefaultValue} strings into constant GraphQL SDL value
 * literals.
 *
 * @since 6.0.0
 */
final class DefaultValueConverter {

    private static final Pattern GRAPHQL_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern NUMBER = Pattern.compile("-?\\d+(\\.\\d+)?([eE][-+]?\\d+)?");
    /**
     * A JSON number, which has no leading zero but for a zero integer part.
     */
    private static final Pattern JSON_NUMBER = Pattern.compile("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][-+]?\\d+)?");

    private static final Set<String> PRIMITIVE_OPTIONALS = Set.of(
        "java.util.OptionalInt", "java.util.OptionalLong", "java.util.OptionalDouble");

    private static final Set<String> STRING_SCALARS = Set.of(
        "java.util.UUID",
        "java.net.URI",
        "java.net.URL",
        "java.time.LocalDate",
        "java.time.LocalTime",
        "java.time.LocalDateTime",
        "java.time.OffsetDateTime",
        "java.time.ZonedDateTime",
        "java.time.Instant",
        "java.time.OffsetTime",
        "java.time.Duration",
        "java.time.Period"
    );

    /**
     * The scalars of a string value whose default {@code @Bindable} carries: those that the
     * annotation processor reads a default of {@code @Bindable} for.
     */
    private static final Set<String> BINDABLE_STRING_SCALARS = Set.of(
        "java.util.UUID",
        "java.time.LocalDate",
        "java.time.LocalTime",
        "java.time.LocalDateTime",
        "java.time.OffsetDateTime",
        "java.time.OffsetTime",
        "java.time.ZonedDateTime",
        "java.time.Instant"
    );

    private static final Set<String> NUMBER_SCALARS = Set.of(
        "byte", "java.lang.Byte",
        "short", "java.lang.Short",
        "int", "java.lang.Integer",
        "long", "java.lang.Long",
        "float", "java.lang.Float",
        "double", "java.lang.Double",
        "java.math.BigInteger",
        "java.math.BigDecimal"
    );

    private DefaultValueConverter() {
    }

    /**
     * @return the text without the whitespace of JSON around it: space, tab, line feed and
     * carriage return, and not, as {@link String#strip()} would, a form feed, which makes it invalid
     */
    private static String stripJson(String raw) {
        int start = 0;
        int end = raw.length();
        while (start < end && " \t\n\r".indexOf(raw.charAt(start)) >= 0) {
            start++;
        }
        while (end > start && " \t\n\r".indexOf(raw.charAt(end - 1)) >= 0) {
            end--;
        }
        return raw.substring(start, end);
    }

    /**
     * @param raw     the value of {@code @DefaultValue}
     * @param element the parameter of an argument, or the field, setter or constructor parameter of
     *                an input field, whose type the value is read as
     * @param context the visitor context, which a value that is not valid fails
     * @return the default value as a constant GraphQL value, or {@code null} if it is not valid,
     * which has been reported
     */
    static @Nullable String toGraphQLLiteral(String raw, TypedElement element, VisitorContext context) {
        ClassElement type = unwrapOptional(element.getGenericType());
        // a list or an input object is read as JSON, which only the whitespace of JSON surrounds
        String text = isListLike(type) || isInputObject(type) ? stripJson(raw) : raw.strip();
        DefaultValueCheck check = DefaultValueCheck.of(element, context);
        if ("null".equals(text) && isNullable(type, element)) {
            return "null";
        }
        if (isListLike(type)) {
            // before the scalars: an array, such as a String[], is assignable to its component type,
            // and the default of a list, formatted or not, is a JSON array
            if (text.startsWith("[")) {
                return convertJson(text, type, check, element, context);
            }
            context.fail("@DefaultValue of MicroProfile GraphQL is not a JSON array for the list " + describe(element) + ": " + raw,
                element);
            return null;
        }
        try {
            // a value that @DateFormat or @NumberFormat formats is a String in the schema, whatever
            // its Java type, and its default is the formatted text, which the argument is parsed from
            if (check.strings() || isStringScalar(type)) {
                // the declared type picks the parsing: a string is the value itself, even one that
                // starts as JSON does
                return quoted(check.text(raw, type));
            }
            if (isBooleanOrNumber(text, type)) {
                return check.number(text, type);
            }
        } catch (IllegalArgumentException e) {
            context.fail("@DefaultValue of MicroProfile GraphQL is not valid for " + describe(element) + ": " + e.getMessage(), element);
            return null;
        }
        if (type.isEnum()) {
            return enumLiteral(text, element, context);
        }
        if (isInputObject(type) && text.startsWith("{")) {
            return convertJson(text, type, check, element, context);
        }
        context.fail("@DefaultValue of MicroProfile GraphQL is not valid for " + describe(element) + ": " + raw, element);
        return null;
    }

    /**
     * @param type    the type of the value of an element, inside any {@code Optional}
     * @param element the element
     * @return whether {@code null} is a default value of the element, rather than its text
     */
    private static boolean isNullable(ClassElement type, TypedElement element) {
        // a list, even an array of strings or of primitives, which are assignable to their component type, may be null,
        // and an OptionalInt, OptionalLong or OptionalDouble is empty for null, though its value is a primitive
        return isListLike(type) || PRIMITIVE_OPTIONALS.contains(element.getGenericType().getName())
            || !type.isPrimitive() && !isStringScalar(type);
    }

    private static boolean isBooleanOrNumber(String text, ClassElement type) {
        return isBooleanScalar(type)
            ? "true".equals(text) || "false".equals(text)
            : isNumberScalar(type) && NUMBER.matcher(text).matches();
    }

    /**
     * The text that {@code @Bindable(defaultValue = ...)} carries for a simple default of an input
     * field: a string, a number, a boolean, the name of an enum constant, a date, a time or a
     * UUID, which Micronaut's conversion service converts from the text to the type of the field,
     * as Micronaut Serialization does when it builds the deserializer of the class. A JSON object
     * or list, a null, a formatted value, a custom scalar and a value in an {@code Optional} are
     * not carried by {@code @Bindable}, whose conversion would fail.
     *
     * @param raw     the value of {@code @DefaultValue}, which {@link #toGraphQLLiteral} has checked
     * @param literal the GraphQL value it converts to
     * @param element the field, setter or constructor parameter of the input field
     * @return the text, without the surrounding whitespace for a value but a string, or
     * {@code null} if {@code @Bindable} does not carry the default
     */
    static @Nullable String toBindableValue(String raw, String literal, TypedElement element) {
        ClassElement type = element.getGenericType();
        if ("null".equals(literal) || element.hasAnnotation(GraphQLScalar.class) || unwrapOptional(type) != type) {
            return null;
        }
        String name = type.getName();
        if ("java.lang.String".equals(name) || "char".equals(name) || "java.lang.Character".equals(name)) {
            return raw;
        }
        if (isNumberScalar(type)) {
            // without the fraction or the exponent of an integer, which no converter reads
            return literal;
        }
        if (isBooleanScalar(type) || BINDABLE_STRING_SCALARS.contains(name)) {
            return raw.strip();
        }
        if (type instanceof EnumElement enumElement
            && enumElement.elements().stream().anyMatch(constant -> constant.getName().equals(literal))) {
            // the name of the constant, without the quotes of a quoted default
            return literal;
        }
        return null;
    }

    private static @Nullable String convertJson(String json, ClassElement targetType, DefaultValueCheck check, TypedElement element,
                                                VisitorContext context) {
        try {
            Object parsed = new JsonReader(json).parseRoot();
            return formatJsonValue(parsed, targetType, check);
        } catch (IllegalArgumentException e) {
            context.fail("@DefaultValue of MicroProfile GraphQL has invalid JSON for " + describe(element) + ": " + e.getMessage(),
                element);
            return null;
        }
    }

    private static String formatJsonValue(@Nullable Object value, ClassElement targetType, DefaultValueCheck check) {
        ClassElement type = unwrapOptional(targetType);
        if (value == null) {
            // an array of primitives, such as a row of an int[][], may be null, and so may an
            // OptionalInt, OptionalLong or OptionalDouble, which binds it as empty
            if (type.isPrimitive() && !type.isArray() && !PRIMITIVE_OPTIONALS.contains(targetType.getName())) {
                throw new IllegalArgumentException("null cannot bind to primitive type " + type.getName());
            }
            return "null";
        }
        if (value instanceof List<?> list) {
            return formatJsonList(list, type, check);
        }
        if (value instanceof Map<?, ?> map) {
            return formatJsonObject(map, type, check);
        }
        if (type.isEnum()) {
            if (value instanceof String str && GRAPHQL_NAME.matcher(str).matches()) {
                return str;
            }
            throw new IllegalArgumentException("invalid enum value " + value + " for " + type.getSimpleName());
        }
        return switch (value) {
            case String str -> quoted(check.text(str, type));
            case RawNumber raw -> {
                String number = check.number(raw.literal(), type);
                yield check.strings() ? quoted(number) : number;
            }
            default -> String.valueOf(value);
        };
    }

    private static String formatJsonList(List<?> list, ClassElement type, DefaultValueCheck check) {
        if (!isListLike(type) && !"java.lang.Object".equals(type.getName())) {
            throw new IllegalArgumentException("expected " + type.getName() + " but found JSON array");
        }
        ClassElement elementType = type.isArray()
            ? type.fromArray()
            : type.getFirstTypeArgument().orElse(ClassElement.of(Object.class));
        List<String> formatted = new ArrayList<>(list.size());
        for (Object item : list) {
            formatted.add(formatJsonValue(item, elementType, check));
        }
        return "[" + String.join(", ", formatted) + "]";
    }

    private static String formatJsonObject(Map<?, ?> map, ClassElement type, DefaultValueCheck check) {
        if (!isInputObject(type)) {
            throw new IllegalArgumentException("expected " + type.getName() + " but found JSON object");
        }
        Map<String, InputField> inputFields = inputFields(type);
        InputField unknown = new InputField(ClassElement.of(Object.class), List.of());
        List<String> fields = new ArrayList<>(map.size());
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (!GRAPHQL_NAME.matcher(key).matches()) {
                throw new IllegalArgumentException("invalid GraphQL input field name: " + key);
            }
            InputField field = inputFields.getOrDefault(key, unknown);
            fields.add(key + ": " + formatJsonValue(entry.getValue(), field.type(), check.field(field.type(), field.sources())));
        }
        return "{" + String.join(", ", fields) + "}";
    }

    /**
     * @return the element as the messages name it: the parameter of an argument, or the field of an input type
     */
    private static String describe(TypedElement element) {
        return (element instanceof ParameterElement && !isConstructorParameter(element) ? "parameter " : "field ") + element.getName();
    }

    private static boolean isConstructorParameter(TypedElement element) {
        return element instanceof ParameterElement parameter && parameter.getMethodElement() instanceof ConstructorElement;
    }

    private static @Nullable String enumLiteral(String stripped, TypedElement element, VisitorContext context) {
        String candidate = stripped;
        if (stripped.length() >= 2 && stripped.startsWith("\"") && stripped.endsWith("\"")) {
            try {
                Object parsed = new JsonReader(stripped).parseRoot();
                if (parsed instanceof String s) {
                    candidate = s;
                }
            } catch (IllegalArgumentException ignored) {
                candidate = stripped;
            }
        }
        if (!GRAPHQL_NAME.matcher(candidate).matches()) {
            context.fail("@DefaultValue for enum " + describe(element) + " is not a valid GraphQL enum value: " + stripped, element);
            return null;
        }
        return candidate;
    }

    private static Map<String, InputField> inputFields(ClassElement type) {
        Map<String, InputField> fields = new LinkedHashMap<>();
        Set<String> constructed = new HashSet<>();
        type.getPrimaryConstructor().ifPresent(ctor -> {
            for (ParameterElement param : ctor.getParameters()) {
                constructed.add(param.getName());
                List<Element> sources = property(type, param.getName())
                    .map(property -> FormatMapping.inputSources(property, param))
                    .orElseGet(() -> List.of(param));
                fields.put(constructorInputName(type, param), new InputField(param.getGenericType(), sources));
            }
        });
        for (PropertyElement property : type.getBeanProperties()) {
            if (!constructed.contains(property.getName())) {
                fields.putIfAbsent(inputName(property, property.getName()),
                    new InputField(property.getGenericType(), FormatMapping.inputSources(property, null)));
            }
        }
        return fields;
    }

    /**
     * A constructor parameter is named by its own {@code @GraphQLName}, or else as the property of the same
     * name is named in the input type, as the annotation processor names it.
     */
    private static String constructorInputName(ClassElement type, ParameterElement parameter) {
        if (parameter.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).isPresent()
            || parameter.stringValue(GraphQLName.class, "input").filter(s -> !s.isEmpty()).isPresent()) {
            return inputName(parameter, parameter.getName());
        }
        return property(type, parameter.getName()).map(property -> inputName(property, property.getName())).orElse(parameter.getName());
    }

    private static Optional<PropertyElement> property(ClassElement type, String name) {
        return type.getBeanProperties().stream().filter(property -> property.getName().equals(name)).findFirst();
    }

    private static String inputName(Element element, String defaultName) {
        return element.stringValue(GraphQLName.class, "input").filter(s -> !s.isEmpty())
            .or(() -> element.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()))
            .orElse(defaultName);
    }

    private static ClassElement unwrapOptional(ClassElement type) {
        return switch (type.getName()) {
            case "java.util.Optional", "io.micronaut.graphql.InputValue" ->
                type.getFirstTypeArgument().orElse(ClassElement.of(Object.class));
            case "java.util.OptionalInt" -> PrimitiveElement.INT;
            case "java.util.OptionalLong" -> PrimitiveElement.LONG;
            case "java.util.OptionalDouble" -> PrimitiveElement.DOUBLE;
            default -> type;
        };
    }

    private static boolean isStringScalar(ClassElement type) {
        return type.isAssignable(CharSequence.class)
            || "char".equals(type.getName())
            || type.isAssignable(Character.class)
            || STRING_SCALARS.contains(type.getName());
    }

    static boolean isNumberScalar(ClassElement type) {
        return NUMBER_SCALARS.contains(type.getName());
    }

    private static boolean isBooleanScalar(ClassElement type) {
        return "boolean".equals(type.getName()) || "java.lang.Boolean".equals(type.getName());
    }

    private static boolean isScalar(ClassElement type) {
        return isStringScalar(type) || isNumberScalar(type) || isBooleanScalar(type);
    }

    private static boolean isListLike(ClassElement type) {
        return type.isArray() || (type.isAssignable(Iterable.class) && !type.isAssignable(Map.class));
    }

    private static boolean isInputObject(ClassElement type) {
        return !type.isPrimitive() && !isListLike(type) && !isScalar(type) && !type.isEnum();
    }

    private static String quoted(String value) {
        StringBuilder quoted = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
                case '"' -> quoted.append("\\\"");
                case '\\' -> quoted.append("\\\\");
                case '\n' -> quoted.append("\\n");
                case '\r' -> quoted.append("\\r");
                case '\t' -> quoted.append("\\t");
                default -> {
                    if (c < 0x20) {
                        quoted.append(String.format("\\u%04x", (int) c));
                    } else {
                        quoted.append(c);
                    }
                }
            }
        }
        return quoted.append('"').toString();
    }

    private record RawNumber(String literal) {
    }

    private static final class JsonReader {
        private final String input;
        private int pos;

        JsonReader(String input) {
            this.input = input;
        }

        @Nullable Object parseRoot() {
            Object value = parseValue();
            skipWhitespace();
            if (pos != input.length()) {
                throw new IllegalArgumentException("unexpected trailing content at position " + pos);
            }
            return value;
        }

        private @Nullable Object parseValue() {
            skipWhitespace();
            if (pos >= input.length()) {
                throw new IllegalArgumentException("unexpected end of JSON");
            }
            char c = input.charAt(pos);
            return switch (c) {
                case '{' -> parseObject();
                case '[' -> parseArray();
                case '"' -> parseString();
                case 't' -> expectLiteral("true", Boolean.TRUE);
                case 'f' -> expectLiteral("false", Boolean.FALSE);
                case 'n' -> expectLiteral("null", null);
                default -> parseNumber();
            };
        }

        private Map<String, @Nullable Object> parseObject() {
            pos++;
            Map<String, @Nullable Object> map = new LinkedHashMap<>();
            skipWhitespace();
            if (peek('}')) {
                pos++;
                return map;
            }
            while (true) {
                skipWhitespace();
                if (!peek('"')) {
                    throw new IllegalArgumentException("expected string key at position " + pos);
                }
                String key = parseString();
                skipWhitespace();
                expect(':');
                Object val = parseValue();
                map.put(key, val);
                skipWhitespace();
                if (peek('}')) {
                    pos++;
                    return map;
                }
                expect(',');
            }
        }

        private List<@Nullable Object> parseArray() {
            pos++;
            List<@Nullable Object> list = new ArrayList<>();
            skipWhitespace();
            if (peek(']')) {
                pos++;
                return list;
            }
            while (true) {
                list.add(parseValue());
                skipWhitespace();
                if (peek(']')) {
                    pos++;
                    return list;
                }
                expect(',');
            }
        }

        private String parseString() {
            expect('"');
            StringBuilder sb = new StringBuilder();
            while (pos < input.length()) {
                char c = input.charAt(pos++);
                if (c == '"') {
                    return sb.toString();
                }
                if (c == '\\') {
                    if (pos >= input.length()) {
                        throw new IllegalArgumentException("unterminated escape sequence");
                    }
                    char esc = input.charAt(pos++);
                    switch (esc) {
                        case '"', '\\', '/' -> sb.append(esc);
                        case 'b' -> sb.append('\b');
                        case 'f' -> sb.append('\f');
                        case 'n' -> sb.append('\n');
                        case 'r' -> sb.append('\r');
                        case 't' -> sb.append('\t');
                        case 'u' -> sb.append(unicodeEscape());
                        default -> throw new IllegalArgumentException("invalid escape \\" + esc);
                    }
                } else if (c < 0x20) {
                    // JSON requires control characters in a string to be escaped
                    throw new IllegalArgumentException(String.format("unescaped control character U+%04X in a string", (int) c));
                } else {
                    sb.append(c);
                }
            }
            throw new IllegalArgumentException("unterminated string");
        }

        /**
         * @return the character of the four hexadecimal digits of a unicode escape, which JSON
         * requires: no sign, as {@link Integer#parseInt} would accept
         */
        private char unicodeEscape() {
            if (pos + 4 > input.length()) {
                throw new IllegalArgumentException("invalid unicode escape");
            }
            int code = 0;
            for (int i = 0; i < 4; i++) {
                char c = input.charAt(pos + i);
                // ASCII only: Character.digit would take other scripts' digits too
                int digit = c < 0x80 ? Character.digit(c, 16) : -1;
                if (digit < 0) {
                    throw new IllegalArgumentException("invalid unicode escape \\u" + input.substring(pos, pos + 4));
                }
                code = code * 16 + digit;
            }
            pos += 4;
            return (char) code;
        }

        private RawNumber parseNumber() {
            int start = pos;
            while (pos < input.length()) {
                char c = input.charAt(pos);
                if (c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E' || (c >= '0' && c <= '9')) {
                    pos++;
                } else {
                    break;
                }
            }
            String token = input.substring(start, pos);
            if (!JSON_NUMBER.matcher(token).matches()) {
                throw new IllegalArgumentException("invalid JSON value at position " + start);
            }
            return new RawNumber(token);
        }

        private @Nullable Object expectLiteral(String literal, @Nullable Object value) {
            if (!input.startsWith(literal, pos)) {
                throw new IllegalArgumentException("invalid literal at position " + pos);
            }
            pos += literal.length();
            return value;
        }

        private void expect(char expected) {
            if (pos >= input.length() || input.charAt(pos) != expected) {
                throw new IllegalArgumentException("expected '" + expected + "' at position " + pos);
            }
            pos++;
        }

        private boolean peek(char ch) {
            return pos < input.length() && input.charAt(pos) == ch;
        }

        private void skipWhitespace() {
            // only the whitespace of JSON: space, tab, line feed and carriage return
            while (pos < input.length() && isJsonWhitespace(input.charAt(pos))) {
                pos++;
            }
        }

        private static boolean isJsonWhitespace(char ch) {
            return ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r';
        }
    }

    /**
     * An input field of a class.
     *
     * @param type    its type
     * @param sources the elements that may have its annotations
     */
    private record InputField(ClassElement type, List<Element> sources) {
    }
}
