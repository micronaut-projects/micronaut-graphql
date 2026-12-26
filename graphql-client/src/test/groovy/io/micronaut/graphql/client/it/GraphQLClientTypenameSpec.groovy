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
package io.micronaut.graphql.client.it

import graphql.ExecutionInput
import graphql.GraphQL
import graphql.schema.TypeResolver
import graphql.schema.idl.RuntimeWiring
import graphql.schema.idl.SchemaGenerator
import graphql.schema.idl.SchemaParser
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.client.annotation.GraphQLOperation
import io.micronaut.graphql.client.interceptor.PreparedOperation
import io.micronaut.inject.ExecutableMethod
import io.micronaut.json.JsonMapper
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Unroll

/**
 * The client reads each response to a document that {@code __typename} is added to.
 */
class GraphQLClientTypenameSpec extends Specification {

    private static final List<String> TYPES = ["Book", "Film"]

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    @Shared
    GraphQL graphQL = service()

    @Unroll
    void "a response to the document as written cannot be read, and each to the sent one can: #method.name"() {
        when:
        String written = method.stringValue(GraphQLOperation).get()
        String sent = method.stringValue(PreparedOperation, "document").get()

        then:
        sent != written
        TYPES.any { !isRead(method, written, it) }
        TYPES.every { isRead(method, sent, it) }

        where:
        method << context.getBeanDefinition(TypenameClient).executableMethods
    }

    void "every operation of the client is checked"() {
        expect:
        context.getBeanDefinition(TypenameClient).executableMethods.size() == TypenameClient.declaredMethods.length
    }

    void "a strict class that is final, or without @JsonTypeInfo, is read only without the type name: #type.simpleName"() {
        given:
        JsonMapper mapper = context.getBean(JsonMapper)

        expect:
        type.isInstance(mapper.readValue(json, type))

        when:
        mapper.readValue(json.replace('"id"', '"__typename":"Book","id"'), type)

        then:
        thrown(IOException)

        where:
        type                          | json
        TypenameClient.StrictBook     | '{"id":"1"}'
        TypenameClient.StrictShelf    | '{"item":{"id":"1"}}'
        TypenameClient.StrictMap      | '{"items":{"a":{"id":"1"}}}'
        TypenameClient.StrictPlainMap | '{"items":{"a":{"id":"1"}}}'
    }

    /**
     * @return whether the client reads the response in which each field gives an object of a type
     */
    private boolean isRead(ExecutableMethod<?, ?> method, String document, String type) {
        def object = [is: type, id: "1", title: "Excession", kind: "paper", near: [is: "Book", id: "2"]]
        def result = graphQL.execute(ExecutionInput.newExecutionInput(document)
            .variables(named: false)
            .root([node: object, thing: object, things: [object], shelf: [item: object]]))
        assert result.errors.empty
        def value = method.stringValues(PreparedOperation, "path").inject(result.data) { data, key -> data[key] }
        JsonMapper mapper = context.getBean(JsonMapper)
        try {
            return mapper.readValue(mapper.writeValueAsString(value), method.returnType.asArgument()) != null
        } catch (IOException ignored) {
            return false
        }
    }

    private static GraphQL service() {
        TypeResolver resolver = { env -> env.schema.getObjectType(env.object.is) }
        def wiring = RuntimeWiring.newRuntimeWiring()
            .type("Node") { it.typeResolver(resolver) }
            .type("Thing") { it.typeResolver(resolver) }
            .build()
        def types = new SchemaParser().parse(GraphQLClientTypenameSpec.getResourceAsStream("/graphql-client/typename.graphqls"))
        GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(types, wiring)).build()
    }
}
