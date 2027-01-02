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
package io.micronaut.graphql.binding;

import graphql.language.Argument;
import graphql.language.ArrayValue;
import graphql.language.BooleanValue;
import graphql.language.Comment;
import graphql.language.Description;
import graphql.language.Directive;
import graphql.language.DirectiveDefinition;
import graphql.language.DirectiveLocation;
import graphql.language.EnumTypeDefinition;
import graphql.language.EnumTypeExtensionDefinition;
import graphql.language.EnumValue;
import graphql.language.EnumValueDefinition;
import graphql.language.FieldDefinition;
import graphql.language.FloatValue;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputObjectTypeExtensionDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.IntValue;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.InterfaceTypeExtensionDefinition;
import graphql.language.ListType;
import graphql.language.NonNullType;
import graphql.language.NullValue;
import graphql.language.ObjectField;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.ObjectValue;
import graphql.language.OperationTypeDefinition;
import graphql.language.ScalarTypeDefinition;
import graphql.language.ScalarTypeExtensionDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.language.StringValue;
import graphql.language.Type;
import graphql.language.TypeName;
import graphql.language.UnionTypeDefinition;
import graphql.language.UnionTypeExtensionDefinition;
import graphql.language.Value;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Builds the nodes of the SDL definitions that the annotation processor generates for a module,
 * see {@link GeneratedGraphQLModule}: the generated code calls these methods, rather than the
 * builders of GraphQL Java, so that it is compact and depends only on this class. An array that
 * is {@code null} is empty. Not for use in application code.
 *
 * @since 6.0.0
 */
@Internal
public final class SchemaNodes {

    private SchemaNodes() {
    }

    /**
     * @param content   the content
     * @param multiLine whether it is a block string
     * @return a description
     */
    public static Description description(String content, boolean multiLine) {
        return new Description(content, null, multiLine);
    }

    /**
     * @param parts the parts of a text too long for one constant of a class file
     * @return the text
     */
    public static String text(String[] parts) {
        return String.join("", parts);
    }

    /**
     * @param chunks arrays of the same component type
     * @return their elements, in an array of that type
     */
    public static Object[] join(Object[][] chunks) {
        int length = 0;
        for (Object[] chunk : chunks) {
            length += chunk.length;
        }
        Object[] joined = Arrays.copyOf(chunks[0], length);
        int offset = chunks[0].length;
        for (int i = 1; i < chunks.length; i++) {
            System.arraycopy(chunks[i], 0, joined, offset, chunks[i].length);
            offset += chunks[i].length;
        }
        return joined;
    }

    /**
     * @param name the name of a type
     * @return a reference to it
     */
    public static TypeName type(String name) {
        return new TypeName(name);
    }

    /**
     * @param type the type of the elements
     * @return a list type
     */
    public static ListType listType(Type<?> type) {
        return new ListType(type);
    }

    /**
     * @param type a nullable type
     * @return the non-null type
     */
    public static NonNullType nonNull(Type<?> type) {
        return new NonNullType(type);
    }

    /**
     * @param name      the name of the directive
     * @param arguments its arguments
     * @return an applied directive
     */
    public static Directive directive(String name, Argument @Nullable [] arguments) {
        return new Directive(name, list(arguments));
    }

    /**
     * @param name  the name of the argument
     * @param value its value
     * @return an argument of a directive
     */
    public static Argument argument(String name, Value<?> value) {
        return new Argument(name, value);
    }

    /**
     * @param value the value
     * @return a string value
     */
    public static StringValue string(String value) {
        return new StringValue(value);
    }

    /**
     * @param value the digits of the value
     * @return an int value
     */
    public static IntValue integer(String value) {
        return new IntValue(new BigInteger(value));
    }

    /**
     * @param value the digits of the value
     * @return a float value
     */
    public static FloatValue decimal(String value) {
        return new FloatValue(new BigDecimal(value));
    }

    /**
     * @param value the value
     * @return a boolean value
     */
    public static BooleanValue bool(boolean value) {
        return new BooleanValue(value);
    }

    /**
     * @return the null value
     */
    public static NullValue nullValue() {
        return NullValue.of();
    }

    /**
     * @param name the name of the enum value
     * @return an enum value
     */
    public static EnumValue enumValue(String name) {
        return new EnumValue(name);
    }

    /**
     * @param values the elements
     * @return a list value
     */
    public static ArrayValue listValue(Value @Nullable [] values) {
        return ArrayValue.newArrayValue().values(list(values)).build();
    }

    /**
     * @param fields the fields
     * @return an object value
     */
    public static ObjectValue objectValue(ObjectField @Nullable [] fields) {
        return ObjectValue.newObjectValue().objectFields(list(fields)).build();
    }

    /**
     * @param name  the name of the field
     * @param value its value
     * @return a field of an object value
     */
    public static ObjectField objectField(String name, Value<?> value) {
        return new ObjectField(name, value);
    }

