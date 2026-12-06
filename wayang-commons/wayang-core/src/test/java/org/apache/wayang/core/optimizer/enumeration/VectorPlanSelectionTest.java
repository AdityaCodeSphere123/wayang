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

package org.apache.wayang.core.optimizer.enumeration;

import org.apache.wayang.core.optimizer.costs.ObjectiveSettings;
import org.apache.wayang.core.optimizer.costs.VectorCost;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertSame;

class VectorPlanSelectionTest {

    private static final double INF = Double.POSITIVE_INFINITY;

    private static final VectorCost FAST = new VectorCost(10, 100);
    private static final VectorCost MID = new VectorCost(20, 40);
    private static final VectorCost CHEAP = new VectorCost(50, 10);
    private static final List<VectorCost> FRONT = Arrays.asList(FAST, MID, CHEAP);

    private static VectorCost pick(List<VectorCost> plans, double budget, double deadline, double wL, double wM) {
        return VectorPlanSelection.pick(plans, cost -> cost, new ObjectiveSettings(0, budget, deadline, wL, wM), (a, b) -> 0);
    }

    @Test
    void weightsSelectTheExtremes() {
        assertSame(FAST, pick(FRONT, INF, INF, 1, 0));
        assertSame(CHEAP, pick(FRONT, INF, INF, 0, 1));
    }

    @Test
    void weightsAreNormalized() {
        // FAST: 1 + 10 = 11, MID: 2 + 4 = 6, CHEAP: 5 + 1 = 6 -> tie, broken towards the faster plan.
        assertSame(MID, pick(FRONT, INF, INF, 1, 1));
    }

    @Test
    void budgetGivesTheFastestAffordablePlan() {
        assertSame(MID, pick(FRONT, 50, INF, 1, 0));
    }

    @Test
    void deadlineGivesTheCheapestPlanThatIsFastEnough() {
        assertSame(MID, pick(FRONT, INF, 30, 0, 1));
    }

    @Test
    void infeasibleBoundsFallBackToTheLeastViolation() {
        assertSame(CHEAP, pick(FRONT, 5, INF, 1, 0));
        assertSame(FAST, pick(FRONT, INF, 5, 0, 1));
    }

    @Test
    void latencyTiesGoToTheCheaperPlan() {
        final VectorCost dear = new VectorCost(10, 100), cheap = new VectorCost(10, 50);
        assertSame(cheap, pick(Arrays.asList(dear, cheap), INF, INF, 1, 0));
    }
}
