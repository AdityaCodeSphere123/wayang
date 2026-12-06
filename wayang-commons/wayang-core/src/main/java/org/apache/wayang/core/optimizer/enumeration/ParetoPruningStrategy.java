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
import org.apache.wayang.core.api.Job;
import org.apache.wayang.core.optimizer.costs.ObjectiveSettings;
import org.apache.wayang.core.optimizer.costs.VectorCost;
import org.apache.wayang.core.plan.wayangplan.ExecutionOperator;
import org.apache.wayang.core.plan.wayangplan.PlanTraversal;
import org.apache.wayang.core.platform.Platform;
import org.apache.wayang.core.util.Tuple;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Multi-objective counterpart of {@link LatentOperatorPruningStrategy}: instead of the single cheapest plan, it keeps
 * the Pareto front over {@code (latency, monetary)} of every group of plans with the same platforms and the same
 * open interface operators.
 *
 * <p><b>Soundness.</b> Plans in one group are completed by the same suffixes, and the cost vector is additive, so if
 * {@code p} dominates {@code q} then {@code p + s} dominates {@code q + s} for every suffix {@code s}. Likewise, costs
 * only grow as a plan is extended, so a plan that already exceeds the budget or the deadline is dropped (unless its
 * whole group does, so that the final pick can still fall back to the least-violating plan).</p>
 *
 * <p><b>Approximation.</b> With {@code objectives.epsilon > 0}, each prune keeps a {@code (1 + ε_step)}-approximate
 * front. Errors multiply along a plan, so {@code ε_step} is chosen such that {@code (1 + ε_step)^k = 1 + ε}, where
 * {@code k} (the number of operators of the job) bounds the prunes a plan goes through.</p>
 */
public class ParetoPruningStrategy implements PlanEnumerationPruningStrategy {

    private ObjectiveSettings settings;

    private Job job;

    private double stepEpsilon;

    @Override
    public void configure(Configuration configuration) {
        this.settings = ObjectiveSettings.of(configuration);
        this.job = null;
    }

    @Override
    public void prune(PlanEnumeration planEnumeration) {
        final Collection<PlanImplementation> plans = planEnumeration.getPlanImplementations();
        if (plans.size() < 2) return;
        final double epsilon = this.getStepEpsilon(plans.iterator().next().getOptimizationContext().getJob());

        final Map<Tuple<Set<Platform>, Set<ExecutionOperator>>, List<PlanImplementation>> groups = plans.stream()
                .collect(Collectors.groupingBy(ParetoPruningStrategy::getGroup, LinkedHashMap::new, Collectors.toList()));
        final List<PlanImplementation> survivors = new ArrayList<>();
        for (List<PlanImplementation> group : groups.values()) {
            survivors.addAll(this.pruneGroup(group, epsilon));
        }
        plans.clear();
        plans.addAll(survivors);
    }

    private List<PlanImplementation> pruneGroup(List<PlanImplementation> group, double epsilon) {
        final Map<PlanImplementation, VectorCost> costs = new IdentityHashMap<>();
        group.forEach(plan -> costs.put(plan, plan.getVectorCostEstimate(true)));

        List<PlanImplementation> candidates = group;
        if (this.settings.hasConstraints()) {
            final List<PlanImplementation> feasible = group.stream()
                    .filter(plan -> this.settings.isFeasible(costs.get(plan)))
                    .collect(Collectors.toList());
            if (!feasible.isEmpty()) candidates = feasible;
        }
        return ParetoFront.retain(candidates, costs::get, epsilon, PlanImplementation.structuralComparator());
    }

    private double getStepEpsilon(Job job) {
        if (this.job != job) {
            this.job = job;
            this.stepEpsilon = this.settings.stepEpsilon(countOperators(job));
        }
        return this.stepEpsilon;
    }

    private static int countOperators(Job job) {
        if (job == null || job.getWayangPlan() == null) return 1;
        return PlanTraversal.upstream().traverse(job.getWayangPlan().getSinks()).getTraversedNodes().size();
    }

    private static Tuple<Set<Platform>, Set<ExecutionOperator>> getGroup(PlanImplementation plan) {
        return new Tuple<>(plan.getUtilizedPlatforms(), new HashSet<>(plan.getInterfaceOperators()));
    }
}
