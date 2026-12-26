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
package io.micronaut.graphql.docs;

import io.micronaut.http.annotation.Body;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Post;

import java.util.Map;

/**
 * A service whose {@code DateTime} is a number of seconds: the next edition is a day later. A text fails the request.
 */
@Controller("/editions/graphql")
public class EditionController {

    @Post
    public Map<String, Object> nextEdition(@Body("variables") Map<String, Object> variables) {
        long after = ((Number) variables.get("after")).longValue();
        return Map.of("data", Map.of("nextEdition", after + 86_400));
    }
}
