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

import graphql.language.Argument;
import graphql.language.ArrayValue;
import graphql.language.BooleanValue;
import graphql.language.Comment;
import graphql.language.Description;
import graphql.language.Directive;
import graphql.language.DirectiveDefinition;
import graphql.language.DirectiveLocation;
import graphql.language.Document;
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
import graphql.language.Node;
import graphql.language.NonNullType;
import graphql.language.NullValue;
import graphql.language.ObjectField;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.ObjectValue;
import graphql.language.OperationTypeDefinition;
import graphql.language.SDLDefinition;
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
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import io.micronaut.graphql.annotation.GraphQLModule;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.ByteCodeWriterUtils;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.ToIntFunction;

/**
 * Writes the class that gives the runtime what a module contributes, as code: the definitions of
 * the module's SDL files, built with the node factories of the runtime rather than parsed when
 * the application starts, and the resolver methods of its {@code @GraphQLApi} classes, bound
 * without scanning the beans. The class implements {@value #MODULE_INTERFACE}, which the runtime
 * loads as a service.
 *
 * <p>The code is split in methods that stay well below the 64 KB limit of the code of a method,
 * and in classes that stay below the 65535 entries of the constant pool of a class, so that a
 * schema of any size compiles.</p>
 *
 * @since 6.0.0
 */
final class GeneratedModuleWriter {

    /**
     * The prefix of the simple name of the generated class, followed by the module's id.
     */
    static final String CLASS_PREFIX = "GraphQLSchema_";

    /**
     * The interface of the generated class, in the runtime.
     */
    static final String MODULE_INTERFACE = "io.micronaut.graphql.binding.GeneratedGraphQLModule";

    private static final ClassTypeDef NODES = ClassTypeDef.of("io.micronaut.graphql.binding.SchemaNodes");
    private static final ClassTypeDef RESOLVER = ClassTypeDef.of("io.micronaut.graphql.binding.GeneratedResolver");

    /**
     * The estimated size of the code of a method above which its arrays are built in methods of
     * their own: the limit is 65535 bytes.
     */
    private static final int METHOD_BYTES = 24_000;

    /**
     * The estimated number of constant pool entries of a class above which methods are written in
     * a class of their own: the limit is 65535.
     */
    private static final int CLASS_CONSTANTS = 40_000;

    /**
     * The estimated size of the code that calls a static method of no arguments.
     */
    private static final int CALL_BYTES = 4;

    private static final TypeDef STRING = TypeDef.STRING;
    private static final TypeDef STRING_ARRAY = TypeDef.array(STRING);
    private static final TypeDef OBJECT_ARRAY = TypeDef.array(TypeDef.OBJECT);
    private static final TypeDef OBJECT_ARRAY_ARRAY = TypeDef.array(TypeDef.OBJECT, 2);
    private static final TypeDef DESCRIPTION = ClassTypeDef.of(Description.class);
    private static final TypeDef TYPE = ClassTypeDef.of(Type.class);
    private static final TypeDef VALUE = ClassTypeDef.of(Value.class);
    private static final TypeDef DIRECTIVES = TypeDef.array(ClassTypeDef.of(Directive.class));
    private static final TypeDef FIELDS = TypeDef.array(ClassTypeDef.of(FieldDefinition.class));
    private static final TypeDef INPUT_VALUES = TypeDef.array(ClassTypeDef.of(InputValueDefinition.class));
    private static final TypeDef TYPES = TypeDef.array(TYPE);
    private static final TypeDef SDL_DEFINITIONS = TypeDef.array(ClassTypeDef.of(SDLDefinition.class));

    private final String className;
    private final List<Part> parts = new ArrayList<>();
    private Part current;
    private int methods;

    private GeneratedModuleWriter(String className) {
        this.className = className;
        this.current = new Part(className);
        parts.add(current);
    }

    /**
     * @param id the module's id
     * @return the name of the generated class
     */
    static String className(String id) {
        return GraphQLModule.PACKAGE + "." + CLASS_PREFIX + id;
    }

