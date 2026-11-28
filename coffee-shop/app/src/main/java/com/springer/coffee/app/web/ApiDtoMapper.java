package com.springer.coffee.app.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.springer.coffee.api.model.Category;
import com.springer.coffee.api.model.ComboOffer;
import com.springer.coffee.api.model.Menu;
import com.springer.coffee.api.model.MenuItem;
import com.springer.coffee.api.model.Order;
import com.springer.coffee.api.model.OrderLine;
import com.springer.coffee.api.model.PaidOrdersResponse;
import com.springer.coffee.api.model.PaymentResult;
import com.springer.coffee.api.model.Receipt;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * Maps domain objects and stored response snapshots onto the generated contract DTOs.
 *
 * <p>The two compatibility fields are intentional: the shipped clients read
 * {@code line.nameSnapshot} (customer-demo) and {@code line.name} (owner-demo), and
 * {@code order.version}. Both aliases are populated with the same value so no client
 * change is required.
 */
@Component
public class ApiDtoMapper {

    public Order toOrder(JsonNode node) {
        Order dto = new Order();
        dto.setId(java.util.UUID.fromString(node.get("id").asText()));
        dto.setOrderNumber(node.get("orderNumber").asText());
        dto.setCustomerName(node.get("customerName").asText());
        dto.setStatus(Order.StatusEnum.fromValue(node.get("status").asText()));
        dto.setCurrency(node.get("currency").asText());
        JsonNode lines = node.get("lines");
        List<OrderLine> mapped = new ArrayList<>();
        if (lines != null) {
            for (JsonNode line : lines) {
                mapped.add(toOrderLine(line));
            }
        }
        dto.setLines(mapped);
        dto.setSubtotalMinor(node.get("subtotalMinor").asLong());
        dto.setDiscountMinor(node.get("discountMinor").asLong());
        dto.setTotalMinor(node.get("totalMinor").asLong());
        JsonNode version = node.get("version");
        if (version != null && !version.isNull()) {
            dto.setVersion(version.asInt());
        }
        dto.setCreatedAt(instant(node.get("createdAt")));
        dto.setPaidAt(instant(node.get("paidAt")));
        return dto;
    }

    public PaymentResult toPaymentResult(JsonNode node) {
        PaymentResult dto = new PaymentResult();
        dto.setOutcome(PaymentResult.OutcomeEnum.fromValue(node.get("outcome").asText()));
        dto.setOrder(toOrder(node.get("order")));
        return dto;
    }

    public Receipt toReceipt(JsonNode node) {
        Receipt dto = new Receipt();
        dto.setOrderNumber(node.get("orderNumber").asText());
        dto.setCustomerName(node.get("customerName").asText());
        dto.setCurrency(node.get("currency").asText());
        dto.setSubtotalMinor(node.get("subtotalMinor").asLong());
        dto.setDiscountMinor(node.get("discountMinor").asLong());
        dto.setTotalMinor(node.get("totalMinor").asLong());
        dto.setPaidAt(instant(node.get("paidAt")));
        List<OrderLine> lines = new ArrayList<>();
        JsonNode lineNodes = node.get("lines");
        if (lineNodes != null) {
            for (JsonNode line : lineNodes) {
                lines.add(toOrderLine(line));
            }
        }
        dto.setLines(lines);
        return dto;
    }

    public PaidOrdersResponse toPaidOrders(JsonNode node) {
        PaidOrdersResponse dto = new PaidOrdersResponse();
        List<Order> orders = new ArrayList<>();
        JsonNode nodes = node.get("orders");
        if (nodes != null) {
            for (JsonNode order : nodes) {
                orders.add(toOrder(order));
            }
        }
        dto.setOrders(orders);
        return dto;
    }

    public Menu toMenu(JsonNode node) {
        Menu dto = new Menu();
        dto.setCurrency(node.get("currency").asText());
        List<Category> categories = new ArrayList<>();
        for (JsonNode category : node.get("categories")) {
            categories.add(new Category()
                    .id(category.get("id").asText())
                    .name(category.get("name").asText()));
        }
        dto.setCategories(categories);
        List<MenuItem> items = new ArrayList<>();
        for (JsonNode item : node.get("items")) {
            items.add(new MenuItem()
                    .id(item.get("id").asText())
                    .categoryId(item.get("categoryId").asText())
                    .name(item.get("name").asText())
                    .priceMinor(item.get("priceMinor").asLong())
                    .currency(item.get("currency").asText())
                    .availableStock(item.get("availableStock").asInt())
                    .available(item.get("available").asBoolean()));
        }
        dto.setItems(items);
        List<ComboOffer> offers = new ArrayList<>();
        for (JsonNode offer : node.get("comboOffers")) {
            offers.add(new ComboOffer()
                    .id(offer.get("id").asText())
                    .name(offer.get("name").asText())
                    .firstItemId(offer.get("firstItemId").asText())
                    .secondItemId(offer.get("secondItemId").asText())
                    .bundlePriceMinor(offer.get("bundlePriceMinor").asLong())
                    .active(offer.get("active").asBoolean()));
        }
        dto.setComboOffers(offers);
        return dto;
    }

    private OrderLine toOrderLine(JsonNode node) {
        JsonNode nameNode = node.get("name");
        JsonNode snapshotNode = node.get("nameSnapshot");
        String name = nameNode != null && !nameNode.isNull()
                ? nameNode.asText()
                : (snapshotNode != null && !snapshotNode.isNull() ? snapshotNode.asText() : "");
        return new OrderLine()
                .itemId(node.get("itemId").asText())
                .name(name)
                .nameSnapshot(name)
                .unitPriceMinor(node.get("unitPriceMinor").asLong())
                .quantity(node.get("quantity").asInt())
                .lineTotalMinor(node.get("lineTotalMinor").asLong());
    }

    private static Instant instant(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        return Instant.parse(node.asText());
    }
}
