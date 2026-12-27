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

import graphql.ParseAndValidate;
import graphql.language.Directive;
import graphql.language.DirectivesContainer;
import graphql.language.Document;
import graphql.language.OperationDefinition;
import graphql.language.Selection;
import graphql.language.SelectionSet;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.SourceLocation;
import graphql.schema.GraphQLSchema;
import graphql.validation.ValidationError;
import io.micronaut.core.annotation.AnnotationClassValue;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Compiles the methods of {@code @GraphQLClient} interfaces: reads the document of each method,
 * validates it against the schema of the service, checks the parameters of the method against the
 * variables of the operation and its return type against the fields the operation selects, adds
 * {@code __typename} where the return type reads it, and records what the client needs at runtime
 * in the method's {@code @PreparedOperation}, so that nothing is parsed when the application runs.
 * Every mismatch fails the build, reported on the method.
 *
 * <p>The schema and the documents are in the directory of the GraphQL client files,
 * {@code src/main/resources/graphql-client}, or the directory that the
 * {@value #CLIENT_DIR_OPTION} annotation processor option names, absolute or relative to the
 * project directory. Groovy, which has no processor options, reads it from the system property
 * of the compiler's JVM.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class GraphQLClientVisitor implements TypeElementVisitor<Object, Object> {

    /**
     * The annotation processor option that sets the directory of the GraphQL client files: the
     * schemas and documents. Default {@code src/main/resources/graphql-client}. Javac and KSP
     * read only the options passed to them; Groovy, which has none, reads the system property.
     */
    public static final String CLIENT_DIR_OPTION = "micronaut.graphql.client.dir";

    static final String GRAPHQL_CLIENT = "io.micronaut.graphql.client.annotation.GraphQLClient";
    static final String GRAPHQL_OPERATION = "io.micronaut.graphql.client.annotation.GraphQLOperation";
    static final String GRAPHQL_VARIABLE = "io.micronaut.graphql.client.annotation.GraphQLVariable";
    static final String GRAPHQL_PATH = "io.micronaut.graphql.client.annotation.GraphQLPath";
    static final String GRAPHQL_RESPONSE = "io.micronaut.graphql.client.GraphQLResponse";
    static final String PREPARED_OPERATION = "io.micronaut.graphql.client.interceptor.PreparedOperation";
    static final String HTTP_CLIENT = "io.micronaut.http.client.annotation.Client";
    static final String HTTP_HEADER = "io.micronaut.http.annotation.Header";
    static final String HTTP_HEADERS = "io.micronaut.http.annotation.Headers";
    static final String SERDE_IMPORT = "io.micronaut.serde.annotation.SerdeImport";
    static final String SERDE_IMPORT_REPEATED = "io.micronaut.serde.annotation.SerdeImport$Repeated";
    private static final String VALUE = "value";
    private static final String CONFIGURATION = "configuration";

    private final SerdeImports serdeImports = new SerdeImports();
    private @Nullable ClientFiles files;

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(GRAPHQL_CLIENT, SERDE_IMPORT, SERDE_IMPORT_REPEATED);
    }

    @Override
    public VisitorKind getVisitorKind() {
        // aggregating, as the visitor of the resolvers, so that both run with the same context: the schema files that
        // it reads are not tied to an element, and the project directory is found once
        return VisitorKind.AGGREGATING;
    }

    @Override
    public Set<String> getSupportedOptions() {
        return Set.of(CLIENT_DIR_OPTION);
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        collectSerdeImports(element);
        if (!element.hasStereotype(GRAPHQL_CLIENT)) {
            return;
        }
        if (!element.isInterface() && !element.isAbstract()) {
            context.fail("A @GraphQLClient must be an interface, whose methods Micronaut implements", element);
            return;
        }
        String id = element.stringValue(GRAPHQL_CLIENT).filter(s -> !s.isBlank())
            .or(() -> element.stringValue(GRAPHQL_CLIENT, "id").filter(s -> !s.isBlank()))
            .orElse(null);
        if (id == null) {
            context.fail("A @GraphQLClient needs the URL of the service, or its service id: @GraphQLClient(\"https://example.com\")",
                element);
            return;
        }
        AnnotationValue<Annotation> client = element.getAnnotation(GRAPHQL_CLIENT);
        if (!bindHttpClient(element, client, context)) {
            return;
        }
        if (files == null) {
            files = new ClientFiles(context);
        }
        Schema schema = schema(element, context);
        if (schema == null) {
            return;
        }
        List<String> classHeaders = collectHeaders(element);
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyAbstract().onlyInstance())) {
            if (bindHttpClient(method, client, context)) {
                compile(method, schema.schema(), classHeaders, context);
            }
        }
    }

    /**
     * Gives a {@code @Client} that an interface or a method has beside {@code @GraphQLClient} the
     * id of the latter, which it would hide otherwise, so that its other members, such as
     * {@code path} and {@code plaintextMode}, configure the HTTP client of the service. The
     * {@code configuration} of {@code @GraphQLClient}, which it would hide too, is copied to it.
     *
     * @return false if it names another service or configuration class, which fails the build
     */
    private static boolean bindHttpClient(io.micronaut.inject.ast.Element element, AnnotationValue<Annotation> graphQLClient,
                                          VisitorContext context) {
        AnnotationValue<Annotation> httpClient = httpClient(element);
        if (httpClient == null) {
            return true;
        }
        String idMember = idMember(graphQLClient);
        String httpIdMember = idMember(httpClient);
        Map<CharSequence, Object> copied = new LinkedHashMap<>();
        if (httpIdMember == null) {
            Object id = graphQLClient.getValues().get(idMember);
            copied.put(VALUE, id);
            copied.put("id", id);
        } else {
            String id = graphQLClient.stringValue(idMember).orElseThrow();
            String httpId = httpClient.stringValue(httpIdMember).orElseThrow();
            if (!id.equals(httpId)) {
                context.fail("@GraphQLClient sends the operations to " + id + ", but the @Client beside it names " + httpId
                    + ". Leave the id out of @Client: its other members apply to the HTTP client of @GraphQLClient", element);
                return false;
            }
        }
        String configuration = graphQLClient.stringValue(CONFIGURATION).orElse(null);
        if (configuration != null) {
            String httpConfiguration = httpClient.stringValue(CONFIGURATION).orElse(null);
            if (httpConfiguration == null) {
                copied.put(CONFIGURATION, graphQLClient.getValues().get(CONFIGURATION));
            } else if (!configuration.equals(httpConfiguration)) {
                context.fail("@GraphQLClient configures the HTTP client with " + configuration
                    + ", but the @Client beside it with " + httpConfiguration + ". Give configuration in one of the two", element);
                return false;
            }
        }
        if (!copied.isEmpty()) {
            element.annotate(AnnotationValue.builder(httpClient).members(copied).build());
        }
        return true;
    }

    /**
     * Gives the {@code @Client} of an interface or a method, with only the members that were given.
     *
     * <p>The development runtime has Groovy compile against loaded classes. Groovy then reads the
     * {@code @Client} of {@code @GraphQLClient} as if it gave every member its default: a blank
     * {@code value} would hide the id, and the default {@code configuration} and HTTP version the
     * configuration of the service. The blank {@code value} beside an id tells that from what an
     * application writes.</p>
     *
     * @return the annotation, or null if there is none
     */
    private static @Nullable AnnotationValue<Annotation> httpClient(io.micronaut.inject.ast.Element element) {
        AnnotationValue<Annotation> httpClient = element.getAnnotation(HTTP_CLIENT);
        if (httpClient == null || !"id".equals(idMember(httpClient)) || !httpClient.contains(VALUE)) {
            return httpClient;
        }
        Map<CharSequence, Object> defaults = Objects.requireNonNullElse(httpClient.getDefaultValues(), Map.of());
        Map<CharSequence, Object> given = new LinkedHashMap<>();
        httpClient.getValues().forEach((member, value) -> {
            if (!"".equals(value) && !Objects.deepEquals(byName(value), byName(defaults.get(member)))) {
                given.put(member, value);
            }
        });
        given.put(VALUE, given.get("id"));
        element.removeAnnotation(HTTP_CLIENT);
        element.annotate(AnnotationValue.builder(HTTP_CLIENT).members(given).build());
        return element.getAnnotation(HTTP_CLIENT);
    }

    /**
     * @return the name of a class or an enum constant, which a member has as itself or by its name, or any other value
     */
    private static @Nullable Object byName(@Nullable Object value) {
        return switch (value) {
            case Class<?> type -> type.getName();
            case AnnotationClassValue<?> type -> type.getName();
            case Enum<?> constant -> constant.name();
            case null, default -> value;
        };
    }

    /**
     * @return the member that gives the id of a client, or null if none does
     */
    private static @Nullable String idMember(AnnotationValue<Annotation> client) {
        for (String member : List.of(VALUE, "id")) {
            if (client.stringValue(member).filter(id -> !id.isBlank()).isPresent()) {
                return member;
            }
        }
        return null;
    }

    private void collectSerdeImports(ClassElement element) {
        for (AnnotationValue<Annotation> av : element.getAnnotationMetadata().getAnnotationValuesByName(SERDE_IMPORT)) {
            av.get(VALUE, AnnotationClassValue.class).ifPresent(cls -> serdeImports.add(cls.getName()));
        }
    }

    @Override
    public void finish(VisitorContext context) {
        // the clients are checked against the imports of every class, whatever the order of the classes
        serdeImports.check(context);
    }

    private static List<String> collectHeaders(io.micronaut.inject.ast.Element element) {
        List<String> headers = new ArrayList<>();
        for (AnnotationValue<Annotation> av : element.getAnnotationMetadata().getAnnotationValuesByName(HTTP_HEADER)) {
            String name = av.stringValue("name").filter(s -> !s.isBlank()).orElse(null);
            String value = av.stringValue(VALUE).filter(s -> !s.isEmpty()).orElse(null);
            if (name != null && value != null) {
                headers.add(name + '\0' + value);
            }
        }
        return headers;
    }

    /**
     * @return the schema of the client, a schema of null to compile without one, or null if it
     * cannot be read
     */
    private @Nullable Schema schema(ClassElement client, VisitorContext context) {
        String schemaFile = client.stringValue(GRAPHQL_CLIENT, "schema").orElse("schema.graphqls").strip();
        if (schemaFile.isEmpty()) {
            return new Schema(null);
        }
        Path directory = directory(client, context);
        if (directory == null) {
            return null;
        }
        Path root = directory.toAbsolutePath().normalize();
        Path projectDir = context.getProjectDir().map(p -> p.toAbsolutePath().normalize()).orElse(null);
        Path boundary = projectDir != null && root.startsWith(projectDir) ? projectDir : root;
        Path path = root.resolve(schemaFile).normalize();
        if (!path.startsWith(boundary)) {
            context.fail("The GraphQL client schema path escapes " + boundary + ": " + schemaFile, client);
            return null;
        }
        ClientFiles.Schema schema = files.schema(path);
        if (schema.schema() != null) {
            return new Schema(schema.schema());
        }
        if (schema.problem() != null) {
            context.fail(schema.problem(), client);
        } else {
            context.fail("The GraphQL client " + client.getSimpleName() + " is validated against the schema of its service, "
                + path + ", which does not exist. Add the schema there, name another file of " + directory
                + " with @GraphQLClient(schema = ...), or set @GraphQLClient(schema = \"\") to validate the documents without a"
                + " schema", client);
        }
        return null;
    }

    private @Nullable Path directory(io.micronaut.inject.ast.Element element, VisitorContext context) {
        Path directory = files.directory();
        if (directory == null) {
            context.fail("The directory of the GraphQL client files is unknown, as the compiler gives no project directory. Set the "
                + CLIENT_DIR_OPTION + " annotation processor option to the directory", element);
        }
        return directory;
    }

    private void compile(MethodElement method, @Nullable GraphQLSchema schema, List<String> classHeaders, VisitorContext context) {
        AnnotationValue<Annotation> operationAnnotation = method.getAnnotation(GRAPHQL_OPERATION);
        if (operationAnnotation == null) {
            context.fail("A method of a @GraphQLClient runs a GraphQL operation, which @GraphQLOperation gives: "
                + "@GraphQLOperation(\"{ books { title } }\"), or @GraphQLOperation(documentName = \"books\")", method);
            return;
        }
        String document = document(method, operationAnnotation, context);
        Document parsed = document == null ? null : parse(method, document, context);
        if (parsed == null) {
            return;
        }
        String operationName = operationAnnotation.stringValue("operationName").filter(s -> !s.isBlank()).map(String::strip)
            .orElse(null);
        List<OperationDefinition> operations = parsed.getDefinitionsOfType(OperationDefinition.class);
        OperationDefinition operation = operation(operations, operationName, method, context);
        if (operation == null || schema != null && !isValid(method, parsed, schema, context)) {
            return;
        }
        boolean useGet = operationAnnotation.booleanValue("useGet").orElse(false);
        if (useGet && operation.getOperation() != OperationDefinition.Operation.QUERY) {
            context.fail("@GraphQLOperation(useGet = true) is only supported for query operations, not "
                + operation.getOperation().name().toLowerCase(Locale.ROOT), method);
            return;
        }
        ClientOperationChecker checker = new ClientOperationChecker(context, schema, document, parsed, operation, method, serdeImports);
        ClientOperationChecker.Result result = checker.check();
        if (result == null) {
            return;
        }
        String changedText = result.changedText();
        if (changedText != null && !isValidWithTypenames(method, changedText, operations.indexOf(operation), schema, context)) {
            return;
        }
        annotate(method, document, parsed, operation, result, useGet, mergeHeaders(classHeaders, collectHeaders(method)));
    }

    /**
     * Gives the method what the client needs to run the operation.
     *
     * @param document the document as written, which is not the one that is sent if the result has a changed one
     */
    private static void annotate(MethodElement method, String document, Document parsed, OperationDefinition operation,
                                 ClientOperationChecker.Result result, boolean useGet, List<String> allHeaders) {
        String sent = result.changedText() == null ? document : result.changedText();
        // a document of several operations names the one to run
        String sentName = parsed.getDefinitionsOfType(OperationDefinition.class).size() > 1 ? operation.getName() : null;
        String sha256 = sha256(sent);
        boolean defer = hasIncrementalDirective(parsed, operation, List.of());
        boolean streamsElements = defer && result.elements() && !hasIncrementalDirective(parsed, operation, result.path());
        method.annotate(PREPARED_OPERATION, builder -> {
            builder.member("document", sent);
            if (sentName != null) {
                builder.member("operationName", sentName);
            }
            builder.member("type", operation.getOperation().name().toLowerCase(Locale.ROOT));
            builder.member("variables", result.variables().toArray(String[]::new));
            builder.member("defaulted", result.defaulted().toArray(String[]::new));
            builder.member("path", result.path().toArray(String[]::new));
            builder.member("elements", result.elements());
            builder.member("sha256", sha256);
            if (result.changedText() != null) {
                builder.member("sourceSha256", sha256(document));
            }
            builder.member("useGet", useGet);
            builder.member("defer", defer);
            builder.member("streamsElements", streamsElements);
            if (!allHeaders.isEmpty()) {
                builder.member("headers", allHeaders.toArray(String[]::new));
            }
            builder.member("headerParameters", result.headerParameters().toArray(String[]::new));
        });
    }

    /**
     * @param text  the document with {@code __typename} added
     * @param index the index of the operation, as the operations keep their order
     */
    private boolean isValidWithTypenames(MethodElement method, String text, int index, GraphQLSchema schema, VisitorContext context) {
        Document document = parseWithTypenames(method, text, schema, context);
        return document != null && new ClientOperationChecker(context, schema, text, document,
            document.getDefinitionsOfType(OperationDefinition.class).get(index), method, serdeImports).checkChanged();
    }

    /**
     * @param text the document with {@code __typename} added
     * @return the document, or null if it is too large or another field has that key
     */
    private static @Nullable Document parseWithTypenames(MethodElement method, String text, GraphQLSchema schema, VisitorContext context) {
        Document document;
        try {
            document = ClientDocuments.parse(text);
        } catch (IllegalArgumentException e) {
            context.fail(ClientTypenames.tooLarge(describe(method)) + ": " + e.getMessage(), method);
            return null;
        }
        List<ValidationError> errors = ParseAndValidate.validate(schema, document, Locale.ENGLISH);
        if (!errors.isEmpty()) {
            context.fail(documentOf(method) + " gives the key __typename, by which the client tells the class of a value, to another field."
                + " Choose another alias: " + errors.stream().map(GraphQLClientVisitor::message).collect(Collectors.joining("; ")), method);
            return null;
        }
        // a server that accepts only known documents needs this text
        context.info(describe(method) + " sends its document with __typename added:\n" + text, method);
        return document;
    }

    /**
     * @return the text of the document that an operation gives or names, or null if it has none
     */
    private @Nullable String document(MethodElement method, AnnotationValue<Annotation> operation, VisitorContext context) {
        String inline = operation.stringValue().orElse("");
        String documentName = operation.stringValue("documentName").orElse("");
        if (!inline.isBlank() && !documentName.isBlank()) {
            context.fail("@GraphQLOperation gives a document, or the name of a document file, not both", method);
            return null;
        }
        if (!inline.isBlank()) {
            return inline;
        }
        if (documentName.isBlank()) {
            context.fail("@GraphQLOperation needs a document, or the name of a document file", method);
            return null;
        }
        Path directory = directory(method, context);
        if (directory == null) {
            return null;
        }
        Path file;
        try {
            file = ClientFiles.document(directory, documentName.strip(), context.getProjectDir().orElse(null));
        } catch (IllegalArgumentException e) {
            context.fail(e.getMessage(), method);
            return null;
        }
        if (file == null) {
            context.fail("The GraphQL document " + documentName + " does not exist: there is no " + documentName + ".graphql or "
                + documentName + ".gql in " + directory, method);
            return null;
        }
        return ClientFiles.read(file);
    }

    private static @Nullable Document parse(MethodElement method, String document, VisitorContext context) {
        try {
            return ClientDocuments.parse(document);
        } catch (IllegalArgumentException e) {
            context.fail(documentOf(method) + " is not valid: " + e.getMessage(), method);
            return null;
        }
    }

    private static boolean isValid(MethodElement method, Document document, GraphQLSchema schema, VisitorContext context) {
        List<ValidationError> errors = ParseAndValidate.validate(schema, document, Locale.ENGLISH);
        if (!errors.isEmpty()) {
            context.fail(documentOf(method) + " is not valid against the schema of the service: "
                + errors.stream().map(GraphQLClientVisitor::message).collect(Collectors.joining("; ")), method);
        }
        return errors.isEmpty();
    }

    /**
     * @return the headers of a method, and those of its class that it does not give itself
     */
    private static List<String> mergeHeaders(List<String> classHeaders, List<String> methodHeaders) {
        Map<String, String> merged = new LinkedHashMap<>();
        for (List<String> headers : List.of(classHeaders, methodHeaders)) {
            for (String header : headers) {
                merged.put(header.substring(0, header.indexOf('\0')), header);
            }
        }
        return List.copyOf(merged.values());
    }

    private static String sha256(String document) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(document.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * @param streamed the response keys to a list whose own {@code @stream} is left out, or none
     * @return whether the operation, or a fragment that it spreads, directly or through another,
     * asks for incremental delivery: another operation of the document does not
     */
    private static boolean hasIncrementalDirective(Document document, OperationDefinition operation, List<String> streamed) {
        Map<String, FragmentDefinition> fragments = new HashMap<>();
        for (FragmentDefinition fragment : document.getDefinitionsOfType(FragmentDefinition.class)) {
            fragments.putIfAbsent(fragment.getName(), fragment);
        }
        return hasIncrementalSelection(operation.getSelectionSet(), fragments, new HashSet<>(), streamed);
    }

    private static boolean hasIncrementalSelection(@Nullable SelectionSet selectionSet, Map<String, FragmentDefinition> fragments,
                                                   Set<String> spread, List<String> streamed) {
        if (selectionSet == null) {
            return false;
        }
        for (Selection<?> selection : selectionSet.getSelections()) {
            boolean onPath = selection instanceof Field field && !streamed.isEmpty() && streamed.get(0).equals(field.getResultKey());
            List<String> below = onPath ? streamed.subList(1, streamed.size()) : List.of();
            if (isIncremental(selection, onPath && below.isEmpty())) {
                return true;
            }
            boolean nested = switch (selection) {
                case Field field -> hasIncrementalSelection(field.getSelectionSet(), fragments, spread, below);
                case InlineFragment inline -> hasIncrementalSelection(inline.getSelectionSet(), fragments, spread, streamed);
                case FragmentSpread fragmentSpread when spread.add(fragmentSpread.getName() + streamed) -> {
                    FragmentDefinition fragment = fragments.get(fragmentSpread.getName());
                    yield fragment != null && hasIncrementalSelection(fragment.getSelectionSet(), fragments, spread, streamed);
                }
                default -> false;
            };
            if (nested) {
                return true;
            }
        }
        return false;
    }

    private static boolean isIncremental(Selection<?> selection, boolean streamed) {
        return selection instanceof DirectivesContainer<?> container && container.getDirectives().stream()
            .map(Directive::getName)
            .anyMatch(name -> "defer".equals(name) || "stream".equals(name) && !streamed);
    }

    private static @Nullable OperationDefinition operation(List<OperationDefinition> operations, @Nullable String name,
                                                           MethodElement method, VisitorContext context) {
        if (operations.isEmpty()) {
            context.fail(documentOf(method) + " has no operation", method);
            return null;
        }
        if (name != null) {
            for (OperationDefinition operation : operations) {
                if (name.equals(operation.getName())) {
                    return operation;
                }
            }
            context.fail(documentOf(method) + " has no operation " + name + ". Its operations are "
                + names(operations), method);
            return null;
        }
        if (operations.size() > 1) {
            context.fail(documentOf(method) + " has several operations, " + names(operations)
                + ". Name the one to run with @GraphQLOperation(operationName = ...)", method);
            return null;
        }
        return operations.get(0);
    }

    private static String names(List<OperationDefinition> operations) {
        List<String> names = new ArrayList<>();
        for (OperationDefinition operation : operations) {
            names.add(operation.getName() == null ? "(anonymous)" : operation.getName());
        }
        return String.join(", ", names);
    }

    private static String message(ValidationError error) {
        String text = error.getMessage();
        // "Validation error (FieldUndefined@[books/titel]) : Field 'titel' in type 'Book' is undefined"
        int separator = text.indexOf(") : ");
        if (text.startsWith("Validation error") && separator > 0) {
            text = text.substring(separator + 4);
        }
        StringBuilder message = new StringBuilder(text);
        List<String> path = error.getQueryPath();
        List<SourceLocation> locations = error.getLocations();
        if (locations != null && !locations.isEmpty()) {
            SourceLocation location = locations.get(0);
            message.append(" (").append(path == null || path.isEmpty() ? "" : "at " + String.join("/", path) + ", ")
                .append("line ").append(location.getLine()).append(", column ").append(location.getColumn()).append(')');
        }
        return message.toString();
    }

    private static String documentOf(MethodElement method) {
        return "The GraphQL document of " + describe(method);
    }

    static String describe(MethodElement method) {
        return method.getOwningType().getSimpleName() + "." + method.getName();
    }

    /**
     * The schema of a client.
     *
     * @param schema the schema, or null to compile without one
     */
    private record Schema(@Nullable GraphQLSchema schema) {
    }
}
