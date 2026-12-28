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
import jakarta.annotation.security.PermitAll;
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

/**
 * An access annotation of an application, which can be given to a parameter or a field.
 */
@Retention(RetentionPolicy.RUNTIME)
@RolesAllowed("ADMIN")
@interface OnlyAdmins {
}

interface Contract {
    @RolesAllowed("ADMIN")
    String getContent();
}

class Safe implements Contract {
    @Override
    public String getContent() {
        return "gold";
    }

    public String getLabel() {
        return "safe";
    }
}

interface DefaultContract {
    @RolesAllowed("ADMIN")
    default String getContent() {
        return "gold";
    }
}

class Heir implements DefaultContract {
}

class Box {
    private final String label;
    private final String content;

    Box(String label, @OnlyAdmins String content) {
        this.label = label;
        this.content = content;
    }

    public String getLabel() {
        return label;
    }

    public String getContent() {
        return content;
    }
}

class SmallBox extends Box {
    SmallBox(String label, String content) {
        super(label, content);
    }
}

class Drawer {
    @OnlyAdmins
    private final String content;

    Drawer(String content) {
        this.content = content;
    }

    public String getContent() {
        return content;
    }
}

class DeepDrawer extends Drawer {
    DeepDrawer(String content) {
        super(content);
    }
}

@OnlyAdmins
class Vault {
    public String getContent() {
        return "gold";
    }
}

class BankVault extends Vault {
}

record Purse(@OnlyAdmins String content, String label) {
}

class Crate {
    private final String content = "straw";

    public String getContent() {
        return content;
    }
}

record Parcel(String content) {
}

@Introspected
class PlainSafe {
    public String getContent() {
        return "gold";
    }
}

class PlainSubtype extends PlainSafe {
}

@RolesAllowed("ADMIN")
class LockedSafe extends PlainSafe {
}

class Chest extends PlainSafe {
    private final String content;

    Chest(@OnlyAdmins String content) {
        this.content = content;
    }

    @Override
    public String getContent() {
        return content;
    }
}

@Introspected
class OpenSafe {
    @PermitAll
    public String getContent() {
        return "gold";
    }
}

@RolesAllowed("ADMIN")
class LockedOpenSafe extends OpenSafe {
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
