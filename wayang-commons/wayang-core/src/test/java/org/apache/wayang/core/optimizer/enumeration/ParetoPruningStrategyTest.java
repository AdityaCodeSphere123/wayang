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

import org.apache.wayang.core.api.Configuration;
import org.apache.wayang.core.optimizer.OptimizationContext;
import org.apache.wayang.core.optimizer.costs.ObjectiveSettings;
import org.apache.wayang.core.optimizer.costs.VectorCost;
import org.apache.wayang.core.plan.wayangplan.ExecutionOperator;
import org.apache.wayang.core.platform.Platform;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ParetoPruningStrategyTest {

    private final OptimizationContext optimizationContext = mock(OptimizationContext.class);

    private final Platform java = mock(Platform.class), spark = mock(Platform.class);

    private final ExecutionOperator interfaceOperator = mock(ExecutionOperator.class);

    private int nextId = 0;

    private PlanImplementation plan(Platform platform, double latency, double monetary) {
        final PlanImplementation plan = mock(PlanImplementation.class);
        when(plan.getOptimizationContext()).thenReturn(this.optimizationContext);
        when(plan.getUtilizedPlatforms()).thenReturn(Collections.singleton(platform));
        when(plan.getInterfaceOperators()).thenReturn(Collections.singletonList(this.interfaceOperator));
        when(plan.getVectorCostEstimate(true)).thenReturn(new VectorCost(latency, monetary));
        when(plan.getDeterministicIdentifier()).thenReturn("plan-" + this.nextId++);
        return plan;
    }

    private static Set<PlanImplementation> prune(Configuration configuration, PlanImplementation... plans) {
        final Collection<PlanImplementation> current = new ArrayList<>(Arrays.asList(plans));
        final PlanEnumeration enumeration = mock(PlanEnumeration.class);
        when(enumeration.getPlanImplementations()).thenReturn(current);
        final ParetoPruningStrategy strategy = new ParetoPruningStrategy();
        strategy.configure(configuration);
        strategy.prune(enumeration);
        return new HashSet<>(current);
    }

    @Test
    void keepsTheFrontOfEachGroup() {
        final PlanImplementation fast = plan(this.java, 1, 10), cheap = plan(this.java, 10, 1);
        final PlanImplementation dominated = plan(this.java, 10, 10);
        // Dominated by "fast", but it uses another platform and thus has different completions: must stay.
        final PlanImplementation otherGroup = plan(this.spark, 20, 20);

        assertEquals(new HashSet<>(Arrays.asList(fast, cheap, otherGroup)),
                prune(new Configuration(), fast, cheap, dominated, otherGroup));
    }

    @Test
    void dropsPlansThatAlreadyBreakTheBudget() {
        final Configuration configuration = new Configuration();
        configuration.setProperty(ObjectiveSettings.BUDGET, "5");
        final PlanImplementation fastButDear = plan(this.java, 1, 10), cheap = plan(this.java, 10, 1);

        assertEquals(Collections.singleton(cheap), prune(configuration, fastButDear, cheap));
    }

    @Test
    void keepsTheFrontWhenNoPlanOfTheGroupIsFeasible() {
        final Configuration configuration = new Configuration();
        configuration.setProperty(ObjectiveSettings.BUDGET, "0.5");
        final PlanImplementation fast = plan(this.java, 1, 10), cheap = plan(this.java, 10, 1);

        assertEquals(new HashSet<>(List.of(fast, cheap)), prune(configuration, fast, cheap));
    }
}
