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
package io.micronaut.graphql.binding;

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Getters of types that are not public, as no type of Groovy is, and those that the Java compiler adds to a
 * class to call them, unlike the one of Groovy.
 */
final class BridgedGetters {

    private BridgedGetters() {
    }

    /**
     * Unlike the annotation it is annotated with, it may be on a field.
     */
    @Retention(RetentionPolicy.RUNTIME)
    @PermitAll
    @interface Everyone {
    }

    static class Hidden {
        @Everyone
        private final String label = "label";

        public String getLabel() {
            return label;
        }

        public String getContent() {
            return "gold";
        }
    }

    @RolesAllowed("ADMIN")
    public static class LockedWithBridge extends Hidden {
        @Everyone
        private final String content = "straw";
    }

    public abstract static class Generic<T> {
        @Everyone
        private final T label;

        Generic(T label) {
            this.label = label;
        }

        public T getLabel() {
            return label;
        }

        public String getContent() {
            return "gold";
        }
    }

    /**
     * A record that has the introspection that an annotation of another type makes, which calls its accessors.
     *
     * @param content what an administrator may read
     * @param label   what everyone may read
     */
    @RolesAllowed("ADMIN")
    public record LockedRecord(String content, String label) {

        public LockedRecord() {
            this("gold", "label");
        }

        @Everyone
        @Override
        public String label() {
            return label;
        }
    }

    /**
     * Has the introspection that an annotation of another type makes.
     */
    @RolesAllowed("ADMIN")
    public static class LockedElsewhere {
        public String content = "gold";

        @Everyone
        public String label = "label";

        @Everyone
        public String getContent() {
            return "straw";
        }
    }

    interface HiddenInterface {
        @Everyone
        default String getContent() {
            return "straw";
        }
    }

    @RolesAllowed("ADMIN")
    static class LockedWithHiddenInterface implements HiddenInterface {
        private final String content = "gold";

        @Everyone
        public String getLabel() {
            return "label";
        }

        @Override
        public String toString() {
            return content;
        }
    }

    interface HiddenGetter {
        @Everyone
        default String getLabel() {
            return "label";
        }
    }

    @RolesAllowed("ADMIN")
    public static class LockedWithHiddenGetter implements HiddenGetter {
        public final int label = 1;
    }

    @RolesAllowed("ADMIN")
    static class HiddenWithGetter {
        public final int label = 1;

        @Everyone
        public String getLabel() {
            return "label";
        }
    }

    @RolesAllowed("ADMIN")
    static class HiddenWithAccessor {
        public final String label = "label";

        @Everyone
        public String label() {
            return label;
        }
    }

    public interface WithGetter {
        @Everyone
        default String getLabel() {
            return "label";
        }
    }

    @RolesAllowed("ADMIN")
    static class HiddenWithGetterOfInterface implements WithGetter {
        public final int label = 1;
    }

    abstract static class OfPackage {
        @Everyone
        abstract String getLabel();
    }

    @RolesAllowed("ADMIN")
    public static class LockedInPackage extends OfPackage {
        @Override
        public String getLabel() {
            return "label";
        }
    }

    @RolesAllowed("ADMIN")
    public static class LockedWithFieldOfOtherType {
        private final int label = 1;

        @Everyone
        String getLabel() {
            return "label " + label;
        }
    }

    public interface Labelled {
        String getLabel();
    }

    @RolesAllowed("ADMIN")
    public static class LockedWithGeneric extends Generic<String> implements Labelled {
        public LockedWithGeneric() {
            super("label");
        }
    }
}
