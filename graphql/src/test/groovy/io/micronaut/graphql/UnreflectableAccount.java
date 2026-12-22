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
package io.micronaut.graphql;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Not introspected, and with a method whose return type {@link UnreflectableAccounts} keeps
 * its class loader from loading, as a native image cannot reflect a type that is not registered for
 * reflection. A Java class, as Groovy would reflect the methods of a class of its own to make it.
 */
public class UnreflectableAccount implements HasOpenBalance {

    @Override
    public Integer getBalance() {
        Calls.COUNT.incrementAndGet();
        return 1;
    }

    public Unloadable unloadable() {
        return null;
    }

    /**
     * The calls of the getter, in a class of its own that the class loader of the test loads, as
     * the class loader that defines the account has a copy of its static fields.
     */
    public static final class Calls {

        /**
         * The calls of the getter.
         */
        public static final AtomicInteger COUNT = new AtomicInteger();

        private Calls() {
        }
    }

    /**
     * The type that cannot be loaded.
     */
    public static class Unloadable {
    }
}
