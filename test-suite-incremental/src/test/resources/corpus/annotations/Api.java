package app;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.graphql.annotation.*;
import org.jspecify.annotations.*;

@GraphQLName("Kind")
enum Genre { @GraphQLName("NOVEL") FICTION, HISTORY, @GraphQLDeprecated("Use HISTORY") PAST }

@Introspected
@GraphQLName(value = "Volume", input = "VolumeData")
record Book(@GraphQLName("name") @GraphQLDescription("The name") @NonNull String title,
            @GraphQLIgnore(input = false) @Nullable String written,
            @GraphQLIgnore(output = false) @Nullable String read,
            @GraphQLDeprecated("Use name") @Nullable String label) {}

@Introspected
record Filter(@Bindable(defaultValue = "10") int limit, @Bindable(defaultValue = "FICTION") @Nullable Genre genre) {}

@GraphQLApi
class Api {
    @Query("volumes") @GraphQLDescription("Counts the volumes")
    int count(@Argument(value = "max", defaultValue = "10") int limit,
              @Argument(defaultValue = "NOVEL") @NonNull Genre genre,
              @GraphQLDeprecated("Use genre") @Nullable Filter filter) { return 1; }

    @Mutation @GraphQLDeprecated("Use another")
    @Nullable Book save(@Nullable Book book) { return null; }
}
