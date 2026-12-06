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

import java.util.Objects;

/**
 * Two-objective plan cost {@code (latency, monetary)}. Latency is in milliseconds; monetary is in the unit of
 * {@code wayang.<platform>.costs.*}. Both components are non-negative.
 */
public final class VectorCost {

    private final double latency;

    private final double monetary;

    public VectorCost(double latency, double monetary) {
        this.latency = sanitize(latency);
        this.monetary = sanitize(monetary);
    }

    /**
     * Negative values become {@code 0}; NaN and infinities become {@code +∞}, so a broken estimate can never look
     * like a free plan.
     */
    private static double sanitize(double value) {
        if (!Double.isFinite(value)) return Double.POSITIVE_INFINITY;
        return Math.max(0d, value);
    }

    public double getLatency() {
        return this.latency;
    }

    public double getMonetary() {
        return this.monetary;
    }

    /**
     * Pareto dominance: at least as good in both objectives and strictly better in one.
     */
    public boolean dominates(VectorCost that) {
        return this.latency <= that.latency
                && this.monetary <= that.monetary
                && (this.latency < that.latency || this.monetary < that.monetary);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || this.getClass() != o.getClass()) return false;
        final VectorCost that = (VectorCost) o;
        return Double.compare(this.latency, that.latency) == 0 && Double.compare(this.monetary, that.monetary) == 0;
    }

    @Override
    public int hashCode() {
        return Objects.hash(this.latency, this.monetary);
    }

    @Override
    public String toString() {
        return String.format("(latency=%.2f, monetary=%.4f)", this.latency, this.monetary);
    }
}
