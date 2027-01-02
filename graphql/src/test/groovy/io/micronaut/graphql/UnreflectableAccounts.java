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

import java.io.IOException;
import java.io.InputStream;
import java.util.List;

/**
 * Makes accounts of a class that a class loader defines that cannot load the type of one of its
 * methods, in a class of its own, as the class loader also defines the account.
 */
public final class UnreflectableAccounts {

    private UnreflectableAccounts() {
    }

    /**
     * @return an account of a class that a class loader defines that cannot load the type of one
     * of its methods, in a list, so that Groovy does not see the account itself
     */
    public static List<Object> accounts() throws ReflectiveOperationException {
        return List.of(loaded().getDeclaredConstructor().newInstance());
    }

    /**
     * @return the class of the accounts
     */
    public static Class<?> loaded() throws ClassNotFoundException {
        return Class.forName(UnreflectableAccount.class.getName(), false, LOADER);
    }

    private static final ClassLoader LOADER = new WithoutClassLoader(UnreflectableAccounts.class.getClassLoader());

    /**
     * Defines {@link UnreflectableAccount} itself, and cannot load {@link UnreflectableAccount.Unloadable}.
     */
    private static final class WithoutClassLoader extends ClassLoader {

        WithoutClassLoader(ClassLoader parent) {
            super(parent);
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(UnreflectableAccount.Unloadable.class.getName())) {
                throw new ClassNotFoundException(name);
            }
            if (!name.equals(UnreflectableAccount.class.getName())) {
                return super.loadClass(name, resolve);
            }
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                if (loaded == null) {
                    try (InputStream input = getParent().getResourceAsStream(name.replace('.', '/') + ".class")) {
                        byte[] bytes = input.readAllBytes();
                        loaded = defineClass(name, bytes, 0, bytes.length);
                    } catch (IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
                return loaded;
            }
        }
    }
}
