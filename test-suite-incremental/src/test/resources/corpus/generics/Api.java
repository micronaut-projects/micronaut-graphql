package app;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.graphql.annotation.*;
import io.micronaut.graphql.pagination.Connection;
import org.jspecify.annotations.*;
import org.reactivestreams.Publisher;
import java.util.*;
import java.util.concurrent.CompletionStage;

@Introspected
record Book(@NonNull String title) {}

@Introspected
record Box<T>(@NonNull T value, @Nullable T other, @NonNull List<@NonNull T> values) {}

abstract class Crud<T> {
    @Query @Nullable T find(@NonNull String title) { return null; }
    @Mutation @NonNull T save(@NonNull T input) { return null; }
}

@GraphQLApi
class Api extends Crud<Book> {
    @Query @NonNull Box<@NonNull Book> box() { return null; }
    @Query @NonNull Connection<@NonNull Book> page(@Nullable Integer first) { return null; }
    @Query @NonNull Optional<Book> optional(@NonNull Optional<String> title) { return null; }
    @Query @NonNull CompletionStage<@NonNull Book> later() { return null; }
    @Query @NonNull CompletionStage<@Nullable Book> maybeLater() { return null; }
    @Subscription @NonNull Publisher<@NonNull Book> added() { return null; }
}
