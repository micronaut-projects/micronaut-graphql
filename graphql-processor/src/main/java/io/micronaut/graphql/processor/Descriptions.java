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

import com.github.javaparser.StaticJavaParser;
import com.github.javaparser.javadoc.Javadoc;
import com.github.javaparser.javadoc.JavadocBlockTag;
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The descriptions of the generated schema: that of {@link GraphQLDescription}, or else, unless
 * the {@value #OPTION} option is {@value #NONE}, the documentation comment of the element, with
 * its markup turned into plain text.
 *
 * <ul>
 *     <li>A type, field or enum value is described by the main description of its comment, without
 *     its block tags. A field of a method with no main description is described by its
 *     {@code @return} tag.</li>
 *     <li>A field of a property is described by the comment of the property, of its field, of its
 *     getter or of its setter, or else by the {@code @param} or {@code @property} tag of its class,
 *     which documents a record component or a Kotlin constructor property.</li>
 *     <li>An argument is described by the {@code @param} tag of its method, and an input field
 *     built through a constructor by that of the constructor, or else as a property.</li>
 * </ul>
 *
 * <p>Javadoc inline tags become text: {@code {@code x}} becomes {@code `x`}, and
 * {@code {@link X label}} the label, or else the reference. HTML tags are removed, paragraphs are
 * kept, and the lines of a paragraph are joined. In Kotlin, a KDoc link {@code [X]} becomes
 * {@code X}.</p>
 *
 * @since 6.0.0
 */
final class Descriptions {

    /**
     * The annotation processor option that sets where the descriptions of a generated schema come
     * from besides {@link GraphQLDescription}: {@value #JAVADOC}, the default, or {@value #NONE}.
     */
    static final String OPTION = "micronaut.graphql.schema.descriptions";

    /**
     * The value of {@link #OPTION} that describes the schema with documentation comments.
     */
    static final String JAVADOC = "javadoc";

    /**
     * The value of {@link #OPTION} that describes the schema with {@link GraphQLDescription} alone.
     */
    static final String NONE = "none";

    /**
     * The tag of a parameter, or of a record component or a constructor property of a class.
     */
    private static final String PARAM = "param";
    /**
     * KDoc's tag of a property of a class.
     */
    private static final String PROPERTY = "property";

    private static final Pattern HTML_TAG = Pattern.compile("</?([a-zA-Z][a-zA-Z0-9]*)\\b[^<>]*>");
    private static final Pattern ENTITY = Pattern.compile("&(#[0-9]+|#[xX][0-9a-fA-F]+|[a-zA-Z]+);");
    private static final Pattern KDOC_LINK = Pattern.compile("\\[([A-Za-z_][\\w.]*)](?![(\\[])");
    /**
     * KDoc's {@code @param[name]} and {@code @property[name]}, which javaparser reads as a tag of
     * that whole name.
     */
    private static final Pattern BRACKETED_TAG = Pattern.compile("(param|property)\\[(.*)]");
    /**
     * Stands for a line break of the text, which the lines of a paragraph that are joined keep.
     */
    private static final char LINE_BREAK = '\uE000';
    private static final Map<String, String> ENTITIES = Map.of(
            "lt", "<", "gt", ">", "amp", "&", "quot", "\"", "apos", "'", "nbsp", " ");

    private final VisitorContext context;
    private final boolean readsComments;
    /**
     * The comments of the classes of the module that an incremental javac compilation reads from
     * their class files, if it is one.
     */
    private final @Nullable JavacComments comments;

    /**
     * @param context       the visitor context
     * @param readsComments whether documentation comments describe the elements that have no
     *                      {@link GraphQLDescription}
     */
    Descriptions(VisitorContext context, boolean readsComments) {
        this.context = context;
        this.readsComments = readsComments;
        this.comments = readsComments && context.getLanguage() == VisitorContext.Language.JAVA ? JavacComments.of(context) : null;
    }

    /**
     * @param context the visitor context
     * @param value   the value of the option, if any
     * @return the descriptions that the option sets, or {@code null} when it is no value of the
     * option
     */
    static @Nullable Descriptions of(VisitorContext context, @Nullable String value) {
        if (describesWithComments(value)) {
            return new Descriptions(context, true);
        }
        return value != null && value.trim().equals(NONE) ? new Descriptions(context, false) : null;
    }

    /**
     * @param value the value of the option, if any
     * @return whether it describes the schema with documentation comments
     */
    static boolean describesWithComments(@Nullable String value) {
        return value == null || value.isBlank() || value.trim().equals(JAVADOC);
    }

    /**
     * @param element a type, a method or an enum constant
     * @return its description, if any
     */
    @Nullable String of(Element element) {
        String explicit = explicit(element);
        if (explicit != null || !readsComments) {
            return explicit;
        }
        Doc doc = doc(element);
        if (doc == null) {
            return null;
        }
        return element instanceof MethodElement && doc.main() == null ? doc.tag("return") : doc.main();
    }

    /**
     * @param property a property of a class
     * @param owner    the class whose field it is
     * @return the description of the property's field, if any
     */
    @Nullable String ofProperty(PropertyElement property, ClassElement owner) {
        String explicit = explicit(property);
        if (explicit != null || !readsComments) {
            return explicit;
        }
        return documented(property, owner);
    }

    /**
     * @param parameter a parameter of a resolver method
     * @param method    the method
     * @return the description of the argument it binds, if any
     */
    @Nullable String ofArgument(ParameterElement parameter, MethodElement method) {
        String explicit = explicit(parameter);
        if (explicit != null || !readsComments) {
            return explicit;
        }
        Doc doc = doc(method);
        return doc == null ? null : doc.tag(PARAM, parameter.getName());
    }

    /**
     * @param parameter   a parameter of the constructor that builds an input type
     * @param constructor the constructor
     * @param type        the class of the input type
     * @return the description of the input field, if any
     */
    @Nullable String ofConstructorParameter(ParameterElement parameter, MethodElement constructor, ClassElement type) {
        String explicit = explicit(parameter);
        PropertyElement property = null;
        for (PropertyElement candidate : type.getBeanProperties()) {
            if (candidate.getName().equals(parameter.getName())) {
                property = candidate;
            }
        }
        if (explicit == null && property != null) {
            explicit = explicit(property);
        }
        if (explicit != null || !readsComments) {
            return explicit;
        }
        Doc doc = doc(constructor);
        String described = doc == null ? null : doc.tag(PARAM, parameter.getName());
        if (described != null) {
            return described;
        }
        return property != null ? documented(property, type) : classTag(type, parameter.getName());
    }

    /**
     * @param element an element that {@link Deprecated} marks
     * @return the reason of its deprecation that the {@code @deprecated} tag of its documentation
     * comment gives, or of the field or the getter of a property, if any
     */
    @Nullable String deprecation(Element element) {
        if (!readsComments) {
            return null;
        }
        List<Element> candidates = new ArrayList<>();
        candidates.add(element);
        ClassElement owner = null;
        if (element instanceof PropertyElement property) {
            owner = property.getOwningType();
            property.getField().ifPresent(candidates::add);
            property.getReadMethod().ifPresent(candidates::add);
        }
        for (Element candidate : candidates) {
            Doc doc = owner != null ? memberDoc(candidate, owner) : doc(candidate);
            String reason = doc == null ? null : doc.tag("deprecated");
            if (reason != null) {
                return reason;
            }
        }
        return null;
    }

    private static @Nullable String explicit(Element element) {
        return element.stringValue(GraphQLDescription.class).orElse(null);
    }

    /**
     * The comment of the property, of its field, getter or setter, or the tag of its class.
     */
    private @Nullable String documented(PropertyElement property, ClassElement owner) {
        List<Element> candidates = new ArrayList<>();
        candidates.add(property);
        property.getField().ifPresent(candidates::add);
        property.getReadMethod().ifPresent(candidates::add);
        property.getWriteMethod().ifPresent(candidates::add);
        for (Element candidate : candidates) {
            Doc doc = memberDoc(candidate, owner);
            if (doc != null) {
                String text = doc.main() != null || !(candidate instanceof MethodElement) ? doc.main() : doc.tag("return");
                if (text != null) {
                    return text;
                }
            }
        }
        return classTag(owner, property.getName());
    }

    /**
     * @return the {@code @param} tag of a record component, or the {@code @property} or
     * {@code @param} tag of a Kotlin constructor property, in the comment of the class
     */
    private @Nullable String classTag(ClassElement owner, String name) {
        Doc doc = doc(owner);
        if (doc == null) {
            return null;
        }
        String property = doc.tag(PROPERTY, name);
        return property != null ? property : doc.tag(PARAM, name);
    }

    private @Nullable Doc doc(Element element) {
        String raw = comment(element);
        return raw == null ? null : parse(raw, isKotlin(element));
    }

    /**
     * @param member a property of the class, or its field or accessor
     * @param owner  the class
     * @return the comment of the member, if it has one that is not that of the class: Groovy gives
     * the comment of a record to the field of its first component as well, which the {@code @param}
     * tag of the record describes instead
     */
    private @Nullable Doc memberDoc(Element member, ClassElement owner) {
        String raw = comment(member);
        if (raw == null || owner.isRecord() && raw.equals(comment(owner))) {
            return null;
        }
        return parse(raw, isKotlin(member));
    }

    private @Nullable String comment(Element element) {
        String raw = documentation(element);
        if (raw == null && element instanceof ClassElement type) {
            // a use of a class, such as a type argument, may not have the comment of its declaration,
            // as in Groovy
            raw = context.getClassElement(type.getName()).map(this::documentation).orElse(null);
        }
        return raw;
    }

    private @Nullable String documentation(Element element) {
        String raw;
        try {
            raw = element.getDocumentation(false).orElse(null);
        } catch (RuntimeException e) {
            // a compiler that cannot give the comment of an element, such as one of a library
            raw = null;
        }
        if (raw == null && comments != null) {
            // a class of the module that an incremental compilation reads from its class file
            raw = comments.comment(element);
        }
        return raw == null || raw.isBlank() ? null : raw;
    }

    private boolean isKotlin(Element element) {
        if (context.getLanguage() == VisitorContext.Language.KOTLIN) {
            return true;
        }
        if (context.getLanguage() != VisitorContext.Language.JAVA) {
            return false;
        }
        ClassElement type = element instanceof ClassElement classElement ? classElement
                : element instanceof MemberElement member ? member.getOwningType() : null;
        // a kapt stub keeps the KDoc of the Kotlin class
        return type != null && KaptStubs.isKotlin(type.getNativeType());
    }

    /**
     * Parses a documentation comment, as the compiler gives it: with or without its delimiters
     * and the leading {@code *} of its lines. javaparser splits it into its main description and
     * block tags; their inline tags and HTML are turned into plain text here, from their text as it
     * is written, as javaparser ends an inline tag at its first closing brace, which would cut
     * {@code {@code {a}}} short.
     *
     * @param raw    the comment
     * @param kotlin whether it is KDoc
     * @return its main description and block tags, as plain text
     */
    static Doc parse(String raw, boolean kotlin) {
        String text = raw.strip();
        if (text.startsWith("/**")) {
            text = text.substring(3);
        }
        if (text.endsWith("*/")) {
            text = text.substring(0, text.length() - 2);
        }
        Javadoc javadoc = StaticJavaParser.parseJavadoc(text, false);
        Map<String, String> tags = new LinkedHashMap<>();
        for (JavadocBlockTag tag : javadoc.getBlockTags()) {
            String content = tag.getContent().toText();
            String name = tag.getTagName();
            Matcher bracketed = BRACKETED_TAG.matcher(name);
            if (bracketed.matches()) {
                name = bracketed.group(1) + ":" + bracketed.group(2).strip();
            } else if (tag.getType() == JavadocBlockTag.Type.PARAM) {
                name = PARAM + ":" + unbracketed(tag.getName().orElse(""));
            } else if (name.equals(PROPERTY)) {
                // KDoc's tag of a constructor property, which javaparser does not know
                String[] parts = content.strip().split("\\s+", 2);
                name = PROPERTY + ":" + unbracketed(parts[0]);
                content = parts.length > 1 ? parts[1] : "";
            }
            tags.putIfAbsent(name, content);
        }
        Map<String, String> rendered = new LinkedHashMap<>();
        tags.forEach((name, value) -> {
            String plain = plain(value, kotlin);
            if (plain != null) {
                rendered.put(name, plain);
            }
        });
        return new Doc(plain(javadoc.getDescription().toText(), kotlin), rendered);
    }

    /**
     * @param name the name of a KDoc {@code @param} or {@code @property} tag, as javaparser reads
     *             it when a space separates the tag from its name
     * @return the name without the brackets that KDoc allows around it, as in {@code @param [first]}
     */
    private static String unbracketed(String name) {
        return name.length() > 1 && name.startsWith("[") && name.endsWith("]") ? name.substring(1, name.length() - 1).strip() : name;
    }

    /**
     * @return the text with its inline tags and HTML turned into plain text, its paragraphs
     * separated by a blank line, or {@code null} if it is empty
     */
    private static @Nullable String plain(String text, boolean kotlin) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < text.length()) {
            Markup markup = markup(text, i, kotlin);
            if (markup != null) {
                out.append(markup.text());
                i = markup.end();
            } else {
                out.append(text.charAt(i));
                i++;
            }
        }
        List<String> paragraphs = new ArrayList<>();
        for (String paragraph : out.toString().split("\\n\\s*\\n")) {
            String joined = paragraph.strip().replaceAll("\\s+", " ")
                    .replaceAll(" ?" + LINE_BREAK + " ?", "\n").strip();
            if (!joined.isEmpty()) {
                paragraphs.add(joined);
            }
        }
        return paragraphs.isEmpty() ? null : String.join("\n\n", paragraphs);
    }

    /**
     * @return the inline tag, HTML tag, entity or KDoc link that starts at the index, or
     * {@code null} if none does
     */
    private static @Nullable Markup markup(String text, int start, boolean kotlin) {
        return switch (text.charAt(start)) {
            case '{' -> {
                int end = text.startsWith("{@", start) ? closingBrace(text, start) : -1;
                yield end > 0 ? new Markup(inlineTag(text.substring(start + 2, end)), end + 1) : null;
            }
            case '<' -> markup(HTML_TAG, text, start, tag -> htmlTag(tag.group(0), tag.group(1).toLowerCase(Locale.ROOT)));
            case '&' -> markup(ENTITY, text, start, entity -> entity(entity.group(1), entity.group(0)));
            case '[' -> kotlin ? markup(KDOC_LINK, text, start, link -> link.group(1)) : null;
            default -> null;
        };
    }

    private static @Nullable Markup markup(Pattern pattern, String text, int start, Function<MatchResult, String> plain) {
        Matcher matcher = pattern.matcher(text).region(start, text.length());
        return matcher.lookingAt() ? new Markup(plain.apply(matcher), matcher.end()) : null;
    }

    /**
     * @return the index of the brace that closes the inline tag that starts at the index, or -1
     */
    private static int closingBrace(String text, int start) {
        int depth = 0;
        for (int i = start; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return -1;
    }

    private static String inlineTag(String tag) {
        String[] parts = tag.split("\\s+", 2);
        String name = parts[0];
        String content = parts.length > 1 ? parts[1].strip() : "";
        return switch (name) {
            case "code" -> content.isEmpty() ? "" : "`" + content + "`";
            case "link", "linkplain" -> {
                int end = referenceEnd(content);
                String label = content.substring(end).strip();
                yield label.isEmpty() ? reference(content.substring(0, end)) : label;
            }
            case "value" -> reference(content);
            case "inheritDoc", "docRoot" -> "";
            default -> content;
        };
    }

    /**
     * @return the end of the reference that a link starts with: the first space that is not in its
     * parameter list
     */
    private static int referenceEnd(String content) {
        int depth = 0;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                depth--;
            } else if (depth <= 0 && Character.isWhitespace(c)) {
                return i;
            }
        }
        return content.length();
    }

    /**
     * @return a reference of a Javadoc link as text: {@code Book#title()} as {@code Book.title}
     */
    private static String reference(String reference) {
        String text = reference;
        int parameters = text.indexOf('(');
        if (parameters >= 0) {
            text = text.substring(0, parameters);
        }
        if (text.startsWith("#")) {
            text = text.substring(1);
        }
        return text.replace('#', '.');
    }

    private static String htmlTag(String tag, String name) {
        boolean closing = tag.startsWith("</");
        return switch (name) {
            case "p", "pre", "ul", "ol", "dl", "blockquote", "h1", "h2", "h3", "h4", "h5", "h6", "table" -> "\n\n";
            case "li", "dt" -> closing ? "" : "\n\n- ";
            case "br" -> String.valueOf(LINE_BREAK);
            case "code", "tt" -> "`";
            default -> "";
        };
    }

    private static String entity(String name, String text) {
        if (name.startsWith("#")) {
            boolean hex = name.startsWith("#x") || name.startsWith("#X");
            int codePoint;
            try {
                codePoint = Integer.parseInt(name.substring(hex ? 2 : 1), hex ? 16 : 10);
            } catch (NumberFormatException e) {
                // beyond the range of an int
                return text;
            }
            // a reference to no character is kept as it is written
            if (!Character.isValidCodePoint(codePoint) || Character.getType(codePoint) == Character.SURROGATE) {
                return text;
            }
            return new String(Character.toChars(codePoint));
        }
        return ENTITIES.getOrDefault(name, text);
    }

    /**
     * A piece of the markup of a documentation comment.
     *
     * @param text what it is as plain text
     * @param end  the index at which the text past it starts
     */
    private record Markup(String text, int end) {
    }

    /**
     * A parsed documentation comment.
     *
     * @param main the main description, if any
     * @param tags the text of each block tag, by name, and by {@code param:name} or
     *             {@code property:name} for those that document a parameter or a property
     */
    record Doc(@Nullable String main, Map<String, String> tags) {

        /**
         * @param name the name of the tag, such as {@code return}
         * @return the text of the tag, if any
         */
        @Nullable String tag(String name) {
            return tags.get(name);
        }

        /**
         * @param name      the name of the tag, {@code param} or {@code property}
         * @param parameter the name of the parameter or property that it documents
         * @return the text of the tag, if any
         */
        @Nullable String tag(String name, String parameter) {
            return tags.get(name + ":" + parameter);
        }
    }
}