    /**
     * @param comments    the lines of the comment before the field
     * @param description the description
     * @param name        the name
     * @param arguments   the arguments
     * @param type        the type
     * @param directives  the directives
     * @return a field definition
     */
    public static FieldDefinition field(String @Nullable [] comments, @Nullable Description description, String name,
                                        InputValueDefinition @Nullable [] arguments, Type<?> type, Directive @Nullable [] directives) {
        return FieldDefinition.newFieldDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .inputValueDefinitions(list(arguments))
                .type(type)
                .directives(list(directives))
                .build();
    }

    /**
     * @param comments     the lines of the comment before the input value
     * @param description  the description
     * @param name         the name
     * @param type         the type
     * @param defaultValue the default value
     * @param directives   the directives
     * @return an argument or input field definition
     */
    public static InputValueDefinition inputValue(String @Nullable [] comments, @Nullable Description description, String name,
                                                  Type<?> type, @Nullable Value<?> defaultValue, Directive @Nullable [] directives) {
        return InputValueDefinition.newInputValueDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .type(type)
                .defaultValue(defaultValue)
                .directives(list(directives))
                .build();
    }

    /**
     * @param comments    the lines of the comment before the enum value
     * @param description the description
     * @param name        the name
     * @param directives  the directives
     * @return an enum value definition
     */
    public static EnumValueDefinition enumValueDefinition(String @Nullable [] comments, @Nullable Description description, String name,
                                                          Directive @Nullable [] directives) {
        return EnumValueDefinition.newEnumValueDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .directives(list(directives))
                .build();
    }

    /**
     * @param extension   whether it is an extension
     * @param comments    the lines of the comment before the definition
     * @param description the description
     * @param name        the name
     * @param interfaces  the interfaces it implements
     * @param directives  the directives
     * @param fields      the fields
     * @return an object type definition or extension
     */
    public static ObjectTypeDefinition objectType(boolean extension, String @Nullable [] comments, @Nullable Description description,
                                                  String name, Type @Nullable [] interfaces, Directive @Nullable [] directives,
                                                  FieldDefinition @Nullable [] fields) {
        if (extension) {
            return ObjectTypeExtensionDefinition.newObjectTypeExtensionDefinition()
                    .comments(comments(comments))
                    .description(description)
                    .name(name)
                    .implementz(list(interfaces))
                    .directives(list(directives))
                    .fieldDefinitions(list(fields))
                    .build();
        }
        return ObjectTypeDefinition.newObjectTypeDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .implementz(list(interfaces))
                .directives(list(directives))
                .fieldDefinitions(list(fields))
                .build();
    }

    /**
     * @param extension   whether it is an extension
     * @param comments    the lines of the comment before the definition
     * @param description the description
     * @param name        the name
     * @param interfaces  the interfaces it implements
     * @param directives  the directives
     * @param fields      the fields
     * @return an interface type definition or extension
     */
    public static InterfaceTypeDefinition interfaceType(boolean extension, String @Nullable [] comments,
                                                        @Nullable Description description, String name, Type @Nullable [] interfaces,
                                                        Directive @Nullable [] directives, FieldDefinition @Nullable [] fields) {
        if (extension) {
            return InterfaceTypeExtensionDefinition.newInterfaceTypeExtensionDefinition()
                    .comments(comments(comments))
                    .description(description)
                    .name(name)
                    .implementz(list(interfaces))
                    .directives(list(directives))
                    .definitions(list(fields))
                    .build();
        }
        return InterfaceTypeDefinition.newInterfaceTypeDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .implementz(list(interfaces))
                .directives(list(directives))
                .definitions(list(fields))
                .build();
    }

    /**
     * @param extension   whether it is an extension
     * @param comments    the lines of the comment before the definition
     * @param description the description
     * @param name        the name
     * @param directives  the directives
     * @param members     the member types
     * @return a union type definition or extension
     */
    public static UnionTypeDefinition unionType(boolean extension, String @Nullable [] comments, @Nullable Description description,
                                                String name, Directive @Nullable [] directives, Type @Nullable [] members) {
        if (extension) {
            return UnionTypeExtensionDefinition.newUnionTypeExtensionDefinition()
                    .comments(comments(comments))
                    .description(description)
                    .name(name)
                    .directives(list(directives))
                    .memberTypes(list(members))
                    .build();
        }
        return UnionTypeDefinition.newUnionTypeDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .directives(list(directives))
                .memberTypes(list(members))
                .build();
    }

    /**
     * @param extension   whether it is an extension
     * @param comments    the lines of the comment before the definition
     * @param description the description
     * @param name        the name
     * @param directives  the directives
     * @param values      the values
     * @return an enum type definition or extension
     */
    public static EnumTypeDefinition enumType(boolean extension, String @Nullable [] comments, @Nullable Description description,
                                              String name, Directive @Nullable [] directives, EnumValueDefinition @Nullable [] values) {
        if (extension) {
            return EnumTypeExtensionDefinition.newEnumTypeExtensionDefinition()
                    .comments(comments(comments))
                    .description(description)
                    .name(name)
                    .directives(list(directives))
                    .enumValueDefinitions(list(values))
                    .build();
        }
        return EnumTypeDefinition.newEnumTypeDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .directives(list(directives))
                .enumValueDefinitions(list(values))
                .build();
    }

