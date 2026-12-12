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
import graphql.language.Document;
import graphql.language.OperationDefinition;
import graphql.language.SourceLocation;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import graphql.schema.GraphQLSchema;
import graphql.validation.ValidationError;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Compiles the methods of {@code @GraphQLClient} interfaces: reads the document of each method,
 * validates it against the schema of the service, checks the parameters of the method against the
 * variables of the operation and its return type against the fields the operation selects, and
 * records what the client needs at runtime in the method's {@code @PreparedOperation}, so that
 * nothing is parsed when the application runs. Every mismatch fails the build, reported on the
 * method.
 *
 * <p>The schema and the documents are in the directory of the GraphQL client files,
 * {@code src/main/resources/graphql-client}, or the directory that the
 * {@value #CLIENT_DIR_OPTION} option or system property names, absolute or relative to the
 * project directory.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class GraphQLClientVisitor implements TypeElementVisitor<Object, Object> {

    /**
     * The option, or system property, that sets the directory of the GraphQL client files: the
     * schemas and documents. Default {@code src/main/resources/graphql-client}.
     */
    public static final String CLIENT_DIR_OPTION = "micronaut.graphql.client.dir";

    static final String GRAPHQL_CLIENT = "io.micronaut.graphql.client.annotation.GraphQLClient";
    static final String GRAPHQL_OPERATION = "io.micronaut.graphql.client.annotation.GraphQLOperation";
    static final String GRAPHQL_VARIABLE = "io.micronaut.graphql.client.annotation.GraphQLVariable";
    static final String GRAPHQL_PATH = "io.micronaut.graphql.client.annotation.GraphQLPath";
    static final String GRAPHQL_RESPONSE = "io.micronaut.graphql.client.GraphQLResponse";
    static final String PREPARED_OPERATION = "io.micronaut.graphql.client.interceptor.PreparedOperation";

    private @Nullable ClientFiles files;

    @Override
    public String getClassType() {
        return GRAPHQL_CLIENT;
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
        if (files == null) {
            files = new ClientFiles(context);
        }
        Schema schema = schema(element, context);
        if (schema == null) {
            return;
        }
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS.onlyAbstract().onlyInstance())) {
            compile(method, schema.schema(), context);
        }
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
        Path path = directory.resolve(schemaFile);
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
                + CLIENT_DIR_OPTION + " processor option, or system property, to the directory", element);
        }
        return directory;
    }

    private void compile(MethodElement method, @Nullable GraphQLSchema schema, VisitorContext context) {
        AnnotationValue<Annotation> operationAnnotation = method.getAnnotation(GRAPHQL_OPERATION);
        if (operationAnnotation == null) {
            context.fail("A method of a @GraphQLClient runs a GraphQL operation, which @GraphQLOperation gives: "
                + "@GraphQLOperation(\"{ books { title } }\"), or @GraphQLOperation(documentName = \"books\")", method);
            return;
        }
        String inline = operationAnnotation.stringValue().orElse("");
        String documentName = operationAnnotation.stringValue("documentName").orElse("");
        String document;
        if (!inline.isBlank() && !documentName.isBlank()) {
            context.fail("@GraphQLOperation gives a document, or the name of a document file, not both", method);
            return;
        } else if (!documentName.isBlank()) {
            Path directory = directory(method, context);
            if (directory == null) {
                return;
            }
            Path file = ClientFiles.document(directory, documentName.strip());
            if (file == null) {
                context.fail("The GraphQL document " + documentName + " does not exist: there is no " + documentName + ".graphql or "
                    + documentName + ".gql in " + directory, method);
                return;
            }
            document = ClientFiles.read(file);
        } else if (!inline.isBlank()) {
            document = inline;
        } else {
            context.fail("@GraphQLOperation needs a document, or the name of a document file", method);
            return;
        }
        Document parsed;
        try {
            parsed = Parser.parse(document);
        } catch (InvalidSyntaxException e) {
            context.fail("The GraphQL document of " + describe(method) + " is not valid: " + e.getMessage(), method);
            return;
        }
        String operationName = operationAnnotation.stringValue("operationName").filter(s -> !s.isBlank()).map(String::strip)
            .orElse(null);
        List<OperationDefinition> operations = parsed.getDefinitionsOfType(OperationDefinition.class);
        OperationDefinition operation = operation(operations, operationName, method, context);
        if (operation == null) {
            return;
        }
        if (schema != null) {
            List<ValidationError> errors = ParseAndValidate.validate(schema, parsed, Locale.ENGLISH);
            if (!errors.isEmpty()) {
                context.fail("The GraphQL document of " + describe(method) + " is not valid against the schema of the service: "
                    + errors.stream().map(GraphQLClientVisitor::message).collect(Collectors.joining("; ")), method);
                return;
            }
        }
        ClientOperationChecker checker = new ClientOperationChecker(context, schema, parsed, operation, method);
        ClientOperationChecker.Result result = checker.check();
        if (result == null) {
            return;
        }
        // a document of several operations names the one to run
        String sentName = operations.size() > 1 ? operation.getName() : null;
        method.annotate(PREPARED_OPERATION, builder -> {
            builder.member("document", document);
            if (sentName != null) {
                builder.member("operationName", sentName);
            }
            builder.member("type", operation.getOperation().name().toLowerCase(Locale.ROOT));
            builder.member("variables", result.variables());
            builder.member("defaulted", result.defaulted());
            builder.member("path", result.path());
            builder.member("elements", result.elements());
        });
    }

    private static @Nullable OperationDefinition operation(List<OperationDefinition> operations, @Nullable String name,
                                                           MethodElement method, VisitorContext context) {
        if (operations.isEmpty()) {
            context.fail("The GraphQL document of " + describe(method) + " has no operation", method);
            return null;
        }
        if (name != null) {
            for (OperationDefinition operation : operations) {
                if (name.equals(operation.getName())) {
                    return operation;
                }
            }
            context.fail("The GraphQL document of " + describe(method) + " has no operation " + name + ". Its operations are "
                + names(operations), method);
            return null;
        }
        if (operations.size() > 1) {
            context.fail("The GraphQL document of " + describe(method) + " has several operations, " + names(operations)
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
        String text = error.getDescription() == null ? error.getMessage() : error.getDescription();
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
