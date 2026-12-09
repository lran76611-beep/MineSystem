package com.minesystem.state;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AffinityReviewStateTest {

    @Test
    void successfulReviewDayIsMonotonicAndPersistsPerSlot(@TempDir Path root) {
        Path firstDir = root.resolve("first");
        CompanionState first = CompanionState.load(firstDir.toFile());
        first.markAffinityReviewDay(17, "evidence-hash");
        first.markAffinityReviewDay(16);

        CompanionState restored = CompanionState.load(firstDir.toFile());
        assertEquals(17, restored.lastAffinityReviewDay());
        assertEquals("evidence-hash", restored.lastAffinityReviewEvidenceHash());

        CompanionState second = CompanionState.load(root.resolve("second").toFile());
        assertEquals(-1, second.lastAffinityReviewDay(),
                "another slot must not inherit the first slot's review watermark");
    }
}
