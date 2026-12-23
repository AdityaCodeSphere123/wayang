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
import org.apache.wayang.core.api.Configuration;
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

    /** Configuration key: how the UDF cost is obtained. */
    static final String MODE_PROPERTY = "wayang.core.optimizer.learned-cost-model.udf-cost";
    /** Configuration key: file that keeps profiled UDF costs across runs (optional). */
    static final String CACHE_PROPERTY = "wayang.core.optimizer.learned-cost-model.udf-cache";

    /**
     * ns per row of the operator's function, or NaN if it has none or it cannot be estimated.
     *
     * <p>Mode ({@value #MODE_PROPERTY}): {@code probe} always profiles (the original behaviour); {@code static}
     * (default) first reads the function's bytecode ({@link UdfStaticAnalysis}) to decide when a profiled cost can be
     * reused: trivial and fixed functions are profiled once per code, data-dependent ones once per code and input, and
     * the result is kept in {@value #CACHE_PROPERTY} if set. Every value is a profiled one, as in the training data;
     * the formula estimate of a trivial function is used only if its input cannot be sampled. {@code compare} is
     * {@code static} but profiles every function, also when a cached value exists.</p>
     */
    static double nsPerRow(Operator op, Configuration configuration) {
        final Object descriptor = descriptor(op);
        if (descriptor == null) return Double.NaN;
        final Double known = CACHE.get(descriptor);
        if (known != null) return known;
        final String mode = configuration.getStringProperty(MODE_PROPERTY, "static");
        final boolean compare = mode.equals("compare");

        final long t0 = System.nanoTime();
        final UdfStaticAnalysis.Result analysis = mode.equals("probe") ? null : UdfStaticAnalysis.analyze(rawFunction(descriptor));
        final long t1 = System.nanoTime();
        final boolean trivial = analysis != null && analysis.kind == UdfStaticAnalysis.Kind.TRIVIAL;
        final String key = analysis == null ? null : cacheKey(analysis, op);
        final String cacheFile = configuration.getOptionalStringProperty(CACHE_PROPERTY).orElse(null);
        final Double stored = key == null || cacheFile == null ? null : DiskCache.get(cacheFile, key);

        double probed = Double.NaN;
        int sampleRows = 0;
        if (compare || analysis == null || stored == null) {
            try {
                final Function<Object, Object> udf = asFunction(descriptor);
                final List<Object> sample = sampleInput(op, 0);
                sampleRows = sample == null ? 0 : sample.size();
                if (udf != null && sampleRows > 0) probed = UdfCostProbe.nsPerCall(udf, sample);
            } catch (RuntimeException e) {
                logger.info("UDF cost of {} not measured: {}", op, e.toString());
            }
        }
        final long t2 = System.nanoTime();

        final double ns;
        final String via;
        // The training data holds profiled values for every kind, so a profiled (or cached) value comes first; the
        // static formula of a trivial function is only a fallback when its input cannot be sampled.
        if (stored != null && !compare) {
            ns = stored;
            via = "cache";
        } else if (!Double.isNaN(probed)) {
            ns = probed;
            via = "probe";
            if (key != null && cacheFile != null) DiskCache.put(cacheFile, key, probed, op.getName());
        } else if (stored != null) {
            ns = stored;
            via = "cache";
        } else if (trivial) {
            ns = analysis.staticNsPerRow();
            via = "static (no sample)";
        } else {
            ns = Double.NaN;
            via = "none";
        }
        logger.info("UDF cost of {}: {} ns/row via {} | kind {} | {} | probe {} ns/row on {} rows | analysis {} ms, probe {} ms",
                op, fmt(ns), via, analysis == null ? "-" : analysis.kind, analysis == null ? "-" : analysis.summary(),
                fmt(probed), sampleRows, fmt((t1 - t0) / 1e6), fmt((t2 - t1) / 1e6));
        CACHE.put(descriptor, ns);
        return ns;
    }

    private static String fmt(double x) {
        return String.format("%.1f", x);
    }

    /** The user's function itself (not the probe's wrapper), for the static analysis. */
    @SuppressWarnings("rawtypes")
    private static Object rawFunction(Object descriptor) {
        if (descriptor instanceof TransformationDescriptor) return ((TransformationDescriptor) descriptor).getJavaImplementation();
        if (descriptor instanceof FlatMapDescriptor) return ((FlatMapDescriptor) descriptor).getJavaImplementation();
        if (descriptor instanceof PredicateDescriptor) return ((PredicateDescriptor) descriptor).getJavaImplementation();
        return null;
    }

    /**
     * Key under which a profiled cost may be reused across runs, or null if it may not: the code for a function
     * whose cost does not depend on the data; code plus input (file, its size and date, upstream functions) for one
     * whose cost does; never for code that could not be read completely.
     */
    private static String cacheKey(UdfStaticAnalysis.Result analysis, Operator op) {
        switch (analysis.kind) {
            case TRIVIAL:
            case FIXED:
                return "v1|code=" + analysis.hash;
            case DATA_DEPENDENT:
                final String input = inputKey(op, 0);
                return input == null ? null : "v1|code=" + analysis.hash + "|input=" + input;
            default:
                return null;
        }
    }

    /** Fingerprint of what flows into input 0 of {@code op}: the source file and the functions on the way. */
    private static String inputKey(Operator op, int depth) {
        if (depth > MAX_DEPTH || op.getNumInputs() != 1) return null;
        final OutputSlot<?> producer = op.getEffectiveOccupant(0);
        if (producer == null) return null;
        final Operator owner = elementaryOwner(producer);
        if (owner == null) return null;
        final String url = inputUrl(owner);
        if (url != null) {
            try {
                final FileSystem fs = FileSystems.getFileSystem(url).orElse(null);
                if (fs == null) return null;
                long modified = 0;
                if (url.startsWith("file:")) modified = new java.io.File(java.net.URI.create(url)).lastModified();
                return url + "@" + fs.getFileSize(url) + "@" + modified;
            } catch (Exception e) {
                return null;
            }
        }
        final Object descriptor = descriptor(owner);
        if (descriptor == null) return null;
        final UdfStaticAnalysis.Result upstream = UdfStaticAnalysis.analyze(rawFunction(descriptor));
        if (upstream.kind == UdfStaticAnalysis.Kind.UNKNOWN) return null;
        final String before = inputKey(owner, depth + 1);
        return before == null ? null : before + ">" + upstream.hash;
    }

    /** Profiled UDF costs kept in a tab-separated file: key, ns per row, operator name. */
    static final class DiskCache {
        private static final Map<String, Map<String, Double>> FILES = new java.util.HashMap<>();

        static synchronized Double get(String file, String key) {
            return load(file).get(key);
        }

        static synchronized void put(String file, String key, double ns, String name) {
            load(file).put(key, ns);
            try {
                java.nio.file.Files.write(java.nio.file.Paths.get(file),
                        (key + "\t" + ns + "\t" + name + "\n").getBytes(StandardCharsets.UTF_8),
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            } catch (java.io.IOException e) {
                logger.warn("Cannot write UDF cost cache {}: {}", file, e.toString());
            }
        }

        private static Map<String, Double> load(String file) {
            return FILES.computeIfAbsent(file, f -> {
                final Map<String, Double> m = new java.util.HashMap<>();
                final java.nio.file.Path p = java.nio.file.Paths.get(f);
                if (java.nio.file.Files.exists(p)) {
                    try {
                        for (String line : java.nio.file.Files.readAllLines(p, StandardCharsets.UTF_8)) {
                            final String[] parts = line.split("\t");
                            if (parts.length >= 2) m.put(parts[0], Double.parseDouble(parts[1]));
                        }
                    } catch (java.io.IOException | RuntimeException e) {
                        logger.warn("Cannot read UDF cost cache {}: {}", f, e.toString());
                    }
                }
                return m;
            });
        }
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
        final Operator owner = elementaryOwner(slot);
        if (owner == null) return null;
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

    /**
     * Steps into operator alternatives and subplans down to the elementary operator that produces {@code slot}
     * (any alternative will do: all of them carry the same function or file).
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Operator elementaryOwner(OutputSlot<?> slot) {
        Operator owner = slot.getOwner();
        for (int guard = 0; guard < MAX_DEPTH; guard++) {
            if (owner instanceof OperatorAlternative) {
                final OperatorAlternative.Alternative alt = ((OperatorAlternative) owner).getAlternatives().get(0);
                slot = alt.traceOutput((OutputSlot) slot);
            } else if (owner instanceof Subplan) {
                slot = ((Subplan) owner).traceOutput((OutputSlot) slot);
            } else {
                return owner;
            }
            if (slot == null) return null;
            owner = slot.getOwner();
        }
        return owner;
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
