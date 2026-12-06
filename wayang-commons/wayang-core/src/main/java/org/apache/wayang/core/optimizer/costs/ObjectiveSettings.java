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

/**
 * Settings of the multi-objective optimizer, read from {@code wayang.core.optimizer.objectives.*}.
 */
public final class ObjectiveSettings {

    private static final String PREFIX = "wayang.core.optimizer.objectives.";

    /** Approximation of the final Pareto front: within a factor {@code 1 + ε} of the exact one. {@code 0} = exact. */
    public static final String EPSILON = PREFIX + "epsilon";

    /** Upper bound on the monetary cost of the picked plan. */
    public static final String BUDGET = PREFIX + "budget";

    /** Upper bound on the latency of the picked plan, in milliseconds. */
    public static final String DEADLINE = PREFIX + "deadline";

    /** Weight of latency when picking a plan from the front. */
    public static final String WEIGHT_LATENCY = PREFIX + "weight.latency";

    /** Weight of monetary cost when picking a plan from the front. */
    public static final String WEIGHT_MONETARY = PREFIX + "weight.monetary";

    private final double epsilon;

    private final double budget;

    private final double deadline;

    private final double latencyWeight;

    private final double monetaryWeight;

    public ObjectiveSettings(double epsilon, double budget, double deadline, double latencyWeight, double monetaryWeight) {
        this.epsilon = nonNegative(epsilon, 0d);
        this.budget = nonNegative(budget, Double.POSITIVE_INFINITY);
        this.deadline = nonNegative(deadline, Double.POSITIVE_INFINITY);
        this.latencyWeight = nonNegative(latencyWeight, 0d);
        this.monetaryWeight = nonNegative(monetaryWeight, 0d);
    }

    public static ObjectiveSettings of(Configuration configuration) {
        return new ObjectiveSettings(
                configuration.getDoubleProperty(EPSILON, 0d),
                configuration.getDoubleProperty(BUDGET, Double.POSITIVE_INFINITY),
                configuration.getDoubleProperty(DEADLINE, Double.POSITIVE_INFINITY),
                configuration.getDoubleProperty(WEIGHT_LATENCY, 1d),
                configuration.getDoubleProperty(WEIGHT_MONETARY, 0d)
        );
    }

    private static double nonNegative(double value, double fallback) {
        return Double.isNaN(value) || value < 0d ? fallback : value;
    }

    /**
     * The ε to apply in each of {@code steps} successive prunes so that the final front is still within {@code 1 + ε}:
     * approximation errors multiply along a plan, so {@code (1 + ε_step)^steps = 1 + ε}.
     */
    public double stepEpsilon(int steps) {
        if (this.epsilon == 0d || !Double.isFinite(this.epsilon)) return this.epsilon;
        return Math.expm1(Math.log1p(this.epsilon) / Math.max(1, steps));
    }

    public boolean hasConstraints() {
        return Double.isFinite(this.budget) || Double.isFinite(this.deadline);
    }

    public boolean isFeasible(VectorCost cost) {
        return cost.getMonetary() <= this.budget && cost.getLatency() <= this.deadline;
    }

    public double getEpsilon() {
        return this.epsilon;
    }

    public double getBudget() {
        return this.budget;
    }

    public double getDeadline() {
        return this.deadline;
    }

    public double getLatencyWeight() {
        return this.latencyWeight;
    }

    public double getMonetaryWeight() {
        return this.monetaryWeight;
    }

    @Override
    public String toString() {
        return String.format("ε=%s, budget=%s, deadline=%s, weights=(%s, %s)",
                this.epsilon, this.budget, this.deadline, this.latencyWeight, this.monetaryWeight);
    }
}
