package com.springer.coffee.app.web;

import com.springer.coffee.api.model.ApiMenu;
import com.springer.coffee.app.config.AppStartupProperties;
import com.springer.coffee.catalog.domain.Category;
import com.springer.coffee.catalog.domain.ComboOffer;
import com.springer.coffee.catalog.domain.MenuItem;
import com.springer.coffee.catalog.repository.CatalogRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** GET /api/v1/menu - sellable items with live stock and active 1+1 offers. */
@RestController
@RequestMapping("/api/v1/menu")
public class MenuController {

    private final CatalogRepository catalog;
    private final AppStartupProperties properties;
    private final ApiMapper mapper;

    public MenuController(CatalogRepository catalog, AppStartupProperties properties, ApiMapper mapper) {
        this.catalog = catalog;
        this.properties = properties;
        this.mapper = mapper;
    }

    @GetMapping
    public ApiMenu getMenu() {
        // One read of each table: category names come from the category row, not from a
        // translation table in code, so an owner can rename a section without a deploy.
        Map<String, Category> categoriesById = catalog.findAllCategories();
        Map<String, MenuItem> itemsById = catalog.findAllItems();

        // Only advertise sections that actually have items; the FK guarantees the
        // category row exists, so the id fallback is defensive only.
        List<Category> categories = itemsById.values().stream()
                .map(MenuItem::categoryId)
                .distinct()
                .sorted()
                .map(id -> categoriesById.getOrDefault(id, new Category(id, id)))
                .toList();
        List<MenuItem> items = itemsById.values().stream()
                .sorted(Comparator.comparing(MenuItem::id))
                .toList();
        List<ComboOffer> offers = catalog.findActiveOffers();

        return mapper.toMenu(new ApiMapper.MenuView(
                properties.getCurrency(), categories, items, offers));
    }
}
