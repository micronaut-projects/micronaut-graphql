import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Instant } from "java:java.time";
import { Assertions, Test } from "java:org.junit.jupiter.api";
import { EditionClient } from "./EditionClient";
import { EpochSeconds } from "./EpochSeconds";

@MicronautTest
export class EditionClientTest {

    @Inject
    private client!: EditionClient;

    @Test
    async nextEdition(): Promise<void> {
        // tag::usage[]
        const published = Instant.parse("2026-12-25T10:15:30Z");
        const next = (await this.client.nextEdition(new EpochSeconds(published))).instant;
        // end::usage[]
        Assertions.assertEquals(Instant.parse("2026-12-26T10:15:30Z"), next);
    }

    @Test
    async after2038(): Promise<void> {
        const next = (await this.client.nextEdition(new EpochSeconds(Instant.parse("2100-01-01T00:00:00Z")))).instant;
        Assertions.assertEquals(Instant.parse("2100-01-02T00:00:00Z"), next);
    }
}
