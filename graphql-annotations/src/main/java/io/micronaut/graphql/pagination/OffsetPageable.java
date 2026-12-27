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

import io.micronaut.data.model.Pageable;
import io.micronaut.data.model.Sort;

import java.util.List;
import java.util.Objects;

/**
 * A {@link Pageable} that starts at any offset, not only at a multiple of its size, so that a
 * client can resume after any edge of a connection with any page size. Micronaut Data reads the
 * offset of a query from {@link #getOffset()}.
 *
 * @param offset       the index of the first item
 * @param size         the number of items
 * @param sort         the order of the items
 * @param requestTotal whether the total number of items is counted
 * @since 6.0.0
 */
record OffsetPageable(long offset, int size, Sort sort, boolean requestTotal) implements Pageable {

    OffsetPageable {
        if (offset < 0) {
            throw new IllegalArgumentException("offset must not be negative, not " + offset);
        }
        if (size <= 0) {
            throw new IllegalArgumentException("size must be positive, not " + size);
        }
        Objects.requireNonNull(sort, "sort");
    }

    @Override
    public int getNumber() {
        // the number of whole pages of this size before the offset, as far as an int counts
        return (int) Math.min(offset / size, Integer.MAX_VALUE);
    }

    @Override
    public int getSize() {
        return size;
    }

    @Override
    public long getOffset() {
        return offset;
    }

    @Override
    public Sort getSort() {
        return sort;
    }

    @Override
    public List<Sort.Order> getOrderBy() {
        return sort.getOrderBy();
    }

    @Override
    public boolean isSorted() {
        return sort.isSorted();
    }

    @Override
    public Pageable next() {
        return new OffsetPageable(Math.addExact(offset, size), size, sort, requestTotal);
    }

    @Override
    public Pageable previous() {
        return new OffsetPageable(Math.max(0, offset - size), size, sort, requestTotal);
    }

    @Override
    public Pageable withSort(Sort sort) {
        return new OffsetPageable(offset, size, sort, requestTotal);
    }

    @Override
    public Pageable withoutSort() {
        return withSort(Sort.UNSORTED);
    }

    @Override
    public Pageable withTotal() {
        return new OffsetPageable(offset, size, sort, true);
    }

    @Override
    public Pageable withoutTotal() {
        return new OffsetPageable(offset, size, sort, false);
    }

    @Override
    public Pageable order(String propertyName) {
        return withSort(sort.order(propertyName));
    }

    @Override
    public Pageable order(Sort.Order order) {
        return withSort(sort.order(order));
    }

    @Override
    public Pageable order(String propertyName, Sort.Order.Direction direction) {
        return withSort(sort.order(propertyName, direction));
    }

    @Override
    public Pageable orders(List<Sort.Order> orders) {
        return withSort(sort.orders(orders));
    }
}
