package com.springer.coffee.common.idempotency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.text.Normalizer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The canonicalizer now sees the validated DTO projection, so undeclared fields and
 * non-integer quantities never reach it; these tests cover the rules a DTO cannot express.
 */
class PayloadCanonicalizerTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final PayloadCanonicalizer payloadCanonicalizer = new PayloadCanonicalizer(objectMapper);

    private String hash(String json) throws Exception {
        return payloadCanonicalizer.hash(objectMapper.readTree(json));
    }

    @Test
    void keyOrderDoesNotAffectHash() throws Exception {
        String a = "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        String b = "{\"items\":[{\"quantity\":2,\"itemId\":\"cappuccino\"}],\"customerName\":\"Alex\"}";
        assertThat(hash(a)).isEqualTo(hash(b));
    }

    @Test
    void cartLineOrderDoesNotAffectHash() throws Exception {
        String a = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2},"
                + "{\"itemId\":\"croissant\",\"quantity\":1}]}";
        String b = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"croissant\",\"quantity\":1},"
                + "{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        assertThat(hash(a)).isEqualTo(hash(b));
    }

    @Test
    void quantityChangeAffectsHash() throws Exception {
        String a = "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        String b = "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":3}]}";
        assertThat(hash(a)).isNotEqualTo(hash(b));
    }

    @Test
    void decimalNumberIsRejectedRatherThanCoerced() throws Exception {
        JsonNode node = objectMapper.readTree("{\"quantity\":1.0}");
        assertThatThrownBy(() -> payloadCanonicalizer.hash(node))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Non-integral");
    }

    @Test
    void unicodeNfcNormalizationIsApplied() throws Exception {
        String nfd = "{\"customerName\":\"Cafe\u0301\",\"items\":[]}";
        String nfc = "{\"customerName\":\"Caf\u00e9\",\"items\":[]}";
        assertThat(hash(nfd)).isEqualTo(hash(nfc));
    }

    @Test
    void objectKeysAreNormalizedToNfc() throws Exception {
        String nfd = "{\"cafe\u0301\":1}";
        String nfc = "{\"caf\u00e9\":1}";
        assertThat(Normalizer.isNormalized(nfd, Normalizer.Form.NFD)).isTrue();
        assertThat(hash(nfd)).isEqualTo(hash(nfc));
    }

    @Test
    void nullAndMissingAreDistinct() throws Exception {
        // Both are rejected by @NotNull at the endpoints; this pins the canonicalizer's own
        // contract for callers that hash a tree directly.
        String explicitNull = "{\"customerName\":null,\"items\":[]}";
        String missing = "{\"items\":[]}";
        assertThat(hash(explicitNull)).isNotEqualTo(hash(missing));
    }

    @Test
    void canonicalJsonIsCompactAndSorted() throws Exception {
        JsonNode node = objectMapper.readTree("{\"b\":1,\"a\":2}");
        assertThat(payloadCanonicalizer.canonicalJson(node)).isEqualTo("{\"a\":2,\"b\":1}");
    }

    @Test
    void hashIs64LowercaseHex() throws Exception {
        assertThat(hash("{}")).matches("[0-9a-f]{64}");
    }

    /**
     * Switching the hash input from raw bytes to the DTO projection must not change the value:
     * stored idempotency records and client retries rely on it. These digests were produced by
     * the pre-refactor raw-tree implementation for the same semantic payloads.
     */
    @Test
    void hashOfContractPayloadsIsStable() throws Exception {
        assertThat(hash("{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":2}]}"))
                .isEqualTo("d9a9bf2b3a9adcdff0c023a5ba5115d2e7e7f0d1641806a827999c565858ea0d");
        assertThat(hash("{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2},{\"itemId\":\"cookie\",\"quantity\":1}]}"))
                .isEqualTo("6bf2a61c7e473cf27b3010ec9d941389083d72b149b1c0f7bfd0f7a77971dd24");
        assertThat(hash("{\"outcome\":\"APPROVE\"}"))
                .isEqualTo("52f83cfb47b871476f9fe8e0592551185f2565762b64a68b89d2d570410a2846");
    }
}
