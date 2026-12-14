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
package io.micronaut.graphql.benchmarks.schemafirst;

import graphql.GraphQL;
import graphql.schema.DataFetcher;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Requires;
import io.micronaut.graphql.DataLoaderRegistrar;
import jakarta.inject.Singleton;
import org.dataloader.DataLoader;
import org.dataloader.DataLoaderFactory;
import org.dataloader.MappedBatchLoader;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * The API of {@link LibraryApi}, wired by hand: the same SDL, with a {@link DataFetcher} for each
 * field and a {@link DataLoader} for each batched field, as an application without annotated
 * resolvers would write it. The {@link GraphQL} bean replaces the one built from the annotations,
 * and goes through the same bean listener, so that both have the same instrumentation and document
 * cache.
 */
@Factory
@Requires(property = Library.API_PROPERTY, value = "hand-written")
public class HandWrittenWiring {

    private static final String AUTHOR_LOADER = "Book.author";
    private static final String BOOKS_LOADER = "Author.books";

    /**
     * @return the GraphQL bean
     */
    @Singleton
    GraphQL graphQL() {
        TypeDefinitionRegistry registry;
        try (InputStream stream = Objects.requireNonNull(HandWrittenWiring.class.getClassLoader().getResourceAsStream("graphql/library.graphqls"));
             Reader reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            registry = new SchemaParser().parse(reader);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        RuntimeWiring wiring = RuntimeWiring.newRuntimeWiring()
                .type("Query", type -> type
                        .dataFetcher("ping", env -> "pong")
                        .dataFetcher("fastPing", env -> "pong")
                        .dataFetcher("securedPing", env -> "pong")
                        .dataFetcher("books", env -> Library.books(env.getArgument("first")))
                        .dataFetcher("countBooks", env -> {
                            Map<?, ?> filter = env.getArgument("filter");
                            String prefix = (String) filter.get("prefix");
                            int minPages = ((Number) filter.get("minPages")).intValue();
                            List<?> tags = (List<?>) filter.get("tags");
                            int count = 0;
                            for (Book book : Library.books(null)) {
                                if (book.pages() >= minPages && book.title().startsWith(prefix)) {
                                    count++;
                                }
                            }
                            return count + tags.size() - tags.size();
                        })
                        .dataFetcher("book", env -> Library.book(env.getArgument("id")))
                        .dataFetcher("authors", env -> Library.authors(env.getArgument("first")))
                        .dataFetcher("failing", env -> {
                            throw new IllegalStateException("Failing on purpose");
                        }))
                .type("Book", type -> type
                        .dataFetcher("summary", env -> Library.summary(env.getSource(), env.getArgument("maxLength")))
                        .dataFetcher("author", env -> env.<Book, Author>getDataLoader(AUTHOR_LOADER).load(env.getSource())))
                .type("Author", type -> type
                        .dataFetcher("books", env -> env.<Author, List<Book>>getDataLoader(BOOKS_LOADER).load(env.getSource()))
                        .dataFetcher("booksNaive", env -> {
                            Author author = env.getSource();
                            return Library.loadBooks(List.of(author.id()), null).get(author.id());
                        }))
                .build();
        return GraphQL.newGraphQL(new SchemaGenerator().makeExecutableSchema(registry, wiring)).build();
    }

    /**
     * @return the registrar that gives each request its data loaders
     */
    @Singleton
    DataLoaderRegistrar dataLoaders() {
        MappedBatchLoader<Book, Author> authors = books -> {
            Map<String, Author> loaded = Library.loadAuthors(books.stream().map(Book::authorId).distinct().toList(), null);
            Map<Book, Author> result = new HashMap<>(books.size() * 2);
            for (Book book : books) {
                result.put(book, loaded.get(book.authorId()));
            }
            return CompletableFuture.completedFuture(result);
        };
        MappedBatchLoader<Author, List<Book>> books = authorSet -> {
            Map<String, List<Book>> loaded = Library.loadBooks(authorSet.stream().map(Author::id).toList(), null);
            Map<Author, List<Book>> result = new HashMap<>(authorSet.size() * 2);
            for (Author author : authorSet) {
                result.put(author, loaded.get(author.id()));
            }
            return CompletableFuture.completedFuture(result);
        };
        return (registry, request) -> {
            registry.register(AUTHOR_LOADER, DataLoaderFactory.newMappedDataLoader(authors));
            registry.register(BOOKS_LOADER, DataLoaderFactory.newMappedDataLoader(books));
        };
    }
}
