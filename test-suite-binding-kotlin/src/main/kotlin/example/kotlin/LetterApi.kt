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
package example.kotlin

import graphql.GraphQLContext
import graphql.execution.CoercedVariables
import graphql.language.StringValue
import graphql.language.Value
import graphql.schema.Coercing
import graphql.schema.GraphQLScalarType
import graphql.schema.idl.RuntimeWiring
import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.GraphQLApi
import io.micronaut.graphql.annotation.GraphQLScalar
import io.micronaut.graphql.annotation.Query
import io.micronaut.graphql.binding.RuntimeWiringConfigurer
import jakarta.inject.Singleton
import java.util.Locale

@GraphQLScalar("Postmark")
data class Postmark(val text: String)

/**
 * Postmarks that cannot be null, and that the schema gives a default value.
 */
@Introspected
data class LetterInput(val sent: Postmark) {
    var received: Postmark = Postmark("none")
}

@GraphQLApi
open class LetterApi {

    @Query
    open fun postmarks(letters: List<LetterInput>): List<String> = letters.map { "${it.sent.text}, ${it.received.text}" }
}

/**
 * Wires the Postmark scalar, whose values depend on the context and the locale of the request.
 */
@Singleton
open class PostmarkScalar : RuntimeWiringConfigurer {

    override fun configure(builder: RuntimeWiring.Builder) {
        builder.scalar(GraphQLScalarType.newScalar().name("Postmark").coercing(PostmarkCoercing()).build())
    }

    private class PostmarkCoercing : Coercing<Postmark, String> {

        override fun serialize(value: Any, context: GraphQLContext, locale: Locale): String = (value as Postmark).text

        override fun parseValue(input: Any, context: GraphQLContext, locale: Locale): Postmark =
            Postmark("$input ${context.getOrDefault("office", "nowhere")} (${locale.language})")

        override fun parseLiteral(input: Value<*>, variables: CoercedVariables, context: GraphQLContext, locale: Locale): Postmark =
            parseValue((input as StringValue).value!!, context, locale)
    }
}
