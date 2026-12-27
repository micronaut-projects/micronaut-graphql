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
package example.binding;

import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.graphql.binding.InputValue;
import io.micronaut.scheduling.annotation.ExecuteOn;
import jakarta.validation.Valid;
import jakarta.validation.constraints.PositiveOrZero;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@GraphQLApi
public class LibraryApi {

    private final Library library;

    public LibraryApi(Library library) {
        this.library = library;
    }

    @Query
    public List<Book> books(@Nullable @PositiveOrZero Integer first) {
        return first == null ? library.books : library.books.stream().limit(first).toList();
    }

    @Query
    public @Nullable Book book(String id) {
        return library.books.stream().filter(book -> book.id().equals(id)).findFirst().orElse(null);
    }

    @Query
    public List<SearchResult> search(String text) {
        return Stream.<SearchResult>concat(
                library.books.stream().filter(book -> book.title().contains(text)),
                library.authors.values().stream().filter(author -> author.name().contains(text))
        ).toList();
    }

    @Query
    public @Nullable Node node(String id) {
        Node author = library.authors.get(id);
        return author != null ? author : book(id);
    }

    @Query
    public String resolverThread() {
        return Thread.currentThread().getName();
    }

    @Mutation
    public Book addBook(@Valid BookInput input) {
        Book book = new Book(UUID.randomUUID().toString(), input.title(), input.pages(), input.genre(), input.authorId(), input.title());
        library.books.add(book);
        library.added.tryEmitNext(book);
        return book;
    }

    @Query
    public Mono<List<Book>> booksLater() {
        return Mono.just(library.books);
    }

    @Query
    public Flux<Book> booksStream() {
        return Flux.fromIterable(library.books);
    }

    @Mutation
    public String rate(@Valid BookNote note) {
        return note.getRating().isOmitted() ? "omitted" : String.valueOf(note.getRating().get());
    }

    @Mutation
    public int addChapters(List<@Valid ChapterInput> chapters, @Valid @Nullable ShelfInput shelf) {
        return chapters.size() + (shelf == null ? 0 : shelf.chapters().size());
    }

    @Mutation
    public int addSections(@Argument("sections") List<@Valid SectionInput> items) {
        return items.size();
    }

    @Mutation
    public String addNotice(@Valid NoticeInput notice) {
        return notice.getText();
    }

    @Mutation
    public int addSection(Optional<@Valid SectionInput> section) {
        return section.isPresent() ? 1 : 0;
    }

    @Mutation
    public String changeSection(InputValue<@Valid SectionInput> section) {
        return section.isOmitted() ? "omitted" : section.get() == null ? "null" : "changed";
    }

    @Mutation
    public Book updateBook(String id, BookPatch patch) {
        Book book = book(id);
        if (book == null) {
            throw new IllegalArgumentException("No book " + id);
        }
        Book updated = new Book(id,
                patch.title().isPresent() && patch.title().get() != null ? patch.title().get() : book.title(),
                patch.pages().orElse(book.pages()),
                book.genre(), book.authorId(), book.label());
        library.books.replaceAll(existing -> existing.id().equals(id) ? updated : existing);
        return updated;
    }

    @Subscription
    public Publisher<Book> bookAdded() {
        // the sink drops an event that the subscriber has not asked for yet
        return library.added.asFlux().onBackpressureBuffer();
    }

    @Subscription
    @ExecuteOn("graphql-subscriptions")
    public Publisher<String> subscriptionThread() {
        return Mono.just(Thread.currentThread().getName());
    }

    /**
     * Gives the tags of each book, one list for each book in order.
     */
    @Field
    @Batched
    public Flux<List<String>> tags(@Source List<Book> books) {
        return Flux.fromIterable(books).map(book -> List.of(book.genre().name().toLowerCase(), "id-" + book.id()));
    }

    @Field
    @Batched
    public Map<Book, Author> author(@Source List<Book> books) {
        library.authorBatches.incrementAndGet();
        return books.stream().collect(Collectors.toMap(Function.identity(), book -> library.authors.get(book.authorId())));
    }

    @Field
    public List<String> reviews(@Source Book book, int limit) {
        return Stream.of("Gripping", "Long", "Classic").limit(limit).toList();
    }
}
