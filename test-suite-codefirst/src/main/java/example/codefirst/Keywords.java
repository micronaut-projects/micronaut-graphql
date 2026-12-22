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

import io.micronaut.graphql.annotation.GraphQLScalar;

import java.util.Iterator;
import java.util.List;

/**
 * Keywords, which iterate over their words, mapped as a whole to the built-in String scalar. The
 * separator of the words is not one of them, so a copy of the words would lose it.
 *
 * @param words     the words
 * @param separator the character between the words
 */
@GraphQLScalar("String")
public record Keywords(List<String> words, char separator) implements Iterable<String> {

    /**
     * @param text words with the same separator between each, such as {@code "desert;spice"}
     * @return the keywords
     */
    static Keywords parse(String text) {
        char separator = text.chars().filter(c -> !Character.isLetter(c)).mapToObj(c -> (char) c).findFirst().orElse(' ');
        return new Keywords(List.of(text.split("[^\\p{L}]")), separator);
    }

    @Override
    public Iterator<String> iterator() {
        return words.iterator();
    }

    @Override
    public String toString() {
        return String.join(String.valueOf(separator), words);
    }
}
