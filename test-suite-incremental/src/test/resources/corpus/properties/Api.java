package app;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.graphql.annotation.*;
import org.jspecify.annotations.*;

@Introspected
abstract class Item {
    private String id;

    @GraphQLId public @NonNull String getId() { return id; }
    public void setId(@NonNull String id) { this.id = id; }
}

@Introspected
class Book extends Item {
    private boolean active;
    private String aName;
    private String URL;

    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public @NonNull String getaName() { return aName; }
    public void setaName(@NonNull String aName) { this.aName = aName; }
    public @Nullable String getURL() { return URL; }
    public void setURL(@Nullable String URL) { this.URL = URL; }
}

@Introspected
record Values(boolean isOpen, @Nullable Boolean isSold, byte b, short s, long l, float f, char c, java.util.@NonNull UUID uuid) {}

@GraphQLApi
class Api {
    @Query @Nullable Book book(@Nullable Book input) { return null; }
    @Query @Nullable Values values(@Nullable Values input) { return null; }
}
