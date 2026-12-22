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
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinition;
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinitions;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.ElementPostponedToNextRoundException;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.writer.GeneratedFile;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.Writer;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Binds the resolver methods of {@link GraphQLApi} classes to the schema when the application
 * compiles.
 *
 * <p>Each resolver method is checked on its own. When the module has SDL files, the methods are
 * then checked against the schema, and every mismatch fails the build, reported on the Java
 * element that causes it. The visitor also describes the module for the runtime and for the
 * builds of dependent modules, see {@link ModuleWriter}.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class GraphQLApiVisitor implements TypeElementVisitor<GraphQLApi, Object> {

    /**
     * The annotation processor option that sets the directory of the SDL files, absolute or
     * relative to the project directory. Default {@code src/main/resources/graphql}.
     */
    public static final String SCHEMA_DIR_OPTION = "micronaut.graphql.schema.dir";

    /**
     * The annotation processor option that maps Java type names to GraphQL scalar names for
     * code-first schemas, as comma-separated {@code fully.qualified.Type=ScalarName} entries.
     */
    public static final String SCALARS_OPTION = "micronaut.graphql.schema.scalars";

    /**
     * The annotation processor option of Micronaut GraphQL for MicroProfile that picks the scalars
     * of the types whose scalars Micronaut GraphQL and MicroProfile GraphQL name differently:
     * {@value #MICRONAUT_SCALARS}, the default, maps {@code long}, {@code Long} and
     * {@code OptionalLong} to {@code Long}, and {@code LocalDateTime} to {@code LocalDateTime};
     * {@value #MICROPROFILE_SCALARS_VALUE} maps them as MicroProfile GraphQL does, to
     * {@code BigInteger} and {@code DateTime}. The scalars that {@link #SCALARS_OPTION} maps take
     * precedence.
     */
    public static final String MICROPROFILE_SCALARS_OPTION = "micronaut.graphql.microprofile.scalars";

    /**
     * The value of {@link #MICROPROFILE_SCALARS_OPTION} that keeps the scalars of Micronaut GraphQL.
     */
    static final String MICRONAUT_SCALARS = "micronaut";

    /**
     * The value of {@link #MICROPROFILE_SCALARS_OPTION} that maps the scalars as MicroProfile GraphQL does.
     */
    static final String MICROPROFILE_SCALARS_VALUE = "microprofile";

    /**
     * The resource that tells the runtime of Micronaut GraphQL for MicroProfile that a module maps
     * the scalars as MicroProfile GraphQL does, so that it wires a {@code DateTime} scalar that
     * takes a {@code LocalDateTime} as well.
     */
    static final String MICROPROFILE_SCALARS_RESOURCE = "META-INF/micronaut/graphql/microprofile/spec-scalars";

    /**
     * The scalars of MicroProfile GraphQL that {@link #MICROPROFILE_SCALARS_OPTION} maps types to.
     */
    static final Map<String, String> MICROPROFILE_SCALARS = Map.of(
            "long", "BigInteger",
            "java.lang.Long", "BigInteger",
            JavaTypes.OPTIONAL_LONG, "BigInteger",
            "java.time.LocalDateTime", "DateTime");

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
     * {@code META-INF}, followed by the module's id and {@code /reflect-config.json}.
     */
    static final String INPUTS_REFLECT_CONFIG = "native-image/io.micronaut.graphql/inputs-";

    private static final Map<Class<? extends Annotation>, ResolverBinding.Kind> KINDS = Map.of(
            Query.class, ResolverBinding.Kind.QUERY,
            Mutation.class, ResolverBinding.Kind.MUTATION,
            Subscription.class, ResolverBinding.Kind.SUBSCRIPTION,
            Field.class, ResolverBinding.Kind.FIELD);

    /**
     * The names of the {@link GraphQLApi} classes visited so far, in every round. Only names are
     * kept: an element of one round must not be used in another, so the classes are resolved again
     * by name when the module is checked.
     */
    private final Set<String> apis = new LinkedHashSet<>();
    /**
     * The KSP source file of each visited class, in a KSP compilation.
     */
    private final Map<String, Object> kspFiles = new HashMap<>();
    private boolean written;

    @Override
    public VisitorKind getVisitorKind() {
        return VisitorKind.AGGREGATING;
    }

    @Override
    public Set<String> getSupportedOptions() {
        return Set.of(SCHEMA_DIR_OPTION, SchemaFiles.MODE_OPTION, ModuleWriter.MODULE_OPTION, SCALARS_OPTION, Descriptions.OPTION,
                MICROPROFILE_SCALARS_OPTION);
    }

    @Override
    public void start(VisitorContext context) {
        apis.clear();
        kspFiles.clear();
        written = false;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (written && !apis.contains(element.getName())) {
            // another processor generated the class after the module was checked and its classes written
            context.fail("The @GraphQLApi class " + element.getName() + " was generated after the GraphQL schema of the module"
                    + " was checked and its classes written. Generate @GraphQLApi classes in the first round of annotation"
                    + " processing, or write them by hand", element);
        }
        apis.add(element.getName());
        Object file = KspSources.file(context, element);
        if (file != null) {
            kspFiles.put(element.getName(), file);
        }
    }

    @Override
    public void visitMethod(MethodElement method, VisitorContext context) {
        if (!method.getOwningType().hasStereotype(GraphQLApi.class)) {
            return;
        }
        // the checks of the method on its own, reported once, and the type of a @Field method recorded
        // in its metadata before the bean definition is written
        bindings(method, context, context::fail);
    }

    /**
     * Checks the module against its schema, and writes its classes, once every {@link GraphQLApi}
     * class can be resolved. A class that refers to a type that another annotation processor
     * generates is postponed by the compiler to a later round, in which this method is called again:
     * until then the module is not complete, and nothing is checked or written.
     */
    @Override
    public void finish(VisitorContext context) {
        if (written) {
            return;
        }
        if (apis.isEmpty()) {
            return;
        }
        Element[] originating;
        String id;
        List<ResolverBinding> bindings = new ArrayList<>();
        // the @GraphQLApi class of each binding, whose bean definition the runtime looks up
        List<String> beanTypes = new ArrayList<>();
        SchemaValidator validator;
        SchemaFiles schema;
        String generated = null;
        // the object type of each class, by binary class name, for the runtime's type resolver
        Map<String, String> typeNames = new TreeMap<>();
        boolean microProfileScalars;
        try {
            List<ClassElement> classes = new ArrayList<>(apis.size());
            // in the order of their names, which does not depend on the order the compiler visits them in
            for (String name : new TreeSet<>(apis)) {
                ClassElement api = context.getClassElement(name).orElse(null);
                if (api == null) {
                    // not resolvable in this round
                    return;
                }
                classes.add(api);
                for (MethodElement method : api.getEnclosedElements(ElementQuery.ALL_METHODS)) {
                    if (method.getOwningType().hasStereotype(GraphQLApi.class)) {
                        // the errors were reported when the method was visited
                        for (ResolverBinding binding : bindings(method, context, (message, element) -> { })) {
                            bindings.add(binding);
                            beanTypes.add(api.getName());
                        }
                    }
                }
            }
            originating = classes.toArray(Element[]::new);
            id = ModuleWriter.id(context, apis);
            schema = SchemaFiles.load(context, ModuleWriter.className(id));
            Boolean mapped = microProfileScalars(context, classes.get(0));
            if (mapped == null) {
                written = true;
                return;
            }
            microProfileScalars = mapped;
            if (schema.mode() == SchemaFiles.Mode.CODE_FIRST) {
                // the schema is derived from the resolver methods and the types they reach
                Map<String, String> scalars = new LinkedHashMap<>(ScalarDescriptors.load(context, classes.get(0)));
                if (microProfileScalars) {
                    MICROPROFILE_SCALARS.forEach(scalars::putIfAbsent);
                }
                scalars.putAll(configuredScalars(ProcessorOptions.get(context, SCALARS_OPTION), context, classes.get(0)));
                String descriptionsOption = ProcessorOptions.get(context, Descriptions.OPTION);
                Descriptions descriptions = Descriptions.of(context, descriptionsOption);
                if (descriptions == null) {
                    written = true;
                    context.fail("The annotation processor option " + Descriptions.OPTION + " is " + descriptionsOption + ", which is none of "
                            + Descriptions.JAVADOC + " and " + Descriptions.NONE, classes.get(0));
                    return;
                }
                SchemaGenerator generator = new SchemaGenerator(context, bindings, schema, scalars, classes, descriptions, classes.get(0));
                generated = generator.generate();
                typeNames.putAll(generator.typeNames());
                if (generated == null) {
                    // a type could not be mapped, which was reported
                    written = true;
                    return;
                }
                if (!generated.isEmpty()) {
                    schema = schema.withOwnFile(ModuleWriter.generatedSchema(id), generated);
                }
            }
            validator = schema.isEmpty() ? null : new SchemaValidator(context, schema, bindings);
            if (validator != null) {
                validator.validate();
                // the classes the generator mapped stay mapped as it mapped them
                validator.typeNames().forEach(typeNames::putIfAbsent);
            }
        } catch (SchemaFiles.SchemaLocationException e) {
            written = true;
            context.fail(e.getMessage(), context.getClassElement(apis.iterator().next()).orElse(null));
            return;
        } catch (RuntimeException e) {
            if (isPostponed(e)) {
                // a type is not generated yet: check the module in a later round
                return;
            }
            throw e;
        }
        written = true;
        if (schema.mode() != SchemaFiles.Mode.CODE_FIRST) {
            for (ResolverBinding binding : bindings) {
                for (ResolverBinding.ArgumentBinding argument : binding.arguments()) {
                    if (argument.parameter().stringValue(Argument.class, "defaultValue").filter(s -> !s.isBlank()).isPresent()) {
                        context.fail("A default value of @Argument applies to a generated schema. Give the default of the argument "
                                + argument.name() + " in the schema file", argument.parameter());
                    }
                }
            }
            for (Element api : originating) {
                if (api.hasAnnotation(GraphQLDirectiveDefinition.class) || api.hasAnnotation(GraphQLDirectiveDefinitions.class)) {
                    context.fail("@GraphQLDirectiveDefinition defines a directive of the schema that the processor generates for"
                            + " a code-first module, but this module has SDL files. Define the directive in an SDL file", api);
                }
            }
        }
        if (validator != null) {
            validator.report();
            writeReflectConfig(context, id, validator.constructedInputs(), originating);
        }
        String option = ProcessorOptions.get(context, ModuleWriter.MODULE_OPTION);
        String name = option != null && !option.isBlank() ? "the module " + option : "the module of " + new TreeSet<>(apis).first();
        ModuleWriter.write(context, id, name, schema.ownFiles(), schema.externalModules(), bindingCoordinates(bindings),
                validator != null ? validator.enumValues() : Set.of(), originating);
        if (generated != null && !generated.isEmpty()) {
            // the generated schema, at a path of the module's own, to read, diff or publish
            ModuleWriter.writeResource(context, ModuleWriter.generatedSchema(id), generated, originating);
        }
        if (microProfileScalars) {
            // the runtime of Micronaut GraphQL for MicroProfile then wires a DateTime that takes a LocalDateTime too
            ModuleWriter.writeResource(context, MICROPROFILE_SCALARS_RESOURCE, id + "\n", originating);
        }
        Map<String, String> hashes = new LinkedHashMap<>();
        schema.ownFiles().forEach((path, content) -> hashes.put(path, ModuleWriter.sha256(content)));
        GeneratedModuleWriter.write(context, id, schema.ownFiles().isEmpty() ? null : schema.root(), schema.ownFiles(), hashes,
                resolvers(bindings, beanTypes),
                validator != null ? validator.enumValues() : Set.of(), typeNames,
                validator != null ? validator.fieldProperties() : Set.of(),
                validator != null ? validator.inputProperties() : Set.of(), new TreeSet<>(apis), originating);
        if (KspSources.isKsp(context)) {
            // an incremental KSP compilation deletes the module after any change, and processes again
            // the files of the classes it is generated from only if they are associated with it
            List<Object> files = new ArrayList<>(originating.length);
            for (Element api : originating) {
                Object file = kspFiles.get(api.getName());
                if (file == null) {
                    file = KspSources.file(context, (ClassElement) api);
                }
                if (file != null) {
                    files.add(file);
                }
            }
            KspSources.associate(context, ModuleWriter.className(id), files);
        }
    }

    /**
     * @return the resolver methods, as the generated class of the module gives them to the runtime
     */
    private static List<GeneratedModuleWriter.Resolver> resolvers(List<ResolverBinding> bindings, List<String> beanTypes) {
        List<GeneratedModuleWriter.Resolver> resolvers = new ArrayList<>(bindings.size());
        for (int i = 0; i < bindings.size(); i++) {
            ResolverBinding binding = bindings.get(i);
            boolean field = binding.kind() == ResolverBinding.Kind.FIELD;
            resolvers.add(new GeneratedModuleWriter.Resolver(beanTypes.get(i), binding.method().getName(),
                    GeneratedModuleWriter.parameterTypes(binding.method()), field ? null : binding.typeName(),
                    field ? binding.typeName() : null, binding.fieldName(), binding.batched(),
                    !field && binding.method().hasStereotype(Field.class)));
        }
        return resolvers;
    }

    /**
     * @return whether {@link #MICROPROFILE_SCALARS_OPTION} maps the scalars as MicroProfile GraphQL
     * does, or {@code null} if its value is not valid, or Micronaut GraphQL for MicroProfile, which
     * wires them at runtime, is not on the annotation processor path, which has been reported
     */
    private static @Nullable Boolean microProfileScalars(VisitorContext context, Element fallback) {
        String option = ProcessorOptions.get(context, MICROPROFILE_SCALARS_OPTION);
        if (option == null || option.isBlank() || option.trim().equals(MICRONAUT_SCALARS)) {
            return false;
        }
        if (!option.trim().equals(MICROPROFILE_SCALARS_VALUE)) {
            context.fail("The annotation processor option " + MICROPROFILE_SCALARS_OPTION + " is " + option
                    + ", which is none of " + MICRONAUT_SCALARS + " and " + MICROPROFILE_SCALARS_VALUE, fallback);
            return null;
        }
        if (!JavaTypes.isMicroProfileMapped()) {
            context.fail("The annotation processor option " + MICROPROFILE_SCALARS_OPTION + " maps the scalars as MicroProfile"
                    + " GraphQL does, which needs micronaut-graphql-microprofile on the annotation processor path", fallback);
            return null;
        }
        return true;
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

    /**
     * @param e an exception thrown while reading the elements of the module
     * @return whether it postpones an element to the next round, because a type it refers to is
     * not generated yet
     */
    private static boolean isPostponed(Throwable e) {
        for (Throwable cause = e; cause != null; cause = cause.getCause()) {
            if (cause instanceof ElementPostponedToNextRoundException
                    || cause.getClass().getName().equals("io.micronaut.annotation.processing.PostponeToNextRoundException")) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> bindingCoordinates(List<ResolverBinding> bindings) {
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
    private static void writeReflectConfig(VisitorContext context, String id, Set<String> classes, Element... originating) {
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
        String path = INPUTS_REFLECT_CONFIG + id + "/reflect-config.json";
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

    /**
     * @return the bindings of a method: none, one, or, for a {@code @Query} or {@code @Mutation}
     * that is also a {@code @Field}, a root field that takes the {@code @Source} as an argument
     * and the field of the source's type
     */
    private static List<ResolverBinding> bindings(MethodElement method, VisitorContext context, Reporter reporter) {
        List<Class<? extends Annotation>> annotations = new ArrayList<>(2);
        for (Class<? extends Annotation> candidate : List.of(Query.class, Mutation.class, Subscription.class, Field.class)) {
            if (method.hasStereotype(candidate)) {
                annotations.add(candidate);
            }
        }
        if (annotations.size() == 2 && annotations.get(1) == Field.class && annotations.get(0) != Subscription.class) {
            ResolverBinding field = binding(method, Field.class, context, reporter);
            if (field == null) {
                return List.of();
            }
            ResolverBinding root = binding(method, annotations.get(0), context, reporter);
            return root == null ? List.of(field) : List.of(root, field);
        }
        if (annotations.size() > 1) {
            reporter.fail("A method can have only one of @Query, @Mutation, @Subscription and @Field, or both @Query or"
                    + " @Mutation and @Field", method);
            return List.of();
        }
        ResolverBinding binding = binding(method, annotations.isEmpty() ? null : annotations.get(0), context, reporter);
        return binding == null ? List.of() : List.of(binding);
    }

    private static @Nullable ResolverBinding binding(MethodElement method, @Nullable Class<? extends Annotation> annotation,
                                                     VisitorContext context, Reporter reporter) {
        if (annotation == null) {
            if (method.hasAnnotation(Batched.class)) {
                reporter.fail("@Batched applies only to @Field methods", method);
            }
            for (ParameterElement parameter : method.getParameters()) {
                if (parameter.hasAnnotation(Source.class)) {
                    reporter.fail("@Source applies only to parameters of @Field methods", parameter);
                }
            }
            return null;
        }
        if (method.isPrivate() || method.isStatic()) {
            reporter.fail("A resolver method must be a non-private instance method", method);
            return null;
        }
        if (hasSecuredExpression(method.getDeclaredMetadata()) || hasSecuredExpression(method.getOwningType().getDeclaredMetadata())) {
            // the rules of a resolver are checked for each field, against the roles of the user
            reporter.fail("The @Secured rule of a resolver method is an expression, which resolver methods do not support."
                    + " Use roles, isAuthenticated(), isAnonymous() or denyAll()", method);
            return null;
        }
        if (mixesAccessAnnotations(method.getDeclaredMetadata()) || mixesAccessAnnotations(method.getOwningType().getDeclaredMetadata())) {
            // Micronaut Security maps @RolesAllowed to @Secured with the same values, which are not rules of their own.
            // A @Secured with other values, even only some of the roles, is declared of its own
            reporter.fail("The resolver method, or its bean, has both @RolesAllowed and @Secured with rules of its own,"
                    + " which cannot be combined. Use one of them", method);
            return null;
        }
        ResolverBinding.Kind kind = KINDS.get(annotation);
        String fieldName = method.stringValue(annotation).filter(s -> !s.isEmpty()).orElse(method.getName());
        if (JavaTypes.isBlockingFuture(method.getGenericReturnType())) {
            reporter.fail("A resolver method cannot return a Future that is not a CompletionStage, as it cannot be awaited"
                    + " without blocking. Return a CompletionStage, or the value itself", method);
            return null;
        }
        boolean sourceArgument = kind != ResolverBinding.Kind.FIELD && method.hasStereotype(Field.class);
        ClassElement returned = method.getGenericReturnType();
        ClassElement inner = JavaTypes.singleValue(returned);
        if (inner != null && (JavaTypes.isSingle(inner) || JavaTypes.isMulti(inner))) {
            // the runtime awaits only the outer CompletionStage or Publisher, which would leave GraphQL Java the inner one
            reporter.fail("A resolver method cannot return a " + inner.getName() + " inside a " + returned.getName()
                    + ", as only the outer one is awaited. Return the value in one CompletionStage or Publisher", method);
            return null;
        }
        boolean batched = method.hasAnnotation(Batched.class) && !sourceArgument;
        if (batched && kind != ResolverBinding.Kind.FIELD) {
            reporter.fail("@Batched applies only to @Field methods", method);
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
                    reporter.fail("@Source applies only to parameters of @Field methods", parameter);
                    return null;
                }
                if (source != null) {
                    reporter.fail("A @Field method can have only one @Source parameter", parameter);
                    return null;
                }
                source = parameter;
            } else if (batched) {
                if (!JavaTypes.isBatchEnvironment(parameter.getGenericType())) {
                    reporter.fail("A @Batched method takes no field arguments. Its parameters are the @Source list and,"
                            + " optionally, a GraphQLRequest, Locale, HttpRequest, Authentication or other Principal, or BatchLoaderEnvironment", parameter);
                    return null;
                }
            } else if (parameter.getGenericType().getName().equals(JavaTypes.BATCH_LOADER_ENVIRONMENT)) {
                reporter.fail("Only a @Batched method can take a BatchLoaderEnvironment", parameter);
                return null;
            } else if (!parameter.hasAnnotation(ContextValue.class) && !JavaTypes.isEnvironment(parameter.getGenericType())) {
                arguments.add(new ResolverBinding.ArgumentBinding(parameter, argumentName(parameter)));
            }
        }
        ClassElement owner = method.getOwningType();
        if (kind != ResolverBinding.Kind.FIELD) {
            if (kind == ResolverBinding.Kind.SUBSCRIPTION && !JavaTypes.isMulti(method.getGenericReturnType())) {
                reporter.fail("A @Subscription method must return a Publisher, a Flow.Publisher or a Kotlin Flow", method);
                return null;
            }
            return new ResolverBinding(kind, owner, method, kind.operation(), fieldName, null, null, false, arguments);
        }
        if (source == null) {
            reporter.fail("A @Field method needs a @Source parameter, which receives the object whose field it resolves", method);
            return null;
        }
        ClassElement sourceType = source.getGenericType();
        if (batched) {
            if (!JavaTypes.isCollection(sourceType) || sourceType.isArray()) {
                reporter.fail("The @Source parameter of a @Batched method must be a List or a Set of the objects", source);
                return null;
            }
            // the objects are given as a LinkedHashSet to a parameter that is a Set, and as a List otherwise
            String declared = sourceType.getName();
            String given = sourceType.isAssignable("java.util.Set") ? "java.util.LinkedHashSet" : "java.util.List";
            if (context.getClassElement(given).filter(collection -> collection.isAssignable(declared)).isEmpty()) {
                reporter.fail("The @Source parameter of a @Batched method must be a List or a Set of the objects, or a type that"
                        + " they are given as: a " + given + ", which " + declared + " is not", source);
                return null;
            }
            sourceType = JavaTypes.elementType(sourceType);
            ClassElement rawResult = method.isSuspend() ? JavaTypes.unwrapSuspendResult(method) : method.getGenericReturnType();
            ClassElement result = unwrapSingle(rawResult);
            if (!JavaTypes.isMap(result) && !JavaTypes.isList(result) && !JavaTypes.isMulti(result)) {
                reporter.fail("A @Batched method must return a Map from each object to its value, or a List of values in the"
                        + " order of the objects, directly or in a CompletionStage or Publisher", method);
                return null;
            }
            if (source.getGenericType().isAssignable("java.util.Set") && !JavaTypes.isMap(result)) {
                reporter.fail("A @Batched method with a @Source Set must return a Map, because a Set does not preserve"
                        + " the order of the source objects", source);
                return null;
            }
            List<ClassElement> entries = JavaTypes.typeArguments(result);
            ClassElement key = JavaTypes.isMap(result) && !entries.isEmpty() ? entries.get(0) : null;
            // the values are looked up by each object, so a map keyed by anything else finds none of them
            if (key != null && !JavaTypes.isUntyped(key) && !JavaTypes.isUntyped(sourceType)
                    && !sourceType.isAssignable(key.getName())) {
                reporter.fail("A @Batched method that returns a Map must key it by the objects of its @Source parameter: a "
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
        ClassElement value = JavaTypes.singleValue(type);
        return value != null ? value : type;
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

    /**
     * Reports a problem of a resolver method.
     */
    @FunctionalInterface
    interface Reporter {

        /**
         * @param message the message
         * @param element the element that causes it
         */
        void fail(String message, @Nullable Element element);
    }
}
