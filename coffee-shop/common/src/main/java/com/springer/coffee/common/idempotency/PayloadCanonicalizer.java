package com.springer.coffee.common.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

/**
 * Semantic canonicalization of a request payload, per docs/phase0/05-idempotency-canonicalization.md.
 *
 * <p>The input is the validated request DTO projected to a {@code JsonNode}, not the raw
 * request bytes: binding plus Bean Validation already guarantee the shape, so the DTO is the
 * canonical form and undeclared fields are gone by construction. Only the rules that a DTO
 * cannot express are applied here:
 * <ol>
 *   <li>object keys sorted by Unicode code point;</li>
 *   <li>strings NFC-normalized;</li>
 *   <li>numbers must be integral — defence in depth, since strict integer binding already
 *       rejects {@code 1.0}, {@code 2.5} and {@code "2"} before validation runs;</li>
 *   <li>arrays whose elements are objects containing {@code itemId} are sorted by
 *       (itemId, quantity) — a cart is a set of lines, not an ordered sequence;</li>
 *   <li>other arrays keep their order;</li>
 *   <li>the result is compact JSON, SHA-256 hashed, lowercase hex.</li>
 * </ol>
 * null and missing fields are distinct here; for the two idempotent endpoints neither can
 * reach this class, because {@code @NotNull} rejects both.
 */
public final class PayloadCanonicalizer {

    private final ObjectMapper objectMapper;

    public PayloadCanonicalizer(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /** Returns the canonical compact JSON string. */
    public String canonicalJson(JsonNode input) {
        return write(canonicalize(input));
    }

    /** Returns the lowercase SHA-256 hex of the canonical JSON bytes (UTF-8). */
    public String hash(JsonNode input) {
        byte[] bytes = canonicalJson(input).getBytes(StandardCharsets.UTF_8);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(bytes);
            StringBuilder sb = new StringBuilder(hashed.length * 2);
            for (byte b : hashed) {
                sb.append(String.format("%02x", b & 0xff));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private JsonNode canonicalize(JsonNode node) {
        if (node == null || node.isNull()) {
            return objectMapper.getNodeFactory().nullNode();
        }
        if (node.isTextual()) {
            return objectMapper.getNodeFactory().textNode(
                    Normalizer.normalize(node.textValue(), Normalizer.Form.NFC));
        }
        if (node.isNumber()) {
            if (!node.isIntegralNumber() || !node.canConvertToLong()) {
                throw new IllegalArgumentException(
                        "Non-integral or out-of-range number is not allowed: " + node.asText());
            }
            return objectMapper.getNodeFactory().numberNode(node.longValue());
        }
        if (node.isBoolean()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode out = objectMapper.createObjectNode();
            List<String> names = new ArrayList<>();
            Iterator<String> it = node.fieldNames();
            while (it.hasNext()) {
                names.add(it.next());
            }
            names.sort(Comparator.comparing(name -> Normalizer.normalize(name, Normalizer.Form.NFC)));
            for (String name : names) {
                out.set(Normalizer.normalize(name, Normalizer.Form.NFC),
                        canonicalize(node.get(name)));
            }
            return out;
        }
        if (node.isArray()) {
            List<JsonNode> elements = new ArrayList<>();
            node.forEach(child -> elements.add(canonicalize(child)));
            if (!elements.isEmpty() && elements.stream().allMatch(this::isCartLine)) {
                elements.sort(Comparator
                        .comparing((JsonNode n) -> n.get("itemId").asText())
                        .thenComparingLong(n -> n.get("quantity").asLong()));
            }
            ArrayNode out = objectMapper.createArrayNode();
            elements.forEach(out::add);
            return out;
        }
        throw new IllegalArgumentException("Unsupported JSON node type: " + node.getNodeType());
    }

    private boolean isCartLine(JsonNode n) {
        return n.isObject() && n.has("itemId") && n.has("quantity")
                && n.get("itemId").isTextual() && n.get("quantity").isIntegralNumber();
    }

    private String write(JsonNode node) {
        try {
            return objectMapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize canonical JSON", e);
        }
    }
}
