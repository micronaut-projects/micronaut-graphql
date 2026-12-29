package io.micronaut.configuration.graphql

import graphql.ExecutionInput
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import io.micronaut.core.async.publisher.Publishers
import io.micronaut.http.HttpRequest
import io.micronaut.http.MutableHttpResponse
import jakarta.inject.Singleton
import org.reactivestreams.Publisher

/**
 * Replaces the query of a request by a stored document, as a persisted query customizer does.
 */
@Singleton
@Replaces(SetRequestResponseInputCustomizer)
@Requires(property = "spec.name", value = "GraphQLControllerSpec")
@Requires(property = "spec.persisted-queries", value = "true")
class PersistedQueryInputCustomizer implements GraphQLExecutionInputCustomizer {

    static final Map<String, Map<String, String>> PERSISTED = [
            "{ persistedQuery }"             : [query: "query persisted { foo }", operationName: "persisted"],
            "{ persistedMutation }"          : [query: "mutation persisted { foo }", operationName: "persisted"],
            "{ persistedSubscription }"      : [query: "subscription { foo }", operationName: null],
            "{ persistedInvalid }"           : [query: "{ foo", operationName: null],
    ]

    @Override
    Publisher<ExecutionInput> customize(ExecutionInput executionInput, HttpRequest httpRequest,
                                        MutableHttpResponse<String> httpResponse) {
        Map<String, String> persisted = PERSISTED[executionInput.query]
        if (persisted != null) {
            return Publishers.just(executionInput.transform {
                it.query(persisted.query).operationName(persisted.operationName)
            })
        }
        if (executionInput.operationName == "read") {
            // selects another operation of the same document
            return Publishers.just(executionInput.transform { it.operationName("write") })
        }
        return Publishers.just(executionInput)
    }
}
