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

import io.micronaut.aop.Intercepted;
import io.micronaut.context.ApplicationContext;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.graphql.binding.PropertyAccess;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The access annotations of types that the GraphQL annotation processor did not check, as those of
 * the tests, which are looked for by reflection. A native image finds them too, though the types are
 * not registered for reflection here.
 */
class ReflectedAccessTest {

    @Test
    void theAnnotationOfAnInterfaceRestrictsAProperty() {
        assertEquals("gold", new Safe().getContent());
        assertTrue(PropertyAccess.isRestricted(Safe.class, "content", null));
        assertFalse(PropertyAccess.isRestricted(Safe.class, "label", null));
        assertEquals("gold", new Heir().getContent());
        assertTrue(PropertyAccess.isRestricted(Heir.class, "content", null));
    }

    @Test
    void theAnnotationOfAConstructorParameterOfASuperclassRestrictsAProperty() {
        assertEquals("gold", new SmallBox("box", "gold").getContent());
        assertTrue(PropertyAccess.isRestricted(SmallBox.class, "content", null));
        assertFalse(PropertyAccess.isRestricted(SmallBox.class, "label", null));
    }

    @Test
    void theAnnotationOfAFieldOfASuperclassRestrictsAProperty() {
        assertEquals("gold", new DeepDrawer("gold").getContent());
        assertTrue(PropertyAccess.isRestricted(DeepDrawer.class, "content", null));
    }

    @Test
    void theAnnotationOfASuperclassRestrictsAProperty() {
        assertEquals("gold", new BankVault().getContent());
        assertTrue(PropertyAccess.isRestricted(BankVault.class, "content", null));
    }

    @Test
    void theAnnotationOfARecordComponentRestrictsAProperty() {
        assertEquals("gold", new Purse("gold", "purse").content());
        assertTrue(PropertyAccess.isRestricted(Purse.class, "content", null));
        assertFalse(PropertyAccess.isRestricted(Purse.class, "label", null));
    }

    @Test
    void aTypeWithoutAnnotationsHasNoRestrictedProperty() {
        assertEquals("straw", new Crate().getContent());
        assertFalse(PropertyAccess.isRestricted(Crate.class, "content", null));
        assertEquals("books", new Parcel("books").content());
        assertFalse(PropertyAccess.isRestricted(Parcel.class, "content", null));
    }

    @Test
    void theAnnotationsThatAreCheckedWithThePropertyOfTheSupertypeDoNotCount() {
        assertEquals("gold", new PlainSubtype().getContent());
        assertFalse(PropertyAccess.isRestricted(PlainSubtype.class, "content", content(PlainSafe.class)));
    }

    @Test
    void theAnnotationOfThePropertyOfTheSupertypeTakesPrecedenceOverThatOfAType() {
        assertEquals("gold", new LockedOpenSafe().getContent());
        assertFalse(PropertyAccess.isRestricted(LockedOpenSafe.class, "content", content(OpenSafe.class)));
        assertEquals("gold", new LockedSafe().getContent());
        assertTrue(PropertyAccess.isRestricted(LockedSafe.class, "content", content(PlainSafe.class)));
    }

    @Test
    void theAnnotationOfAConstructorParameterOfASubtypeRestrictsAPropertyOfItsSupertype() {
        assertEquals("gold", new Chest("gold").getContent());
        assertTrue(PropertyAccess.isRestricted(Chest.class, "content", content(PlainSafe.class)));
    }

    @Test
    void aProxyHasNoAnnotationsToLookFor() {
        try (ApplicationContext context = ApplicationContext.run()) {
            AdvisedSafe safe = context.getBean(AdvisedSafe.class);
            assertInstanceOf(Intercepted.class, safe);
            assertEquals("gold", safe.getContent());
            assertFalse(PropertyAccess.isRestricted(safe.getClass(), "content", content(AdvisedSafe.class)));
        }
    }

    private static BeanProperty<?, ?> content(Class<?> type) {
        return BeanIntrospection.getIntrospection(type).getRequiredProperty("content", String.class);
    }
}
