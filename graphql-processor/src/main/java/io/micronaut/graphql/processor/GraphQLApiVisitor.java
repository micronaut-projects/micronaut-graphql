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

import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLAccessChecked;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinition;
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinitions;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.ElementPostponedToNextRoundException;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.StringJoiner;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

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
     * The annotation processor option that maps Java type names to GraphQL scalar names, as
     * comma-separated {@code fully.qualified.Type=ScalarName} entries: a generated schema has the
     * scalar for the type, and the type binds to a {@code String} or an {@code ID} of an SDL file.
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

    static final String BIG_INTEGER = "BigInteger";

    /**
     * The scalars of MicroProfile GraphQL that {@link #MICROPROFILE_SCALARS_OPTION} maps types to.
     */
    static final Map<String, String> MICROPROFILE_SCALARS = Map.of(
            "long", BIG_INTEGER,
            "java.lang.Long", BIG_INTEGER,
            JavaTypes.OPTIONAL_LONG, BIG_INTEGER,
            "java.time.LocalDateTime", "DateTime");

    /**
     * The native image configuration that registers the constructors of input types, relative to
     * {@code META-INF}, followed by the module's id and {@code /reflect-config.json}.
     */
    static final String INPUTS_REFLECT_CONFIG = "native-image/io.micronaut.graphql/inputs-";

    private static final String EXECUTE_ON = "io.micronaut.scheduling.annotation.ExecuteOn";

    /**
     * How the messages about a value of an option that is not valid start, followed by its name.
     */
    private static final String THE_OPTION = "The annotation processor option ";

    /**
     * The exceptions besides {@link ElementPostponedToNextRoundException} that postpone an element
     * to the next round. They are known by name, as the classes of the annotation processor of
     * Java are not on the classpath of every compilation.
     */
    private static final Set<String> POSTPONING_EXCEPTIONS = Set.of("io.micronaut.annotation.processing.PostponeToNextRoundException");

    /**
     * The names of the {@link GraphQLApi} classes visited so far, in every round. Only names are
     * kept: an element of one round must not be used in another, so the classes are resolved again
     * by name when the module is checked.
     */
    private final Set<String> apis = new LinkedHashSet<>();
    /**
     * The KSP source files of the {@link GraphQLApi} classes visited so far, by class name, in a KSP
     * compilation.
     */
    private final Map<String, Object> kspFiles = new HashMap<>();
    private final Set<String> visitedMethods = new HashSet<>();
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
        visitedMethods.clear();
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
        ResolverContracts.checkKapt(element, context);
    }

    @Override
    public void visitMethod(MethodElement method, VisitorContext context) {
        if (!method.getOwningType().hasStereotype(GraphQLApi.class)) {
            return;
        }
        visitedMethods.add(methodKey(method.getOwningType(), method));
        // the checks of the method on its own, reported once, and the type of a @Field method recorded
        // in its metadata before the bean definition is written
        if (!ResolverMethodBinder.bindings(method, context, context::fail).isEmpty() && AccessAnnotations.isDecided(method, context)) {
            method.annotate(GraphQLAccessChecked.class);
        }
        ResolverContracts.warn(method, context);
    }

    /**
     * Checks the module against its schema, and writes its classes, once every {@link GraphQLApi}
     * class can be resolved. A class that refers to a type that another annotation processor
     * generates is postponed by the compiler to a later round, in which this method is called again:
     * until then the module is not complete, and nothing is checked or written.
     */
    @Override
    public void finish(VisitorContext context) {
        if (written || apis.isEmpty()) {
            return;
        }
        CheckedModule module;
        try {
            List<ClassElement> classes = apiClasses(context);
            if (classes == null) {
                // not resolvable in this round
                return;
            }
            module = check(classes, context);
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
        if (module != null) {
            write(module, context);
        }
    }

    /**
     * @return the {@link GraphQLApi} classes of the module, or {@code null} if one cannot be
     * resolved in this round
     */
    private @Nullable List<ClassElement> apiClasses(VisitorContext context) {
        List<ClassElement> classes = new ArrayList<>(apis.size());
        // in the order of their names, which does not depend on the order the compiler visits them in
        for (String name : new TreeSet<>(apis)) {
            ClassElement api = context.getClassElement(name).orElse(null);
            if (api == null) {
                return null;
            }
            classes.add(api);
        }
        return classes;
    }

    /**
     * Checks the module against its schema, which is generated if the module has no SDL files.
     *
     * @param classes the {@link GraphQLApi} classes of the module
     * @return the module, or {@code null} if an option is not valid or its schema could not be
     * generated, which was reported
     */
    private @Nullable CheckedModule check(List<ClassElement> classes, VisitorContext context) {
        List<Resolver> resolvers = resolvers(classes, context);
        List<ResolverBinding> bindings = resolvers.stream().map(Resolver::binding).toList();
        String id = ModuleWriter.id(context, apis);
        SchemaFiles schema = SchemaFiles.load(context, ModuleWriter.className(id), apis);
        ScalarNames scalarNames = scalarNames(context, classes.get(0));
        if (scalarNames == null) {
            return null;
        }
        ScalarTypes scalars = scalarTypes(scalarNames, context, classes.get(0));
        GeneratedSchema generated = null;
        if (schema.mode() == SchemaFiles.Mode.CODE_FIRST) {
            generated = generateSchema(schema, bindings, classes, scalars, context);
            if (generated == null) {
                return null;
            }
            if (!generated.sdl().isEmpty()) {
                schema = schema.withOwnFile(ModuleWriter.generatedSchema(id), generated.sdl());
            }
        }
        Problems problems = new Problems();
        SchemaMerger merger = new SchemaMerger(schema, problems);
        TypeDefinitionRegistry registry = schema.isEmpty() ? null : merger.parse();
        SchemaValidator validator = registry == null ? null
                : new SchemaValidator(context, schema, bindings, registry, merger.addedFields(), scalars, problems);
        if (validator != null) {
            validator.validate();
        }
        // only next to another mismatch: without one, the compiler says it itself
        if (problems.size() > 0) {
            classes.forEach(api -> problems.explain(ResolverContracts.unimplemented(api, context), api));
        }
        return new CheckedModule(id, classes, resolvers, schema, scalarNames, generated, problems, validator);
    }

    private List<Resolver> resolvers(List<ClassElement> classes, VisitorContext context) {
        List<Resolver> resolvers = new ArrayList<>();
        for (ClassElement api : classes) {
            for (MethodElement method : api.getEnclosedElements(ElementQuery.ALL_METHODS)) {
                if (method.getOwningType().hasStereotype(GraphQLApi.class)) {
                    // Inherited methods from non-@GraphQLApi superclasses are not visited by visitMethod
                    ResolverMethodBinder.Reporter reporter = visitedMethods.add(methodKey(api, method))
                            ? context::fail
                            : (message, element) -> { };
                    for (ResolverBinding binding : ResolverMethodBinder.bindings(method, context, reporter)) {
                        resolvers.add(new Resolver(api.getName(), binding));
                    }
                }
            }
        }
        return resolvers;
    }

    /**
     * @return what tells the method from the others of the class: its name and the names of its
     * parameters' types, with their packages, as overloads can differ in these alone
     */
    private static String methodKey(ClassElement owner, MethodElement method) {
        StringJoiner key = new StringJoiner(",", owner.getName() + "#" + method.getName() + "(", ")");
        for (ParameterElement parameter : method.getParameters()) {
            ClassElement type = parameter.getType();
            key.add(type.getName() + "[]".repeat(type.getArrayDimensions()));
        }
        return key.toString();
    }

    /**
     * Derives the schema of a code-first module from its resolver methods and the types they reach.
     *
     * @return the schema, or {@code null} if it could not be generated, which was reported
     */
    private static @Nullable GeneratedSchema generateSchema(SchemaFiles schema, List<ResolverBinding> bindings, List<ClassElement> classes,
                                                            ScalarTypes scalars, VisitorContext context) {
        ClassElement fallback = classes.get(0);
        String descriptionsOption = ProcessorOptions.get(context, Descriptions.OPTION);
        Descriptions descriptions = Descriptions.of(context, descriptionsOption);
        if (descriptions == null) {
            context.fail(THE_OPTION + Descriptions.OPTION + " is " + descriptionsOption + ", which is none of "
                    + Descriptions.JAVADOC + " and " + Descriptions.NONE, fallback);
            return null;
        }
        SchemaGenerator generator = new SchemaGenerator(context, bindings, schema, scalars, classes, descriptions, fallback);
        String sdl = generator.generate();
        return sdl == null ? null : new GeneratedSchema(sdl, generator.typeNames());
    }

    /**
     * @return the scalars that the scalar descriptors, the scalars of MicroProfile GraphQL if they
     * are picked, and {@link #SCALARS_OPTION} map Java types to, of which the last takes precedence
     */
    private static ScalarTypes scalarTypes(ScalarNames names, VisitorContext context, ClassElement fallback) {
        Map<String, String> configured = configuredScalars(ProcessorOptions.get(context, SCALARS_OPTION), context, fallback);
        ScalarDescriptors.Discovered discovered = ScalarDescriptors.load(context, fallback, configured.keySet());
        Map<String, String> scalars = new LinkedHashMap<>(discovered.scalars());
        if (names == ScalarNames.MICROPROFILE) {
            MICROPROFILE_SCALARS.forEach(scalars::putIfAbsent);
        }
        scalars.putAll(configured);
        return new ScalarTypes(context, scalars, discovered.conflicts());
    }

    /**
     * @return the names of the scalars that {@link #MICROPROFILE_SCALARS_OPTION} picks, or
     * {@code null} if its value is not valid, or Micronaut GraphQL for MicroProfile, which wires the
     * scalars of MicroProfile GraphQL at runtime, is not on the annotation processor path, which has
     * been reported
     */
    private static @Nullable ScalarNames scalarNames(VisitorContext context, Element fallback) {
        String option = ProcessorOptions.get(context, MICROPROFILE_SCALARS_OPTION);
        if (option == null || option.isBlank() || option.trim().equals(MICRONAUT_SCALARS)) {
            return ScalarNames.MICRONAUT;
        }
        if (!option.trim().equals(MICROPROFILE_SCALARS_VALUE)) {
            context.fail(THE_OPTION + MICROPROFILE_SCALARS_OPTION + " is " + option
                    + ", which is none of " + MICRONAUT_SCALARS + " and " + MICROPROFILE_SCALARS_VALUE, fallback);
            return null;
        }
        if (!JavaTypes.isMicroProfileMapped()) {
            context.fail(THE_OPTION + MICROPROFILE_SCALARS_OPTION + " maps the scalars as MicroProfile"
                    + " GraphQL does, which needs micronaut-graphql-microprofile on the annotation processor path", fallback);
            return null;
        }
        return ScalarNames.MICROPROFILE;
    }

    /**
     * Reports the mismatches of a module, and writes its classes and resources.
     */
    private void write(CheckedModule module, VisitorContext context) {
        String id = module.id();
        SchemaFiles schema = module.schema();
        SchemaValidator validator = module.validator();
        Element[] originating = module.classes().toArray(Element[]::new);
        if (schema.mode() != SchemaFiles.Mode.CODE_FIRST) {
            checkNoDefaultValues(module.bindings(), context);
            checkNoDirectiveDefinitions(module.classes(), context);
        }
        module.problems().report(context);
        if (validator != null) {
            writeReflectConfig(context, id, validator.constructedInputs(), originating);
        }
        String option = ProcessorOptions.get(context, ModuleWriter.MODULE_OPTION);
        String name = option != null && !option.isBlank() ? "the module " + option : "the module of " + new TreeSet<>(apis).first();
        ModuleWriter.write(context, id, name, schema.ownFiles(), schema.externalModules(), new TreeSet<>(apis),
                bindingCoordinates(module.bindings()), validator != null ? validator.enumValues() : Set.of(), originating);
        GeneratedSchema generated = module.generated();
        if (generated != null && !generated.sdl().isEmpty()) {
            // the generated schema, at a path of the module's own, to read, diff or publish
            ModuleWriter.writeResource(context, ModuleWriter.generatedSchema(id), generated.sdl(), originating);
        }
        if (validator != null && !module.resolvers().isEmpty()) {
            // sorted, one line for each field, so that a change of a resolver shows as a change of its line
            Set<String> lines = new TreeSet<>();
            module.resolvers().forEach(resolver -> lines.add(validator.coordinate(resolver.binding()) + " = " + resolver.line() + "\n"));
            ModuleWriter.writeResource(context, ModuleWriter.resolvers(id), String.join("", lines), originating);
        }
        if (module.scalarNames() == ScalarNames.MICROPROFILE) {
            // the runtime of Micronaut GraphQL for MicroProfile then wires a DateTime that takes a LocalDateTime too
            ModuleWriter.writeResource(context, MICROPROFILE_SCALARS_RESOURCE, id + "\n", originating);
        }
        writeRuntimeModule(module, context, originating);
        if (KspSources.isKsp(context)) {
            associateSources(module, context);
        }
    }

    /**
     * Writes the class that gives the runtime what the module contributes.
     */
    private void writeRuntimeModule(CheckedModule module, VisitorContext context, Element... originating) {
        SchemaValidator validator = module.validator();
        Map<String, String> files = module.schema().ownFiles();
        Map<String, String> hashes = new LinkedHashMap<>();
        files.forEach((path, content) -> hashes.put(path, ModuleWriter.sha256(content)));
        // the object type of each class, by binary class name, for the runtime's type resolver
        Map<String, String> typeNames = new TreeMap<>();
        if (module.generated() != null) {
            typeNames.putAll(module.generated().typeNames());
        }
        if (validator != null) {
            // the classes the generator mapped stay mapped as it mapped them
            validator.typeNames().forEach(typeNames::putIfAbsent);
        }
        GeneratedModuleWriter.write(context, module.id(), files.isEmpty() ? null : module.schema().root(), files, hashes,
                module.resolvers().stream().map(Resolver::describe).toList(),
                validator != null ? validator.enumValues() : Set.of(), typeNames,
                validator != null ? validator.fieldProperties() : Set.of(),
                validator != null ? validator.inputProperties() : Set.of(), new TreeSet<>(apis), originating);
    }

    /**
     * Fails for the default values that the methods of a module with SDL files give arguments.
     */
    private static void checkNoDefaultValues(List<ResolverBinding> bindings, VisitorContext context) {
        for (ResolverBinding binding : bindings) {
            for (ResolverBinding.ArgumentBinding argument : binding.arguments()) {
                if (argument.parameter().stringValue(Argument.class, "defaultValue").filter(s -> !s.isBlank()).isPresent()) {
                    context.fail("A default value of @Argument applies to a generated schema. Give the default of the argument "
                            + argument.name() + " in the schema file", argument.parameter());
                }
            }
        }
    }

    /**
     * Fails for the directives that the classes of a module with SDL files define.
     */
    private static void checkNoDirectiveDefinitions(List<ClassElement> classes, VisitorContext context) {
        for (ClassElement api : classes) {
            if (api.hasAnnotation(GraphQLDirectiveDefinition.class) || api.hasAnnotation(GraphQLDirectiveDefinitions.class)) {
                context.fail("@GraphQLDirectiveDefinition defines a directive of the schema that the processor generates for"
                        + " a code-first module, but this module has SDL files. Define the directive in an SDL file", api);
            }
        }
    }

    /**
     * Associates the class generated for a module with the files of its {@link GraphQLApi} classes:
     * an incremental KSP compilation deletes the module after any change, and processes again the
     * files of the classes it is generated from only if they are associated with it.
     */
    private void associateSources(CheckedModule module, VisitorContext context) {
        List<Object> files = new ArrayList<>(module.classes().size());
        for (ClassElement api : module.classes()) {
            Object file = kspFiles.get(api.getName());
            if (file == null) {
                file = KspSources.file(context, api);
            }
            if (file != null) {
                files.add(file);
            }
        }
        KspSources.associate(context, ModuleWriter.className(module.id()), files);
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
                    || POSTPONING_EXCEPTIONS.contains(cause.getClass().getName())) {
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
        ModuleWriter.writeResource(context, "META-INF/" + INPUTS_REFLECT_CONFIG + id + "/reflect-config.json", json.toString(), originating);
    }

    /**
     * @param type a return type
     * @return the type in a single-value async wrapper, which the runtime awaits once, or the type itself
     */
    static ClassElement unwrapSingle(ClassElement type) {
        ClassElement value = JavaTypes.singleValue(type);
        return value != null ? value : type;
    }

    /**
     * Which names the scalars have that Micronaut GraphQL and MicroProfile GraphQL name differently.
     */
    private enum ScalarNames {
        MICRONAUT,
        MICROPROFILE
    }

    /**
     * A resolver method of the module.
     *
     * @param beanType the name of the {@link GraphQLApi} class that has the method, whose bean
     *                 definition the runtime looks up, and which can inherit it
     * @param binding  the binding of the method
     */
    private record Resolver(String beanType, ResolverBinding binding) {

        /**
         * @return the resolver method, as the generated class of the module gives it to the runtime
         */
        GeneratedModuleWriter.Resolver describe() {
            boolean field = binding.kind() == ResolverBinding.Kind.FIELD;
            return new GeneratedModuleWriter.Resolver(beanType, binding.method().getName(),
                    GeneratedModuleWriter.parameterTypes(binding.method()), field ? null : binding.typeName(),
                    field ? binding.typeName() : null, binding.fieldName(), binding.batched(),
                    !field && binding.method().hasStereotype(Field.class));
        }

        /**
         * @return the resolver method and what decides who may call it, and how it runs, as
         * {@code example.BookApi#author(java.util.List) @Batched(50) @Secured["ADMIN"] @ExecuteOn("io")}
         */
        String line() {
            MethodElement method = binding.method();
            List<String> types = GeneratedModuleWriter.parameterTypes(method);
            if (method.isSuspend()) {
                // without the Continuation
                types = types.subList(0, types.size() - 1);
            }
            StringBuilder line = new StringBuilder(LineText.name(beanType)).append('#').append(LineText.name(method.getName()))
                    .append(types.stream().map(LineText::name).collect(Collectors.joining(", ", "(", ")")));
            if (binding.batched()) {
                int size = method.intValue(Batched.class, "maxBatchSize").orElse(0);
                line.append(size > 0 ? " @Batched(" + size + ")" : " @Batched");
            }
            String rule = AccessAnnotations.rule(method);
            if (rule != null) {
                line.append(' ').append(rule);
            }
            AnnotationValue<?> executeOn = method.getAnnotation(EXECUTE_ON);
            if (executeOn != null) {
                Object executor = executeOn.getValues().get(AnnotationMetadata.VALUE_MEMBER);
                // an expression has the text of the source
                line.append(" @ExecuteOn(")
                        .append(LineText.quote(String.valueOf(executor instanceof EvaluatedExpressionReference expression ? expression.annotationValue() : executor)))
                        .append(')');
            }
            return line.toString();
        }
    }

    /**
     * The schema generated for a code-first module.
     *
     * @param sdl       the SDL, which is empty if the module adds nothing to the schemas of its
     *                  dependencies
     * @param typeNames the object type of each class that it has an object type of, by binary class
     *                  name
     */
    private record GeneratedSchema(String sdl, Map<String, String> typeNames) {
    }

    /**
     * A module that was checked against its schema.
     *
     * @param id          the module's id
     * @param classes     its {@link GraphQLApi} classes
     * @param resolvers   its resolver methods
     * @param schema      its SDL files, the generated one included, and those of its dependencies
     * @param scalarNames the names of its scalars
     * @param generated   the schema that was generated for it, if it is code-first
     * @param problems    the mismatches found
     * @param validator   what checked it, or {@code null} if there is no valid schema to check it
     *                    against
     */
    private record CheckedModule(String id, List<ClassElement> classes, List<Resolver> resolvers, SchemaFiles schema,
                                 ScalarNames scalarNames, @Nullable GeneratedSchema generated, Problems problems,
                                 @Nullable SchemaValidator validator) {

        List<ResolverBinding> bindings() {
            return resolvers.stream().map(Resolver::binding).toList();
        }
    }
}
