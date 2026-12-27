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
package example.client;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;
import io.micronaut.serde.annotation.Serdeable;

import java.time.Instant;

/**
 * A {@code DateTime} that is a number of seconds on the wire: the type of the guide's section on wire forms.
 *
 * @param instant the time
 */
@Serdeable
public record EpochSeconds(Instant instant) {

    /**
     * @param seconds the seconds since the epoch
     * @return the time
     */
    @JsonCreator
    public static EpochSeconds of(long seconds) {
        return new EpochSeconds(Instant.ofEpochSecond(seconds));
    }

    /**
     * @return the seconds since the epoch
     */
    @JsonValue
    public long seconds() {
        return instant.getEpochSecond();
    }
}
