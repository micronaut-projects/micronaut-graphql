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
package io.micronaut.graphql;

import graphql.GraphQL;
import graphql.schema.idl.SchemaPrinter;
import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.util.StringUtils;
import io.micronaut.graphql.binding.GraphQLSchemaConfiguration;
import io.micronaut.http.MediaType;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;

/**
 * Serves the schema of the {@link GraphQL} bean as SDL at the GraphQL path followed by
 * {@code /schema}, and by {@code /schema.graphql}, where MicroProfile GraphQL serves it, when
 * {@value GraphQLSchemaConfiguration#PRINTER_ENABLED_CONFIG} is set.
 *
 * @since 6.0.0
 */
@Controller("${" + GraphQLConfiguration.PATH_CONFIG + ":" + GraphQLConfiguration.DEFAULT_PATH + "}")
@Requires(property = GraphQLSchemaConfiguration.PRINTER_ENABLED_CONFIG, value = StringUtils.TRUE, defaultValue = StringUtils.FALSE)
public class GraphQLSchemaController {

    private final BeanProvider<GraphQL> graphQL;

    /**
     * @param graphQL the GraphQL bean, resolved on each request so that a refreshed bean is printed
     */
    public GraphQLSchemaController(BeanProvider<GraphQL> graphQL) {
        this.graphQL = graphQL;
    }

    /**
     * @return the schema as SDL
     */
    @Get(uris = {"/schema", "/schema.graphql"}, produces = MediaType.TEXT_PLAIN + ";charset=utf-8")
    public String schema() {
        return new SchemaPrinter()
                .print(graphQL.get().getGraphQLSchema());
    }
}
