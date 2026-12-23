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
import io.micronaut.serde.Encoder;

import java.io.IOException;

/**
 * An encoder that can leave out an omitted {@link InputValue}, whatever the inclusion of the
 * property that holds it: a serializer is called once the key is encoded, so that with any other
 * encoder it has to write a {@code null}.
 *
 * @since 6.0.0
 */
@Internal
public interface InputValueEncoder extends Encoder {

    /**
     * Leaves out the key encoded last. An element of an array, which cannot be left out, is
     * encoded as {@code null}.
     *
     * @throws IOException if the value cannot be encoded
     */
    void encodeOmitted() throws IOException;
}
