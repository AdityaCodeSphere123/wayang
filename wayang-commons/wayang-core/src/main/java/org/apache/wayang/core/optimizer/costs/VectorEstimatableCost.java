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

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.wayang.core.api.Configuration;
import org.apache.wayang.core.api.exception.WayangException;
import org.apache.wayang.core.optimizer.OptimizationContext;
import org.apache.wayang.core.optimizer.ProbabilisticDoubleInterval;
import org.apache.wayang.core.optimizer.enumeration.LoopImplementation;
import org.apache.wayang.core.optimizer.enumeration.ParetoFront;
import org.apache.wayang.core.optimizer.enumeration.PlanImplementation;
import org.apache.wayang.core.optimizer.enumeration.VectorPlanSelection;
import org.apache.wayang.core.plan.executionplan.Channel;
import org.apache.wayang.core.plan.executionplan.ExecutionPlan;
import org.apache.wayang.core.plan.executionplan.ExecutionStage;
import org.apache.wayang.core.platform.Junction;
import org.apache.wayang.core.platform.Platform;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.function.ToDoubleFunction;
import java.util.stream.Collectors;

/**
 * Two-objective cost model {@code (latency, monetary)}, enabled with {@code wayang.core.optimizer.cost.model=vector}.
 *
 * <p>Both objectives are sums over the plan's execution operators, conversion operators and loop iterations
 * {@code e}, plus a start-up term for every platform {@code p} the plan uses:</p>
 * <pre>
 *   latency  = Σ_e s(time_e)  + Σ_p startUp_p
 *   monetary = Σ_e s(cost_e)  + Σ_p s(cost of startUp_p)
 * </pre>
 * <p>{@code time_e} is Wayang's time estimate, {@code cost_e} is that time priced with
 * {@code wayang.<platform>.costs.*}, and {@code s} is Wayang's cost squasher. The monetary objective is therefore
 * exactly Wayang's scalar cost. Squashing every term <i>before</i> summing keeps both objectives additive, which is
 * what makes the Pareto pruning of partial plans ({@link org.apache.wayang.core.optimizer.enumeration.ParetoPruningStrategy})
 * sound.</p>
 */
public class VectorEstimatableCost extends DefaultEstimatableCost {

    private static final Logger logger = LogManager.getLogger(VectorEstimatableCost.class);

    public static final EstimatableCostFactory FACTORY = new Factory();

    @Override
    public EstimatableCostFactory getFactory() {
        return FACTORY;
    }

    @Override
    public VectorCost getVectorEstimate(PlanImplementation plan, boolean isOverheadIncluded) {
        final OptimizationContext optCtx = plan.getOptimizationContext();
        final Configuration configuration = optCtx.getConfiguration();
        final ToDoubleFunction<ProbabilisticDoubleInterval> squasher = configuration.getCostSquasherProvider().provide();
        double latency = 0d, monetary = 0d;

        for (var operator : plan.getOperators()) {
            final OptimizationContext.OperatorContext opCtx = optCtx.getOperatorContext(operator);
            if (opCtx == null) continue;
            latency += squashTime(opCtx, squasher);
            monetary += opCtx.getSquashedCostEstimate();
        }

        for (OptimizationContext defaultCtx : optCtx.getDefaultOptimizationContexts()) {
            for (Junction junction : plan.getJunctions().values()) {
                for (OptimizationContext.OperatorContext opCtx : junction.getConversionOperatorContexts(defaultCtx)) {
                    latency += squashTime(opCtx, squasher);
                    monetary += opCtx.getSquashedCostEstimate();
                }
            }
        }

        // Loop bodies without start-up: that is paid once, at the top level.
        for (LoopImplementation loop : plan.getLoopImplementations().values()) {
            for (LoopImplementation.IterationImplementation iteration : loop.getIterationImplementations()) {
                final VectorCost body = iteration.getBodyImplementation().getVectorCostEstimate(false);
                latency += body.getLatency();
                monetary += body.getMonetary();
            }
        }

        if (isOverheadIncluded) {
            for (Platform platform : plan.getUtilizedPlatforms()) {
                final long startUp = configuration.getPlatformStartUpTimeProvider().provideFor(platform);
                final TimeToCostConverter converter = configuration.getTimeToCostConverterProvider().provideFor(platform);
                latency += startUp;
                monetary += squasher.applyAsDouble(converter.convert(new TimeEstimate(startUp, startUp, 1d)));
            }
        }
        return new VectorCost(latency, monetary);
    }

    private static double squashTime(OptimizationContext.OperatorContext opCtx,
                                     ToDoubleFunction<ProbabilisticDoubleInterval> squasher) {
        final TimeEstimate time = opCtx.getTimeEstimate();
        if (time == null) return 0d;
        return squasher.applyAsDouble(new ProbabilisticDoubleInterval(
                time.getLowerEstimate(), time.getUpperEstimate(), time.getCorrectnessProbability()));
    }

    @Override
    public PlanImplementation pickBestExecutionPlan(Collection<PlanImplementation> executionPlans,
                                                    ExecutionPlan existingPlan,
                                                    Set<Channel> openChannels,
                                                    Set<ExecutionStage> executedStages) {
        if (executionPlans.isEmpty()) {
            throw new WayangException("Could not find an execution plan.");
        }
        final ObjectiveSettings settings =
                ObjectiveSettings.of(executionPlans.iterator().next().getOptimizationContext().getConfiguration());

        // Plans were pruned within their groups only; across groups they may still dominate each other.
        final List<PlanImplementation> front = ParetoFront.retain(
                executionPlans, plan -> plan.getVectorCostEstimate(true), 0d, PlanImplementation.structuralComparator());
        final PlanImplementation picked = VectorPlanSelection.pick(
                front, plan -> plan.getVectorCostEstimate(true), settings, PlanImplementation.structuralComparator());

        if (logger.isInfoEnabled()) {
            logger.info("Pareto front of {} plans: {}", executionPlans.size(),
                    front.stream().map(VectorEstimatableCost::describe).collect(Collectors.joining("; ")));
            logger.info("Picked {} ({}).", describe(picked), settings);
        }
        return picked;
    }

    private static String describe(PlanImplementation plan) {
        final String platforms = plan.getUtilizedPlatforms().stream()
                .map(Platform::getName).sorted().collect(Collectors.joining("+"));
        return String.format("[%s] %s", platforms, plan.getVectorCostEstimate(true));
    }

    public static class Factory implements EstimatableCostFactory {
        @Override
        public EstimatableCost makeCost() {
            return new VectorEstimatableCost();
        }
    }
}
