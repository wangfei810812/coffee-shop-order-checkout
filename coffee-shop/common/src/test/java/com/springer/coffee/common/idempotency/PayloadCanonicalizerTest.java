package com.springer.coffee.common.idempotency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PayloadCanonicalizerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final PayloadCanonicalizer canonicalizer = new PayloadCanonicalizer(mapper);

    private static final CanonicalizationSchema CREATE_SCHEMA = CanonicalizationSchema.of(
            "customerName", "items", "items.itemId", "items.quantity");
    private static final CanonicalizationSchema PAY_SCHEMA = CanonicalizationSchema.of("outcome");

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

    @Test
    void undeclaredFieldsAreIgnoredBySchema() throws Exception {
        String base = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        String withExtras = "{\"customerName\":\"Alex\",\"clientTrace\":\"a\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2,\"note\":\"foam\"}]}";
        assertThat(canonicalizer.hash(base.getBytes(StandardCharsets.UTF_8), CREATE_SCHEMA))
                .isEqualTo(canonicalizer.hash(withExtras.getBytes(StandardCharsets.UTF_8), CREATE_SCHEMA));
    }

    @Test
    void differentUndeclaredFieldValuesDoNotAffectHash() throws Exception {
        String a = "{\"customerName\":\"Alex\",\"clientTrace\":\"a\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        String b = "{\"customerName\":\"Alex\",\"clientTrace\":\"b\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        assertThat(canonicalizer.hash(a.getBytes(StandardCharsets.UTF_8), CREATE_SCHEMA))
                .isEqualTo(canonicalizer.hash(b.getBytes(StandardCharsets.UTF_8), CREATE_SCHEMA));
    }

    @Test
    void undeclaredFieldsAreNotCanonicalizedOrValidated() {
        String withDecimalExtra = "{\"customerName\":\"Alex\",\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2}],\"clientTrace\":1.0}";
        assertThatCode(() -> canonicalizer.hash(
                withDecimalExtra.getBytes(StandardCharsets.UTF_8), CREATE_SCHEMA))
                .doesNotThrowAnyException();
    }

    @Test
    void paymentSchemaIgnoresUndeclaredFields() throws Exception {
        String base = "{\"outcome\":\"APPROVE\"}";
        String withExtra = "{\"outcome\":\"APPROVE\",\"clientTrace\":\"x\"}";
        assertThat(canonicalizer.hash(base.getBytes(StandardCharsets.UTF_8), PAY_SCHEMA))
                .isEqualTo(canonicalizer.hash(withExtra.getBytes(StandardCharsets.UTF_8), PAY_SCHEMA));
    }

    @Test
    void nullAndMissingRemainDistinctUnderSchema() throws Exception {
        String explicitNull = "{\"customerName\":null,\"items\":["
                + "{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        String missing = "{\"items\":[{\"itemId\":\"cappuccino\",\"quantity\":2}]}";
        assertThat(canonicalizer.hash(explicitNull.getBytes(StandardCharsets.UTF_8), CREATE_SCHEMA))
                .isNotEqualTo(canonicalizer.hash(missing.getBytes(StandardCharsets.UTF_8), CREATE_SCHEMA));
    }

    @Test
    void nfcNormalizedKeyStillMatchesWhitelist() throws Exception {
        CanonicalizationSchema schema = CanonicalizationSchema.of("caf\u00e9");
        String nfd = "{\"cafe\u0301\":1}";
        String nfc = "{\"caf\u00e9\":1}";
        assertThat(canonicalizer.hash(nfd.getBytes(StandardCharsets.UTF_8), schema))
                .isEqualTo(canonicalizer.hash(nfc.getBytes(StandardCharsets.UTF_8), schema));
    }
}
