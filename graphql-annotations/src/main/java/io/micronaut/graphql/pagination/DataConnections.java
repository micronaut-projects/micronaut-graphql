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
package io.micronaut.graphql.pagination;

import io.micronaut.data.model.CursoredPage;
import io.micronaut.data.model.Page;
import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;
import org.jspecify.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;

/**
 * Builds a {@link Connection} from a Micronaut Data page. Requires {@code micronaut-data-model}.
 *
 * <p>The items of a {@link Page} get offset cursors, which {@link #pageable(Integer, String)} turns
 * back into the {@link Pageable} of the page that follows. The items of a {@link CursoredPage} get
 * the cursors of the page, encoded by a function the application gives, since only it knows how
 * to encode the values of its sort columns.</p>
 *
 * @since 6.0.0
 */
public final class DataConnections {

    /**
     * The default upper bound on the page size accepted by {@link #pageable(Integer, String)}.
     */
    public static final int DEFAULT_MAX_PAGE_SIZE = 1000;

    private static final int MAX_CURSOR_LENGTH = 64;
    private static final String OFFSET_PREFIX = "offset:";

    private DataConnections() {
    }

    /**
     * Builds a connection from an offset page. Each item's cursor is its offset in the whole list.
     *
     * @param page the page
     * @param <T>  the type of the items
     * @return the connection
     */
    public static <T> Connection<T> of(Page<T> page) {
        List<T> content = page.getContent();
        List<Edge<T>> edges = new ArrayList<>(content.size());
        long offset = page.getPageable().isUnpaged() ? 0 : page.getOffset();
        for (int i = 0; i < content.size(); i++) {
            edges.add(new Edge<>(content.get(i), offsetCursor(offset + i)));
        }
        return Connection.of(edges, hasNext(page), !content.isEmpty() && offset > 0);
    }

    /**
     * Builds a connection from a cursored page.
     *
     * @param page   the page
     * @param cursor encodes the cursor of an item as a string
     * @param <T>    the type of the items
     * @return the connection
     */
    public static <T> Connection<T> of(CursoredPage<T> page, Function<Pageable.Cursor, String> cursor) {
        List<T> content = page.getContent();
        List<Edge<T>> edges = new ArrayList<>(content.size());
        for (int i = 0; i < content.size(); i++) {
            int index = i;
            Pageable.Cursor itemCursor = page.getCursor(i)
                    .orElseThrow(() -> new IllegalArgumentException("The page has no cursor for item " + index));
            edges.add(new Edge<>(content.get(i), cursor.apply(itemCursor)));
        }
        return Connection.of(edges, hasNext(page), page.hasPrevious());
    }

    /**
     * @return whether another page follows, which none does if the page has every item: its size is
     * then -1, which {@link Page#hasNext()} takes for the number of its items
     */
    private static boolean hasNext(Page<?> page) {
        return !page.getPageable().isUnpaged() && page.hasNext();
    }

    /**
     * Turns the {@code first} and {@code after} arguments of a connection field into the
     * {@link Pageable} of the page they ask for, for a connection built by {@link #of(Page)}.
     *
     * @param first the number of items, or {@code null} for the default of 10
     * @param after the cursor of the item to start after, or {@code null} to start at the first item
     * @return the pageable
     * @throws IllegalArgumentException if {@code first} is not positive, exceeds {@value #DEFAULT_MAX_PAGE_SIZE},
     *                                  or the cursor is not an offset cursor of an item that another item can follow
     */
    public static Pageable pageable(@Nullable Integer first, @Nullable String after) {
        return pageable(first, after, DEFAULT_MAX_PAGE_SIZE);
    }

    /**
     * Turns the {@code first} and {@code after} arguments of a connection field into the
     * {@link Pageable} of the page they ask for, bounded by {@code maxSize}.
     *
     * @param first   the number of items, or {@code null} for the default of 10
     * @param after   the cursor of the item to start after, or {@code null} to start at the first item
     * @param maxSize the maximum allowed page size
     * @return the pageable
     * @throws IllegalArgumentException if {@code first} is not in {@code 1..maxSize}, {@code maxSize} is not positive,
     *                                  or the cursor is not an offset cursor of an item that another item can follow
     */
    public static Pageable pageable(@Nullable Integer first, @Nullable String after, int maxSize) {
        if (maxSize <= 0) {
            throw new IllegalArgumentException("maxSize must be positive, not " + maxSize);
        }
        int size = first == null ? Math.min(10, maxSize) : first;
        if (size <= 0) {
            throw new IllegalArgumentException("first must be positive, not " + size);
        }
        if (size > maxSize) {
            throw new IllegalArgumentException("first must not exceed " + maxSize + ", not " + size);
        }
        long start = 0;
        if (after != null) {
            long offset = offset(after);
            if (offset == Long.MAX_VALUE) {
                throw new IllegalArgumentException("No item can follow the cursor " + after);
            }
            start = offset + 1;
        }
        // the page starts right after the edge, whatever size the earlier pages had
        return new OffsetPageable(start, size, Sort.UNSORTED, true);
    }

    /**
     * @param offset the offset of an item in the whole list
     * @return its cursor
     */
    public static String offsetCursor(long offset) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString((OFFSET_PREFIX + offset).getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @param cursor a cursor made by {@link #offsetCursor(long)}
     * @return the offset of its item
     * @throws IllegalArgumentException if it is not an offset cursor
     */
    public static long offset(String cursor) {
        if (cursor.length() > MAX_CURSOR_LENGTH) {
            throw new IllegalArgumentException("Invalid cursor: " + cursor.substring(0, MAX_CURSOR_LENGTH) + "...");
        }
        String decoded;
        try {
            decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Invalid cursor: " + cursor, e);
        }
        if (!decoded.startsWith(OFFSET_PREFIX)) {
            throw new IllegalArgumentException("Invalid cursor: " + cursor);
        }
        try {
            long offset = Long.parseLong(decoded.substring(OFFSET_PREFIX.length()));
            if (offset < 0) {
                throw new IllegalArgumentException("Invalid cursor: " + cursor);
            }
            return offset;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Invalid cursor: " + cursor, e);
        }
    }
}
