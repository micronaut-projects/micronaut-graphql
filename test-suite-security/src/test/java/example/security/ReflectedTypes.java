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

import io.micronaut.aop.Around;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.core.annotation.Introspected;
import jakarta.annotation.security.RolesAllowed;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * The types of {@link ReflectedAccessTest}. They are not nested in it, as the native test support
 * registers a test with its nested types for reflection.
 */
final class ReflectedTypes {
    private ReflectedTypes() {
    }
}

interface RegisteredContract {
    @RolesAllowed("ADMIN")
    String getContent();
}

interface Contract {
    @RolesAllowed("ADMIN")
    String getContent();
}

interface SoleContract {
    @RolesAllowed("ADMIN")
    String getContent();
}

@Introspected
class RegisteredSafe implements RegisteredContract {
    @Override
    public String getContent() {
        return "gold";
    }

    public String getLabel() {
        return "safe";
    }
}

@Introspected
class Safe implements Contract {
    @Override
    public String getContent() {
        return "gold";
    }
}

// its interface is not registered
@Introspected
class SoleRegisteredSafe implements SoleContract {
    @Override
    public String getContent() {
        return "gold";
    }
}

@Introspected
class UnregisteredSafe {
    public String getContent() {
        return "gold";
    }
}

class RegisteredSubtype extends UnregisteredSafe {
}

@Around
@Retention(RetentionPolicy.RUNTIME)
@interface Advised {
}

@Prototype
@Advised
@Introspected
class AdvisedSafe {
    public String getContent() {
        return "gold";
    }
}