    /**
     * @param extension   whether it is an extension
     * @param comments    the lines of the comment before the definition
     * @param description the description
     * @param name        the name
     * @param directives  the directives
     * @param fields      the input fields
     * @return an input object type definition or extension
     */
    public static InputObjectTypeDefinition inputType(boolean extension, String @Nullable [] comments, @Nullable Description description,
                                                      String name, Directive @Nullable [] directives,
                                                      InputValueDefinition @Nullable [] fields) {
        if (extension) {
            return InputObjectTypeExtensionDefinition.newInputObjectTypeExtensionDefinition()
                    .comments(comments(comments))
                    .description(description)
                    .name(name)
                    .directives(list(directives))
                    .inputValueDefinitions(list(fields))
                    .build();
        }
        return InputObjectTypeDefinition.newInputObjectDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .directives(list(directives))
                .inputValueDefinitions(list(fields))
                .build();
    }

    /**
     * @param extension   whether it is an extension
     * @param comments    the lines of the comment before the definition
     * @param description the description
     * @param name        the name
     * @param directives  the directives
     * @return a scalar type definition or extension
     */
    public static ScalarTypeDefinition scalarType(boolean extension, String @Nullable [] comments, @Nullable Description description,
                                                  String name, Directive @Nullable [] directives) {
        if (extension) {
            return ScalarTypeExtensionDefinition.newScalarTypeExtensionDefinition()
                    .comments(comments(comments))
                    .description(description)
                    .name(name)
                    .directives(list(directives))
                    .build();
        }
        return ScalarTypeDefinition.newScalarTypeDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .directives(list(directives))
                .build();
    }

    /**
     * @param comments    the lines of the comment before the definition
     * @param description the description
     * @param name        the name
     * @param repeatable  whether it is repeatable
     * @param arguments   the arguments
     * @param locations   the names of the locations it applies to
     * @return a directive definition
     */
    public static DirectiveDefinition directiveDefinition(String @Nullable [] comments, @Nullable Description description, String name,
                                                          boolean repeatable, InputValueDefinition @Nullable [] arguments,
                                                          String[] locations) {
        List<DirectiveLocation> directiveLocations = new ArrayList<>(locations.length);
        for (String location : locations) {
            directiveLocations.add(new DirectiveLocation(location));
        }
        return DirectiveDefinition.newDirectiveDefinition()
                .comments(comments(comments))
                .description(description)
                .name(name)
                .repeatable(repeatable)
                .inputValueDefinitions(list(arguments))
                .directiveLocations(directiveLocations)
                .build();
    }

    /**
     * @param comments    the lines of the comment before the definition
     * @param description the description
     * @param directives  the directives
     * @param operations  the operation types
     * @return a schema definition
     */
    public static SchemaDefinition schema(String @Nullable [] comments, @Nullable Description description, Directive @Nullable [] directives,
                                          OperationTypeDefinition @Nullable [] operations) {
        return SchemaDefinition.newSchemaDefinition()
                .comments(comments(comments))
                .description(description)
                .directives(list(directives))
                .operationTypeDefinitions(list(operations))
                .build();
    }

    /**
     * @param comments   the lines of the comment before the extension
     * @param directives the directives
     * @param operations the operation types
     * @return a schema extension
     */
    public static SchemaExtensionDefinition schemaExtension(String @Nullable [] comments, Directive @Nullable [] directives,
                                                            OperationTypeDefinition @Nullable [] operations) {
        return SchemaExtensionDefinition.newSchemaExtensionDefinition()
                .comments(comments(comments))
                .directives(list(directives))
                .operationTypeDefinitions(list(operations))
                .build();
    }

    /**
     * @param operation the operation: {@code query}, {@code mutation} or {@code subscription}
     * @param typeName  the name of its root type
     * @return an operation type definition
     */
    public static OperationTypeDefinition operation(String operation, String typeName) {
        return new OperationTypeDefinition(operation, new TypeName(typeName));
    }

    private static List<Comment> comments(String @Nullable [] lines) {
        if (lines == null) {
            return List.of();
        }
        List<Comment> comments = new ArrayList<>(lines.length);
        for (String line : lines) {
            comments.add(new Comment(line, null));
        }
        return comments;
    }

    @SuppressWarnings("unchecked")
    private static <T> List<T> list(Object @Nullable [] elements) {
        if (elements == null) {
            return new ArrayList<>();
        }
        List<T> list = new ArrayList<>(elements.length);
        for (Object element : elements) {
            list.add((T) element);
        }
        return list;
    }
}
