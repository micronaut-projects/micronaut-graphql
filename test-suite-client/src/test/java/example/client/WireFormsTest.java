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

import io.micronaut.core.type.Argument;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.json.JsonMapper;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Two generated clients in one application, each with its own JSON form of the {@code DateTime} scalar.
 * The stub service answers with the variables it received.
 */
@MicronautTest
class WireFormsTest {

    private static final Instant FIRST = Instant.parse("2026-12-25T10:15:30Z");
    private static final Instant SECOND = Instant.parse("2027-01-01T00:00:00Z");

    @Inject
    Epoch epoch;

    @Inject
    Iso iso;

    @Inject
    JsonMapper jsonMapper;

    @Test
    void aClientWithItsOwnTypeSendsAndReadsNumbers() throws IOException {
        List<EpochSeconds> reprints = List.of(new EpochSeconds(FIRST), new EpochSeconds(SECOND));
        var edition = epoch.edition(new EpochSeconds(FIRST), reprints);
        assertJson("{\"at\":1798193730,\"reprints\":[1798193730,1798761600]}", edition.sent());
        assertEquals(new EpochSeconds(FIRST), edition.at());
        assertEquals(reprints, edition.reprints());

        var withoutDate = epoch.edition(null, List.of(new EpochSeconds(SECOND)));
        assertJson("{\"at\":null,\"reprints\":[1798761600]}", withoutDate.sent());
        assertNull(withoutDate.at());
        assertEquals(List.of(new EpochSeconds(SECOND)), withoutDate.reprints());
    }

    @Test
    void theOtherClientSendsAndReadsTexts() throws IOException {
        var edition = iso.edition(FIRST, List.of(FIRST, SECOND));
        assertJson("{\"at\":\"2026-12-25T10:15:30Z\",\"reprints\":[\"2026-12-25T10:15:30Z\",\"2027-01-01T00:00:00Z\"]}", edition.sent());
        assertEquals(FIRST, edition.at());
        assertEquals(List.of(FIRST, SECOND), edition.reprints());

        var withoutDate = iso.edition(null, List.of(SECOND));
        assertJson("{\"at\":null,\"reprints\":[\"2027-01-01T00:00:00Z\"]}", withoutDate.sent());
        assertNull(withoutDate.at());
        assertEquals(List.of(SECOND), withoutDate.reprints());
    }

    @Test
    void theGeneratedVariablesHaveTheFormOfTheirClient() throws IOException {
        assertJson("{\"at\":1798193730,\"reprints\":[1798193730,1798761600]}",
            jsonMapper.writeValueAsString(new example.client.epoch.GetEditionQuery.Variables(
                new EpochSeconds(FIRST), List.of(new EpochSeconds(FIRST), new EpochSeconds(SECOND)))));
        assertJson("{\"at\":\"2026-12-25T10:15:30Z\",\"reprints\":[\"2026-12-25T10:15:30Z\",\"2027-01-01T00:00:00Z\"]}",
            jsonMapper.writeValueAsString(new example.client.iso.GetEditionQuery.Variables(FIRST, List.of(FIRST, SECOND))));
    }

    /**
     * Compares the values, whatever the order of the keys.
     */
    private void assertJson(String expected, String actual) throws IOException {
        assertEquals(jsonMapper.readValue(expected, Argument.mapOf(String.class, Object.class)),
            jsonMapper.readValue(actual, Argument.mapOf(String.class, Object.class)));
    }

    @GraphQLClient("/")
    interface Epoch {

        @GraphQLOperation(example.client.epoch.GetEditionQuery.DOCUMENT)
        example.client.epoch.GetEditionQuery.Edition edition(@Nullable EpochSeconds at, List<EpochSeconds> reprints);
    }

    @GraphQLClient("/")
    interface Iso {

        @GraphQLOperation(example.client.iso.GetEditionQuery.DOCUMENT)
        example.client.iso.GetEditionQuery.Edition edition(@Nullable Instant at, List<Instant> reprints);
    }
}
