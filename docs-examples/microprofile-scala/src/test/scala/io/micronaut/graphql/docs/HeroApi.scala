package io.micronaut.graphql.docs

// tag::imports[]
import org.eclipse.microprofile.graphql.{DefaultValue, Description, GraphQLApi, Name, NonNull, Query, Source}

import scala.jdk.CollectionConverters.*
// end::imports[]

// tag::clazz[]
@GraphQLApi
class HeroApi:

  private val heroes = Seq(Hero("Iron Man", "Avengers"), Hero("Wolverine", "X-Men"))

  @Query
  @Description("Every hero")
  def getAllHeroes: java.util.List[Hero] = heroes.asJava // <1>

  @Query("superhero")
  def find(@Name("name") @NonNull name: String): Hero = heroes.find(_.name == name).orNull

  def team(@Source heroes: java.util.List[Hero]): java.util.List[Team] = // <2>
    heroes.asScala.map(hero => Team(hero.team)).asJava

  @Query
  def greet(@DefaultValue("Hello") greeting: String): String = s"$greeting, heroes" // <3>
// end::clazz[]
