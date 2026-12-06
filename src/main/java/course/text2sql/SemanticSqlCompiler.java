package course.text2sql;

import java.util.*;
import static course.text2sql.Types.*;

/** 指标表达式由目录定义，用户值始终作为参数绑定。 */
public final class SemanticSqlCompiler {
    public static Sql compile(Plan plan) {
        PlanContract.validate(plan);
        var metric = Catalog.DATA.metrics().get(plan.metric());
        String source = metric.source(), value = metric.expression();
        List<Object> params = new ArrayList<>(List.of(plan.start(), plan.end()));
        Set<String> joins = new LinkedHashSet<>();
        List<String> dimensions = plan.dimensions() == null ? List.of() : plan.dimensions();
        for (String dimension : dimensions) {
            String dimensionJoin = metric.dimensionJoins().get(dimension);
            if (dimensionJoin != null && !dimensionJoin.isBlank()) joins.add(dimensionJoin);
        }
        if (PlanContract.hasCityFilter(plan)) {
            String cityJoin = metric.dimensionJoins().get("city");
            if (cityJoin != null && !cityJoin.isBlank()) joins.add(cityJoin);
        }
        if (!joins.isEmpty()) source += " " + String.join(" ", joins);
        // 每个维度单独成列，支持「天 × 城市」这类交叉分组。
        List<String> selects = new ArrayList<>(), groups = new ArrayList<>();
        for (int i = 0; i < dimensions.size(); i++) {
            String expr = switch (dimensions.get(i)) {
                case "day" -> "SUBSTR(" + metric.timeColumn() + ", 1, 10)";
                case "month" -> "SUBSTR(" + metric.timeColumn() + ", 1, 7)";
                default -> metric.groups().get(dimensions.get(i));
            };
            if (expr == null) throw new IllegalArgumentException("不支持该分组：" + dimensions.get(i));
            String alias = "dim" + (i + 1);
            selects.add(expr + " AS " + alias);
            groups.add(alias);
        }
        // 城市列由指标定义决定：明细模型是 d.city，指标宽表是城市名列
        String cityColumn = metric.groups().getOrDefault("city", "d.city");
        String where = metric.condition() + " AND " + metric.timeColumn() + " >= ? AND " + metric.timeColumn() + " < ?";
        if (plan.city() != null) {
            where += " AND " + cityColumn + " = ?";
            params.add(plan.city());
        } else if (plan.cities() != null && !plan.cities().isEmpty()) {
            where += " AND " + cityColumn + " IN (" + String.join(",", Collections.nCopies(plan.cities().size(), "?")) + ")";
            params.addAll(plan.cities());
        }
        String select = selects.isEmpty() ? "" : String.join(", ", selects) + ", ";
        String grouping = groups.isEmpty() ? "" : " GROUP BY " + String.join(", ", groups) + " ORDER BY " + String.join(", ", groups);
        return new Sql("SELECT " + select + value + " AS value FROM " + source + " WHERE " + where + grouping + " LIMIT 1001", params);
    }
}
