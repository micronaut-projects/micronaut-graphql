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
package io.micronaut.graphql.tck;

import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.context.Initialized;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Singleton;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;

/**
 * Emulates the one CDI event that the TCK's applications observe: the initialization of the
 * application scope, which loads their data. A bean of the applications is given the event when
 * Micronaut creates it, through its observer method, called by reflection as CDI would call it.
 */
@Singleton
final class ApplicationInitializedEvents implements BeanCreatedEventListener<Object> {

    private static final String TCK_APPS = "org.eclipse.microprofile.graphql.tck.apps.";

    @Override
    public Object onCreated(BeanCreatedEvent<Object> event) {
        Object bean = event.getBean();
        if (!bean.getClass().getName().startsWith(TCK_APPS)) {
            return bean;
        }
        for (Class<?> type = bean.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            for (Method method : type.getDeclaredMethods()) {
                if (observesApplicationInitialized(method)) {
                    invoke(bean, method);
                }
            }
        }
        return bean;
    }

    private static boolean observesApplicationInitialized(Method method) {
        if (method.getParameterCount() != 1) {
            return false;
        }
        Parameter parameter = method.getParameters()[0];
        Initialized initialized = parameter.getAnnotation(Initialized.class);
        return parameter.isAnnotationPresent(Observes.class)
            && initialized != null
            && initialized.value() == ApplicationScoped.class;
    }

    private static void invoke(Object bean, Method method) {
        try {
            method.setAccessible(true);
            method.invoke(bean, new Object());
        } catch (InvocationTargetException e) {
            throw new IllegalStateException("The observer " + method + " failed", e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("Unable to call the observer " + method, e);
        }
    }
}
