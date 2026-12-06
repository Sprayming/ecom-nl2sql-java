package course.text2sql;

import java.util.*;
import org.springframework.ai.tool.annotation.Tool;

public record Catalog(Map<String, Object> models, List<Object> relationships,
        Map<String, Metric> metrics, Map<String, String> ambiguousTerms,
        Map<String, String> dimensionDefinitions) {
    public static final Catalog DATA = Json.read(Json.resource("semantic-model.json"), Catalog.class);
    public record Metric(String name, List<String> aliases, String description, Set<String> dimensions,
            Set<String> tables, String source, String timeColumn, String condition, String expression,
            Map<String, String> groups, Map<String, String> dimensionJoins,
            Map<String, String> dimensionTables, String format) {}

    @Tool(name = "read_catalog", description = "Read metric definitions, aliases, dimensions, table joins and relationships before planning.")
    public String readCatalog() {
        Map<String, Object> definitions = new LinkedHashMap<>();
        metrics.forEach((key, metric) -> {
            Map<String, Object> definition = new LinkedHashMap<>();
            definition.put("name", metric.name());
            definition.put("aliases", metric.aliases());
            definition.put("description", metric.description());
            definition.put("dimensions", new TreeSet<>(metric.dimensions()));
            definition.put("tables", new TreeSet<>(metric.tables()));
            definition.put("dimensionTables", metric.dimensionTables());
            definition.put("format", metric.format());
            definitions.put(key, definition);
        });
        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("models", models);
        catalog.put("relationships", relationships);
        catalog.put("metrics", definitions);
        catalog.put("ambiguousTerms", ambiguousTerms);
        catalog.put("dimensionDefinitions", dimensionDefinitions);
        return Json.write(catalog);
    }
}
