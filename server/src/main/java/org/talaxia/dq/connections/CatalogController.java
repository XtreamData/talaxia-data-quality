package org.talaxia.dq.connections;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the connection dialog offers: the known databases, the generic JDBC presets, the flavours, and the drivers (the
 * lists' drivers and the vendor drivers uploaded to the studio, each marked when it is already here).
 *
 * <pre>
 * GET /api/catalog   {databases, presets, flavours}
 * GET /api/drivers   {studio: {ok, message}, drivers: [{coordinate, uploaded, cached}]}
 * </pre>
 */
@RestController
public class CatalogController {

    public record DriverRow(String coordinate, boolean uploaded, boolean cached) {
    }

    private final DriverStore drivers;

    public CatalogController(DriverStore drivers) {
        this.drivers = drivers;
    }

    @GetMapping("/api/catalog")
    public Map<String, Object> catalog() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("databases", Catalog.DATABASES);
        out.put("presets", Catalog.PRESETS);
        out.put("flavours", Catalog.FLAVOURS);
        return out;
    }

    @GetMapping("/api/drivers")
    public Map<String, Object> drivers() {
        DriverStore.StudioDrivers studio = drivers.studio();
        List<String> all = new ArrayList<>(Catalog.knownDrivers());
        for (String c : studio.uploaded()) if (!all.contains(c)) all.add(c);
        for (String c : drivers.cachedDrivers()) if (!all.contains(c)) all.add(c);
        all.sort(null);
        List<DriverRow> rows = all.stream().map(c -> new DriverRow(c, studio.uploaded().contains(c), drivers.cached(c))).toList();
        Map<String, Object> s = new LinkedHashMap<>();
        s.put("ok", studio.ok());
        if (studio.message() != null) s.put("message", studio.message());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("studio", s);
        out.put("drivers", rows);
        return out;
    }
}
