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

import org.jboss.arquillian.container.spi.ConfigurationException;
import org.jboss.arquillian.container.spi.client.container.ContainerConfiguration;

/**
 * The configuration of the {@link MicronautDeployableContainer}, which the TCK leaves to its
 * defaults: the server listens on a random port.
 */
public class MicronautContainerConfiguration implements ContainerConfiguration {

    private int port = -1;

    /**
     * @return the port of the server, or {@code -1} for a random port
     */
    public int getPort() {
        return port;
    }

    /**
     * @param port the port of the server, or {@code -1} for a random port
     */
    public void setPort(int port) {
        this.port = port;
    }

    @Override
    public void validate() throws ConfigurationException {
        if (port < -1 || port > 65535) {
            throw new ConfigurationException("Invalid port " + port);
        }
    }
}
