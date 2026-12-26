package app

import io.micronaut.core.annotation.Introspected
import io.micronaut.graphql.annotation.*
import org.jspecify.annotations.*

@Introspected
abstract class Item {
    @GraphQLId @NonNull String id
}

@Introspected
class Book extends Item {
    boolean active
    @NonNull String aName
    @Nullable String URL
}

@Introspected
record Values(boolean isOpen, @Nullable Boolean isSold, byte b, short s, long l, float f, char c, @NonNull UUID uuid) {}

@GraphQLApi
class Api {
    @Query @Nullable Book book(@Nullable Book input) { null }
    @Query @Nullable Values values(@Nullable Values input) { null }
}
