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
package io.micronaut.graphql.processor

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import spock.lang.TempDir

import javax.tools.JavaFileObject
import java.nio.file.Files
import java.nio.file.Path

class DataFetcherResultSpec extends AbstractTypeElementSpec {

    Map<String, String> options = [:]

    @TempDir
    Path tempDir

    void "schema-first validation unwraps DataFetcherResult and List of DataFetcherResult"() {
        given:
        Path schemaDir = tempDir.resolve("graphql")
        Files.createDirectories(schemaDir)
        Files.writeString(schemaDir.resolve("schema.graphqls"), """
            type Query {
                book: Book!
                maybeBook: Book
                optBook: Book
                asyncBook: Book!
                books: [Book!]!
                nullableBooks: [Book]!
            }
            type Book {
                title: String!
            }
        """)
        options[GraphQLApiVisitor.SCHEMA_DIR_OPTION] = schemaDir.toString()

        when:
        def files = newJavaParser().generate('test.Api', '''
            package test;

            import graphql.execution.DataFetcherResult;
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.GraphQLApi;
            import io.micronaut.graphql.annotation.Query;
            import org.jspecify.annotations.Nullable;

            import java.util.List;
            import java.util.Optional;
            import java.util.concurrent.CompletableFuture;
            import java.util.concurrent.CompletionStage;

            @Introspected
            record Book(@NonNull String title) {}

            @GraphQLApi
            class Api {
                @Query
                DataFetcherResult<@NonNull Book> book() {
                    return DataFetcherResult.<Book>newResult().data(new Book("Dune")).build();
                }

                @Query
                DataFetcherResult<@Nullable Book> maybeBook() {
                    return DataFetcherResult.<Book>newResult().data(null).build();
                }

                @Query
                DataFetcherResult<Optional<Book>> optBook() {
                    return DataFetcherResult.<Optional<Book>>newResult().data(Optional.empty()).build();
                }

                @Query
                CompletionStage<DataFetcherResult<@NonNull Book>> asyncBook() {
                    return CompletableFuture.completedFuture(DataFetcherResult.<Book>newResult().data(new Book("Dune")).build());
                }

                @Query
                @NonNull List<DataFetcherResult<@NonNull Book>> books() {
                    return List.of();
                }

                @Query
                List<DataFetcherResult<@Nullable Book>> nullableBooks() {
                    return List.of();
                }
            }
        ''')

        then:
        files != null
        !files.isEmpty()
    }

    void "schema-first validation rejects DataFetcherResult with wrong inner type"() {
        given:
        Path schemaDir = tempDir.resolve("graphql")
        Files.createDirectories(schemaDir)
        Files.writeString(schemaDir.resolve("schema.graphqls"), """
            type Query {
                book: Book!
            }
            type Book {
                title: String!
            }
        """)
        options[GraphQLApiVisitor.SCHEMA_DIR_OPTION] = schemaDir.toString()

        when:
        newJavaParser().generate('test.Api', '''
            package test;

            import graphql.execution.DataFetcherResult;
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.GraphQLApi;
            import io.micronaut.graphql.annotation.Query;

            @Introspected
            record Wrong(@NonNull String name) {}

            @GraphQLApi
            class Api {
                @Query
                DataFetcherResult<@NonNull Wrong> book() {
                    return DataFetcherResult.<Wrong>newResult().data(new Wrong("nope")).build();
                }
            }
        ''')

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Book.title")
    }

    void "code-first generation unwraps DataFetcherResult and List of DataFetcherResult"() {
        given:
        options[SchemaFiles.MODE_OPTION] = SchemaFiles.CODE_FIRST
        options[ModuleWriter.MODULE_OPTION] = "dfr"

        when:
        def files = newJavaParser().generate('test.Api', '''
            package test;

            import graphql.execution.DataFetcherResult;
            import io.micronaut.core.annotation.Introspected;
            import io.micronaut.core.annotation.NonNull;
            import io.micronaut.graphql.annotation.GraphQLApi;
            import io.micronaut.graphql.annotation.Query;
            import org.jspecify.annotations.Nullable;

            import java.util.List;

            @Introspected
            record Book(@NonNull String title) {}

            @GraphQLApi
            class Api {
                @Query
                DataFetcherResult<@NonNull Book> book() {
                    return DataFetcherResult.<Book>newResult().data(new Book("Dune")).build();
                }

                @Query
                DataFetcherResult<@Nullable Book> maybeBook() {
                    return DataFetcherResult.<Book>newResult().data(null).build();
                }

                @Query
                @NonNull List<DataFetcherResult<@NonNull Book>> books() {
                    return List.of();
                }
            }
        ''')
        JavaFileObject file = files.find { it.toUri().toString().matches(".*/META-INF/micronaut/graphql/generated/[^/]+/schema\\.graphqls") }
        String sdl = file?.getCharContent(true)?.toString()

        then:
        sdl != null
        sdl.contains("book: Book!")
        sdl.contains("maybeBook: Book")
        sdl.contains("books: [Book!]!")
        !sdl.contains("DataFetcherResult")
    }

    @Override
    protected JavaParser newJavaParser() {
        Map<String, String> processorOptions = new LinkedHashMap<>(options)
        return new JavaParser() {
            @Override
            protected Set<String> getCompilerOptions() {
                Set<String> compilerOptions = new LinkedHashSet<>(super.getCompilerOptions())
                processorOptions.each { name, value -> compilerOptions << ("-A" + name + "=" + value).toString() }
                return compilerOptions
            }
        }
    }
}
