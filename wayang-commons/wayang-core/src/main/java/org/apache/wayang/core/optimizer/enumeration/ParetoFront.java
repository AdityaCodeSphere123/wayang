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

import org.apache.wayang.core.optimizer.costs.VectorCost;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Exact and {@code (1 + ε)}-approximate Pareto fronts over {@code (latency, monetary)}.
 *
 * <p>The approximation follows Trummer and Koch (SIGMOD 2014): the cost space is cut into cells whose sides grow by a
 * factor {@code 1 + ε} (a log-scale grid), and only the best item of each cell is a candidate. Every item then has a
 * survivor that is at most {@code 1 + ε} times worse in both objectives. The fastest and the cheapest item are always
 * kept, so the two extremes of the front stay exact.</p>
 */
public final class ParetoFront {

    private ParetoFront() {
    }

    /**
     * @param items      the candidates; {@code null} items are ignored
     * @param costOf     the cost of an item
     * @param epsilon    approximation factor; {@code 0} for the exact front
     * @param tieBreaker orders items with equal cost, so that the result is deterministic
     * @return the front, ordered by increasing latency (and thus decreasing monetary cost)
     */
    public static <T> List<T> retain(Collection<T> items,
                                     Function<T, VectorCost> costOf,
                                     double epsilon,
                                     Comparator<T> tieBreaker) {
        // Evaluate each cost once.
        final Map<T, VectorCost> costs = new IdentityHashMap<>();
        for (T item : items) {
            if (item != null) costs.computeIfAbsent(item, costOf);
        }
        final Comparator<T> byLatency = Comparator
                .<T>comparingDouble(item -> costs.get(item).getLatency())
                .thenComparingDouble(item -> costs.get(item).getMonetary())
                .thenComparing(tieBreaker);
        final List<T> sorted = new ArrayList<>(costs.keySet());
        sorted.sort(byLatency);

        // A vanishing ε would overflow the cell indices; treat it as exact.
        final boolean isApproximate = epsilon > 0d && Math.log1p(epsilon) >= 1e-12;
        final List<T> front = new ArrayList<>();
        final Set<List<Long>> occupiedCells = new HashSet<>();
        final T cheapest = sorted.stream()
                .min(Comparator.<T>comparingDouble(item -> costs.get(item).getMonetary()).thenComparing(byLatency))
                .orElse(null);
        double bestMonetary = Double.POSITIVE_INFINITY;
        for (T item : sorted) {
            final VectorCost cost = costs.get(item);
            // The fastest item always survives (even if its cost is infinite).
            if (front.isEmpty()) {
                front.add(item);
                bestMonetary = cost.getMonetary();
                if (isApproximate) occupiedCells.add(cell(cost, epsilon));
                continue;
            }
            // In latency order, an item is on the exact front iff it is cheaper than everything before it.
            if (cost.getMonetary() >= bestMonetary) continue;
            // With ε > 0, only the first (i.e., best) item of each grid cell survives - except the cheapest item.
            final boolean isNewCell = !isApproximate || occupiedCells.add(cell(cost, epsilon));
            if (isNewCell || item == cheapest) {
                front.add(item);
                bestMonetary = cost.getMonetary();
            }
        }
        return front;
    }

    /**
     * The log-scale grid cell of {@code cost}: coordinate {@code v} falls into {@code floor(log_{1+ε}(v))}.
     */
    private static List<Long> cell(VectorCost cost, double epsilon) {
        final double logBase = Math.log1p(epsilon);
        return Arrays.asList(index(cost.getLatency(), logBase), index(cost.getMonetary(), logBase));
    }

    private static long index(double value, double logBase) {
        if (value <= 0d) return Long.MIN_VALUE;
        if (!Double.isFinite(value)) return Long.MAX_VALUE;
        return (long) Math.floor(Math.log(value) / logBase);
    }
}
