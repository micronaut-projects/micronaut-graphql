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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.ContextValue;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Writer;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Binds the resolver methods of {@link GraphQLApi} classes to the schema when the application
 * compiles.
 *
 * <p>Each resolver method is checked on its own. When the module has SDL files, the methods are
 * then checked against the schema, and every mismatch fails the build, reported on the Java
 * element that causes it. The visitor also writes two indexes that the runtime and the builds of
 * dependent modules read: the SDL files of the module, and the fields its methods resolve.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class GraphQLApiVisitor implements TypeElementVisitor<GraphQLApi, Object> {

    /**
     * The option, or system property, that sets the directory of the SDL files, absolute or
     * relative to the project directory. Default {@code src/main/resources/graphql}.
     */
    public static final String SCHEMA_DIR_OPTION = "micronaut.graphql.schema.dir";

    /**
     * The option, or system property, that sets where the schema of a module without SDL files
     * is written, relative to {@code META-INF}. Default {@value #DEFAULT_GENERATED_SCHEMA}. A
     * library that generates its schema sets a path of its own, so that it does not hide the
     * schema of the application or of another library.
     */
    public static final String GENERATED_SCHEMA_OPTION = "micronaut.graphql.schema.generated";

    /**
     * The option, or system property, that maps Java type names to GraphQL scalar names for
     * code-first schemas as comma-separated {@code fully.qualified.Type=ScalarName} entries.
     */
    public static final String SCALARS_OPTION = "micronaut.graphql.schema.scalars";

    /**
     * The default path of a generated schema, relative to {@code META-INF}.
     */
    static final String DEFAULT_GENERATED_SCHEMA = "graphql/schema.graphqls";

    /**
     * The index of the SDL files of a module, relative to {@code META-INF}.
     */
    static final String SCHEMA_INDEX = "micronaut/graphql/schema-files";

    /**
     * The index of the fields that the resolver methods of a module resolve, relative to
     * {@code META-INF}.
     */
    static final String BINDINGS_INDEX = "micronaut/graphql/bindings";

    /**
     * The index of the enum values and their Java constant names, relative to
     * {@code META-INF}: {@code Enum.VALUE=CONSTANT} lines.
     */
    static final String ENUM_VALUES_INDEX = "micronaut/graphql/enum-values";

    /**
     * The index of the Java property that each field of an object type that no resolver method
     * resolves is read from, for each class it is read from, relative to {@code META-INF}:
     * {@code class#field=property} lines.
     */
    static final String FIELD_PROPERTIES_INDEX = "micronaut/graphql/field-properties";

    /**
     * The index of the constructor parameter or writable property that each field of an input
     * object type sets, for each class it builds, relative to {@code META-INF}:
     * {@code class#field=property} lines.
     */
    static final String INPUT_PROPERTIES_INDEX = "micronaut/graphql/input-properties";

    /**
     * The access annotation of Micronaut Security, whose rules are checked for each field.
     */
    static final String SECURED = "io.micronaut.security.annotation.Secured";

    /**
     * The Jakarta access annotation that grants roles.
     */
    static final String ROLES_ALLOWED = "jakarta.annotation.security.RolesAllowed";

    /**
     * The native image configuration that registers the constructors of input types, relative to
     * {@code META-INF}.
     */
    static final String INPUTS_REFLECT_CONFIG = "native-image/io.micronaut.graphql/inputs/reflect-config.json";

    private static final Map<Class<? extends Annotation>, ResolverBinding.Kind> KINDS = Map.of(
            Query.class, ResolverBinding.Kind.QUERY,
            Mutation.class, ResolverBinding.Kind.MUTATION,
            Subscription.class, ResolverBinding.Kind.SUBSCRIPTION,
            Field.class, ResolverBinding.Kind.FIELD);

    private final List<ResolverBinding> bindings = new ArrayList<>();
    private final Set<ClassElement> apis = new LinkedHashSet<>();
    private boolean finished;

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.AGGREGATING;
    }

    @Override
    public Set<String> getSupportedOptions() {
        return Set.of(SCHEMA_DIR_OPTION, GENERATED_SCHEMA_OPTION, SCALARS_OPTION);
    }

    @Override
    public void start(VisitorContext context) {
        bindings.clear();
        apis.clear();
        finished = false;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        apis.add(element);
    }

    @Override
    public void visitMethod(MethodElement method, VisitorContext context) {
        if (!method.getOwningType().hasStereotype(GraphQLApi.class)) {
            return;
        }
        bindings.addAll(bindings(method, context));
    }

    @Override
    public void finish(VisitorContext context) {
        if (apis.isEmpty() || finished) {
            return;
        }
        finished = true;
        Element[] originating = apis.toArray(Element[]::new);
        Element fallback = apis.iterator().next();
        SchemaFiles schema = SchemaFiles.load(context);
        writeIndex(context, BINDINGS_INDEX, bindingCoordinates(), originating);
        if (schema.ownFiles().isEmpty()) {
            // code-first: the schema is derived from the resolver methods
            schema = generate(context, schema, fallback, originating);
            if (schema == null) {
                return;
            }
        } else {
            for (ResolverBinding binding : bindings) {
                for (ResolverBinding.ArgumentBinding argument : binding.arguments()) {
                    if (argument.parameter().stringValue(Argument.class, "defaultValue").filter(s -> !s.isBlank()).isPresent()) {
                        context.fail("A default value of @Argument applies to a generated schema. Give the default of the argument "
                                + argument.name() + " in the schema file", argument.parameter());
                    }
                }
            }
        }
        writeIndex(context, SCHEMA_INDEX, schema.ownFiles().keySet(), originating);
        SchemaValidator validator = new SchemaValidator(context, schema, bindings, fallback);
        validator.validate();
        writeIndex(context, ENUM_VALUES_INDEX, validator.enumValues(), originating);
        writeIndex(context, FIELD_PROPERTIES_INDEX, validator.fieldProperties(), originating);
        writeIndex(context, INPUT_PROPERTIES_INDEX, validator.inputProperties(), originating);
        writeReflectConfig(context, validator.constructedInputs(), originating);
    }

    private @Nullable SchemaFiles generate(VisitorContext context, SchemaFiles schema, Element fallback, Element... originating) {
        String option = option(context, GENERATED_SCHEMA_OPTION);
        String path = option == null || option.isBlank() ? DEFAULT_GENERATED_SCHEMA : option.strip();
        String classpathPath = "META-INF/" + path;
        Map<String, String> configuredScalars = configuredScalars(option(context, SCALARS_OPTION), context, fallback);
        String sdl = new SchemaGenerator(context, bindings, schema, configuredScalars, fallback).generate();
        if (sdl == null) {
            return null;
        }
        if (sdl.isEmpty()) {
            // nothing to add to the schema of the dependencies: no resource, which would be empty
            return schema;
        }
        if (schema.externalFiles().containsKey(classpathPath)) {
            context.fail("A dependency already has the generated schema " + classpathPath + ", which the schema of this module"
                    + " would hide. Set the " + GENERATED_SCHEMA_OPTION + " option of the library that generates it, or of this"
                    + " module, to another path", fallback);
            return null;
        }
        GeneratedFile file = context.visitMetaInfFile(path, originating).orElse(null);
        if (file == null) {
            // without the resource, the application would only fail when it starts
            context.fail("Unable to create the generated schema " + classpathPath, fallback);
            return null;
        }
        try (Writer writer = file.openWriter()) {
            writer.write(sdl);
        } catch (IOException e) {
            context.fail("Unable to write " + classpathPath + ": " + e.getMessage(), fallback);
            return null;
        }
        return schema.withOwnFile(classpathPath, sdl);
    }

    static @Nullable String option(VisitorContext context, String name) {
        try {
            String value = context.getOptions().get(name);
            if (value != null) {
                return value;
            }
        } catch (NullPointerException ignored) {
            // VisitorContextUtils.getSystemOptions() throws NPE when a processor option has a null value under kapt.
        }
        return System.getProperty(name);
    }

    private static Map<String, String> configuredScalars(@Nullable String option, VisitorContext context, Element fallback) {
        if (option == null || option.isBlank()) {
            return Map.of();
        }
        Map<String, String> scalars = new LinkedHashMap<>();
        for (String entry : option.split(",")) {
            String trimmed = entry.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            int equals = trimmed.indexOf('=');
            if (equals <= 0 || equals == trimmed.length() - 1) {
                context.fail("Invalid " + SCALARS_OPTION + " entry '" + trimmed + "'. Expected fully.qualified.Type=ScalarName", fallback);
                continue;
            }
            scalars.put(trimmed.substring(0, equals).trim(), trimmed.substring(equals + 1).trim());
        }
        return Map.copyOf(scalars);
    }

    private Set<String> bindingCoordinates() {
        Set<String> coordinates = new LinkedHashSet<>();
        for (ResolverBinding binding : bindings) {
            coordinates.add(binding.kind() == ResolverBinding.Kind.FIELD
                    ? binding.typeName() + "." + binding.fieldName()
                    : "@" + binding.typeName() + "." + binding.fieldName());
        }
        return coordinates;
    }

    /**
     * Registers the constructors of the given classes for native images. Native Image reads the
     * file of each module on the class path, so modules do not clash.
     */
    private static void writeReflectConfig(VisitorContext context, Set<String> classes, Element... originating) {
        if (classes.isEmpty()) {
            return;
        }
        StringBuilder json = new StringBuilder("[\n");
        for (String type : classes) {
            if (json.length() > 2) {
                json.append(",\n");
            }
            json.append("  {\n    \"name\": \"").append(type).append("\",\n")
                    .append("    \"queryAllDeclaredConstructors\": true,\n")
                    .append("    \"allDeclaredConstructors\": true\n  }");
        }
        json.append("\n]\n");
        String content = json.toString();
        String path = INPUTS_REFLECT_CONFIG;
        GeneratedFile file = context.visitMetaInfFile(path, originating).orElse(null);
        if (file == null) {
            return;
        }
        try (Writer writer = file.openWriter()) {
            writer.write(content);
        } catch (IOException e) {
            context.fail("Unable to write META-INF/" + path + ": " + e.getMessage(), originating.length > 0 ? originating[0] : null);
        }
    }

    private static void writeIndex(VisitorContext context, String path, Set<String> lines, Element... originating) {
        if (lines.isEmpty()) {
            return;
        }
        GeneratedFile file = context.visitMetaInfFile(path, originating).orElse(null);
        if (file == null) {
            return;
        }
        try (Writer writer = file.openWriter()) {
            for (String line : lines) {
                writer.write(line);
                writer.write('\n');
            }
        } catch (IOException e) {
            context.fail("Unable to write META-INF/" + path + ": " + e.getMessage(), originating.length > 0 ? originating[0] : null);
        }
    }

    /**
     * @return the bindings of a method: none, one, or, for a {@code @Query} or {@code @Mutation}
     * that is also a {@code @Field}, a root field that takes the {@code @Source} as an argument
     * and the field of the source's type
     */
    private static List<ResolverBinding> bindings(MethodElement method, VisitorContext context) {
        List<Class<? extends Annotation>> annotations = new ArrayList<>(2);
        for (Class<? extends Annotation> candidate : List.of(Query.class, Mutation.class, Subscription.class, Field.class)) {
            if (method.hasStereotype(candidate)) {
                annotations.add(candidate);
            }
        }
        if (annotations.size() == 2 && annotations.get(1) == Field.class && annotations.get(0) != Subscription.class) {
            ResolverBinding field = binding(method, Field.class, context);
            if (field == null) {
                return List.of();
            }
            ResolverBinding root = binding(method, annotations.get(0), context);
            return root == null ? List.of(field) : List.of(root, field);
        }
        if (annotations.size() > 1) {
            context.fail("A method can have only one of @Query, @Mutation, @Subscription and @Field, or both @Query or"
                    + " @Mutation and @Field", method);
            return List.of();
        }
        ResolverBinding binding = binding(method, annotations.isEmpty() ? null : annotations.get(0), context);
        return binding == null ? List.of() : List.of(binding);
    }

    private static @Nullable ResolverBinding binding(MethodElement method, @Nullable Class<? extends Annotation> annotation,
                                                     VisitorContext context) {
        if (annotation == null) {
            if (method.hasAnnotation(Batched.class)) {
                context.fail("@Batched applies only to @Field methods", method);
            }
            for (ParameterElement parameter : method.getParameters()) {
                if (parameter.hasAnnotation(Source.class)) {
                    context.fail("@Source applies only to parameters of @Field methods", parameter);
                }
            }
            return null;
        }
        if (method.isPrivate() || method.isStatic()) {
            context.fail("A resolver method must be a non-private instance method", method);
            return null;
        }
        if (hasSecuredExpression(method.getDeclaredMetadata()) || hasSecuredExpression(method.getOwningType().getDeclaredMetadata())) {
            // the rules of a resolver are checked for each field, against the roles of the user
            context.fail("The @Secured rule of a resolver method is an expression, which resolver methods do not support."
                    + " Use roles, isAuthenticated(), isAnonymous() or denyAll()", method);
            return null;
        }
        if (mixesAccessAnnotations(method.getDeclaredMetadata()) || mixesAccessAnnotations(method.getOwningType().getDeclaredMetadata())) {
            // Micronaut Security maps @RolesAllowed to @Secured with the same values, which are not rules of their own.
            // A @Secured with other values, even only some of the roles, is declared of its own
            context.fail("The resolver method, or its bean, has both @RolesAllowed and @Secured with rules of its own,"
                    + " which cannot be combined. Use one of them", method);
            return null;
        }
        ResolverBinding.Kind kind = KINDS.get(annotation);
        String fieldName = method.stringValue(annotation).filter(s -> !s.isEmpty()).orElse(method.getName());
        if (JavaTypes.isBlockingFuture(method.getGenericReturnType())) {
            context.fail("A resolver method cannot return a Future that is not a CompletionStage, as it cannot be awaited"
                    + " without blocking. Return a CompletionStage, or the value itself", method);
            return null;
        }
        boolean sourceArgument = kind != ResolverBinding.Kind.FIELD && method.hasStereotype(Field.class);
        ClassElement returned = method.getGenericReturnType();
        ClassElement inner = JavaTypes.isSingle(returned) ? returned.getFirstTypeArgument().orElse(null) : null;
        if (inner != null && (JavaTypes.isSingle(inner) || JavaTypes.isMulti(inner))) {
            // the runtime awaits only the outer CompletionStage or Publisher, which would leave GraphQL Java the inner one
            context.fail("A resolver method cannot return a " + inner.getName() + " inside a " + returned.getName()
                    + ", as only the outer one is awaited. Return the value in one CompletionStage or Publisher", method);
            return null;
        }
        boolean batched = method.hasAnnotation(Batched.class) && !sourceArgument;
        if (batched && kind != ResolverBinding.Kind.FIELD) {
            context.fail("@Batched applies only to @Field methods", method);
            return null;
        }
        ParameterElement source = null;
        List<ResolverBinding.ArgumentBinding> arguments = new ArrayList<>();
        for (ParameterElement parameter : method.getParameters()) {
            if (parameter.hasAnnotation(Source.class) && sourceArgument) {
                // named as any argument is, as the runtime reads it
                arguments.add(new ResolverBinding.ArgumentBinding(parameter, argumentName(parameter)));
            } else if (parameter.hasAnnotation(Source.class)) {
                if (kind != ResolverBinding.Kind.FIELD) {
                    context.fail("@Source applies only to parameters of @Field methods", parameter);
                    return null;
                }
                if (source != null) {
                    context.fail("A @Field method can have only one @Source parameter", parameter);
                    return null;
                }
                source = parameter;
            } else if (batched) {
                if (!JavaTypes.isBatchEnvironment(parameter.getGenericType())) {
                    context.fail("A @Batched method takes no field arguments. Its parameters are the @Source list and,"
                            + " optionally, a GraphQLRequest, Locale, HttpRequest, Authentication or other Principal, or BatchLoaderEnvironment", parameter);
                    return null;
                }
            } else if (parameter.getGenericType().getName().equals(JavaTypes.BATCH_LOADER_ENVIRONMENT)) {
                context.fail("Only a @Batched method can take a BatchLoaderEnvironment", parameter);
                return null;
            } else if (!parameter.hasAnnotation(ContextValue.class) && !JavaTypes.isEnvironment(parameter.getGenericType())) {
                arguments.add(new ResolverBinding.ArgumentBinding(parameter, argumentName(parameter)));
            }
        }
        ClassElement owner = method.getOwningType();
        if (kind != ResolverBinding.Kind.FIELD) {
            if (kind == ResolverBinding.Kind.SUBSCRIPTION && !JavaTypes.isMulti(method.getGenericReturnType())) {
                context.fail("A @Subscription method must return a Publisher, a Flow.Publisher or a Kotlin Flow", method);
                return null;
            }
            return new ResolverBinding(kind, owner, method, kind.operation(), fieldName, null, null, false, arguments);
        }
        if (source == null) {
            context.fail("A @Field method needs a @Source parameter, which receives the object whose field it resolves", method);
            return null;
        }
        ClassElement sourceType = source.getGenericType();
        if (batched) {
            if (!JavaTypes.isCollection(sourceType) || sourceType.isArray()) {
                context.fail("The @Source parameter of a @Batched method must be a List or a Set of the objects", source);
                return null;
            }
            // the objects are given as a LinkedHashSet to a parameter that is a Set, and as a List otherwise
            String declared = sourceType.getName();
            String given = sourceType.isAssignable("java.util.Set") ? "java.util.LinkedHashSet" : "java.util.List";
            if (context.getClassElement(given).filter(collection -> collection.isAssignable(declared)).isEmpty()) {
                context.fail("The @Source parameter of a @Batched method must be a List or a Set of the objects, or a type that"
                        + " they are given as: a " + given + ", which " + declared + " is not", source);
                return null;
            }
            sourceType = JavaTypes.elementType(sourceType);
            ClassElement rawResult = method.isSuspend() ? JavaTypes.unwrapSuspendResult(method) : method.getGenericReturnType();
            ClassElement result = unwrapSingle(rawResult);
            if (!JavaTypes.isMap(result) && !JavaTypes.isList(result) && !JavaTypes.isMulti(result)) {
                context.fail("A @Batched method must return a Map from each object to its value, or a List of values in the"
                        + " order of the objects, directly or in a CompletionStage or Publisher", method);
                return null;
            }
            if (source.getGenericType().isAssignable("java.util.Set") && !JavaTypes.isMap(result)) {
                context.fail("A @Batched method with a @Source Set must return a Map, because a Set does not preserve"
                        + " the order of the source objects", source);
                return null;
            }
            List<ClassElement> entries = JavaTypes.typeArguments(result);
            ClassElement key = JavaTypes.isMap(result) && !entries.isEmpty() ? entries.get(0) : null;
            // the values are looked up by each object, so a map keyed by anything else finds none of them
            if (key != null && !JavaTypes.isUntyped(key) && !JavaTypes.isUntyped(sourceType)
                    && !sourceType.isAssignable(key.getName())) {
                context.fail("A @Batched method that returns a Map must key it by the objects of its @Source parameter: a "
                        + sourceType.getName() + " is not a " + key.getName(), method);
                return null;
            }
        }
        String explicitType = method.stringValue(Field.class, "type").filter(s -> !s.isEmpty()).orElse(null);
        String typeName = explicitType != null ? explicitType : JavaTypes.graphQLName(sourceType);
        if (explicitType == null) {
            method.annotate(Field.class, builder -> builder.member("type", typeName));
        }
        return new ResolverBinding(kind, owner, method, typeName, fieldName, source, sourceType, batched, arguments);
    }

    /**
     * @param parameter a parameter that is an argument of a field
     * @return the name of the argument: that of {@code @Argument}, else of {@code @GraphQLName}, else the parameter's
     */
    private static String argumentName(ParameterElement parameter) {
        return parameter.stringValue(Argument.class).filter(s -> !s.isEmpty())
                .orElseGet(() -> JavaTypes.graphQLName(parameter, parameter.getName()));
    }

    /**
     * @param type a return type
     * @return the type in a single-value async wrapper, which the runtime awaits once, or the type itself
     */
    static ClassElement unwrapSingle(ClassElement type) {
        if (JavaTypes.isSingle(type) && type.getFirstTypeArgument().isPresent()) {
            return type.getFirstTypeArgument().get();
        }
        return type;
    }

    private static boolean mixesAccessAnnotations(AnnotationMetadata metadata) {
        if (!metadata.hasStereotype(ROLES_ALLOWED) || !metadata.hasStereotype(SECURED)) {
            return false;
        }
        Set<String> rules = new LinkedHashSet<>(Arrays.asList(metadata.stringValues(SECURED)));
        Set<String> roles = new LinkedHashSet<>(Arrays.asList(metadata.stringValues(ROLES_ALLOWED)));
        return !rules.equals(roles);
    }

    private static boolean hasSecuredExpression(AnnotationMetadata metadata) {
        AnnotationValue<Annotation> secured = metadata.getAnnotation(SECURED);
        if (secured == null) {
            return false;
        }
        for (Object value : secured.getValues().values()) {
            if (containsExpression(value)) {
                return true;
            }
        }
        for (String rule : metadata.stringValues(SECURED)) {
            if (rule.contains("#{")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsExpression(@Nullable Object value) {
        if (value instanceof EvaluatedExpressionReference) {
            return true;
        }
        if (value instanceof Object[] array) {
            for (Object element : array) {
                if (containsExpression(element)) {
                    return true;
                }
            }
        }
        return false;
    }
}
