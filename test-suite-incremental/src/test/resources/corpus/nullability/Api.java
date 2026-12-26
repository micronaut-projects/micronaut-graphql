package app;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.graphql.annotation.*;
import org.jspecify.annotations.*;
import java.util.List;

@Introspected
record Book(@NonNull String title, @Nullable String note, @NonNull List<@NonNull String> tags) {}

@GraphQLApi
class Api {
    @Query @NonNull Book book(@NonNull String title, @Nullable String note, int year, @Nullable Integer pages) { return null; }
    @Query @Nullable Book maybeBook(@NonNull Book like, @Nullable Book unlike) { return null; }
    @Query @NonNull List<@NonNull Book> books(@NonNull List<@NonNull String> titles) { return null; }
    @Query @NonNull List<@Nullable Book> gaps(@Nullable List<@Nullable Integer> years) { return null; }
    @Query @Nullable List<@NonNull List<@Nullable Book>> shelves() { return null; }
    @Query List<Book> unannotated(String title) { return null; }
}
