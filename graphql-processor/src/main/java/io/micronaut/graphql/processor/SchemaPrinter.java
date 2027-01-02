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

import graphql.language.AstPrinter;
import graphql.language.AstTransformer;
import graphql.language.Description;
import graphql.language.DescribedNode;
import graphql.language.DirectiveDefinition;
import graphql.language.DirectiveLocation;
import graphql.language.Document;
import graphql.language.EnumTypeDefinition;
import graphql.language.EnumValueDefinition;
import graphql.language.FieldDefinition;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.Node;
import graphql.language.NodeVisitorStub;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ScalarTypeDefinition;
import graphql.language.StringValue;
import graphql.language.TypeName;
import graphql.language.UnionTypeDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import graphql.util.TraversalControl;
import graphql.util.TraverserContext;
import graphql.util.TreeTransformerUtil;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Prints a generated schema with GraphQL Java's printer, except for the fields that it prints
 * with a described argument inside the field's line, or with the arguments of a described field
 * each on a line without indentation, closing the list on the last one's line. The arguments of a
 * field stay on its line, as those of any other field, unless one has a description: they are
 * then each on a line of its own, indented, with the list closed on a line after them, as
 * GraphQL.js prints them. So are the arguments of a directive definition, which GraphQL Java prints
 * with a described argument on the line of the directive.
 *
 * <pre>
 * "Lists the books"
 * books(first: Int): [Book!]!
 * "Finds a book"
 * find(
 *   "The title"
 *   title: String
 * ): Book
 * </pre>
 *
 * <p>A description of several lines is printed as a block string, on lines of its own indented as
 * the definition it describes, with its quotes escaped. GraphQL Java's printer writes the text of
 * a block string as it is, and indents only its first line.</p>
 *
 * @since 6.0.0
 */
final class SchemaPrinter {

    private static final String INDENT = "  ";
    private static final String BLOCK_QUOTES = "\"\"\"";

    private SchemaPrinter() {
    }

    /**
     * @param document the schema
     * @return the SDL of the schema
     */
    static String print(Document document) {
        String descriptionPrefix = unique(AstPrinter.printAst(document), "__description");
        Map<String, String> blocks = new HashMap<>();
        // the descriptions to print as block strings are replaced by placeholders, which their lines then replace
        Node<?> withPlaceholders = new AstTransformer().transform(document, new NodeVisitorStub() {
            @Override
            protected TraversalControl visitNode(Node node, TraverserContext<Node> context) {
                Node<?> replaced = replaceDescription(node, descriptionPrefix, blocks);
                return replaced != node ? TreeTransformerUtil.changeNode(context, replaced) : TraversalControl.CONTINUE;
            }
        });
        String sdl = printFields((Document) withPlaceholders);
        return blocks.isEmpty() ? sdl : expand(sdl, '"' + descriptionPrefix, blocks);
    }

    /**
     * Replaces a description of several lines by a placeholder, or by an escaped string if a block
     * string would not keep it as it is.
     *
     * @param prefix the prefix of the placeholders
     * @param blocks the descriptions to print as block strings, by their quoted placeholders, to
     *               which this one is added
     * @return the definition with the new description, or the definition itself if nothing is
     * replaced
     */
    private static Node<?> replaceDescription(Node<?> node, String prefix, Map<String, String> blocks) {
        if (!(node instanceof DescribedNode<?> described) || described.getDescription() == null
                || !described.getDescription().isMultiLine()) {
            return node;
        }
        String content = described.getDescription().getContent();
        if (!survivesBlockString(content)) {
            // reading a block string drops its leading and trailing blank lines and the
            // indentation its lines share, and blanks a line of spaces: an escaped string
            // keeps such a description as it is
            return describe(node, new Description(content, null, false));
        }
        String placeholder = prefix + blocks.size();
        Node<?> replaced = describe(node, new Description(placeholder, null, false));
        if (replaced != node) {
            blocks.put('"' + placeholder + '"', content);
        }
        return replaced;
    }

