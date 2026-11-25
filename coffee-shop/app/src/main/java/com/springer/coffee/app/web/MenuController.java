package com.springer.coffee.app.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springer.coffee.app.config.AppStartupProperties;
import com.springer.coffee.catalog.repository.CatalogRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** GET /api/v1/menu - sellable items with live stock and active 1+1 offers. */
@RestController
@RequestMapping("/api/v1/menu")
public class MenuController {

    private final CatalogRepository catalog;
    private final AppStartupProperties properties;
    private final ObjectMapper mapper;

    public MenuController(CatalogRepository catalog, AppStartupProperties properties, ObjectMapper mapper) {
        this.catalog = catalog;
        this.properties = properties;
        this.mapper = mapper;
    }

    @GetMapping
    public ObjectNode getMenu() {
        ObjectNode root = mapper.createObjectNode();
        root.put("currency", properties.getCurrency());

        ArrayNode categories = root.putArray("categories");
        catalog.findAllItems().values().stream()
                .map(item -> item.categoryId())
                .distinct()
                .sorted()
                .forEach(id -> {
                    ObjectNode c = categories.addObject();
                    c.put("id", id);
                    c.put("name", switch (id) {
                        case "beverages" -> "Beverages";
                        case "bakery" -> "Bakery";
                        default -> id;
                    });
                });

        ArrayNode items = root.putArray("items");
        catalog.findAllItems().values().stream()
                .sorted(java.util.Comparator.comparing(i -> i.id()))
                .forEach(item -> {
                    ObjectNode n = items.addObject();
                    n.put("id", item.id());
                    n.put("categoryId", item.categoryId());
                    n.put("name", item.name());
                    n.put("priceMinor", item.priceMinor());
                    n.put("currency", item.currency());
                    n.put("availableStock", item.availableStock());
                    n.put("available", item.available());
                });

        ArrayNode offers = root.putArray("comboOffers");
        catalog.findActiveOffers().forEach(offer -> {
            ObjectNode n = offers.addObject();
            n.put("id", offer.id());
            n.put("name", offer.name());
            n.put("firstItemId", offer.firstItemId());
            n.put("secondItemId", offer.secondItemId());
            n.put("bundlePriceMinor", offer.bundlePriceMinor());
            n.put("active", offer.active());
        });
        return root;
    }
}
