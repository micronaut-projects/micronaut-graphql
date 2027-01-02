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

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap;
import org.jspecify.annotations.Nullable;

import java.util.Iterator;
import java.util.function.ToIntBiFunction;

/**
 * Keeps documents, or what was made of them, in memory: up to a number of them, and up to a total
 * length in characters. The least recently used are dropped first.
 *
 * @param <K> the type of the keys
 * @param <V> the type of the values
 * @since 6.0.0
 */
@Internal
public final class BoundedDocumentMap<K, V> {

    private final ConcurrentLinkedHashMap<K, V> map;
    private final int maximumSize;

    /**
     * @param maximumSize   the maximum number of documents
     * @param maximumLength the maximum total length of the documents, in characters. A document
     *                      that is longer is not kept, and drops every other one, so it must not be put
     * @param length        gives the length of the document of an entry
     */
    public BoundedDocumentMap(int maximumSize, long maximumLength, ToIntBiFunction<K, V> length) {
        // the map bounds the total length of the documents, and put(...) their number
        this.map = new ConcurrentLinkedHashMap.Builder<K, V>()
                .maximumWeightedCapacity(maximumLength)
                .weigher((K key, V value) -> Math.max(length.applyAsInt(key, value), 1))
                .build();
        this.maximumSize = maximumSize;
    }

    /**
     * @param key the key
     * @return the value of the key, which is now the most recently used, or {@code null}
     */
    public @Nullable V get(K key) {
        return map.get(key);
    }

    /**
     * @param key the key
     * @return whether the key has a value, which does not count as a use of it
     */
    public boolean containsKey(K key) {
        return map.containsKey(key);
    }

    /**
     * Keeps a value, then drops the least recently used ones beyond the maximums. It is called
     * only for a document that was just parsed and validated, so taking turns costs little.
     *
     * @param key   the key
     * @param value the value
     */
    public synchronized void put(K key, V value) {
        map.put(key, value);
        while (map.size() > maximumSize) {
            Iterator<K> eldest = map.ascendingKeySetWithLimit(1).iterator();
            if (!eldest.hasNext()) {
                break;
            }
            map.remove(eldest.next());
        }
    }

    /**
     * @return the number of documents
     */
    int size() {
        return map.size();
    }

    /**
     * @return the total length of the documents, in characters
     */
    long length() {
        return map.weightedSize();
    }
}
