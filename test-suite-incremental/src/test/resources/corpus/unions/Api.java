package app;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.graphql.annotation.*;
import org.jspecify.annotations.*;

sealed interface Hit permits Album, Book {}

@Introspected
record Album(@NonNull String name) implements Hit {}

@Introspected
record Book(@NonNull String title) implements Hit {}

@GraphQLApi
class Api {
    @Query @Nullable Hit search() { return null; }
}
