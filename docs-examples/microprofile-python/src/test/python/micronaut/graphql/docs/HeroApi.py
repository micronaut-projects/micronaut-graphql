# tag::imports[]
from typing import Annotated

from org.eclipse.microprofile.graphql import DefaultValue, Description, GraphQLApi, Name, NonNull, Query, Source

from .Hero import Hero
from .Team import Team
# end::imports[]


# tag::clazz[]
@GraphQLApi
class HeroApi:

    def __init__(self) -> None:
        self._heroes = [Hero("Iron Man", "Avengers"), Hero("Wolverine", "X-Men")]

    @Query
    @Description("Every hero")
    def getAllHeroes(self) -> list[Hero]:  # <1>
        return self._heroes

    @Query("superhero")
    def find(self, name: Annotated[str, Name("name"), NonNull]) -> Hero | None:
        return next((hero for hero in self._heroes if hero.name == name), None)

    def team(self, heroes: Annotated[list[Hero], Source]) -> list[Team]:  # <2>
        return [Team(hero.team) for hero in heroes]

    @Query
    def greet(self, greeting: Annotated[str, DefaultValue("Hello")]) -> str:  # <3>
        return f"{greeting}, heroes"
# end::clazz[]
