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

import graphql.Scalars;
import graphql.introspection.Introspection;
import graphql.language.AstPrinter;
import graphql.language.BooleanValue;
import graphql.language.Definition;
import graphql.language.Directive;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.ListType;
import graphql.language.Node;
import graphql.language.NonNullType;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.language.Type;
import graphql.language.TypeName;
import graphql.language.VariableDefinition;
import graphql.schema.FieldCoordinates;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLUnionType;
import graphql.schema.idl.TypeInfo;
import io.micronaut.graphql.generator.GraphQLSourceException;
import io.micronaut.graphql.generator.OperationLoader;
import io.micronaut.graphql.generator.Problem;
import io.micronaut.graphql.generator.SchemaLoader;
import io.micronaut.graphql.generator.SourceFiles;
import io.micronaut.graphql.generator.client.ClientModel.ComponentModel;
import io.micronaut.graphql.generator.client.ClientModel.ConstantModel;
import io.micronaut.graphql.generator.client.ClientModel.EnumModel;
import io.micronaut.graphql.generator.client.ClientModel.EnumValueModel;
import io.micronaut.graphql.generator.client.ClientModel.PossibleTypeModel;
import io.micronaut.graphql.generator.client.ClientModel.RecordModel;
import io.micronaut.graphql.generator.client.ClientModel.TypeRef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.SourceVersion;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Generates Java sources for GraphQL client operations.
 *
 * <p>Each named operation is lowered into an immutable {@link ClientModel} and rendered via the selected
 * {@link ClientEmitter} SPI implementation (defaulting to {@link SourceGenClientEmitter}, backed by
 * Micronaut SourceGen):</p>
 * <ul>
 *     <li>a record per operation named after the operation and its type ({@code query GetBook} becomes
 *     {@code GetBookQuery}) whose components are the root fields it selects</li>
 *     <li>a nested record per selection of an object, interface or union type, named after the field (or
 *     its alias); the fields selected by fragment spreads and inline fragments are flattened into it, so the
 *     ones of a fragment on a narrower type are nullable</li>
 *     <li>a nested {@code Variables} record when the operation declares variables</li>
 *     <li>{@code OPERATION_NAME} and {@code DOCUMENT} constants, the document holding the operation and the
 *     fragments it uses, ready to send</li>
 * </ul>
 * <p>Enums and input objects used by the operations become top-level types. The output is deterministic:
 * the same schema and operations always produce the same files.</p>
 *
 * @since 6.0.0
 */
public final class ClientGenerator {

    /**
     * The marker on the first line of the generated files. Files of the generated package that start with it,
     * whatever their extension, are deleted when a generation does not write them again, so that the sources of
     * removed operations do not linger; the build plugins delete those of the other packages that they generated
     * before.
     */
    public static final String GENERATED_MARKER = "// Generated by the Micronaut GraphQL client generator. Do not edit.";

    private static final String SERDEABLE = "Serdeable";
    private static final String OBJECT = "java.lang.Object";
    // a record component must not have the name of these methods of Object (JLS 8.10.1)
    private static final Set<String> FORBIDDEN_COMPONENTS = Set.of(
        "clone", "finalize", "getClass", "hashCode", "notify", "notifyAll", "toString", "wait"
    );
    // contextual keywords that cannot name a type (JLS 3.9)
    private static final Set<String> RESTRICTED_TYPE_NAMES = Set.of("permits", "record", "sealed", "var", "yield");
    // the java.lang types the generated sources refer to, which a generated type of the same name would shadow
    private static final Set<String> LANG_TYPES = Set.of("String", "Integer", "Double", "Boolean", "Object");
    private static final Set<String> JSPECIFY_ANNOTATIONS = Set.of("Nullable", "NullMarked");
    private static final Map<String, String> BOXES = Map.of(
        "boolean", "java.lang.Boolean",
        "byte", "java.lang.Byte",
        "short", "java.lang.Short",
        "char", "java.lang.Character",
        "int", "java.lang.Integer",
        "long", "java.lang.Long",
        "float", "java.lang.Float",
        "double", "java.lang.Double"
    );
    private static final Set<String> OPERATION_CONSTANTS = Set.of("OPERATION_NAME", "DOCUMENT");
    private static final String VARIABLES = "Variables";
    // the scalar of the files of a multipart request
    private static final String UPLOAD = "Upload";
    // the parameter slots of a method are at most 255 (JVMS 4.3.3), one of them this for a constructor
    private static final int MAX_CONSTRUCTOR_SLOTS = 254;
    // the first identifier of a qualified name, which a type of the same simple name obscures (JLS 6.4.2)
    private static final Pattern QUALIFIED_NAME_ROOT = Pattern.compile("(?<![\\w$.])([A-Za-z_$][\\w$]*)\\s*\\.");

    private final ClientGeneratorConfig config;
    private final GraphQLSchema schema;
    private final Map<String, FragmentDefinition> fragments;
    private final Map<String, String> classpathScalars;
    private final Set<String> reservedNames = new HashSet<>();
    // the Java names of the enums and input objects of the schema, by GraphQL name
    private final Map<String, String> typeNames = new TreeMap<>();
    private final Set<String> enums = new TreeSet<>();
    private final Set<String> inputs = new TreeSet<>();
    private final Set<String> warnings = new TreeSet<>();
    private final List<Problem> unmappedScalars = new ArrayList<>();
    private final Set<String> reportedUnmappedScalars = new HashSet<>();
    // a fragment has the same problem in each operation that uses it
    private final Set<Problem> differentMappings = new LinkedHashSet<>();
    private final List<Problem> uploads = new ArrayList<>();
    // the records whose canonical constructor would take more parameter slots than the JVM allows
    private final List<Problem> oversized = new ArrayList<>();

    private ClientGenerator(ClientGeneratorConfig config,
                            GraphQLSchema schema,
                            Map<String, FragmentDefinition> fragments,
                            Map<String, String> classpathScalars) {
        this.config = config;
        this.schema = schema;
        this.fragments = fragments;
        this.classpathScalars = classpathScalars;
        // simple names a nested record must not shadow
        reservedNames.addAll(List.of("String", "Integer", "Double", "Boolean", "Object", "List", SERDEABLE, VARIABLES));
        if (config.nullability() == NullabilityMode.JSPECIFY) {
            reservedNames.addAll(JSPECIFY_ANNOTATIONS);
        }
        ClientGeneratorConfig.DEFAULT_SCALARS.values().forEach(reservedNames::add);
        classpathScalars.values().stream()
            .filter(type -> !type.contains("."))
            .map(type -> type.replaceAll("<.*", "").strip())
            .forEach(reservedNames::add);
        config.scalars().values().stream()
            .filter(type -> !type.contains("."))
            .map(type -> type.replaceAll("<.*", "").strip())
            .forEach(reservedNames::add);
        // the introspection enums included, such as __TypeKind, which an operation reaches through __schema
        List<String> generatedTypes = schema.getAllTypesAsList().stream()
            .filter(type -> type instanceof GraphQLEnumType || type instanceof GraphQLInputObjectType)
            .map(GraphQLNamedType::getName)
            .sorted()
            .toList();
        // the sources qualify java.lang, java.util, Serdeable, JsonProperty, JSpecify, scalar types and the
        // Variables of the package: a generated type named like the first identifier of one would make it unresolvable
        Set<String> qualifiedNameRoots = new HashSet<>(List.of("java", "io", "com"));
        if (config.nullability() == NullabilityMode.JSPECIFY) {
            qualifiedNameRoots.add("org");
        }
        qualifiedNameRoots.addAll(qualifiedNameRoots(config.packageName() + "."));
        Stream.concat(
                Stream.concat(ClientGeneratorConfig.DEFAULT_SCALARS.values().stream(), classpathScalars.values().stream()),
                config.scalars().values().stream())
            .forEach(type -> qualifiedNameRoots.addAll(qualifiedNameRoots(type)));
        reservedNames.addAll(qualifiedNameRoots);
        typeNames.putAll(escape(generatedTypes, name ->
            isReservedTypeName(name)
                || qualifiedNameRoots.contains(name)
                || (config.nullability() == NullabilityMode.JSPECIFY && JSPECIFY_ANNOTATIONS.contains(name))));
        reservedNames.addAll(typeNames.values());
    }