    /**
     * @param quotedPrefix the prefix of the placeholders, after a quote
     * @return the SDL with the descriptions in the place of their placeholders
     */
    private static String expand(String sdl, String quotedPrefix, Map<String, String> blocks) {
        StringBuilder expanded = new StringBuilder();
        for (String line : sdl.split("\n", -1)) {
            String block = blocks.get(line.strip());
            if (block == null) {
                // a description that GraphQL Java prints on the line of what it describes is an
                // escaped string there
                expandInline(line, quotedPrefix, blocks, expanded);
                expanded.append('\n');
                continue;
            }
            String indent = line.substring(0, line.length() - line.stripLeading().length());
            expanded.append(indent).append(BLOCK_QUOTES).append('\n');
            blockLines(block).forEach(text -> expanded.append(text.isEmpty() ? "" : indent + text).append('\n'));
            expanded.append(indent).append(BLOCK_QUOTES).append('\n');
        }
        return expanded.substring(0, expanded.length() - 1);
    }

    /**
     * @return the lines of a description printed as a block string, unindented, with its triple
     * quotes escaped and its blank lines empty
     */
    private static List<String> blockLines(String content) {
        return content.replace(BLOCK_QUOTES, "\\\"\"\"").lines().map(text -> text.isBlank() ? "" : text).toList();
    }

    /**
     * @return whether a description printed as a block string reads back as it is
     */
    private static boolean survivesBlockString(String content) {
        StringBuilder block = new StringBuilder(BLOCK_QUOTES + "\n");
        blockLines(content).forEach(text -> block.append(text).append('\n'));
        block.append(BLOCK_QUOTES);
        try {
            return Parser.parseValue(block.toString()) instanceof StringValue value && content.equals(value.getValue());
        } catch (InvalidSyntaxException e) {
            return false;
        }
    }

    /**
     * Appends a line, with each placeholder of a description in it replaced by the description as
     * an escaped string. The placeholders are found by their prefix, which no other text has.
     */
    private static void expandInline(String line, String quotedPrefix, Map<String, String> blocks, StringBuilder expanded) {
        int from = 0;
        int at = line.indexOf(quotedPrefix);
        while (at >= 0) {
            int end = at + quotedPrefix.length();
            while (end < line.length() && Character.isDigit(line.charAt(end))) {
                end++;
            }
            String content = end < line.length() && line.charAt(end) == '"' ? blocks.get(line.substring(at, end + 1)) : null;
            if (content == null) {
                expanded.append(line, from, end);
            } else {
                expanded.append(line, from, at).append(AstPrinter.printAst(StringValue.of(content)));
                end++;
            }
            from = end;
            at = line.indexOf(quotedPrefix, from);
        }
        expanded.append(line, from, line.length());
    }

    /**
     * @return a prefix of placeholders that the text does not contain
     */
    private static String unique(String text, String prefix) {
        String unique = prefix;
        while (text.contains(unique)) {
            unique += "_";
        }
        return unique;
    }

    /**
     * @return the definition with the description, or the definition itself if it is of a kind
     * that the generated schema does not describe
     */
    private static Node<?> describe(Node<?> node, Description description) {
        return switch (node) {
            case FieldDefinition field -> field.transform(builder -> builder.description(description));
            case InputValueDefinition input -> input.transform(builder -> builder.description(description));
            case EnumValueDefinition value -> value.transform(builder -> builder.description(description));
            case ObjectTypeDefinition type when type.getClass() == ObjectTypeDefinition.class ->
                    type.transform(builder -> builder.description(description));
            case InterfaceTypeDefinition type when type.getClass() == InterfaceTypeDefinition.class ->
                    type.transform(builder -> builder.description(description));
            case UnionTypeDefinition type when type.getClass() == UnionTypeDefinition.class ->
                    type.transform(builder -> builder.description(description));
            case EnumTypeDefinition type when type.getClass() == EnumTypeDefinition.class ->
                    type.transform(builder -> builder.description(description));
            case InputObjectTypeDefinition type when type.getClass() == InputObjectTypeDefinition.class ->
                    type.transform(builder -> builder.description(description));
            case ScalarTypeDefinition type when type.getClass() == ScalarTypeDefinition.class ->
                    type.transform(builder -> builder.description(description));
            case DirectiveDefinition directive -> directive.transform(builder -> builder.description(description));
            default -> node;
        };
    }

