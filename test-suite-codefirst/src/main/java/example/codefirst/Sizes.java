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
package example.codefirst;

import java.util.AbstractMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Sizes by name in a unit, a map that the scalars option of the processor maps as a whole to the
 * built-in String scalar. The unit is not one of its entries, so a copy of the entries would lose
 * it.
 */
public final class Sizes extends AbstractMap<String, Integer> {

    private final Map<String, Integer> sizes;
    private final String unit;

    /**
     * @param sizes the sizes by name
     * @param unit  the unit
     */
    public Sizes(Map<String, Integer> sizes, String unit) {
        this.sizes = sizes;
        this.unit = unit;
    }

    /**
     * @param text sizes and their unit, such as {@code "width=12,height=20 cm"}
     * @return the sizes
     */
    static Sizes parse(String text) {
        String[] parts = text.split(" ", 2);
        Map<String, Integer> sizes = new LinkedHashMap<>();
        for (String size : parts[0].split(",")) {
            String[] entry = size.split("=", 2);
            sizes.put(entry[0], Integer.valueOf(entry[1]));
        }
        return new Sizes(sizes, parts[1]);
    }

    /**
     * @return the unit
     */
    public String unit() {
        return unit;
    }

    @Override
    public Set<Entry<String, Integer>> entrySet() {
        return sizes.entrySet();
    }

    @Override
    public String toString() {
        StringBuilder text = new StringBuilder();
        sizes.forEach((name, size) -> text.append(text.isEmpty() ? "" : ",").append(name).append('=').append(size));
        return text.append(' ').append(unit).toString();
    }
}
