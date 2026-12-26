from typing import Annotated

from jakarta.inject import Inject
from java.time import Instant
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .EditionClient import EditionClient
from .EpochSeconds import EpochSeconds


@MicronautTest
class EditionClientTest:

    client: Annotated[EditionClient, Inject]

    @Test
    def test_next_edition(self) -> None:
        # tag::usage[]
        published = Instant.parse("2026-12-25T10:15:30Z")
        following = self.client.next_edition(EpochSeconds(published)).instant
        # end::usage[]
        assert following == Instant.parse("2026-12-26T10:15:30Z")

    @Test
    def test_after_2038(self) -> None:
        """An int of Python is an int of Java, which is too small for these seconds: the type uses Long."""
        following = self.client.next_edition(EpochSeconds(Instant.parse("2100-01-01T00:00:00Z"))).instant
        assert following == Instant.parse("2100-01-02T00:00:00Z")
