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
package io.micronaut.graphql.binding;

import graphql.language.SDLDefinition;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

/**
 * What a module compiled with the GraphQL annotation processor contributes to the schema and to
 * the runtime wiring, as code the processor generated: the definitions of its SDL files, built
 * without parsing them, and the resolver methods that its {@code @GraphQLApi} classes bind,
 * found without scanning the beans. The processor generates one implementation for each module,
 * {@code io.micronaut.graphql.generated.GraphQLSchema_<id>}, which the runtime loads as a
 * service. Not for use in application code.
 *
 * @since 6.0.0
 */
@Internal
public interface GeneratedGraphQLModule {

    /**
     * @return the id of the module, which names its resources and its classes
     */
    String id();

    /**
     * @return the classpath paths of the SDL files the module was compiled with
     */
    String[] files();

    /**
     * @return the classpath path of the module's schema directory, in which an SDL file added
     * since the module compiled is looked for, also if it had none, or {@code null} if the module
     * reads none, as its compiler option says that it is code-first
     */
    default @Nullable String root() {
        return null;
    }

    /**
     * @return the hex SHA-256 digest of the content of each SDL file, in the order of {@link #files()}
     */
    String[] hashes();

    /**
     * @return the definitions of each SDL file, in the order of {@link #files()} and, in each
     * file, in the order of the file
     */
    @SuppressWarnings("java:S1452") // the definitions are of different kinds
    SDLDefinition<?>[][] definitions();

    /**
     * @return the Java constants that the module's Java enums bind schema enum values to, as
     * {@code Enum.VALUE=CONSTANT}
     */
    String[] enumValues();

    /**
     * The object type of each Java class that the processor found to correspond to one, which
     * resolves the object type of a value of an interface or union type without reading the
     * class's annotations: in a code-first module, each class that the generated schema has an
     * object type of, and in a module with SDL files, each class that the schema's object types
     * are bound to, including the permitted subtypes of a sealed type that an interface or union
     * is bound to.
     *
     * @return the entries, as {@code binary.ClassName=TypeName}, the class named as
     * {@link Class#getName()} names it; none for a module compiled by an older processor
     */
    default String[] typeNames() {
        return new String[0];
    }

    /**
     * @return the property that each field of an object type that no resolver method resolves is
     * read from, as {@code class#field=property}
     */
    String[] fieldProperties();

    /**
     * @return the constructor parameter or property that each field of an input type sets, as
     * {@code inputType|class#field=property}
     */
    String[] inputProperties();

    /**
     * @return the names of the module's {@code @GraphQLApi} classes
     */
    String[] apis();

    /**
     * @return the resolver methods of the module's {@code @GraphQLApi} classes
     */
    GeneratedResolver[] resolvers();
}
