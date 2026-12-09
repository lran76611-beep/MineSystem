package com.minesystem.activity;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** An owner-only point sample, not a continuous route or a claim about player intent. */
public record ActivityEnvironmentSample(long observedAt, String dimension, String biome,
                                        double x, double y, double z, String footBlock,
                                        Sky sky, StructureStatus structureStatus,
                                        List<String> structures, ActivityEvent.Source source,
                                        boolean discontinuity) {
    public static final int MAX_ID = 192;
    public static final int MAX_STRUCTURES = 16;
    public static final double MAX_COORDINATE = 30_000_000.0;
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");

    public enum Sky { VISIBLE, OBSTRUCTED, NOT_APPLICABLE, UNKNOWN }
    /** KNOWN describes checked registered bounding ranges, not all possible modded geometry. */
    public enum StructureStatus { KNOWN, PARTIAL, UNKNOWN }

    public ActivityEnvironmentSample {
        if (observedAt < 0 || !coordinate(x) || !coordinate(y) || !coordinate(z))
            throw new IllegalArgumentException("Invalid environment time or coordinate");
        dimension = checkedId(dimension, false);
        biome = checkedId(biome, true);
        footBlock = checkedId(footBlock, true);
        Objects.requireNonNull(sky, "sky");
        Objects.requireNonNull(structureStatus, "structureStatus");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(structures, "structures");
        if (structures.size() > MAX_STRUCTURES || (structureStatus == StructureStatus.UNKNOWN && !structures.isEmpty()))
            throw new IllegalArgumentException("Invalid structure coverage");
        for (String value : structures) checkedId(value, false);
        if (new HashSet<>(structures).size() != structures.size())
            throw new IllegalArgumentException("Duplicate structure ID");
        structures = structures.stream().sorted().toList();
    }

    public ActivityEnvironmentSample at(long receiptTime) {
        return new ActivityEnvironmentSample(receiptTime, dimension, biome, x, y, z, footBlock,
                sky, structureStatus, structures, source, discontinuity);
    }

    public ActivityEnvironmentSample withDiscontinuity(boolean interrupted) {
        return new ActivityEnvironmentSample(observedAt, dimension, biome, x, y, z, footBlock,
                sky, structureStatus, structures, source, interrupted);
    }

    private static boolean coordinate(double value) {
        return Double.isFinite(value) && Math.abs(value) <= MAX_COORDINATE;
    }

    private static String checkedId(String value, boolean unknownAllowed) {
        if (value == null || value.length() > MAX_ID
                || !(unknownAllowed && value.equals("unknown")) && !ID.matcher(value).matches())
            throw new IllegalArgumentException("Invalid environment registry ID");
        return value;
    }
}
