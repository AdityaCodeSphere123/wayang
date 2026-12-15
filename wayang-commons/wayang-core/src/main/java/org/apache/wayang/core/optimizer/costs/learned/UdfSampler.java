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

package org.apache.wayang.core.optimizer.costs.learned;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.apache.wayang.core.function.FlatMapDescriptor;
import org.apache.wayang.core.function.PredicateDescriptor;
import org.apache.wayang.core.function.TransformationDescriptor;
import org.apache.wayang.core.plan.wayangplan.Operator;
import org.apache.wayang.core.plan.wayangplan.OperatorAlternative;
import org.apache.wayang.core.plan.wayangplan.OutputSlot;
import org.apache.wayang.core.plan.wayangplan.Subplan;
import org.apache.wayang.core.util.fs.FileSystem;
import org.apache.wayang.core.util.fs.FileSystems;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Measures, at optimization time, how expensive the user-defined function of a map, filter or flatmap is: the
 * {@code udf_ns_per_row} feature of the learned cost model, measured with {@link UdfCostProbe} exactly as the Java
 * profiler measures it for the training data.
 *
 * <p>The operator's real input is sampled by walking upstream to a text file source, reading its first
 * {@link UdfCostProbe#SAMPLE_ROWS} lines and replaying the upstream maps, filters and flatmaps on them. If the chain
 * contains anything else (a join, a collection source, ...), the feature is unknown ({@code NaN}). Results are cached
 * per function, so each function is measured once per JVM (a few tens of milliseconds).</p>
 *
 * <p>wayang-core cannot depend on wayang-basic, so operators are inspected by reflection
 * ({@code getFunctionDescriptor}, {@code getPredicateDescriptor}, {@code getInputUrl}).</p>
 */
final class UdfSampler {

    private static final Logger logger = LogManager.getLogger(UdfSampler.class);
    private static final Map<Object, Double> CACHE = Collections.synchronizedMap(new IdentityHashMap<>());
    private static final int MAX_DEPTH = 32;

    private UdfSampler() {
    }

    /** ns per row of the operator's function, or NaN if it has none or its input cannot be sampled. */
    static double nsPerRow(Operator op) {
        final Object descriptor = descriptor(op);
        if (descriptor == null) return Double.NaN;
        final Double cached = CACHE.get(descriptor);
        if (cached != null) return cached;
        double ns = Double.NaN;
        try {
            final Function<Object, Object> udf = asFunction(descriptor);
            final List<Object> sample = sampleInput(op, 0);
            if (udf != null && sample != null && !sample.isEmpty()) ns = UdfCostProbe.nsPerCall(udf, sample);
            logger.info("UDF cost of {}: {} ns/row (sample of {} rows)", op, String.format("%.1f", ns),
                    sample == null ? 0 : sample.size());
        } catch (RuntimeException e) {
            logger.info("UDF cost of {} not measured: {}", op, e.toString());
        }
        CACHE.put(descriptor, ns);
        return ns;
    }

    /** The function descriptor of a map / flatmap (getFunctionDescriptor) or filter (getPredicateDescriptor). */
    private static Object descriptor(Operator op) {
        for (String getter : new String[]{"getFunctionDescriptor", "getPredicateDescriptor"}) {
            try {
                final Object d = op.getClass().getMethod(getter).invoke(op);
                if (d instanceof TransformationDescriptor || d instanceof FlatMapDescriptor
                        || d instanceof PredicateDescriptor) {
                    return d;
                }
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // not this kind of operator
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Function<Object, Object> asFunction(Object descriptor) {
        if (descriptor instanceof TransformationDescriptor) {
            return ((TransformationDescriptor) descriptor).getJavaImplementation();
        }
        if (descriptor instanceof FlatMapDescriptor) {
            return UdfCostProbe.ofFlatMap(((FlatMapDescriptor) descriptor).getJavaImplementation());
        }
        if (descriptor instanceof PredicateDescriptor) {
            return UdfCostProbe.ofPredicate(((PredicateDescriptor) descriptor).getJavaImplementation());
        }
        return null;
    }

    /** Sample of what flows into input 0 of {@code op}, or null. */
    private static List<Object> sampleInput(Operator op, int depth) {
        if (depth > MAX_DEPTH || op.getNumInputs() != 1) return null;
        final OutputSlot<?> producer = op.getEffectiveOccupant(0);
        return producer == null ? null : sampleOutput(producer, depth + 1);
    }

    /** Sample of what {@code slot} emits: read from a text file source or replayed through maps/filters/flatmaps. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> sampleOutput(OutputSlot<?> slot, int depth) {
        // Step into operator alternatives and subplans down to an elementary operator (any alternative will do:
        // all of them carry the same function or file).
        Operator owner = slot.getOwner();
        for (int guard = 0; guard < MAX_DEPTH; guard++) {
            if (owner instanceof OperatorAlternative) {
                final OperatorAlternative.Alternative alt = ((OperatorAlternative) owner).getAlternatives().get(0);
                slot = alt.traceOutput(slot);
            } else if (owner instanceof Subplan) {
                slot = ((Subplan) owner).traceOutput(slot);
            } else {
                break;
            }
            if (slot == null) return null;
            owner = slot.getOwner();
        }
        final String url = inputUrl(owner);
        if (url != null) return readLines(url);

        final Object descriptor = descriptor(owner);
        if (descriptor == null) return null;
        final List<Object> in = sampleInput(owner, depth);
        if (in == null) return null;
        final List<Object> out = new ArrayList<>(in.size());
        if (descriptor instanceof TransformationDescriptor) {
            final Function f = ((TransformationDescriptor) descriptor).getJavaImplementation();
            for (Object x : in) out.add(f.apply(x));
        } else if (descriptor instanceof PredicateDescriptor) {
            final java.util.function.Predicate p = ((PredicateDescriptor) descriptor).getJavaImplementation();
            for (Object x : in) if (p.test(x)) out.add(x);
        } else {
            final Function f = ((FlatMapDescriptor) descriptor).getJavaImplementation();
            for (Object x : in) {
                for (Object o : (Iterable) f.apply(x)) {
                    out.add(o);
                    if (out.size() >= UdfCostProbe.SAMPLE_ROWS) return out;
                }
            }
        }
        return out;
    }

    private static String inputUrl(Operator op) {
        if (!op.getClass().getSimpleName().endsWith("TextFileSource")) return null;
        try {
            final Object url = op.getClass().getMethod("getInputUrl").invoke(op);
            return url == null ? null : url.toString();
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static List<Object> readLines(String url) {
        final FileSystem fs = FileSystems.getFileSystem(url).orElse(null);
        if (fs == null) return null;
        final List<Object> lines = new ArrayList<>(UdfCostProbe.SAMPLE_ROWS);
        try (BufferedReader r = new BufferedReader(new InputStreamReader(fs.open(url), StandardCharsets.UTF_8))) {
            for (String line; lines.size() < UdfCostProbe.SAMPLE_ROWS && (line = r.readLine()) != null; ) {
                lines.add(line);
            }
        } catch (Exception e) {
            return null;
        }
        return lines;
    }
}