    /**
     * Writes the class of the module, and its service entry.
     *
     * @param context     the visitor context
     * @param id          the module's id
     * @param root        the classpath path of the module's schema directory, or null if it reads none
     * @param files       the module's own SDL files, by classpath path
     * @param hashes      the hex SHA-256 digest of each file, by classpath path
     * @param resolvers   the resolver methods of the module
     * @param enumValues  the enum values its Java enums bind
     * @param typeNames   the object type of each class that corresponds to one, by binary class name
     * @param fieldProperties the property of each field of an object type that no resolver method
     *                    resolves, as {@code class#field=property}
     * @param inputProperties the constructor parameter or property that each input field sets, as
     *                    {@code inputType|class#field=property}
     * @param apis        the names of the module's {@code @GraphQLApi} classes
     * @param originating the module's {@code @GraphQLApi} classes
     * @return whether the class was written: it is not when an SDL file does not parse, which the
     * validation of the schema reports
     */
    static boolean write(VisitorContext context, String id, @Nullable String root, Map<String, String> files, Map<String, String> hashes,
                         List<Resolver> resolvers, Iterable<String> enumValues, Map<String, String> typeNames,
                         Iterable<String> fieldProperties, Iterable<String> inputProperties, Iterable<String> apis,
                         Element... originating) {
        Map<String, byte[]> classes;
        try {
            classes = generate(context, id, root, files, hashes, resolvers, enumValues, typeNames, fieldProperties, inputProperties, apis);
        } catch (UnparsedFileException e) {
            // an SDL file that does not parse, which the validation of the schema reports
            return false;
        } catch (UnsupportedNodeException e) {
            context.fail("The GraphQL schema of the module cannot be generated as code: " + e.getMessage(),
                    originating.length > 0 ? originating[0] : null);
            return false;
        } catch (RuntimeException e) {
            // without the class, the runtime would build the schema without the module
            context.fail("The GraphQL schema of the module cannot be generated as code: " + e,
                    originating.length > 0 ? originating[0] : null);
            return false;
        }
        for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
            try (OutputStream output = context.visitClass(entry.getKey(), originating)) {
                output.write(entry.getValue());
            } catch (IOException e) {
                context.fail("Unable to write the class " + entry.getKey() + ": " + e.getMessage(),
                        originating.length > 0 ? originating[0] : null);
                return false;
            }
        }
        context.visitServiceDescriptor(MODULE_INTERFACE, className(id), originating.length > 0 ? originating[0] : null);
        return true;
    }

    /**
     * Generates the classes of the module.
     *
     * @param context    the visitor context, or {@code null} outside a compilation
     * @param id         the module's id
     * @param root       the classpath path of the module's schema directory, or null if it reads none
     * @param files      the module's own SDL files, by classpath path
     * @param hashes     the hex SHA-256 digest of each file, by classpath path
     * @param resolvers  the resolver methods of the module
     * @param enumValues the enum values its Java enums bind
     * @param typeNames  the object type of each class that corresponds to one, by binary class name
     * @param fieldProperties the property of each field of an object type that no resolver method
     *                   resolves, as {@code class#field=property}
     * @param inputProperties the constructor parameter or property that each input field sets, as
     *                   {@code inputType|class#field=property}
     * @param apis       the names of the module's {@code @GraphQLApi} classes
     * @return the bytecode of each class, by class name, the class of the module first
     */
    static Map<String, byte[]> generate(@Nullable VisitorContext context, String id, @Nullable String root, Map<String, String> files,
                                        Map<String, String> hashes, List<Resolver> resolvers, Iterable<String> enumValues,
                                        Map<String, String> typeNames, Iterable<String> fieldProperties,
                                        Iterable<String> inputProperties, Iterable<String> apis) {
        Map<String, List<SDLDefinition<?>>> definitions = new LinkedHashMap<>();
        files.forEach((path, content) -> {
            try {
                definitions.put(path, parse(content));
            } catch (RuntimeException e) {
                throw new UnparsedFileException(path, e);
            }
        });
        GeneratedModuleWriter writer = new GeneratedModuleWriter(className(id));
        Map<String, byte[]> classes = new LinkedHashMap<>();
        for (ClassDef classDef : writer.classes(id, root, definitions, hashes, resolvers, enumValues, typeNames, fieldProperties, inputProperties, apis)) {
            classes.put(classDef.getName(), ByteCodeWriterUtils.writeByteCode(classDef, context));
        }
        return classes;
    }

    /**
     * Parses an SDL file as the runtime parsed it, with the options of GraphQL Java for SDL.
     *
     * @param content the content of the file
     * @return its definitions
     */
    static List<SDLDefinition<?>> parse(String content) {
        Document document = Parser.parse(ParserEnvironment.newParserEnvironment()
                .document(content)
                .parserOptions(ParserOptions.getDefaultSdlParserOptions())
                .build());
        List<SDLDefinition<?>> definitions = new ArrayList<>();
        for (Object definition : document.getDefinitions()) {
            if (!(definition instanceof SDLDefinition<?> sdl)) {
                throw new IllegalArgumentException("Not an SDL definition: " + definition);
            }
            definitions.add(sdl);
        }
        return definitions;
    }

    /**
     * @param method a resolver method
     * @return the names of the erased types of its parameters, as the bean definition of its
     * class gives them, which includes the continuation of a suspend function
     */
    static List<String> parameterTypes(MethodElement method) {
        ParameterElement[] parameters = method.isSuspend() ? method.getSuspendParameters() : method.getParameters();
        List<String> types = new ArrayList<>(parameters.length);
        for (ParameterElement parameter : parameters) {
            ClassElement type = parameter.getType();
            String name = type.getName();
            if (type.isArray() && !name.endsWith("[]")) {
                name = name + "[]".repeat(Math.max(1, type.getArrayDimensions()));
            }
            types.add(name);
        }
        return types;
    }

    private List<ClassDef> classes(String id, @Nullable String root, Map<String, List<SDLDefinition<?>>> definitions, Map<String, String> hashes,
                                   List<Resolver> resolvers, Iterable<String> enumValues, Map<String, String> typeNames,
                                   Iterable<String> fieldProperties, Iterable<String> inputProperties,
                                   Iterable<String> apis) {
        List<String> paths = new ArrayList<>(definitions.keySet());
        List<String> fileHashes = new ArrayList<>();
        List<ExpressionDef> files = new ArrayList<>();
        for (Map.Entry<String, List<SDLDefinition<?>>> file : definitions.entrySet()) {
            fileHashes.add(hashes.get(file.getKey()));
            // a method for each file, so that their sizes do not add up
            List<SDLDefinition<?>> nodes = file.getValue();
            files.add(method(SDL_DEFINITIONS, () -> array(SDL_DEFINITIONS, nodes, GeneratedModuleWriter::size, this::definition, false)));
        }
        Part main = parts.get(0);
        main.methods.add(publicMethod("id", STRING, constant(id)));
        if (root != null) {
            // the directory in which the runtime looks for SDL files added since the compilation, the
            // empty path for the root of the classpath, rather than none, which would look in none
            main.methods.add(publicMethod("root", STRING, constant(root)));
        }
        main.methods.add(publicMethod("files", STRING_ARRAY, strings(paths)));
        main.methods.add(publicMethod("hashes", STRING_ARRAY, strings(fileHashes)));
        // the calls of the methods of the files, in methods of their own when there are many files
        TypeDef definitionsArray = TypeDef.array(ClassTypeDef.of(SDLDefinition.class), 2);
        main.methods.add(publicMethod("definitions", definitionsArray,
                array(definitionsArray, files, call -> CALL_BYTES, call -> call, false)));
        main.methods.add(publicMethod("enumValues", STRING_ARRAY, strings(enumValues)));
        if (!typeNames.isEmpty()) {
            // in the order of the class names, which does not depend on the order the compiler visits them in
            List<String> lines = new ArrayList<>(typeNames.size());
            new TreeMap<>(typeNames).forEach((className, typeName) -> lines.add(className + "=" + typeName));
            main.methods.add(publicMethod("typeNames", STRING_ARRAY, strings(lines)));
        }
        main.methods.add(publicMethod("fieldProperties", STRING_ARRAY, strings(fieldProperties)));
        main.methods.add(publicMethod("inputProperties", STRING_ARRAY, strings(inputProperties)));
        main.methods.add(publicMethod("apis", STRING_ARRAY, strings(apis)));
        TypeDef resolverArray = TypeDef.array(RESOLVER);
        main.methods.add(publicMethod("resolvers", resolverArray,
                method(resolverArray, () -> array(resolverArray, resolvers, Resolver::size, this::resolver, false))));
        List<ClassDef> classes = new ArrayList<>();
        for (Part part : parts) {
            ClassDef.ClassDefBuilder builder = ClassDef.builder(part.className)
                    .addModifiers(Modifier.PUBLIC, Modifier.FINAL);
            if (part == main) {
                builder.addSuperinterface(ClassTypeDef.of(MODULE_INTERFACE));
            }
            part.methods.forEach(builder::addMethod);
            classes.add(builder.build());
        }
        return classes;
    }

    private ExpressionDef strings(Iterable<String> values) {
        List<String> list = new ArrayList<>();
        values.forEach(list::add);
        return method(STRING_ARRAY, () -> array(STRING_ARRAY, list, GeneratedModuleWriter::lineBytes, this::constant, false));
    }

    private static MethodDef publicMethod(String name, TypeDef returns, ExpressionDef value) {
        return MethodDef.builder(name)
                .addModifiers(Modifier.PUBLIC)
                .returns(returns)
                .addStatement(value.returning())
                .build();
    }

    /**
     * Builds a value in a static method of its own, of the current class, or else, when the
     * constant pool of the current one is full, of the last class added, or of a new one when that
     * is full too.
     *
     * @return the call of the method
     */
    private ExpressionDef method(TypeDef returns, Supplier<ExpressionDef> body) {
        Part outer = current;
        if (current.constants() > CLASS_CONSTANTS) {
            Part last = parts.get(parts.size() - 1);
            if (last != current && last.constants() <= CLASS_CONSTANTS) {
                // the methods of the values that follow one another fill a class before the next
                current = last;
            } else {
                // a name that no module's class can have, as an id has no '$'
                current = new Part(className + "$Part" + parts.size());
                parts.add(current);
            }
        }
        Part owner = current;
        String name = "m" + methods++;
        owner.methodCount++;
        ExpressionDef value = body.get();
        owner.methods.add(MethodDef.builder(name)
                .addModifiers(Modifier.STATIC)
                .returns(returns)
                .addStatement(value.returning())
                .build());
        current = outer;
        return ClassTypeDef.of(owner.className).invokeStatic(name, List.of(), returns, List.of());
    }

    /**
     * An array of the given elements, built in the current method when it is small, and else in
     * methods of their own, whose arrays are joined.
     */
    private <T> ExpressionDef array(TypeDef arrayType, List<T> elements, ToIntFunction<T> size, Function<T, ExpressionDef> emit,
                                    boolean nullIfEmpty) {
        if (elements.isEmpty() && nullIfEmpty) {
            return ExpressionDef.nullValue();
        }
        TypeDef.Array type = (TypeDef.Array) arrayType;
        int total = 0;
        for (T element : elements) {
            total += size.applyAsInt(element) + 6;
        }
        if (total <= METHOD_BYTES) {
            List<ExpressionDef> values = new ArrayList<>(elements.size());
            for (T element : elements) {
                values.add(emit.apply(element));
            }
            return type.instantiate(values);
        }
        List<ExpressionDef> chunks = new ArrayList<>();
        int start = 0;
        int bytes = 0;
        for (int i = 0; i < elements.size(); i++) {
            int elementBytes = size.applyAsInt(elements.get(i)) + 6;
            if (bytes + elementBytes > METHOD_BYTES && i > start) {
                chunks.add(chunk(type, elements.subList(start, i), emit));
                start = i;
                bytes = 0;
            }
            bytes += elementBytes;
        }
        chunks.add(chunk(type, elements.subList(start, elements.size()), emit));
        if (chunks.size() == 1) {
            return chunks.get(0);
        }
        ExpressionDef joined = NODES.invokeStatic("join", List.of(OBJECT_ARRAY_ARRAY), OBJECT_ARRAY,
                List.of(((TypeDef.Array) OBJECT_ARRAY_ARRAY).instantiate(chunks)));
        return joined.cast(type);
    }

    private <T> ExpressionDef chunk(TypeDef.Array type, List<T> elements, Function<T, ExpressionDef> emit) {
        List<T> copy = List.copyOf(elements);
        return method(type, () -> {
            List<ExpressionDef> values = new ArrayList<>(copy.size());
            for (T element : copy) {
                values.add(emit.apply(element));
            }
            return type.instantiate(values);
        });
    }

    private ExpressionDef constant(String value) {
        if (ModuleWriter.chunks(value).size() > 1) {
            List<ExpressionDef> parts = new ArrayList<>();
            for (String part : ModuleWriter.chunks(value)) {
                parts.add(constant(part));
            }
            return NODES.invokeStatic("text", List.of(STRING_ARRAY), STRING, List.of(((TypeDef.Array) STRING_ARRAY).instantiate(parts)));
        }
        current.strings.add(value);
        return ExpressionDef.constant(value);
    }

    private ExpressionDef nullableConstant(@Nullable String value) {
        return value == null ? ExpressionDef.nullValue() : constant(value);
    }

    private ExpressionDef resolver(Resolver resolver) {
        List<TypeDef> types = List.of(STRING, STRING, STRING_ARRAY, STRING, STRING, STRING, TypeDef.Primitive.BOOLEAN, TypeDef.Primitive.BOOLEAN);
        List<ExpressionDef> parameterTypes = new ArrayList<>();
        for (String type : resolver.parameterTypes()) {
            parameterTypes.add(constant(type));
        }
        return RESOLVER.instantiate(types, List.of(
                constant(resolver.beanType()),
                constant(resolver.method()),
                ((TypeDef.Array) STRING_ARRAY).instantiate(parameterTypes),
                nullableConstant(resolver.operation()),
                nullableConstant(resolver.typeName()),
                constant(resolver.field()),
                ExpressionDef.constant(resolver.batched()),
                ExpressionDef.constant(resolver.sourceArgument())));
    }

    // the nodes

    private ExpressionDef definition(SDLDefinition<?> definition) {
        if (definition instanceof ObjectTypeDefinition type) {
            return nodes("objectType", ObjectTypeDefinition.class, List.of(TypeDef.Primitive.BOOLEAN, STRING_ARRAY, DESCRIPTION, STRING,
                            TYPES, DIRECTIVES, FIELDS),
                    ExpressionDef.constant(type instanceof ObjectTypeExtensionDefinition), comments(type), description(type.getDescription()),
                    constant(type.getName()), types(type.getImplements()), directives(type.getDirectives()),
                    fields(type.getFieldDefinitions()));
        }
        if (definition instanceof InterfaceTypeDefinition type) {
            return nodes("interfaceType", InterfaceTypeDefinition.class, List.of(TypeDef.Primitive.BOOLEAN, STRING_ARRAY, DESCRIPTION,
                            STRING, TYPES, DIRECTIVES, FIELDS),
                    ExpressionDef.constant(type instanceof InterfaceTypeExtensionDefinition), comments(type),
                    description(type.getDescription()), constant(type.getName()), types(type.getImplements()),
                    directives(type.getDirectives()), fields(type.getFieldDefinitions()));
        }
        if (definition instanceof UnionTypeDefinition type) {
            return nodes("unionType", UnionTypeDefinition.class, List.of(TypeDef.Primitive.BOOLEAN, STRING_ARRAY, DESCRIPTION, STRING,
                            DIRECTIVES, TYPES),
                    ExpressionDef.constant(type instanceof UnionTypeExtensionDefinition), comments(type), description(type.getDescription()),
                    constant(type.getName()), directives(type.getDirectives()), types(type.getMemberTypes()));
        }
        if (definition instanceof EnumTypeDefinition type) {
            TypeDef values = TypeDef.array(ClassTypeDef.of(EnumValueDefinition.class));
            return nodes("enumType", EnumTypeDefinition.class, List.of(TypeDef.Primitive.BOOLEAN, STRING_ARRAY, DESCRIPTION, STRING,
                            DIRECTIVES, values),
                    ExpressionDef.constant(type instanceof EnumTypeExtensionDefinition), comments(type), description(type.getDescription()),
                    constant(type.getName()), directives(type.getDirectives()),
                    array(values, type.getEnumValueDefinitions(), GeneratedModuleWriter::size, this::enumValueDefinition, true));
        }
        if (definition instanceof InputObjectTypeDefinition type) {
            return nodes("inputType", InputObjectTypeDefinition.class, List.of(TypeDef.Primitive.BOOLEAN, STRING_ARRAY, DESCRIPTION, STRING,
                            DIRECTIVES, INPUT_VALUES),
                    ExpressionDef.constant(type instanceof InputObjectTypeExtensionDefinition), comments(type),
                    description(type.getDescription()), constant(type.getName()), directives(type.getDirectives()),
                    inputValues(type.getInputValueDefinitions()));
        }
        if (definition instanceof ScalarTypeDefinition type) {
            return nodes("scalarType", ScalarTypeDefinition.class, List.of(TypeDef.Primitive.BOOLEAN, STRING_ARRAY, DESCRIPTION, STRING,
                            DIRECTIVES),
                    ExpressionDef.constant(type instanceof ScalarTypeExtensionDefinition), comments(type),
                    description(type.getDescription()), constant(type.getName()), directives(type.getDirectives()));
        }
        if (definition instanceof DirectiveDefinition directive) {
            List<String> locations = directive.getDirectiveLocations().stream().map(DirectiveLocation::getName).toList();
            List<ExpressionDef> locationNames = new ArrayList<>();
            for (String location : locations) {
                locationNames.add(constant(location));
            }
            return nodes("directiveDefinition", DirectiveDefinition.class, List.of(STRING_ARRAY, DESCRIPTION, STRING,
                            TypeDef.Primitive.BOOLEAN, INPUT_VALUES, STRING_ARRAY),
                    comments(directive), description(directive.getDescription()), constant(directive.getName()),
                    ExpressionDef.constant(directive.isRepeatable()), inputValues(directive.getInputValueDefinitions()),
                    ((TypeDef.Array) STRING_ARRAY).instantiate(locationNames));
        }
        TypeDef operations = TypeDef.array(ClassTypeDef.of(OperationTypeDefinition.class));
        if (definition instanceof SchemaExtensionDefinition schema) {
            return nodes("schemaExtension", SchemaExtensionDefinition.class, List.of(STRING_ARRAY, DIRECTIVES, operations),
                    comments(schema), directives(schema.getDirectives()),
                    array(operations, schema.getOperationTypeDefinitions(), node -> 12, this::operation, true));
        }
        if (definition instanceof SchemaDefinition schema) {
            return nodes("schema", SchemaDefinition.class, List.of(STRING_ARRAY, DESCRIPTION, DIRECTIVES, operations),
                    comments(schema), description(schema.getDescription()), directives(schema.getDirectives()),
                    array(operations, schema.getOperationTypeDefinitions(), node -> 12, this::operation, true));
        }
        throw new UnsupportedNodeException(definition);
    }

    private ExpressionDef operation(OperationTypeDefinition operation) {
        return nodes("operation", OperationTypeDefinition.class, List.of(STRING, STRING),
                constant(operation.getName()), constant(operation.getTypeName().getName()));
    }

    private ExpressionDef fields(List<FieldDefinition> fields) {
        return array(FIELDS, fields, GeneratedModuleWriter::size, this::field, true);
    }

    private ExpressionDef field(FieldDefinition field) {
        return nodes("field", FieldDefinition.class, List.of(STRING_ARRAY, DESCRIPTION, STRING, INPUT_VALUES, TYPE, DIRECTIVES),
                comments(field), description(field.getDescription()), constant(field.getName()),
                inputValues(field.getInputValueDefinitions()), type(field.getType()), directives(field.getDirectives()));
    }

    private ExpressionDef inputValues(List<InputValueDefinition> values) {
        return array(INPUT_VALUES, values, GeneratedModuleWriter::size, this::inputValue, true);
    }

    private ExpressionDef inputValue(InputValueDefinition value) {
        return nodes("inputValue", InputValueDefinition.class, List.of(STRING_ARRAY, DESCRIPTION, STRING, TYPE, VALUE, DIRECTIVES),
                comments(value), description(value.getDescription()), constant(value.getName()), type(value.getType()),
                value.getDefaultValue() == null ? ExpressionDef.nullValue() : value(value.getDefaultValue()),
                directives(value.getDirectives()));
    }

    private ExpressionDef enumValueDefinition(EnumValueDefinition value) {
        return nodes("enumValueDefinition", EnumValueDefinition.class, List.of(STRING_ARRAY, DESCRIPTION, STRING, DIRECTIVES),
                comments(value), description(value.getDescription()), constant(value.getName()), directives(value.getDirectives()));
    }

    private ExpressionDef types(List<Type> types) {
        return array(TYPES, types, GeneratedModuleWriter::size, this::type, true);
    }

    private ExpressionDef type(Type<?> type) {
        if (type instanceof NonNullType nonNull) {
            return nodes("nonNull", NonNullType.class, List.of(TYPE), type(nonNull.getType()));
        }
        if (type instanceof ListType list) {
            return nodes("listType", ListType.class, List.of(TYPE), type(list.getType()));
        }
        if (type instanceof TypeName name) {
            return nodes("type", TypeName.class, List.of(STRING), constant(name.getName()));
        }
        throw new UnsupportedNodeException(type);
    }

    private ExpressionDef directives(List<Directive> directives) {
        return array(DIRECTIVES, directives, GeneratedModuleWriter::size, this::directive, true);
    }

    private ExpressionDef directive(Directive directive) {
        TypeDef arguments = TypeDef.array(ClassTypeDef.of(Argument.class));
        return nodes("directive", Directive.class, List.of(STRING, arguments), constant(directive.getName()),
                array(arguments, directive.getArguments(), GeneratedModuleWriter::size, this::argument, true));
    }

    private ExpressionDef argument(Argument argument) {
        return nodes("argument", Argument.class, List.of(STRING, VALUE), constant(argument.getName()), value(argument.getValue()));
    }

    private ExpressionDef value(Value<?> value) {
        if (value instanceof StringValue string) {
            return nodes("string", StringValue.class, List.of(STRING), constant(string.getValue()));
        }
        if (value instanceof IntValue integer) {
            return nodes("integer", IntValue.class, List.of(STRING), constant(integer.getValue().toString()));
        }
        if (value instanceof FloatValue decimal) {
            return nodes("decimal", FloatValue.class, List.of(STRING), constant(decimal.getValue().toString()));
        }
        if (value instanceof BooleanValue bool) {
            return nodes("bool", BooleanValue.class, List.of(TypeDef.Primitive.BOOLEAN), ExpressionDef.constant(bool.isValue()));
        }
        if (value instanceof NullValue) {
            return nodes("nullValue", NullValue.class, List.of());
        }
        if (value instanceof EnumValue enumValue) {
            return nodes("enumValue", EnumValue.class, List.of(STRING), constant(enumValue.getName()));
        }
        if (value instanceof ArrayValue list) {
            TypeDef values = TypeDef.array(VALUE);
            return nodes("listValue", ArrayValue.class, List.of(values),
                    array(values, list.getValues(), GeneratedModuleWriter::size, this::value, true));
        }
        if (value instanceof ObjectValue object) {
            TypeDef fields = TypeDef.array(ClassTypeDef.of(ObjectField.class));
            return nodes("objectValue", ObjectValue.class, List.of(fields),
                    array(fields, object.getObjectFields(), GeneratedModuleWriter::size, this::objectField, true));
        }
        throw new UnsupportedNodeException(value);
    }

    private ExpressionDef objectField(ObjectField field) {
        return nodes("objectField", ObjectField.class, List.of(STRING, VALUE), constant(field.getName()), value(field.getValue()));
    }

    private ExpressionDef description(@Nullable Description description) {
        if (description == null) {
            return ExpressionDef.nullValue();
        }
        return NODES.invokeStatic("description", List.of(STRING, TypeDef.Primitive.BOOLEAN), DESCRIPTION,
                List.of(constant(description.getContent()), ExpressionDef.constant(description.isMultiLine())));
    }

    /**
     * The comments of a definition, which GraphQL Java takes for its description when it has none.
     */
    private ExpressionDef comments(Node<?> node) {
        List<Comment> comments = node.getComments();
        if (comments.isEmpty()) {
            return ExpressionDef.nullValue();
        }
        List<String> lines = new ArrayList<>(comments.size());
        for (Comment comment : comments) {
            lines.add(comment.getContent());
        }
        // in methods of their own when there are too many lines for the code of the current one
        return array(STRING_ARRAY, lines, GeneratedModuleWriter::lineBytes, this::constant, false);
    }

    /**
     * @return an estimate of the size of the code that builds a line of text
     */
    private static int lineBytes(String line) {
        return 4 + line.length() / 20;
    }

    private static ExpressionDef nodes(String factory, Class<?> returns, List<TypeDef> parameters, ExpressionDef... values) {
        return NODES.invokeStatic(factory, parameters, ClassTypeDef.of(returns), List.of(values));
    }

    /**
     * @return an estimate of the size of the code that builds a node and its children
     */
    private static int size(Node<?> node) {
        int size = 12;
        for (Comment comment : node.getComments()) {
            size += lineBytes(comment.getContent()) + 6;
        }
        if (node instanceof SDLDefinition<?> || node instanceof FieldDefinition || node instanceof InputValueDefinition
                || node instanceof EnumValueDefinition) {
            size += 16;
        }
        for (Node<?> child : node.getChildren()) {
            size += size(child) + 6;
        }
        return size;
    }

    /**
     * A resolver method of the module.
     *
     * @param beanType       the name of its {@code @GraphQLApi} class
     * @param method         its name
     * @param parameterTypes the names of the types of its parameters
     * @param operation      the operation of a root field, else {@code null}
     * @param typeName       the type of a field that is not a root field, else {@code null}
     * @param field          the name of the field
     * @param batched        whether the method is batched
     * @param sourceArgument whether the root field takes the source as an argument
     */
    record Resolver(String beanType, String method, List<String> parameterTypes, @Nullable String operation, @Nullable String typeName,
                    String field, boolean batched, boolean sourceArgument) {

        /**
         * @return an estimate of the size of the code that builds the resolver
         */
        int size() {
            return 40 + 8 * parameterTypes.size();
        }
    }

    /**
     * The constants and methods of one generated class.
     */
    private static final class Part {
        private final String className;
        private final Set<String> strings = new HashSet<>();
        private final List<MethodDef> methods = new ArrayList<>();
        private int methodCount;

        /**
         * @param className the name of the class
         */
        Part(String className) {
            this.className = className;
        }

        /**
         * @return an estimate of the number of entries of the constant pool of the class
         */
        int constants() {
            // a string is an entry and its UTF-8 another; a method its name, descriptor, name and type, and reference
            return 2 * strings.size() + 4 * methodCount + 400;
        }
    }

    /**
     * Thrown for an SDL file that does not parse.
     */
    private static final class UnparsedFileException extends RuntimeException {

        /**
         * @param path  the classpath path of the file
         * @param cause why it does not parse
         */
        UnparsedFileException(String path, RuntimeException cause) {
            super(path + " does not parse", cause);
        }
    }

    /**
     * Thrown for a node that the processor cannot write as code.
     */
    private static final class UnsupportedNodeException extends RuntimeException {

        /**
         * @param node the node
         */
        UnsupportedNodeException(Object node) {
            super("unsupported node " + node);
        }
    }
}
