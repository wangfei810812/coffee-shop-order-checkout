package com.springer.coffee.common.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;

/**
 * Semantic canonicalization of a JSON payload, per phase0/05-idempotency-canonicalization.md.
 *
 * <p>Rules applied recursively:
 * <ol>
 *   <li>object keys sorted by Unicode code point;</li>
 *   <li>strings NFC-normalized;</li>
 *   <li>numbers must be integral (a decimal such as 1.0 is rejected rather than silently coerced);</li>
 *   <li>arrays whose elements are objects containing {@code itemId} are sorted by
 *       (itemId, quantity) — a cart is a set of lines, not an ordered sequence;</li>
 *   <li>other arrays keep their order;</li>
 *   <li>fields not declared by the endpoint's {@link CanonicalizationSchema} are discarded
 *       with a warning — undeclared fields are not part of semantic identity;</li>
 *   <li>the result is compact JSON, SHA-256 hashed, lowercase hex.</li>
 * </ol>
 * null and missing fields are distinct; required-field presence is a validation concern,
 * handled before canonicalization.
 */
public final class PayloadCanonicalizer {

    private static final Logger log = LoggerFactory.getLogger(PayloadCanonicalizer.class);

    private final ObjectMapper mapper;

    public PayloadCanonicalizer(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    /** Normalization only, without endpoint field filtering. */
    public String canonicalJson(JsonNode input) {
        return canonicalJson(input, CanonicalizationSchema.ALL);
    }

    /** Returns the canonical compact JSON string after applying the endpoint schema. */
    public String canonicalJson(JsonNode input, CanonicalizationSchema schema) {
        return write(canonicalize(input, "", schema));
    }

    /** Normalization only, without endpoint field filtering. */
    public String hash(JsonNode input) {
        return hash(input, CanonicalizationSchema.ALL);
    }

    /** Returns the lowercase SHA-256 hex of the canonical JSON bytes (UTF-8). */
    public String hash(JsonNode input, CanonicalizationSchema schema) {
        byte[] bytes = canonicalJson(input, schema).getBytes(StandardCharsets.UTF_8);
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

    /** Normalization only, without endpoint field filtering. */
    public String hash(byte[] rawJson) {
        return hash(rawJson, CanonicalizationSchema.ALL);
    }

    /** Convenience overload for callers holding raw JSON bytes and an endpoint schema. */
    public String hash(byte[] rawJson, CanonicalizationSchema schema) {
        try {
            return hash(mapper.readTree(rawJson), schema);
        } catch (java.io.IOException e) {
            throw new IllegalArgumentException("Invalid JSON payload", e);
        }
    }

    private JsonNode canonicalize(JsonNode node, String path, CanonicalizationSchema schema) {
        if (node == null || node.isNull()) {
            return mapper.getNodeFactory().nullNode();
        }
        if (node.isTextual()) {
            return mapper.getNodeFactory().textNode(
                    Normalizer.normalize(node.textValue(), Normalizer.Form.NFC));
        }
        if (node.isNumber()) {
            if (!node.isIntegralNumber() || !node.canConvertToLong()) {
                throw new IllegalArgumentException(
                        "Non-integral or out-of-range number is not allowed: " + node.asText());
            }
            return mapper.getNodeFactory().numberNode(node.longValue());
        }
        if (node.isBoolean()) {
            return node;
        }
        if (node.isObject()) {
            ObjectNode out = mapper.createObjectNode();
            List<String> names = new ArrayList<>();
            Iterator<String> it = node.fieldNames();
            while (it.hasNext()) {
                names.add(it.next());
            }
            names.sort(Comparator.comparing(name -> Normalizer.normalize(name, Normalizer.Form.NFC)));
            for (String name : names) {
                String normalizedName = Normalizer.normalize(name, Normalizer.Form.NFC);
                String childPath = path.isEmpty() ? normalizedName : path + "." + normalizedName;
                if (!schema.allows(childPath)) {
                    log.warn("canonicalization_unknown_field_ignored path={}", childPath);
                    continue;
                }
                out.set(normalizedName, canonicalize(node.get(name), childPath, schema));
            }
            return out;
        }
        if (node.isArray()) {
            List<JsonNode> elements = new ArrayList<>();
            node.forEach(child -> elements.add(canonicalize(child, path, schema)));
            if (!elements.isEmpty() && elements.stream().allMatch(this::isCartLine)) {
                elements.sort(Comparator
                        .comparing((JsonNode n) -> n.get("itemId").asText())
                        .thenComparingLong(n -> n.get("quantity").asLong()));
            }
            ArrayNode out = mapper.createArrayNode();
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
            return mapper.writeValueAsString(node);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize canonical JSON", e);
        }
    }
}