    /**
     * @param document the schema
     * @return the SDL of the schema, with the fields that GraphQL Java does not print as wanted
     * printed here
     */
    private static String printFields(Document document) {
        String prefix = "__field";
        String plain = AstPrinter.printAst(document);
        while (plain.contains(prefix)) {
            prefix += "_";
        }
        // the fields to print here are replaced by placeholders, which their SDL then replaces
        String placeholderPrefix = prefix;
        Map<String, String> fields = new HashMap<>();
        Node<?> replaced = new AstTransformer().transform(document, new NodeVisitorStub() {
            @Override
            public TraversalControl visitFieldDefinition(FieldDefinition node, TraverserContext<Node> context) {
                if (!multiline(node)) {
                    return TraversalControl.CONTINUE;
                }
                String placeholder = placeholderPrefix + fields.size();
                fields.put(placeholder + ": Int", field(node));
                return TreeTransformerUtil.changeNode(context,
                        FieldDefinition.newFieldDefinition().name(placeholder).type(new TypeName("Int")).build());
            }

            @Override
            public TraversalControl visitDirectiveDefinition(DirectiveDefinition node, TraverserContext<Node> context) {
                if (node.getInputValueDefinitions().stream().allMatch(argument -> argument.getDescription() == null)) {
                    return TraversalControl.CONTINUE;
                }
                DirectiveDefinition replacement = DirectiveDefinition.newDirectiveDefinition()
                        .name(placeholderPrefix + fields.size())
                        .directiveLocation(DirectiveLocation.newDirectiveLocation().name("QUERY").build())
                        .build();
                fields.put(AstPrinter.printAst(replacement), directive(node));
                return TreeTransformerUtil.changeNode(context, replacement);
            }
        });
        if (fields.isEmpty()) {
            return plain;
        }
        StringBuilder sdl = new StringBuilder();
        for (String line : AstPrinter.printAst(replaced).split("\n", -1)) {
            String indent = line.substring(0, line.length() - line.stripLeading().length());
            String field = fields.get(line.strip());
            if (field == null) {
                sdl.append(line).append('\n');
            } else {
                field.lines().forEach(fieldLine -> sdl.append(indent).append(fieldLine).append('\n'));
            }
        }
        return sdl.substring(0, sdl.length() - 1);
    }

    /**
     * @return the SDL of a directive definition that has a described argument, with each argument
     * on a line of its own
     */
    private static String directive(DirectiveDefinition directive) {
        DirectiveDefinition withoutArguments = directive.transform(builder -> builder.inputValueDefinitions(List.of()));
        String described = AstPrinter.printAst(withoutArguments);
        String undescribed = AstPrinter.printAst(withoutArguments.transform(builder -> builder.description(null)));
        String description = described.substring(0, described.length() - undescribed.length());
        String head = "directive @" + directive.getName();
        return arguments(new StringBuilder(description).append(head), directive.getInputValueDefinitions())
                .append(undescribed.substring(head.length()))
                .toString();
    }

    /**
     * @return the SDL, with the arguments appended each on a line of its own, indented, and the
     * list closed on a line after them
     */
    private static StringBuilder arguments(StringBuilder sdl, List<InputValueDefinition> arguments) {
        sdl.append("(\n");
        for (InputValueDefinition argument : arguments) {
            AstPrinter.printAst(argument).lines().forEach(line -> sdl.append(INDENT).append(line).append('\n'));
        }
        return sdl.append(')');
    }

    private static boolean multiline(FieldDefinition field) {
        List<InputValueDefinition> arguments = field.getInputValueDefinitions();
        return !arguments.isEmpty()
                && (field.getDescription() != null || arguments.stream().anyMatch(argument -> argument.getDescription() != null));
    }

    /**
     * @return the SDL of a field, with its arguments on its line, or each on a line of its own when
     * one has a description
     */
    private static String field(FieldDefinition field) {
        FieldDefinition withoutArguments = field.transform(builder -> builder.inputValueDefinitions(List.of()));
        String described = AstPrinter.printAst(withoutArguments);
        String undescribed = AstPrinter.printAst(withoutArguments.transform(builder -> builder.description(null)));
        String description = described.substring(0, described.length() - undescribed.length());
        if (field.getInputValueDefinitions().stream().allMatch(argument -> argument.getDescription() == null)) {
            // without its description, GraphQL Java prints the field with its arguments on its line
            return description + AstPrinter.printAst(field.transform(builder -> builder.description(null)));
        }
        return arguments(new StringBuilder(description).append(field.getName()), field.getInputValueDefinitions())
                .append(undescribed.substring(field.getName().length()))
                .toString();
    }
}
