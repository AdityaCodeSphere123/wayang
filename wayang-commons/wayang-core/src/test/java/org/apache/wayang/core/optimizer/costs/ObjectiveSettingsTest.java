/*
 * Licensed to the Apache Software Foundation (ASF) under one
 * or more contributor license agreements.  See the NOTICE file
 * distributed with this work for additional information
 * regarding copyright ownership.  The ASF licenses this file
 * to you under the Apache License, Version 2.0 (the
 * "License"); you may not use this file except in compliance
 * with the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.apache.wayang.core.optimizer.costs;

import org.apache.wayang.core.api.Configuration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ObjectiveSettingsTest {

    @Test
    void vectorCostDominance() {
        final VectorCost a = new VectorCost(1, 1);
        assertTrue(a.dominates(new VectorCost(1, 2)));
        assertTrue(a.dominates(new VectorCost(2, 2)));
        assertFalse(a.dominates(new VectorCost(1, 1)));
        assertFalse(a.dominates(new VectorCost(0, 5)));
    }

    @Test
    void vectorCostSanitizesBrokenEstimates() {
        final VectorCost cost = new VectorCost(Double.NaN, -3);
        assertEquals(Double.POSITIVE_INFINITY, cost.getLatency());
        assertEquals(0d, cost.getMonetary());
    }

    @Test
    void defaultsMeanExactFastestUnbounded() {
        final ObjectiveSettings settings = ObjectiveSettings.of(new Configuration());
        assertEquals(0d, settings.getEpsilon());
        assertEquals(1d, settings.getLatencyWeight());
        assertEquals(0d, settings.getMonetaryWeight());
        assertFalse(settings.hasConstraints());
    }

    @Test
    void readsConfiguration() {
        final Configuration configuration = new Configuration();
        configuration.setProperty(ObjectiveSettings.EPSILON, "0.1");
        configuration.setProperty(ObjectiveSettings.BUDGET, "50");
        configuration.setProperty(ObjectiveSettings.DEADLINE, "-1");
        final ObjectiveSettings settings = ObjectiveSettings.of(configuration);
        assertEquals(0.1, settings.getEpsilon());
        assertEquals(50d, settings.getBudget());
        assertEquals(Double.POSITIVE_INFINITY, settings.getDeadline(), "a negative bound means no bound");
        assertTrue(settings.isFeasible(new VectorCost(1e9, 50)));
        assertFalse(settings.isFeasible(new VectorCost(1, 51)));
    }

    @Test
    void stepEpsilonCompoundsToTheTarget() {
        final ObjectiveSettings settings = new ObjectiveSettings(0.1, Double.POSITIVE_INFINITY, Double.POSITIVE_INFINITY, 1, 0);
        assertEquals(1.1, Math.pow(1 + settings.stepEpsilon(20), 20), 1e-12);
        assertEquals(0.1, settings.stepEpsilon(1), 1e-12);
        assertEquals(0d, new ObjectiveSettings(0, 0, 0, 1, 0).stepEpsilon(20));
    }

    @Test
    void costModelPropertySwitchesTheModel() {
        final Configuration configuration = new Configuration();
        configuration.setProperty("wayang.core.optimizer.cost.model", "vector");
        assertInstanceOf(VectorEstimatableCost.class, configuration.getCostModel());
        configuration.setProperty("wayang.core.optimizer.cost.model", "default");
        assertFalse(configuration.getCostModel() instanceof VectorEstimatableCost);
    }
}
