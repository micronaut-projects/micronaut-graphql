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

import jakarta.annotation.security.PermitAll;
import jakarta.annotation.security.RolesAllowed;

/**
 * Accounts of classes that are not introspected, though their supertypes are. In Java, as the
 * annotation processor does not process the Java classes of the tests, while it introspects a Groovy
 * class whose supertype is introspected.
 */
public final class UnintrospectedAccounts {

    private UnintrospectedAccounts() {
    }

    /**
     * Restricts a getter that it overrides.
     */
    public static class RestrictedBalance extends SecuredPropertySpec.OpenAccount {

        public RestrictedBalance(String owner, Integer balance) {
            super(owner, balance);
        }

        @Override
        @RolesAllowed("ADMIN")
        public Integer getBalance() {
            return super.getBalance();
        }
    }

    /**
     * Restricts a property on the parameter of its constructor.
     */
    public static class Constructed extends SecuredPropertySpec.OpenAccount {

        public Constructed(String owner, @SecuredPropertySpec.AdminOnly Integer balance) {
            super(owner, balance);
        }
    }

    /**
     * Restricts its properties, except one.
     */
    @RolesAllowed("ADMIN")
    public static class Restricted extends SecuredPropertySpec.OpenAccount {

        public Restricted(String owner, Integer balance) {
            super(owner, balance);
        }

        @Override
        @PermitAll
        public String getOwner() {
            return super.getOwner();
        }
    }

    /**
     * Restricts a getter that it implements.
     */
    public static class RestrictedOwned implements SecuredPropertySpec.OwnedAccount {

        private final String owner;
        private final Integer balance;

        public RestrictedOwned(String owner, Integer balance) {
            this.owner = owner;
            this.balance = balance;
        }

        @Override
        public String getOwner() {
            return owner;
        }

        @Override
        @RolesAllowed("ADMIN")
        public Integer getBalance() {
            return balance;
        }
    }

    /**
     * Inherits a restriction from an interface that its superclass does not implement.
     */
    public static class InheritingOpen extends SecuredPropertySpec.OpenAccount implements SecuredPropertySpec.HasBalance {

        public InheritingOpen(String owner, Integer balance) {
            super(owner, balance);
        }
    }

    /**
     * Restricts its properties to another role than its superclass does.
     */
    @RolesAllowed("AUDITOR")
    public static class Audited extends SecuredPropertySpec.LockedAccount {

        public Audited(String owner, Integer balance) {
            super(owner, balance);
        }
    }

    /**
     * Adds nothing to a class that restricts a property.
     */
    public static class Plain extends SecuredPropertySpec.Account {

        public Plain(String owner, Integer balance) {
            super(owner, balance);
        }
    }

    /**
     * Adds nothing to a class that restricts its properties.
     */
    public static class PlainLocked extends SecuredPropertySpec.LockedAccount {

        public PlainLocked(String owner, Integer balance) {
            super(owner, balance);
        }
    }

    /**
     * Adds nothing to a class that restricts its properties with an inherited annotation.
     */
    public static class PlainSecured extends SecuredPropertySpec.SecuredAccount {

        public PlainSecured(String owner, Integer balance) {
            super(owner, balance);
        }
    }

    /**
     * Permits everyone to read a property that its superclass restricts.
     */
    public static class Permitted extends SecuredPropertySpec.Account {

        public Permitted(String owner, Integer balance) {
            super(owner, balance);
        }

        @Override
        @PermitAll
        public Integer getBalance() {
            return super.getBalance();
        }
    }

    /**
     * Restricts its properties, and does not read the field that everyone may read with a getter that it overrides.
     */
    @RolesAllowed("ADMIN")
    public static class OverridingPermitted extends SecuredPropertySpec.PermittedFieldAccount {

        private final Integer balance;

        public OverridingPermitted(String owner, Integer balance) {
            super(owner, 0);
            this.balance = balance;
        }

        @Override
        @PermitAll
        public String getOwner() {
            return super.getOwner();
        }

        @Override
        public Integer getBalance() {
            return balance;
        }
    }

    /**
     * Restricts its properties to another role than the field is that it does not read.
     */
    @RolesAllowed("AUDITOR")
    public static class OverridingRestricted extends SecuredPropertySpec.RestrictedFieldAccount {

        private final Integer balance;

        public OverridingRestricted(String owner, Integer balance) {
            super(owner, 0);
            this.balance = balance;
        }

        @Override
        @PermitAll
        public String getOwner() {
            return super.getOwner();
        }

        @Override
        public Integer getBalance() {
            return balance;
        }
    }

    /**
     * Restricts its properties, and overrides a getter that its superclass permits everyone to call.
     */
    @RolesAllowed("ADMIN")
    public static class OverridingAnonymous extends SecuredPropertySpec.AnonymousAccount {

        public OverridingAnonymous(String owner, Integer balance) {
            super(owner, balance);
        }

        @Override
        public Integer getBalance() {
            return super.getBalance();
        }
    }

    /**
     * Restricts its properties to another role than its superclass does a getter.
     */
    @RolesAllowed("AUDITOR")
    public static class AuditedAccount extends SecuredPropertySpec.Account {

        public AuditedAccount(String owner, Integer balance) {
            super(owner, balance);
        }

        @Override
        @PermitAll
        public String getOwner() {
            return super.getOwner();
        }
    }

    /**
     * Overrides a getter of its superclass, whose annotation a method does not inherit.
     */
    @RolesAllowed("AUDITOR")
    public static class OverridingAccount extends SecuredPropertySpec.Account {

        public OverridingAccount(String owner, Integer balance) {
            super(owner, balance);
        }

        @Override
        @PermitAll
        public String getOwner() {
            return super.getOwner();
        }

        @Override
        public Integer getBalance() {
            return super.getBalance();
        }
    }

    /**
     * Restricts its properties to the role that its superclass does, which its annotation does not inherit.
     */
    @RolesAllowed("ADMIN")
    public static class LockedAlike extends SecuredPropertySpec.LockedAccount {

        public LockedAlike(String owner, Integer balance) {
            super(owner, balance);
        }
    }

    /**
     * Restricts its properties, one of which everyone may read for the compiler only.
     */
    @RolesAllowed("ADMIN")
    public static class RestrictedCompiled extends SecuredPropertySpec.CompiledAccount {

        public RestrictedCompiled(String owner, Integer balance) {
            super(owner, balance);
        }

        @Override
        @PermitAll
        public String getOwner() {
            return super.getOwner();
        }
    }

    /**
     * Overrides a getter that everyone may call for the compiler only.
     */
    @RolesAllowed("ADMIN")
    public static class OverridingCompiled extends SecuredPropertySpec.CompiledAccount {

        public OverridingCompiled(String owner, Integer balance) {
            super(owner, balance);
        }

        @Override
        @PermitAll
        public String getOwner() {
            return super.getOwner();
        }

        @Override
        public Integer getBalance() {
            return super.getBalance();
        }
    }

    /**
     * Restricts its properties, one of which its superclass permits everyone to read.
     */
    @RolesAllowed("ADMIN")
    public static class RestrictedAnonymous extends SecuredPropertySpec.AnonymousAccount {

        public RestrictedAnonymous(String owner, Integer balance) {
            super(owner, balance);
        }
    }
}
