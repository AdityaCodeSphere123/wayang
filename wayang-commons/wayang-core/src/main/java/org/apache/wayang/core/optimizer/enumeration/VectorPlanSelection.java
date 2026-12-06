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

import java.util.Collection;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/**
 * Picks one plan from a Pareto front.
 *
 * <ol>
 *   <li>Keep the feasible plans: {@code monetary <= budget} and {@code latency <= deadline}.</li>
 *   <li>Among them, minimise {@code wL · latency / L* + wM · monetary / M*}, where {@code L*} and {@code M*} are the
 *       best latency and monetary cost among the feasible plans (this makes the weights unit-free). With only one
 *       non-zero weight, this is simply the fastest (or cheapest) plan; ties go to the plan that is better in the
 *       other objective.</li>
 *   <li>If no plan is feasible, take the plan that violates the bounds the least, relative to the bounds.</li>
 * </ol>
 */
public final class VectorPlanSelection {

    private VectorPlanSelection() {
    }

    public static <T> T pick(Collection<T> plans,
                             Function<T, VectorCost> costOf,
                             ObjectiveSettings settings,
                             Comparator<T> tieBreaker) {
        final Map<T, VectorCost> costs = new IdentityHashMap<>();
        for (T plan : plans) {
            if (plan != null) costs.computeIfAbsent(plan, costOf);
        }
        if (costs.isEmpty()) return null;

        final List<T> feasible = costs.keySet().stream()
                .filter(plan -> settings.isFeasible(costs.get(plan)))
                .collect(Collectors.toList());
        if (feasible.isEmpty()) {
            return costs.keySet().stream()
                    .min(Comparator.<T>comparingDouble(plan -> violation(costs.get(plan), settings))
                            .thenComparing(tieBreaker))
                    .orElse(null);
        }

        final double wL = settings.getLatencyWeight(), wM = settings.getMonetaryWeight();
        final double refL = best(feasible, costs, VectorCost::getLatency);
        final double refM = best(feasible, costs, VectorCost::getMonetary);
        final Comparator<T> byScore = Comparator.comparingDouble(plan -> {
            final VectorCost cost = costs.get(plan);
            return wL * cost.getLatency() / refL + wM * cost.getMonetary() / refM;
        });
        final Comparator<T> byLatency = Comparator.<T>comparingDouble(plan -> costs.get(plan).getLatency())
                .thenComparingDouble(plan -> costs.get(plan).getMonetary());
        final Comparator<T> byMonetary = Comparator.<T>comparingDouble(plan -> costs.get(plan).getMonetary())
                .thenComparingDouble(plan -> costs.get(plan).getLatency());
        return feasible.stream()
                .min(byScore.thenComparing(wL >= wM ? byLatency : byMonetary).thenComparing(tieBreaker))
                .orElse(null);
    }

    /**
     * How far {@code cost} exceeds the bounds, relative to the bounds; {@code 0} if it respects both.
     */
    static double violation(VectorCost cost, ObjectiveSettings settings) {
        return Math.max(
                excess(cost.getMonetary(), settings.getBudget()),
                excess(cost.getLatency(), settings.getDeadline())
        );
    }

    private static double excess(double value, double bound) {
        if (!Double.isFinite(bound) || value <= bound) return 0d;
        return bound > 0d ? (value - bound) / bound : Double.POSITIVE_INFINITY;
    }

    /**
     * The smallest positive value of an objective, used to normalise it; {@code 1} if there is none.
     */
    private static <T> double best(List<T> plans, Map<T, VectorCost> costs, ToDoubleFunction<VectorCost> objective) {
        return plans.stream()
                .mapToDouble(plan -> objective.applyAsDouble(costs.get(plan)))
                .filter(value -> value > 0d && Double.isFinite(value))
                .min()
                .orElse(1d);
    }
}