    /**
     * Assigns a Java name to each GraphQL name: itself, or for a reserved word the name followed by as many
     * {@code _} as needed to differ from the other names, which keep their own, and from the reserved words.
     */
    private static Map<String, String> escape(List<String> names, Predicate<String> reserved) {
        Set<String> taken = new HashSet<>();
        names.stream().filter(name -> !reserved.test(name)).forEach(taken::add);
        Map<String, String> javaNames = new LinkedHashMap<>();
        for (String name : names) {
            String javaName = name;
            if (reserved.test(name)) {
                javaName = name + "_";
                while (reserved.test(javaName) || !taken.add(javaName)) {
                    javaName = javaName + "_";
                }
            }
            javaNames.put(name, javaName);
        }
        return javaNames;
    }

    /**
     * Generates the sources of the operations of a configuration.
     *
     * @param config the configuration
     * @return the result
     * @throws GraphQLSourceException if the schema or the operations are invalid
     */
    public static Result generate(ClientGeneratorConfig config) {
        return generate(config, Map.of());
    }

    /**
     * Generates the sources of the operations of a configuration with additional scalar mappings
     * discovered from the consuming project's compile classpath.
     *
     * @param config                   the configuration
     * @param extraClasspathScalars    additional {@code ScalarName -> JavaType} mappings from the project classpath
     * @return the result
     * @throws GraphQLSourceException if the schema or the operations are invalid
     */
    public static Result generate(ClientGeneratorConfig config, Map<String, String> extraClasspathScalars) {
        ClientEmitter emitter = resolveEmitter(config.style());
        GraphQLSchema schema = SchemaLoader.loadOrFail(config.schemaSources(), config.baseDir());
        OperationLoader.Result loaded = OperationLoader.load(config.operationSources(), config.baseDir());
        if (loaded.document() == null) {
            throw new GraphQLSourceException("Invalid GraphQL operations:", loaded.problems());
        }
        Document document = loaded.document();
        List<Problem> problems = new ArrayList<>(OperationLoader.validate(schema, document));
        List<OperationDefinition> operations = document.getDefinitionsOfType(OperationDefinition.class);
        for (OperationDefinition operation : operations) {
            if (operation.getName() == null) {
                problems.add(Problem.of(operation.getSourceLocation(), null,
                    "Anonymous operation: client generation needs a name for each operation"));
            }
        }
        if (!problems.isEmpty()) {
            throw new GraphQLSourceException("Invalid GraphQL operations:", problems);
        }
        Map<String, FragmentDefinition> fragments = new TreeMap<>();
        document.getDefinitionsOfType(FragmentDefinition.class).forEach(fragment -> fragments.put(fragment.getName(), fragment));
        Map<String, String> classpathScalars = new LinkedHashMap<>(loadClasspathScalars());
        extraClasspathScalars.forEach(classpathScalars::putIfAbsent);
        return new ClientGenerator(config, schema, fragments, Map.copyOf(classpathScalars)).generate(operations, emitter);
    }

