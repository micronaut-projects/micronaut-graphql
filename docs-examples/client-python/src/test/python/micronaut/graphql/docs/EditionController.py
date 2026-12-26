from typing import Annotated, Any

from micronaut.http.annotation import Body, Controller, Post


@Controller("/editions/graphql")
class EditionController:
    """A service whose DateTime is a number of seconds: the next edition is a day later. A text fails the request."""

    @Post
    def next_edition(self, variables: Annotated[dict[str, Any], Body("variables")]) -> dict[str, Any]:
        return {"data": {"nextEdition": variables["after"] + 86_400}}
