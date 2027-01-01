/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package example.security;

import io.micronaut.context.annotation.AliasFor;
import io.micronaut.core.annotation.Introspected;
import jakarta.annotation.security.RolesAllowed;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * The types of {@link IntrospectedAccessTest}. They are not nested in it, as the native test support
 * registers a test with its nested types for reflection.
 */
final class IntrospectedTypes {
    private IntrospectedTypes() {
    }
}

/**
 * An access annotation of an application that is told its roles.
 */
@Retention(RetentionPolicy.RUNTIME)
@interface Only {
    @AliasFor(annotation = RolesAllowed.class, member = "value")
    String[] roles();
}

@Introspected
@RolesAllowed("USER")
class Strongbox {
    @OnlyAdmins
    public String getContent() {
        return "gold";
    }
}

@Introspected
@RolesAllowed("USER")
class Coffer {
    @Only(roles = "ADMIN")
    public String getContent() {
        return "gold";
    }
}

interface Counter {
    @RolesAllowed("USER")
    String getContent();
}

@Introspected
@RolesAllowed("USER")
class Till implements Counter {
    @Override
    public String getContent() {
        return "gold";
    }
}

interface Hoard {
    @Only(roles = "ADMIN")
    String getContent();
}

@Introspected
@RolesAllowed("USER")
class Stash implements Hoard {
    @Override
    public String getContent() {
        return "gold";
    }
}
