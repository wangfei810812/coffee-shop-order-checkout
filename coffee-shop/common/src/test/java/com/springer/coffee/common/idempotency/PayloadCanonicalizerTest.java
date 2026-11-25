package com.springer.coffee.common.idempotency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PayloadCanonicalizerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final PayloadCanonicalizer canonicalizer = new PayloadCanonicalizer(mapper);

    @Test
    void keyOrderDoesNotAffectHash() throws Exception {
        String a = "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        String b = "{\"items\":[{\"quantity\":2,\"itemId\":\"cappuccino\"}],\"customerName\":\"Alex\"}";
        assertThat(canonicalizer.hash(a.getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(canonicalizer.hash(b.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void cartLineOrderDoesNotAffectHash() throws Exception {
        String a = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2},"
                + "{\"itemId\":\"croissant\",\"quantity\":1}]}";
        String b = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"croissant\",\"quantity\":1},"
                + "{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        assertThat(canonicalizer.hash(a.getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(canonicalizer.hash(b.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void quantityChangeAffectsHash() throws Exception {
        String a = "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        String b = "{\"customerName\":\"Alex\",\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":3}]}";
        assertThat(canonicalizer.hash(a.getBytes(StandardCharsets.UTF_8)))
                .isNotEqualTo(canonicalizer.hash(b.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void decimalNumberIsRejectedRatherThanCoerced() throws Exception {
        JsonNode node = mapper.readTree("{\"quantity\":1.0}");
        assertThatThrownBy(() -> canonicalizer.hash(node))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Non-integral");
    }

    @Test
    void unicodeNfcNormalizationIsApplied() throws Exception {
        String nfd = "{\"customerName\":\"Cafe\u0301\",\"items\":[]}";
        String nfc = "{\"customerName\":\"Caf\u00e9\",\"items\":[]}";
        assertThat(canonicalizer.hash(nfd.getBytes(StandardCharsets.UTF_8)))
                .isEqualTo(canonicalizer.hash(nfc.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void nullAndMissingAreDistinct() throws Exception {
        String explicitNull = "{\"customerName\":null,\"items\":[]}";
        String missing = "{\"items\":[]}";
        assertThat(canonicalizer.hash(explicitNull.getBytes(StandardCharsets.UTF_8)))
                .isNotEqualTo(canonicalizer.hash(missing.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void canonicalJsonIsCompactAndSorted() throws Exception {
        JsonNode node = mapper.readTree("{\"b\":1,\"a\":2}");
        assertThat(canonicalizer.canonicalJson(node)).isEqualTo("{\"a\":2,\"b\":1}");
    }

    @Test
    void hashIs64LowercaseHex() throws Exception {
        String hash = canonicalizer.hash("{}".getBytes(StandardCharsets.UTF_8));
        assertThat(hash).matches("[0-9a-f]{64}");
    }
}
