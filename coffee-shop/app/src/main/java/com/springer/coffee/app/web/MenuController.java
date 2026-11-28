package com.springer.coffee.app.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.springer.coffee.api.model.Menu;
import com.springer.coffee.app.config.AppStartupProperties;
import com.springer.coffee.catalog.domain.Category;
import com.springer.coffee.catalog.domain.MenuItem;
import com.springer.coffee.catalog.repository.CatalogRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** GET /api/v1/menu - sellable items with live stock and active 1+1 offers. */
@RestController
@RequestMapping("/api/v1/menu")
public class MenuController {

    private final CatalogRepository catalog;
    private final AppStartupProperties properties;
    private final ObjectMapper mapper;
    private final ApiDtoMapper dtoMapper;

    public MenuController(CatalogRepository catalog, AppStartupProperties properties,
                          ObjectMapper mapper, ApiDtoMapper dtoMapper) {
        this.catalog = catalog;
        this.properties = properties;
        this.mapper = mapper;
        this.dtoMapper = dtoMapper;
    }

    @GetMapping
    public Menu getMenu() {
        ObjectNode root = mapper.createObjectNode();
        root.put("currency", properties.getCurrency());

        // One read of each table: category names come from the category row, not from a
        // translation table in code, so an owner can rename a section without a deploy.
        Map<String, Category> categoriesById = catalog.findAllCategories();
        Map<String, MenuItem> itemsById = catalog.findAllItems();

        ArrayNode categories = root.putArray("categories");
        itemsById.values().stream()
                .map(MenuItem::categoryId)
                .distinct()
                .sorted()
                // Only advertise sections that actually have items; the FK guarantees the
                // category row exists, so the id fallback is defensive only.
                .forEach(id -> {
                    Category category = categoriesById.get(id);
                    ObjectNode c = categories.addObject();
                    c.put("id", id);
                    c.put("name", category == null ? id : category.name());
                });

        ArrayNode items = root.putArray("items");
        itemsById.values().stream()
                .sorted(java.util.Comparator.comparing(MenuItem::id))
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
        return dtoMapper.toMenu(root);
    }
}
