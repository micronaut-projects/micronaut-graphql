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
import io.micronaut.core.annotation.Internal;
import io.micronaut.graphql.annotation.GraphQLAccessChecked;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinition;
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinitions;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.utils.JsonWriter;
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
     * The annotation processor option that maps Java type names to GraphQL scalar names, as
     * comma-separated {@code fully.qualified.Type=ScalarName} entries: a generated schema has the
     * scalar for the type, and the type binds to a {@code String} or an {@code ID} of an SDL file.
     */
    public static final String SCALARS_OPTION = "micronaut.graphql.schema.scalars";

    /**
     * The native image configuration that registers the constructors of input types, relative to
     * {@code META-INF}, followed by the module's id and {@code /reflect-config.json}.
     */
    static final String INPUTS_REFLECT_CONFIG = "native-image/io.micronaut.graphql/inputs-";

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
        return Set.of(SCHEMA_DIR_OPTION, SchemaFiles.MODE_OPTION, ModuleWriter.MODULE_OPTION, SCALARS_OPTION, Descriptions.OPTION);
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
            // another processor generated the class after the module was checked and indexed
            context.fail("The @GraphQLApi class " + element.getName() + " was generated after the GraphQL schema of the module"
                    + " was checked and its index written. Generate @GraphQLApi classes in the first round of annotation"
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
        visitedMethods.add(methodKey(method.getOwningType(), method));
        // the checks of the method on its own, reported once, and the type of a @Field method recorded
        // in its metadata before the bean definition is written
        if (new ResolverMethodBinder(method, context, context::fail).binding() != null && AccessAnnotations.isDecided(method, context)) {
            method.annotate(GraphQLAccessChecked.class);
        }
    }

    /**
     * Checks the module against its schema, and writes its indexes, once every {@link GraphQLApi}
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
     * @return the module, or {@code null} if its schema could not be generated, which was reported
     */
    private @Nullable CheckedModule check(List<ClassElement> classes, VisitorContext context) {
        List<ResolverBinding> bindings = bindings(classes, context);
        String id = ModuleWriter.id(context, apis);
        SchemaFiles schema = SchemaFiles.load(context, ModuleWriter.className(id), apis);
        ScalarTypes scalars = new ScalarTypes(context, configuredScalars(ProcessorOptions.get(context, SCALARS_OPTION), context, classes.get(0)));
        String generated = null;
        if (schema.mode() == SchemaFiles.Mode.CODE_FIRST) {
            generated = generateSchema(schema, bindings, classes, scalars, context);
            if (generated == null) {
                return null;
            }
            if (!generated.isEmpty()) {
                schema = schema.withOwnFile(ModuleWriter.generatedSchema(id), generated);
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
        return new CheckedModule(id, classes, bindings, schema, generated, problems, validator);
    }

    private List<ResolverBinding> bindings(List<ClassElement> classes, VisitorContext context) {
        List<ResolverBinding> bindings = new ArrayList<>();
        for (ClassElement api : classes) {
            for (MethodElement method : api.getEnclosedElements(ElementQuery.ALL_METHODS)) {
                if (method.getOwningType().hasStereotype(GraphQLApi.class)) {
                    // Inherited methods from non-@GraphQLApi superclasses are not visited by visitMethod
                    ResolverMethodBinder.Reporter reporter = visitedMethods.add(methodKey(api, method))
                            ? context::fail
                            : (message, element) -> { };
                    ResolverBinding binding = new ResolverMethodBinder(method, context, reporter).binding();
                    if (binding != null) {
                        bindings.add(binding);
                    }
                }
            }
        }
        return bindings;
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
     * @return the SDL, which is empty if the module adds nothing to the schemas of its dependencies,
     * or {@code null} if it could not be generated, which was reported
     */
    private static @Nullable String generateSchema(SchemaFiles schema, List<ResolverBinding> bindings, List<ClassElement> classes,
                                                   ScalarTypes scalars, VisitorContext context) {
        ClassElement fallback = classes.get(0);
        String descriptionsOption = ProcessorOptions.get(context, Descriptions.OPTION);
        Descriptions descriptions = Descriptions.of(context, descriptionsOption);
        if (descriptions == null) {
            context.fail("The annotation processor option " + Descriptions.OPTION + " is " + descriptionsOption + ", which is none of "
                    + Descriptions.JAVADOC + " and " + Descriptions.NONE, fallback);
            return null;
        }
        return new SchemaGenerator(context, bindings, schema, scalars, classes, descriptions, fallback).generate();
    }

    /**
     * Reports the mismatches of a module, and writes its indexes.
     */
    private void write(CheckedModule module, VisitorContext context) {
        String id = module.id();
        SchemaFiles schema = module.schema();
        SchemaValidator validator = module.validator();
        String generated = module.generated();
        Element[] originating = module.classes().toArray(Element[]::new);
        if (schema.mode() != SchemaFiles.Mode.CODE_FIRST) {
            checkNoDirectiveDefinitions(module.classes(), context);
        }
        module.problems().report(context);
        if (validator != null) {
            writeReflectConfig(context, id, validator.constructedInputs(), originating);
        }
        String option = ProcessorOptions.get(context, ModuleWriter.MODULE_OPTION);
        String name = option != null && !option.isBlank() ? "the module " + option : "the module of " + new TreeSet<>(apis).first();
        ModuleWriter.write(context, id, name, schema.mode(), schema.root(), schema.ownFiles(), schema.externalModules(),
                new TreeSet<>(apis), bindingCoordinates(module.bindings()), validator != null ? validator.enumValues() : Set.of(), originating);
        if (generated != null && !generated.isEmpty()) {
            // the generated schema, at a path of the module's own, to read, diff or publish
            ModuleWriter.writeResource(context, ModuleWriter.generatedSchema(id), generated, originating);
        }
        if (KspSources.isKsp(context)) {
            associateSources(module, context);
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
        JsonWriter json = JsonWriter.indented("  ").beginArray();
        for (String type : classes) {
            json.beginObject()
                    .name("name").value(type)
                    .name("queryAllDeclaredConstructors").value(true)
                    .name("allDeclaredConstructors").value(true)
                    .endObject();
        }
        ModuleWriter.writeResource(context, "META-INF/" + INPUTS_REFLECT_CONFIG + id + "/reflect-config.json", json.endArray() + "\n", originating);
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
     * A module that was checked against its schema.
     *
     * @param id        the module's id
     * @param classes   its {@link GraphQLApi} classes
     * @param bindings  its resolver methods
     * @param schema    its SDL files, the generated one included, and those of its dependencies
     * @param generated the schema that was generated for it, if it is code-first
     * @param problems  the mismatches found
     * @param validator what checked it, or {@code null} if there is no valid schema to check it
     *                  against
     */
    private record CheckedModule(String id, List<ClassElement> classes, List<ResolverBinding> bindings, SchemaFiles schema,
                                 @Nullable String generated, Problems problems, @Nullable SchemaValidator validator) {
    }
}
