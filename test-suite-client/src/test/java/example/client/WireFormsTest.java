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

import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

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

    @Test
    void aClientWithItsOwnTypeSendsAndReadsNumbers() {
        List<EpochSeconds> reprints = List.of(new EpochSeconds(FIRST), new EpochSeconds(SECOND));
        assertEquals(new example.client.epoch.GetEditionQuery.Edition(
            "{\"at\":1798193730,\"reprints\":[1798193730,1798761600]}", new EpochSeconds(FIRST), reprints),
            epoch.edition(new EpochSeconds(FIRST), reprints));
        assertEquals(new example.client.epoch.GetEditionQuery.Edition(
            "{\"at\":null,\"reprints\":[1798761600]}", null, List.of(new EpochSeconds(SECOND))),
            epoch.edition(null, List.of(new EpochSeconds(SECOND))));
    }

    @Test
    void theOtherClientSendsAndReadsTexts() {
        assertEquals(new example.client.iso.GetEditionQuery.Edition(
            "{\"at\":\"2026-12-25T10:15:30Z\",\"reprints\":[\"2026-12-25T10:15:30Z\",\"2027-01-01T00:00:00Z\"]}",
            FIRST, List.of(FIRST, SECOND)),
            iso.edition(FIRST, List.of(FIRST, SECOND)));
        assertEquals(new example.client.iso.GetEditionQuery.Edition(
            "{\"at\":null,\"reprints\":[\"2027-01-01T00:00:00Z\"]}", null, List.of(SECOND)),
            iso.edition(null, List.of(SECOND)));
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
