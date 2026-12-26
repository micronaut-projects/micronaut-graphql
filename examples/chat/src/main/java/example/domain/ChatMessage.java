/*
 * Copyright 2017-2020 original authors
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
package example.domain;

import java.time.ZonedDateTime;

/**
 * A message of the chat.
 *
 * @param from the name of its author
 * @param text its text
 * @param time when it was sent
 * @author Gerard Klijs
 */
public record ChatMessage(String from, String text, ZonedDateTime time) {

    /**
     * A message sent now.
     *
     * @param text its text
     * @param from the name of its author
     */
    public ChatMessage(String text, String from) {
        this(from, text, ZonedDateTime.now());
    }
}
