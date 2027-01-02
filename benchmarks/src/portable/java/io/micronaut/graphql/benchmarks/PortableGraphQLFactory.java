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
package io.micronaut.graphql.benchmarks;

import graphql.GraphQL;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Singleton;
import org.dataloader.DataLoaderFactory;
import org.dataloader.DataLoaderRegistry;
import org.dataloader.MappedBatchLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * The application of the {@code graphql-bean} case of {@link HttpEndToEndBenchmark}: a
 * {@code GraphQL} bean of the application's own for the schema of {@code graphql/library.graphqls},
 * wired with {@code DataFetcher}s, and a {@code DataLoaderRegistry} bean for each request, whose
 * data loaders resolve {@code Book.author} and {@code Author.books} in one call per level.
 *
 * <p>It uses only GraphQL Java and Micronaut, no Micronaut GraphQL type, so that it runs unchanged
 * on Micronaut GraphQL 5.x, which uses both beans the same way: {@code benchmarks/v5} builds it
 * against the published 5.x artifacts. Its data are the maps of {@link Queries}: the property
 * fetcher reads map entries, so that it needs no type of its own.</p>
 */
@Factory
@Requires(property = PortableGraphQLFactory.API_PROPERTY, value = PortableGraphQLFactory.API)
public class PortableGraphQLFactory {

    /**
     * The property that selects the API of the application.
     */
    static final String API_PROPERTY = "benchmark.api";

    /**
     * The value of {@link #API_PROPERTY} that selects this application.
     */
    static final String API = "graphql-bean";

    private static final String AUTHOR_LOADER = "author";
    private static final String BOOKS_LOADER = "books";
    private static final String AUTHOR_ID = "authorId";
    private static final int AUTHORS = 100;
    private static final int BOOKS = 300;
    private static final List<Map<String, Object>> BOOK_LIST = new ArrayList<>(BOOKS);
    private static final List<Map<String, Object>> AUTHOR_LIST = new ArrayList<>(AUTHORS);
    private static final Map<Object, Map<String, Object>> BOOKS_BY_ID = new HashMap<>();
    private static final Map<Object, Map<String, Object>> AUTHORS_BY_ID = new HashMap<>();
    private static final Map<Object, List<Map<String, Object>>> BOOKS_BY_AUTHOR = new HashMap<>();

    static {
        for (int a = 0; a < AUTHORS; a++) {
            Map<String, Object> author = new LinkedHashMap<>();
            author.put("id", "a" + a);
            author.put("name", "Author " + a);
            AUTHOR_LIST.add(author);
            AUTHORS_BY_ID.put(author.get("id"), author);
        }
        for (int b = 0; b < BOOKS; b++) {
            Map<String, Object> book = Queries.bookScalars(b);
            book.put(AUTHOR_ID, "a" + b % AUTHORS);
            BOOK_LIST.add(book);
            BOOKS_BY_ID.put(book.get("id"), book);
            BOOKS_BY_AUTHOR.computeIfAbsent(book.get(AUTHOR_ID), id -> new ArrayList<>()).add(book);
        }
    }

    /**
     * @return the GraphQL bean
     */
    @Singleton
    GraphQL graphQL() {
        TypeDefinitionRegistry registry;
        try (InputStream stream = Objects.requireNonNull(PortableGraphQLFactory.class.getClassLoader().getResourceAsStream("graphql/library.graphqls"));
             Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            registry = new SchemaParser().parse(reader);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type
                        .dataFetcher("ping", env -> "pong")
                        .dataFetcher("books", env -> first(BOOK_LIST, env.getArgument("first")))
                        .dataFetcher("book", env -> BOOKS_BY_ID.get(env.getArgument("id")))
                        .dataFetcher("authors", env -> first(AUTHOR_LIST, env.getArgument("first"))))
                .type("Book", type -> type
                        .dataFetcher("summary", env -> {
                            Map<String, Object> book = env.getSource();
                            String summary = book.get("title") + " (" + book.get("pages") + " pages)";
                            Integer maxLength = env.getArgument("maxLength");
                            return maxLength == null || summary.length() <= maxLength ? summary : summary.substring(0, maxLength);
                        })
                        .dataFetcher("author", env -> env.getDataLoader(AUTHOR_LOADER).load(env.<Map<String, Object>>getSource().get(AUTHOR_ID))))
                .type("Author", type -> type
                        .dataFetcher("books", env -> env.getDataLoader(BOOKS_LOADER).load(env.<Map<String, Object>>getSource().get("id")))
                        .dataFetcher("booksNaive", env -> BOOKS_BY_AUTHOR.get(env.<Map<String, Object>>getSource().get("id"))))
                .build();
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build();
    }

    /**
     * @return a new registry for each request, which both 5.x and 6.0 take from the context
     */
    @Prototype
    DataLoaderRegistry dataLoaderRegistry() {
        MappedBatchLoader<Object, Map<String, Object>> authors = ids -> {
            Map<Object, Map<String, Object>> loaded = new HashMap<>(ids.size() * 2);
            for (Object id : ids) {
                loaded.put(id, AUTHORS_BY_ID.get(id));
            }
            return CompletableFuture.completedFuture(loaded);
        };
        MappedBatchLoader<Object, List<Map<String, Object>>> books = ids -> {
            Map<Object, List<Map<String, Object>>> loaded = new HashMap<>(ids.size() * 2);
            for (Object id : ids) {
                loaded.put(id, BOOKS_BY_AUTHOR.getOrDefault(id, List.of()));
            }
            return CompletableFuture.completedFuture(loaded);
        };
        DataLoaderRegistry registry = new DataLoaderRegistry();
        registry.register(AUTHOR_LOADER, DataLoaderFactory.newMappedDataLoader(authors));
        registry.register(BOOKS_LOADER, DataLoaderFactory.newMappedDataLoader(books));
        return registry;
    }

    private static List<Map<String, Object>> first(List<Map<String, Object>> list, Integer first) {
        return first == null || first >= list.size() ? list : list.subList(0, Math.max(0, first));
    }
}
