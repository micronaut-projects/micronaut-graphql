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

import io.micronaut.core.util.NativeImageUtils;
import io.micronaut.graphql.binding.PropertyAccess;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The access annotations of types that the GraphQL annotation processor did not check, as those of
 * the tests, which are looked for by reflection. In a native image, reflect-config.json registers
 * those that are named "Registered".
 */
class ReflectedAccessTest {

    @Test
    void theAnnotationOfAnInterfaceRestrictsAProperty() {
        assertTrue(PropertyAccess.isRestricted(RegisteredSafe.class, "content"));
        // registering a class registers the methods that it overrides, too
        assertTrue(PropertyAccess.isRestricted(SoleRegisteredSafe.class, "content"));
        assertFalse(PropertyAccess.isRestricted(RegisteredSafe.class, "label"));
        // and those that it inherits
        assertTrue(PropertyAccess.isRestricted(RegisteredHeir.class, "content"));
    }

    @Test
    void aClassWithSomeMembersRegisteredHasAllOfThem() {
        assertTrue(PropertyAccess.isRestricted(RegisteredByConstructors.class, "content"));
        assertEquals("gold", new RegisteredByConstructors().getContent());
    }

    @Test
    void theAnnotationOfAConstructorParameterOfASuperclassRestrictsAProperty() {
        assertTrue(PropertyAccess.isRestricted(RegisteredBoxSubtype.class, "content"));
        assertFalse(PropertyAccess.isRestricted(RegisteredBoxSubtype.class, "label"));
    }

    @Test
    void anAnnotationThatCannotBeLookedForIsNotTakenForMissing() {
        if (NativeImageUtils.inImageRuntimeCode()) {
            assertThrows(LinkageError.class, () -> PropertyAccess.isRestricted(Safe.class, "content"));
        } else {
            assertTrue(PropertyAccess.isRestricted(Safe.class, "content"));
        }
        assertEquals("gold", new Safe().getContent());
        assertEquals("gold", new SoleRegisteredSafe().getContent());
        assertEquals("gold", new RegisteredHeir().getContent());
        assertEquals("gold", new RegisteredBoxSubtype("box", "gold").getContent());
    }

    @Test
    void aSuperclassThatIsNotRegisteredIsNotTakenForOneWithoutAnnotations() {
        assertEquals("gold", new RegisteredDrawerSubtype("gold").getContent());
        if (NativeImageUtils.inImageRuntimeCode()) {
            // the methods of the superclass are there, but neither its fields nor its constructors
            assertThrows(LinkageError.class, () -> PropertyAccess.isRestricted(RegisteredDrawerSubtype.class, "content"));
        } else {
            assertTrue(PropertyAccess.isRestricted(RegisteredDrawerSubtype.class, "content"));
        }
    }
}
