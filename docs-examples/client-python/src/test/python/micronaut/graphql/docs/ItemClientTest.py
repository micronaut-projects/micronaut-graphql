# tag::imports[]
from typing import Annotated

from jakarta.inject import Inject
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .ItemClient import ItemClient
# end::imports[]


# tag::clazz[]
@MicronautTest
class ItemClientTest:

    client: Annotated[ItemClient, Inject]

    @Test
    def test_items(self) -> None:
        book, film = self.client.items()
        assert (book.title(), book.pages()) == ("Excession", 451)
        assert (film.title(), film.minutes()) == ("Alien", 117)
# end::clazz[]
