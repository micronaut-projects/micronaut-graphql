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

import jakarta.inject.Singleton;
import reactor.core.publisher.Sinks;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The library's data, held in memory.
 */
@Singleton
public class Library {

    final List<Book> books = new CopyOnWriteArrayList<>(List.of(
            new Book("1", "Dune", 412, Genre.FICTION, "a1", "Dune (1965)"),
            new Book("2", "SPQR", null, Genre.HISTORY, "a2", "SPQR (2015)"),
            new Book("3", "Children of Dune", 444, Genre.FICTION, "a1", "Children of Dune (1976)")));
    final Map<String, Author> authors = new ConcurrentHashMap<>(Map.of(
            "a1", new Author("a1", "Frank Herbert"),
            "a2", new Author("a2", "Mary Beard")));
    final Sinks.Many<Book> added = Sinks.many().multicast().directBestEffort();
    final AtomicInteger authorBatches = new AtomicInteger();
}
