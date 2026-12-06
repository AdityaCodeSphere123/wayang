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
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ParetoFrontTest {

    private static final Function<VectorCost, VectorCost> IDENTITY = cost -> cost;

    private static final Comparator<VectorCost> NO_TIES = (a, b) -> 0;

    private static VectorCost v(double latency, double monetary) {
        return new VectorCost(latency, monetary);
    }

    @Test
    void exactFrontDropsDominatedItems() {
        final List<VectorCost> items = Arrays.asList(v(5, 5), v(1, 10), v(10, 1), v(6, 6), v(3, 3), v(3, 4));
        assertEquals(Arrays.asList(v(1, 10), v(3, 3), v(10, 1)), ParetoFront.retain(items, IDENTITY, 0, NO_TIES));
    }

    @Test
    void equalCostsKeepOneItemChosenByTheTieBreaker() {
        final List<String> items = Arrays.asList("b", "a", "c");
        final List<String> front = ParetoFront.retain(items, s -> v(1, 1), 0, Comparator.naturalOrder());
        assertEquals(Collections.singletonList("a"), front);
    }

    @Test
    void infiniteCostsStillLeaveOneItem() {
        final List<VectorCost> items = Arrays.asList(v(Double.NaN, Double.NaN), v(Double.NaN, Double.NaN));
        assertEquals(1, ParetoFront.retain(items, IDENTITY, 0, NO_TIES).size());
    }

    @Test
    void approximateFrontCoversEveryItemWithinOnePlusEpsilon() {
        final Random random = new Random(42);
        final double epsilon = 0.1;
        for (int round = 0; round < 50; round++) {
            final List<VectorCost> items = new ArrayList<>();
            for (int i = 0; i < 500; i++) {
                // Points around the curve latency * monetary = 1000, as on a typical trade-off front.
                final double latency = 1 + random.nextDouble() * 999;
                items.add(v(latency, 1000 / latency * (1 + random.nextDouble() * 0.05)));
            }
            final List<VectorCost> exact = ParetoFront.retain(items, IDENTITY, 0, NO_TIES);
            final List<VectorCost> approx = ParetoFront.retain(items, IDENTITY, epsilon, NO_TIES);

            assertTrue(approx.size() <= exact.size());
            for (VectorCost item : items) {
                assertTrue(approx.stream().anyMatch(kept -> kept.getLatency() <= (1 + epsilon) * item.getLatency()
                                && kept.getMonetary() <= (1 + epsilon) * item.getMonetary()),
                        () -> item + " is not covered");
            }
            // The extremes are exact.
            assertEquals(exact.get(0), approx.get(0));
            assertEquals(exact.get(exact.size() - 1), approx.get(approx.size() - 1));
            // The result is still a front.
            for (VectorCost a : approx) {
                for (VectorCost b : approx) assertFalse(a.dominates(b));
            }
        }
    }

    @Test
    void approximationShrinksLargeFronts() {
        final List<VectorCost> items = new ArrayList<>();
        for (int i = 1; i <= 1000; i++) items.add(v(i, 1000.0 / i));
        assertEquals(1000, ParetoFront.retain(items, IDENTITY, 0, NO_TIES).size());
        // A front can cross at most ~2 grid cells per factor (1 + ε) of latency range: 2 * log_1.1(1000) + 2 ≈ 147.
        final double bound = 2 * Math.log(1000) / Math.log1p(0.1) + 2;
        assertTrue(ParetoFront.retain(items, IDENTITY, 0.1, NO_TIES).size() <= bound);
    }
}