    private static Map<String, String> loadClasspathScalars() {
        Map<String, String> merged = new LinkedHashMap<>();
        ClassLoader ownLoader = ClientGenerator.class.getClassLoader();
        merged.putAll(ClientGeneratorConfig.loadClasspathScalars(ownLoader));
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null && tccl != ownLoader) {
            ClientGeneratorConfig.loadClasspathScalars(tccl).forEach(merged::putIfAbsent);
        }
        return merged.isEmpty() ? Map.of() : Map.copyOf(merged);
    }

    private static ClientEmitter resolveEmitter(String style) {
        Map<String, ClientEmitter> available = new TreeMap<>();
        available.put(ClientGeneratorConfig.DEFAULT_STYLE, new SourceGenClientEmitter());
        ClassLoader ownLoader = ClientGenerator.class.getClassLoader();
        ServiceLoader.load(ClientEmitter.class, ownLoader)
            .forEach(emitter -> available.put(emitter.name(), emitter));
        ClassLoader tccl = Thread.currentThread().getContextClassLoader();
        if (tccl != null && tccl != ownLoader) {
            ServiceLoader.load(ClientEmitter.class, tccl)
                .forEach(emitter -> available.put(emitter.name(), emitter));
        }
        ClientEmitter selected = available.get(style);
        if (selected == null) {
            throw new IllegalArgumentException("Unknown GraphQL client style '" + style
                + "'. Available styles: " + String.join(", ", available.keySet()));
        }
        return selected;
    }

    private Result generate(List<OperationDefinition> operations, ClientEmitter emitter) {
        Map<String, RecordModel> operationModels = new TreeMap<>();
        List<Problem> problems = new ArrayList<>();
        operations.stream()
            .sorted(Comparator.comparing(OperationDefinition::getName))
            .forEach(operation -> {
                String className = operationClassName(operation);
                if (reservedNames.contains(className) || operationModels.containsKey(className)) {
                    problems.add(Problem.of(operation.getSourceLocation(), null, "The class " + className
                        + " generated for the operation " + operation.getName() + " clashes with another generated type"));
                } else {
                    operationModels.put(className, lowerOperation(operation, className));
                }
            });
        failOnProblems(problems);
        // inputs reach other inputs and enums: lower them until no new type is found
        Map<String, RecordModel> inputModels = new TreeMap<>();
        Set<String> loweredInputs = new HashSet<>();
        while (!loweredInputs.containsAll(inputs)) {
            for (String input : new ArrayList<>(inputs)) {
                if (loweredInputs.add(input)) {
                    RecordModel inputModel = lowerInput((GraphQLInputObjectType) schema.getType(input));
                    inputModels.put(inputModel.name(), inputModel);
                }
            }
        }
        Map<String, EnumModel> enumModels = new TreeMap<>();
        for (String enumName : enums) {
            EnumModel enumModel = lowerEnum((GraphQLEnumType) schema.getType(enumName));
            enumModels.put(enumModel.javaName(), enumModel);
        }
        failOnProblems(uploads);
        failOnProblems(unmappedScalars);
        failOnProblems(List.copyOf(differentMappings));
        failOnProblems(oversized);

        Set<String> packageTypeNames = new TreeSet<>();
        packageTypeNames.addAll(operationModels.keySet());
        packageTypeNames.addAll(inputModels.keySet());
        packageTypeNames.addAll(enumModels.keySet());

        ClientModel model = new ClientModel(
            config.packageName(),
            config.serdeable(),
            config.nullability(),
            packageTypeNames,
            new ArrayList<>(operationModels.values()),
            new ArrayList<>(inputModels.values()),
            new ArrayList<>(enumModels.values())
        );

        Map<String, String> emitted = emitter.emit(model);
        Map<String, String> sources = new TreeMap<>();
        emitted.forEach((fileName, content) -> sources.put(fileName, withMarker(content)));
        return new Result(write(sources), List.copyOf(warnings));
    }

    private static String withMarker(String content) {
        return content.startsWith(GENERATED_MARKER) ? content : GENERATED_MARKER + "\n" + content;
    }

    private List<Path> write(Map<String, String> sources) {
        Path outputDirectory = config.outputDirectory();
        Path packageDirectory = outputDirectory.resolve(config.packageName().replace('.', '/'));
        checkFileNames(sources.keySet(), packageDirectory);
        checkConflicts(sources.keySet(), packageDirectory);
        try {
            // only the package of this generation: another one may share the output directory. Before the
            // files are written, as on a case-insensitive file system one may have the name of a stale file
            delete(generatedFiles(packageDirectory, false).stream()
                .filter(file -> !sources.containsKey(file.getFileName().toString()))
                .toList());
            Files.createDirectories(packageDirectory);
            List<Path> files = new ArrayList<>();
            for (Map.Entry<String, String> entry : sources.entrySet()) {
                Path file = packageDirectory.resolve(entry.getKey());
                writeIfChanged(file, entry.getValue().getBytes(StandardCharsets.UTF_8));
                files.add(file);
            }
            return files;
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to write the GraphQL client sources to " + outputDirectory + ": " + e.getMessage(), e);
        }
    }

    private void checkFileNames(Set<String> fileNames, Path packageDirectory) {
        List<Problem> problems = new ArrayList<>();
        for (String fileName : fileNames) {
            Path file = packageDirectory.resolve(fileName).normalize();
            if (!packageDirectory.normalize().equals(file.getParent()) || !file.getFileName().toString().equals(fileName)) {
                problems.add(new Problem(null, 0, 0, "The client style " + config.style() + " generates '" + fileName
                    + "', which is not the name of a file of the package"));
            }
        }
        failOnProblems(problems);
    }

    private void checkConflicts(Set<String> fileNames, Path packageDirectory) {
        List<Problem> conflicts = new ArrayList<>();
        // types whose names differ only in case would be written to one file on a case-insensitive file system
        Map<String, String> byFoldedName = new HashMap<>();
        for (String fileName : fileNames) {
            String other = byFoldedName.putIfAbsent(fileName.toLowerCase(Locale.ROOT), fileName);
            if (other != null) {
                conflicts.add(new Problem(SourceFiles.displayName(packageDirectory.resolve(fileName), config.baseDir()), 0, 0,
                    "The generated types " + stripJava(other) + " and " + stripJava(fileName)
                        + " differ only in case, which a case-insensitive file system does not tell apart:"
                        + " rename one of the operations or types"));
            }
        }
        // a file the generator did not write, such as a hand-written class of the same package, is never replaced
        for (String fileName : fileNames) {
            Path file = packageDirectory.resolve(fileName);
            if (Files.exists(file) && !isGenerated(file)) {
                conflicts.add(new Problem(SourceFiles.displayName(file, config.baseDir()), 0, 0,
                    "The generated type " + stripJava(fileName) + " would replace this file, which the client generator"
                        + " did not write: rename the operation or type, move the file, or generate the client into another package"));
            }
        }
        failOnProblems(conflicts);
    }

    private static void failOnProblems(List<Problem> problems) {
        if (!problems.isEmpty()) {
            throw new GraphQLSourceException("Unable to generate the GraphQL client:", problems);
        }
    }

    /**
     * Writes a file, unless it has the content already: one written again would have the module compiled again.
     */
    private static void writeIfChanged(Path file, byte[] content) throws IOException {
        if (!Files.exists(file) || !Arrays.equals(content, Files.readAllBytes(file))) {
            Files.write(file, content);
        }
    }

    private static String stripJava(String fileName) {
        return fileName.endsWith(".java") ? fileName.substring(0, fileName.length() - 5) : fileName;
    }

    /**
     * Deletes the files that a previous generation wrote to an output directory, the ones that start with
     * {@link #GENERATED_MARKER}, for when there is nothing left to generate.
     *
     * @param outputDirectory the output directory
     * @return the deleted files
     */
    public static List<Path> clean(Path outputDirectory) {
        return clean(outputDirectory, List.of());
    }

    /**
     * Deletes the files that a previous generation wrote to an output directory, the ones that start with
     * {@link #GENERATED_MARKER}, except those to keep, such as the files of the generation that just ran.
     *
     * @param outputDirectory the output directory
     * @param keep            the files to keep
     * @return the deleted files
     */
    public static List<Path> clean(Path outputDirectory, Collection<Path> keep) {
        try {
            Set<Path> kept = real(keep);
            return delete(generatedFiles(outputDirectory, true).stream()
                .filter(file -> !kept.contains(real(file)))
                .toList());
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to delete the GraphQL client sources of " + outputDirectory + ": " + e.getMessage(), e);
        }
    }

    /**
     * Deletes those of the given files that a generation wrote, the ones that start with
     * {@link #GENERATED_MARKER}, except those to keep: for a build whose output directory other generations
     * share, which deletes only the files it generated before.
     *
     * @param files the files that a previous generation wrote
     * @param keep  the files to keep
     * @return the deleted files
     */
    public static List<Path> clean(Collection<Path> files, Collection<Path> keep) {
        try {
            Set<Path> kept = real(keep);
            return delete(files.stream()
                .filter(file -> !kept.contains(real(file)))
                .filter(file -> Files.isRegularFile(file) && isGenerated(file))
                .toList());
        } catch (IOException e) {
            throw new UncheckedIOException("Unable to delete the GraphQL client sources " + files + ": " + e.getMessage(), e);
        }
    }

    private static Set<Path> real(Collection<Path> files) {
        Set<Path> real = new HashSet<>();
        for (Path file : files) {
            real.add(real(file));
        }
        return real;
    }

    /**
     * @return the path of a file as the file system has it, so that two paths that differ in case are the same
     * where the file system does not tell them apart
     */
    private static Path real(Path file) {
        try {
            return file.toRealPath();
        } catch (IOException e) {
            return file.toAbsolutePath().normalize();
        }
    }

    private static List<Path> generatedFiles(Path directory, boolean recursive) throws IOException {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (Stream<Path> walk = recursive ? Files.walk(directory) : Files.list(directory)) {
            return walk.filter(file -> Files.isRegularFile(file) && isGenerated(file))
                .toList();
        }
    }

    private static List<Path> delete(List<Path> files) throws IOException {
        for (Path file : files) {
            Files.delete(file);
        }
        return files;
    }

    private static boolean isGenerated(Path file) {
        byte[] marker = GENERATED_MARKER.getBytes(StandardCharsets.UTF_8);
        try (InputStream in = Files.newInputStream(file)) {
            byte[] start = in.readNBytes(marker.length + 1);
            return start.length >= marker.length && Arrays.equals(marker, 0, marker.length, start, 0, marker.length)
                && (start.length == marker.length || start[marker.length] == '\n' || start[marker.length] == '\r');
        } catch (IOException e) {
            return false;
        }
    }

    private String operationClassName(OperationDefinition operation) {
        String suffix = switch (operation.getOperation()) {
            case QUERY -> "Query";
            case MUTATION -> "Mutation";
            case SUBSCRIPTION -> "Subscription";
        };
        String name = capitalize(operation.getName());
        return typeName(name.endsWith(suffix) ? name : name + suffix);
    }

    private RecordModel lowerOperation(OperationDefinition operation, String className) {
        GraphQLObjectType rootType = switch (operation.getOperation()) {
            case QUERY -> schema.getQueryType();
            case MUTATION -> schema.getMutationType();
            case SUBSCRIPTION -> schema.getSubscriptionType();
        };
        String kind = operation.getOperation().name().toLowerCase(Locale.ROOT);
        String fqn = config.packageName() + "." + className;
        MutableRecord model = lowerRecord(className, fqn, rootType,
            List.of(new TypedSelectionSet(rootType, operation.getSelectionSet(), scope(null, rootType, rootType), Set.of(rootType), Set.of(), Set.of())), "",
            new ArrayDeque<>(), Set.of(VARIABLES), OPERATION_CONSTANTS);
        model.javadoc = "The data of the {@code " + operation.getName() + "} " + kind + ".";
        model.constants.add(new ConstantModel("OPERATION_NAME", "The name of the operation.", operation.getName()));
        model.constants.add(new ConstantModel("DOCUMENT", "The document of the operation, with the fragments it uses.",
            AstPrinter.printAstCompact(operationDocument(operation))));
        if (!operation.getVariableDefinitions().isEmpty()) {
            MutableRecord variables = new MutableRecord(VARIABLES);
            variables.oversizedAdvice = "declare fewer variables in the operation, for example with an input object";
            variables.javadoc = "The variables of the {@code " + operation.getName() + "} " + kind + ".";
            Set<String> used = new HashSet<>();
            for (VariableDefinition variable : operation.getVariableDefinitions()) {
                checkNoUpload(schema.getType(TypeInfo.typeInfo(variable.getType()).getName()),
                    "The variable $" + variable.getName() + " of the operation " + operation.getName(), variable);
                variables.components.add(new ComponentModel(
                    componentName(variable.getName(), used, Set.of()),
                    variable.getName(),
                    variableTypeRef(variable.getType()),
                    null,
                    false,
                    variable.getDefaultValue() != null,
                    null));
            }
            model.nested.add(0, variables);
        }
        checkConstructorSize(model, className);
        return model.freeze();
    }

    private Document operationDocument(OperationDefinition operation) {
        Set<String> used = new TreeSet<>();
        collectFragments(operation.getSelectionSet(), used);
        List<Definition> definitions = new ArrayList<>();
        definitions.add(operation);
        used.forEach(name -> definitions.add(fragments.get(name)));
        return Document.newDocument().definitions(definitions).build();
    }

    private void collectFragments(@Nullable SelectionSet selectionSet, Set<String> used) {
        if (selectionSet == null) {
            return;
        }
        for (Selection<?> selection : selectionSet.getSelections()) {
            if (selection instanceof Field field) {
                collectFragments(field.getSelectionSet(), used);
            } else if (selection instanceof InlineFragment inline) {
                collectFragments(inline.getSelectionSet(), used);
            } else if (selection instanceof FragmentSpread spread && used.add(spread.getName())) {
                collectFragments(fragments.get(spread.getName()).getSelectionSet(), used);
            }
        }
    }

    private MutableRecord lowerRecord(String name, String enclosingFqn, GraphQLNamedType type,
                                      Collection<TypedSelectionSet> selectionSets, String path,
                                      Deque<String> enclosing, Set<String> reservedNested,
                                      Set<String> reservedComponents) {
        Map<String, FieldGroup> groups = new LinkedHashMap<>();
        for (TypedSelectionSet selectionSet : selectionSets) {
            collect(selectionSet, selectionSet.type(), path, groups, new HashSet<>());
        }
        for (FieldGroup group : groups.values()) {
            group.conditional = isConditional(selectionSets, group.occurrences);
        }
        MutableRecord model = new MutableRecord(name);
        model.javadoc = "The selection of {@code " + type.getName() + "}.";
        enclosing.push(name);
        Set<String> nestedNames = new HashSet<>(reservedNested);
        Set<String> componentNames = new HashSet<>();
        for (FieldGroup group : groups.values()) {
            GraphQLNamedType fieldType = (GraphQLNamedType) GraphQLTypeUtil.unwrapAll(group.type);
            String nestedFqn = null;
            if (fieldType instanceof GraphQLCompositeType) {
                String nestedName = nestedName(capitalize(group.key), enclosing, nestedNames);
                nestedNames.add(nestedName);
                nestedFqn = enclosingFqn + "$" + nestedName;
                model.nested.add(lowerRecord(nestedName, nestedFqn, fieldType, group.selectionSets, path + "/" + group.key,
                    enclosing, Set.of(), Set.of()));
            }
            GraphQLType componentType = group.conditional ? GraphQLTypeUtil.unwrapNonNull(group.type) : group.type;
            FieldCoordinates mapped = mappedField(type, group);
            group.mapped = mapped;
            TypeRef typeRef = schemaTypeRef(componentType, nestedFqn, mapped.getTypeName(), mapped.getFieldName(), false, false, true);
            model.components.add(new ComponentModel(
                componentName(group.key, componentNames, reservedComponents),
                group.key,
                typeRef,
                group.description,
                false,
                false,
                group.deprecationReason));
        }
        Set<GraphQLObjectType> objectTypes = new LinkedHashSet<>();
        selectionSets.forEach(selectionSet -> objectTypes.addAll(selectionSet.objects()));
        if (!objectTypes.equals(Set.of(type))) {
            for (GraphQLObjectType objectType : objectTypes) {
                String javaName = nestedName(capitalize(objectType.getName()), enclosing, nestedNames);
                nestedNames.add(javaName);
                model.possibleTypes.add(new PossibleTypeModel(javaName, objectType.getName(),
                    possibleTypeComponents(objectType, selectionSets, groups.values(), model.components)));
            }
        }
        enclosing.pop();
        return model;
    }

    /**
     * @return the components of the merged record that an object type has, with the types of its own fields
     */
    private List<ComponentModel> possibleTypeComponents(GraphQLObjectType objectType, Collection<TypedSelectionSet> selectionSets,
                                                        Collection<FieldGroup> groups, List<ComponentModel> mergedComponents) {
        List<TypedSelectionSet> ownSelectionSets = selectionSets.stream()
            .filter(selectionSet -> selectionSet.objects().contains(objectType)).toList();
        List<ComponentModel> components = new ArrayList<>();
        Iterator<ComponentModel> merged = mergedComponents.iterator();
        for (FieldGroup group : groups) {
            ComponentModel component = merged.next();
            List<ObjectField> selected = group.byObject.get(objectType);
            if (selected != null) {
                components.add(possibleTypeComponent(objectType, ownSelectionSets, group, selected, component));
            }
        }
        return components;
    }

    private ComponentModel possibleTypeComponent(GraphQLObjectType objectType, Collection<TypedSelectionSet> selectionSets,
                                                 FieldGroup group, List<ObjectField> selected, ComponentModel merged) {
        boolean conditional = isConditional(selectionSets, selected.stream().map(ObjectField::conditions).collect(Collectors.toSet()));
        TypeRef.ClassRef value = valueClass(merged.type());
        Map<String, List<SelectedField>> fields = new LinkedHashMap<>();
        selected.forEach(field -> fields.computeIfAbsent(field.selected().field().getFieldName(), name -> new ArrayList<>()).add(field.selected()));
        TypeRef type = null;
        for (Map.Entry<String, List<SelectedField>> field : fields.entrySet()) {
            GraphQLType fieldType = fieldDefinition(objectType, field.getKey()).getType();
            FieldCoordinates mapped = mappedField(objectType, field.getKey(), field.getValue(), group.mapped);
            // the merged record decides whether a scalar without a mapping is reported
            TypeRef own = schemaTypeRef(conditional ? GraphQLTypeUtil.unwrapNonNull(fieldType) : fieldType,
                value.nested() ? value.qualifiedName() : null, mapped.getTypeName(), mapped.getFieldName(), false, false, false);
            type = type == null ? own : common(type, own);
        }
        GraphQLFieldDefinition definition = fieldDefinition(objectType, fields.keySet().iterator().next());
        return new ComponentModel(merged.javaName(), merged.graphQLName(), type, definition.getDescription(), false, false,
            definition.getDeprecationReason());
    }

    /**
     * @param object   the object type
     * @param name     the name of its field
     * @param selected the selections of the field that the object type has
     * @param merged   the field whose mapping the merged record has
     * @return the field whose {@code Type.field} mapping the object type has: its own, or else that of the interface which
     * gives the merged record its type, or else that of the interface that a fragment on the object type selects it on
     */
    private FieldCoordinates mappedField(GraphQLObjectType object, String name, List<SelectedField> selected, FieldCoordinates merged) {
        FieldCoordinates own = FieldCoordinates.coordinates(object.getName(), name);
        if (hasMapping(own)) {
            return own;
        }
        if (merged.getFieldName().equals(name) && hasMapping(merged) && !(schema.getType(merged.getTypeName()) instanceof GraphQLObjectType)) {
            return merged;
        }
        return nearestMappings(selected).values().stream().findFirst().orElse(own);
    }

    /**
     * @return whether one of the selection sets can leave out a field that is selected on the given conditions
     */
    private static boolean isConditional(Collection<TypedSelectionSet> selectionSets, Set<Set<String>> occurrences) {
        return !selectionSets.stream().map(TypedSelectionSet::conditions).distinct()
            .allMatch(conditions -> occurrences.stream().anyMatch(conditions::containsAll));
    }

    /**
     * @return the type that holds the values of two fields with one key: their type if it is the same, nullable if one of
     * them is, and {@code Object} for scalars mapped to different types. A valid document has no other differences
     */
    private static TypeRef common(TypeRef first, TypeRef second) {
        if (first.equals(second)) {
            return first;
        }
        if (first instanceof TypeRef.ListRef one && second instanceof TypeRef.ListRef other) {
            return new TypeRef.ListRef(common(one.element(), other.element()), one.nullable() || other.nullable());
        }
        TypeRef.ClassRef one = valueClass(first);
        TypeRef.ClassRef other = valueClass(second);
        boolean nullable = one.nullable() || other.nullable();
        return one.qualifiedName().equals(other.qualifiedName())
            ? new TypeRef.ClassRef(one.qualifiedName(), one.samePackage(), one.nested(), nullable)
            : new TypeRef.ClassRef(OBJECT, false, false, nullable);
    }

    /**
     * @return the class of a value, without the lists around it
     */
    private static TypeRef.ClassRef valueClass(TypeRef type) {
        return switch (type) {
            case TypeRef.Primitive primitive -> new TypeRef.ClassRef(BOXES.get(primitive.name()), false, false, false);
            case TypeRef.ClassRef ref -> ref;
            case TypeRef.ListRef ref -> valueClass(ref.element());
        };
    }

    private void collect(TypedSelectionSet selectionSet, GraphQLNamedType recordType, String path, Map<String, FieldGroup> groups,
                         Set<TypedSelectionSet> visited) {
        if (!visited.add(selectionSet)) {
            return; // a fragment that is spread more than once
        }
        GraphQLNamedType parentType = selectionSet.type();
        for (Selection<?> selection : selectionSet.selectionSet().getSelections()) {
            if (selection instanceof Field field) {
                GraphQLFieldDefinition definition = fieldDefinition(parentType, field.getName());
                Set<String> fieldConditions = with(selectionSet.conditions(), field.getDirectives(), null, path);
                FieldGroup group = groups.computeIfAbsent(field.getResultKey(),
                    key -> new FieldGroup(key, definition.getType(), definition.getDescription(), definition.getDeprecationReason()));
                SelectedField selected = new SelectedField(FieldCoordinates.coordinates(parentType.getName(), definition.getName()),
                    selectionSet.scope(), field.getSourceLocation());
                group.fields.add(selected);
                group.occurrences.add(fieldConditions);
                ObjectField objectField = new ObjectField(selected, with(selectionSet.objectConditions(), field.getDirectives(), null, path));
                selectionSet.objects().forEach(object -> group.byObject.computeIfAbsent(object, key -> new ArrayList<>()).add(objectField));
                if (field.getSelectionSet() != null) {
                    GraphQLNamedType fieldType = (GraphQLNamedType) GraphQLTypeUtil.unwrapAll(definition.getType());
                    group.selectionSets.add(new TypedSelectionSet(fieldType, field.getSelectionSet(), scope(null, fieldType, fieldType),
                        returnedObjects(selectionSet.objects(), field.getName()), fieldConditions, fieldConditions));
                }
            } else if (selection instanceof InlineFragment inline) {
                GraphQLNamedType condition = inline.getTypeCondition() == null
                    ? parentType
                    : (GraphQLNamedType) schema.getType(inline.getTypeCondition().getName());
                collect(fragment(selectionSet, condition, inline.getSelectionSet(), inline.getDirectives(), recordType, path),
                    recordType, path, groups, visited);
            } else if (selection instanceof FragmentSpread spread) {
                FragmentDefinition fragment = fragments.get(spread.getName());
                GraphQLNamedType condition = (GraphQLNamedType) schema.getType(fragment.getTypeCondition().getName());
                collect(fragment(selectionSet, condition, fragment.getSelectionSet(), spread.getDirectives(), recordType, path),
                    recordType, path, groups, visited);
            }
        }
    }

    private TypedSelectionSet fragment(TypedSelectionSet around, GraphQLNamedType condition, SelectionSet selectionSet,
                                       List<Directive> directives, GraphQLNamedType recordType, String path) {
        Set<GraphQLObjectType> objects = around.objects();
        if (condition != around.type()) {
            Set<GraphQLObjectType> matching = new HashSet<>(possibleObjects(condition));
            objects = objects.stream().filter(matching::contains).collect(Collectors.toCollection(LinkedHashSet::new));
        }
        return new TypedSelectionSet(condition, selectionSet, scope(around.scope(), around.type(), condition), objects,
            fragmentConditions(around.conditions(), directives, condition, recordType, path),
            with(around.objectConditions(), directives, null, path));
    }

    /**
     * @return the object types that a field returns for the given parents, whose own field may have a narrower type than that
     * of their interface
     */
    private Set<GraphQLObjectType> returnedObjects(Set<GraphQLObjectType> parents, String fieldName) {
        Set<GraphQLNamedType> types = new LinkedHashSet<>();
        parents.forEach(parent -> types.add((GraphQLNamedType) GraphQLTypeUtil.unwrapAll(fieldDefinition(parent, fieldName).getType())));
        Set<GraphQLObjectType> objects = new LinkedHashSet<>();
        types.forEach(type -> objects.addAll(possibleObjects(type)));
        return objects;
    }

    /**
     * @param around     the scope around a selection set, or {@code null} for the selection set of a field
     * @param aroundType the type of the selection set around
     * @param type       the type of the selection set
     * @return the objects that the selection set is for: those of the type, and of the types around it
     */
    private Scope scope(@Nullable Scope around, GraphQLNamedType aroundType, GraphQLNamedType type) {
        if (around != null && aroundType.getName().equals(type.getName())) {
            return around;
        }
        Set<String> objects = new TreeSet<>();
        possibleObjects(type).forEach(object -> objects.add(object.getName()));
        if (around == null) {
            return new Scope(objects, type instanceof GraphQLObjectType, 0);
        }
        objects.retainAll(around.objects());
        return new Scope(objects, type instanceof GraphQLObjectType || around.ofObject(), around.depth() + 1);
    }

    /**
     * Finds the field whose {@code Type.field} mapping a component has. An interface that has a mapping gives it to the
     * values of all objects that are selected through it. Otherwise each object has its own mapping, or else that of the
     * interface that a fragment on it selects the field on, or else the one of the scalar. As the component holds the
     * values of all these objects, their Java types must be the same.
     *
     * @param recordType the type of the selection
     * @param group      the selections of the field
     * @return the field
     */
    private FieldCoordinates mappedField(GraphQLNamedType recordType, FieldGroup group) {
        FieldCoordinates first = group.fields.getFirst().field();
        if (!(GraphQLTypeUtil.unwrapAll(group.type) instanceof GraphQLScalarType scalar)) {
            return first;
        }
        Set<String> objects = new TreeSet<>();
        group.fields.forEach(selected -> objects.addAll(selected.scope().objects()));
        List<SelectedField> ofAll = group.fields.stream()
            .filter(selected -> !selected.scope().ofObject() && selected.scope().objects().containsAll(objects)).toList();
        Optional<FieldCoordinates> ofInterface = nearestMapping(recordType, group, ofAll, scalar);
        if (ofInterface.isPresent()) {
            return ofInterface.get();
        }
        Map<String, FieldCoordinates> ofObjects = new TreeMap<>();
        for (String object : objects) {
            List<SelectedField> onObject = group.fields.stream().filter(selected -> selected.scope().objects().contains(object)).toList();
            FieldCoordinates own = FieldCoordinates.coordinates(object, onObject.getFirst().field().getFieldName());
            ofObjects.put(object, hasMapping(own) ? own : nearestMapping(recordType, group, onObject, scalar).orElse(own));
        }
        checkJavaTypes(recordType, group, ofObjects, scalar, "Give it an alias in a fragment on each of these types"
            + (ofAll.isEmpty() ? "" : ", or map " + ofAll.getFirst().field().getTypeName() + "." + ofAll.getFirst().field().getFieldName()
                + " to a type that suits them all"));
        return ofObjects.isEmpty() ? first : ofObjects.values().iterator().next();
    }

    /**
     * @return the field that has a mapping and is selected with the fewest type conditions around it, so that a fragment
     * within the selection of an interface does not change the type that the mapping of the interface gives
     */
    private Optional<FieldCoordinates> nearestMapping(GraphQLNamedType recordType, FieldGroup group, List<SelectedField> fields,
                                                      GraphQLScalarType scalar) {
        Map<String, FieldCoordinates> nearest = nearestMappings(fields);
        checkJavaTypes(recordType, group, nearest, scalar, "Map it to the same type for each, or give it an alias in one of the fragments"
            + (recordType instanceof GraphQLObjectType ? ", or map " + recordType.getName() + "." + group.fields.getFirst().field().getFieldName() : ""));
        return nearest.values().stream().findFirst();
    }

    /**
     * @return the mapped fields that are selected with the fewest type conditions around them, by the name of their type
     */
    private Map<String, FieldCoordinates> nearestMappings(List<SelectedField> fields) {
        List<SelectedField> mapped = fields.stream().filter(selected -> hasMapping(selected.field())).toList();
        int depth = mapped.stream().mapToInt(selected -> selected.scope().depth()).min().orElse(0);
        Map<String, FieldCoordinates> nearest = new TreeMap<>();
        mapped.stream().filter(selected -> selected.scope().depth() == depth)
            .forEach(selected -> nearest.put(selected.field().getTypeName(), selected.field()));
        return nearest;
    }

    private void checkJavaTypes(GraphQLNamedType recordType, FieldGroup group, Map<String, FieldCoordinates> fields,
                                GraphQLScalarType scalar, String advice) {
        Map<String, String> javaTypes = new TreeMap<>();
        fields.forEach((type, field) -> javaTypes.put(type, javaTypeOf(field, scalar)));
        if (Set.copyOf(javaTypes.values()).size() > 1) {
            differentMappings.add(Problem.of(group.fields.getFirst().location(), null, "The field " + group.key + " of "
                + recordType.getName() + " has one Java type in the generated record, but is mapped to "
                + javaTypes.entrySet().stream().map(type -> type.getValue() + " for " + type.getKey()).collect(Collectors.joining(", "))
                + ". " + advice));
        }
    }

    private String javaTypeOf(FieldCoordinates field, GraphQLScalarType scalar) {
        String javaType = config.javaTypeOfFieldScalar(field.getTypeName(), field.getFieldName(), scalar.getName(), classpathScalars);
        if (javaType == null) {
            reportUnmapped(scalar.getName());
            return OBJECT;
        }
        return BOXES.getOrDefault(javaType, qualify(javaType));
    }

    private static String qualify(String javaType) {
        return LANG_TYPES.contains(javaType) ? "java.lang." + javaType : javaType;
    }

    private boolean hasMapping(FieldCoordinates field) {
        return !config.scalars().getOrDefault(field.getTypeName() + "." + field.getFieldName(), "").isBlank();
    }

    private Set<String> fragmentConditions(Set<String> conditions, List<Directive> directives, GraphQLNamedType typeCondition,
                                           GraphQLNamedType recordType, String path) {
        return with(conditions, directives, covers(typeCondition, recordType) ? null : typeCondition, path);
    }

    private static Set<String> with(Set<String> conditions, List<Directive> directives,
                                    @Nullable GraphQLNamedType typeCondition, String path) {
        Set<String> result = new HashSet<>(conditions);
        directives.stream().filter(ClientGenerator::isConditional).map(directive -> condition(directive, path)).forEach(result::add);
        if (typeCondition != null) {
            result.add("... on " + typeCondition.getName() + " at " + path);
        }
        return result;
    }

    private static String condition(Directive directive, String path) {
        if (!directive.getName().equals("defer")) {
            return AstPrinter.printAst(directive);
        }
        // each deferred fragment arrives on its own, so each is a condition of its own: a fragment
        // deferred in another one is not there when the outer one arrives
        SourceLocation location = directive.getSourceLocation();
        return "@defer at " + path + " " + (location == null ? "#" + System.identityHashCode(directive)
            : location.getSourceName() + ":" + location.getLine() + ":" + location.getColumn());
    }

    private static boolean isConditional(Directive directive) {
        return switch (directive.getName()) {
            case "include" -> !(directive.getArgument("if") != null
                && directive.getArgument("if").getValue() instanceof BooleanValue value && value.isValue());
            // a deferred fragment is not in the first snapshot of the response
            case "defer", "skip" -> !(directive.getArgument("if") != null
                && directive.getArgument("if").getValue() instanceof BooleanValue value && !value.isValue());
            default -> false;
        };
    }

    private boolean covers(GraphQLNamedType condition, GraphQLNamedType type) {
        if (condition.getName().equals(type.getName())) {
            return true;
        }
        return type instanceof GraphQLCompositeType && possibleObjects(type).stream().allMatch(object -> condition instanceof GraphQLObjectType
            ? condition.getName().equals(object.getName())
            : schema.isPossibleType(condition, object));
    }

    private List<GraphQLObjectType> possibleObjects(GraphQLNamedType type) {
        if (type instanceof GraphQLObjectType object) {
            return List.of(object);
        }
        if (type instanceof GraphQLInterfaceType anInterface) {
            return List.copyOf(schema.getImplementations(anInterface));
        }
        if (type instanceof GraphQLUnionType union) {
            return union.getTypes().stream().map(GraphQLObjectType.class::cast).toList();
        }
        return List.of();
    }

    private GraphQLFieldDefinition fieldDefinition(GraphQLNamedType parentType, String fieldName) {
        if (Introspection.TypeNameMetaFieldDef.getName().equals(fieldName)) {
            return GraphQLFieldDefinition.newFieldDefinition()
                .name(fieldName)
                .description("The name of the object type.")
                .type(GraphQLNonNull.nonNull(Scalars.GraphQLString))
                .build();
        }
        if (parentType == schema.getQueryType()) {
            if (Introspection.SchemaMetaFieldDef.getName().equals(fieldName)) {
                return Introspection.SchemaMetaFieldDef;
            }
            if (Introspection.TypeMetaFieldDef.getName().equals(fieldName)) {
                return Introspection.TypeMetaFieldDef;
            }
        }
        GraphQLFieldDefinition definition = parentType instanceof GraphQLFieldsContainer container
            ? container.getFieldDefinition(fieldName)
            : null;
        if (definition == null) {
            throw new IllegalStateException("Field " + fieldName + " not found in type " + parentType.getName());
        }
        return definition;
    }

    private RecordModel lowerInput(GraphQLInputObjectType input) {
        MutableRecord model = new MutableRecord(typeNames.get(input.getName()));
        model.oversizedAdvice = "the record of an input object has a component for each field it declares in the schema,"
            + " whatever the operations set, so " + input.getName() + " needs fewer fields in the schema";
        model.oneOf = input.isOneOf();
        model.javadoc = input.getDescription() == null ? "The {@code " + input.getName() + "} input." : input.getDescription();
        Set<String> used = new HashSet<>();
        for (GraphQLInputObjectField field : input.getFieldDefinitions()) {
            checkNoUpload(GraphQLTypeUtil.unwrapAll(field.getType()), "The input field " + input.getName() + "." + field.getName(),
                field.getDefinition());
            TypeRef typeRef = schemaTypeRef(field.getType(), null, input.getName(), field.getName(), false, false, true);
            model.components.add(new ComponentModel(
                componentName(field.getName(), used, Set.of()),
                field.getName(),
                typeRef,
                field.getDescription(),
                input.isOneOf() || field.hasSetDefaultValue() && !GraphQLTypeUtil.isNonNull(field.getType()),
                field.hasSetDefaultValue(),
                field.getDeprecationReason()));
        }
        checkConstructorSize(model, model.name);
        return model.freeze();
    }

    /**
     * @param type       the type of a variable or of a field of an input object, without its lists
     * @param what       the variable or field, for the message
     * @param definition its definition, if the schema has it
     */
    private void checkNoUpload(@Nullable GraphQLType type, String what, @Nullable Node<?> definition) {
        if (type instanceof GraphQLScalarType scalar && UPLOAD.equals(scalar.getName())) {
            uploads.add(Problem.of(definition == null ? null : definition.getSourceLocation(), null, what + " takes an Upload, but the"
                + " generated client does not support uploads: its records are the JSON of a request. Send the file in a multipart request"
                + " with an HTTP client"));
        }
    }

    private EnumModel lowerEnum(GraphQLEnumType enumType) {
        String description = enumType.getDescription() == null ? "The {@code " + enumType.getName() + "} enum." : enumType.getDescription();
        List<GraphQLEnumValueDefinition> values = enumType.getValues();
        Map<String, String> constants = escape(values.stream().map(GraphQLEnumValueDefinition::getName).toList(), SourceVersion::isKeyword);
        List<EnumValueModel> valueModels = new ArrayList<>(values.size());
        for (GraphQLEnumValueDefinition value : values) {
            valueModels.add(new EnumValueModel(constants.get(value.getName()), value.getName(), value.getDescription(),
                value.getDeprecationReason()));
        }
        return new EnumModel(typeNames.get(enumType.getName()), enumType.getName(), description, valueModels);
    }

    private void checkConstructorSize(MutableRecord model, String qualifiedName) {
        int slots = 0;
        for (ComponentModel component : model.components) {
            slots += component.type() instanceof TypeRef.Primitive p && ("long".equals(p.name()) || "double".equals(p.name())) ? 2 : 1;
        }
        if (slots > MAX_CONSTRUCTOR_SLOTS) {
            oversized.add(new Problem(null, 0, 0, "The record " + qualifiedName + " would need " + slots
                + " constructor parameter slots for its " + model.components.size() + " components, more than the "
                + MAX_CONSTRUCTOR_SLOTS + " the JVM allows (two for a long or a double): " + model.oversizedAdvice));
        }
        for (MutableRecord nested : model.nested) {
            checkConstructorSize(nested, qualifiedName + "." + nested.name);
        }
    }

    private TypeRef schemaTypeRef(GraphQLType type, @Nullable String nestedFqn,
                                  @Nullable String parentTypeName, @Nullable String fieldName,
                                  boolean nonNull, boolean inTypeArgument, boolean report) {
        if (type instanceof GraphQLNonNull nn) {
            return schemaTypeRef(nn.getWrappedType(), nestedFqn, parentTypeName, fieldName, true, inTypeArgument, report);
        }
        boolean nullable = !nonNull;
        if (type instanceof GraphQLList list) {
            return new TypeRef.ListRef(schemaTypeRef(list.getWrappedType(), nestedFqn, parentTypeName, fieldName, false, true, report), nullable);
        }
        if (type instanceof GraphQLScalarType scalar) {
            return scalarTypeRef(scalar.getName(), parentTypeName, fieldName, nullable, inTypeArgument, report);
        }
        if (type instanceof GraphQLEnumType enumType) {
            enums.add(enumType.getName());
            return new TypeRef.ClassRef(config.packageName() + "." + typeNames.get(enumType.getName()), true, false, nullable);
        }
        if (type instanceof GraphQLInputObjectType input) {
            inputs.add(input.getName());
            return new TypeRef.ClassRef(config.packageName() + "." + typeNames.get(input.getName()), true, false, nullable);
        }
        if (nestedFqn == null) {
            throw new IllegalStateException("No record generated for " + GraphQLTypeUtil.simplePrint(type));
        }
        return new TypeRef.ClassRef(nestedFqn, true, true, nullable);
    }

    private TypeRef variableTypeRef(Type<?> type) {
        return variableTypeRef(type, false, false);
    }

    private TypeRef variableTypeRef(Type<?> type, boolean nonNull, boolean inTypeArgument) {
        if (type instanceof NonNullType nn) {
            return variableTypeRef(nn.getType(), true, inTypeArgument);
        }
        boolean nullable = !nonNull;
        if (type instanceof ListType list) {
            return new TypeRef.ListRef(variableTypeRef(list.getType(), false, true), nullable);
        }
        GraphQLType schemaType = schema.getType(((TypeName) type).getName());
        return schemaTypeRef(schemaType, null, null, null, nonNull, inTypeArgument, true);
    }

    private void reportUnmapped(String scalar) {
        if (!config.failOnUnmappedScalars()) {
            warnings.add("The scalar " + scalar + " has no Java type mapping and is generated as Object");
        } else if (reportedUnmappedScalars.add(scalar)) {
            unmappedScalars.add(new Problem(null, 0, 0,
                "The scalar " + scalar + " has no Java type mapping. Configure it in scalars or add it to "
                    + ClientGeneratorConfig.SCALARS_RESOURCE));
        }
    }

    private TypeRef scalarTypeRef(String scalar, @Nullable String parentTypeName, @Nullable String fieldName,
                                  boolean nullable, boolean inTypeArgument, boolean report) {
        String javaType = (parentTypeName != null && fieldName != null)
            ? config.javaTypeOfFieldScalar(parentTypeName, fieldName, scalar, classpathScalars)
            : config.javaTypeOfScalar(scalar, classpathScalars);
        if (javaType == null) {
            if (report) {
                reportUnmapped(scalar);
            }
            return new TypeRef.ClassRef(OBJECT, false, false, nullable);
        }
        if (BOXES.containsKey(javaType)) {
            if (nullable || inTypeArgument) {
                return new TypeRef.ClassRef(BOXES.get(javaType), false, false, nullable);
            }
            return new TypeRef.Primitive(javaType);
        }
        return new TypeRef.ClassRef(qualify(javaType), false, false, nullable);
    }

    private String nestedName(String candidate, Deque<String> enclosing, Set<String> siblings) {
        String base = typeName(candidate);
        String name = base;
        int i = 2;
        while (reservedNames.contains(name) || enclosing.contains(name) || siblings.stream().anyMatch(name::equalsIgnoreCase)) {
            name = base + i++;
        }
        return name;
    }

    private static String componentName(String graphQLName, Set<String> used, Set<String> reserved) {
        String name = graphQLName;
        if (SourceVersion.isKeyword(name) || FORBIDDEN_COMPONENTS.contains(name) || reserved.contains(name)) {
            name = name + "_";
        }
        while (used.contains(name)) {
            name = name + "_";
        }
        used.add(name);
        return name;
    }

    private static String typeName(String name) {
        return isReservedTypeName(name) ? name + "_" : name;
    }

    private static Set<String> qualifiedNameRoots(String type) {
        Set<String> roots = new HashSet<>();
        Matcher matcher = QUALIFIED_NAME_ROOT.matcher(type);
        while (matcher.find()) {
            roots.add(matcher.group(1));
        }
        return roots;
    }

    private static boolean isReservedTypeName(String name) {
        return SourceVersion.isKeyword(name) || RESTRICTED_TYPE_NAMES.contains(name);
    }

    private static String capitalize(String name) {
        if (name.isEmpty()) {
            return name;
        }
        int start = 0;
        while (start < name.length() - 1 && name.charAt(start) == '_') {
            start++;
        }
        if (Character.isDigit(name.charAt(start))) {
            return "_" + name.substring(start);
        }
        return Character.toUpperCase(name.charAt(start)) + name.substring(start + 1);
    }

    /**
     * The result of a generation.
     *
     * @param files    the generated files
     * @param warnings the warnings, such as scalars without Java type mapping
     */
    public record Result(List<Path> files, List<String> warnings) {
    }

    /**
     * A selection set of a record, or of a fragment in one.
     *
     * @param type             the type that the selection set is on
     * @param selectionSet     the selection set
     * @param scope            the objects that it is for, as the mapping of the merged record sees them: of all types that the
     *                         field around the record is declared to return
     * @param objects          the object types that can get here, given the parents and fragments around the selection set
     * @param conditions       the conditions that its fields are in the merged record on
     * @param objectConditions the same without the types of the fragments of the record, which each of the objects matches
     */
    private record TypedSelectionSet(GraphQLNamedType type, SelectionSet selectionSet, Scope scope, Set<GraphQLObjectType> objects,
                                     Set<String> conditions, Set<String> objectConditions) {
    }

    /**
     * A field that an object type has, as one selection set selects it.
     *
     * @param selected   the selection
     * @param conditions the conditions that it is in the object on
     */
    private record ObjectField(SelectedField selected, Set<String> conditions) {
    }

    /**
     * The objects that a selection set is for.
     *
     * @param objects  the names of the object types
     * @param ofObject whether it is within a selection on an object type
     * @param depth    how many type conditions are around it that differ from the type around them
     */
    private record Scope(Set<String> objects, boolean ofObject, int depth) {
    }

    /**
     * A field that a selection set selects.
     *
     * @param field    the field of the type of the selection set
     * @param scope    what the selection set is for
     * @param location where the operation selects it
     */
    private record SelectedField(FieldCoordinates field, Scope scope, @Nullable SourceLocation location) {
    }

    private static final class FieldGroup {
        private final String key;
        private final GraphQLType type;
        private final @Nullable String description;
        private final @Nullable String deprecationReason;
        private final List<SelectedField> fields = new ArrayList<>();
        // for each object type that can be there, the fields that it has
        private final Map<GraphQLObjectType, List<ObjectField>> byObject = new LinkedHashMap<>();
        // sets, since fragments that are spread more than once select the same again
        private final Set<TypedSelectionSet> selectionSets = new LinkedHashSet<>();
        private final Set<Set<String>> occurrences = new HashSet<>();
        private boolean conditional;
        private @Nullable FieldCoordinates mapped;

        private FieldGroup(String key, GraphQLType type, @Nullable String description, @Nullable String deprecationReason) {
            this.key = key;
            this.type = type;
            this.description = description;
            this.deprecationReason = deprecationReason;
        }
    }

    private static final class MutableRecord {
        private final String name;
        private String javadoc = "";
        private final List<ComponentModel> components = new ArrayList<>();
        private final List<ConstantModel> constants = new ArrayList<>();
        private final List<MutableRecord> nested = new ArrayList<>();
        private final List<PossibleTypeModel> possibleTypes = new ArrayList<>();
        private boolean oneOf;
        private String oversizedAdvice = "select fewer fields in this selection set";

        private MutableRecord(String name) {
            this.name = name;
        }

        private RecordModel freeze() {
            return new RecordModel(
                name,
                javadoc,
                components,
                constants,
                nested.stream().map(MutableRecord::freeze).toList(),
                oneOf,
                possibleTypes
            );
        }
    }
}
