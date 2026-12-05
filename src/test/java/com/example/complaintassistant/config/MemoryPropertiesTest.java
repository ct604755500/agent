package com.example.complaintassistant.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class MemoryPropertiesTest {
    private final Path workspace = Path.of("workspace");

    @Test
    void acceptsLiteralRedisNamespaceWithDots() {
        String prefix = "complaint.prod:conversation:";
        assertEquals(prefix, new MemoryProperties(prefix, workspace).keyPrefix());
    }

    @Test
    void rejectsMissingSeparatorAndCharactersWithKeyScanMeaning() {
        for (String prefix :
                List.of(
                        "complaint",
                        ":",
                        "complaint*:",
                        "complaint?:",
                        "complaint[1]:",
                        "complaint\\:",
                        "complaint prod:")) {
            assertThrows(
                    IllegalArgumentException.class,
                    () -> new MemoryProperties(prefix, workspace),
                    prefix);
        }
    }
}
