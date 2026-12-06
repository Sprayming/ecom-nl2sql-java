package course.text2sql;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import static course.text2sql.Types.Plan;

public final class PlanContract {
    public static Plan normalize(Plan plan) {
        if (plan.end_inclusive() == null) throw new IllegalArgumentException("缺少日期末日包含标记");
        LocalDate end = LocalDate.parse(plan.end());
        if (Boolean.TRUE.equals(plan.end_inclusive())) end = end.plusDays(1);
        List<String> cities = plan.cities() == null || plan.cities().isEmpty() ? null : plan.cities();
        // 空列表等价于不分组；把 "none" 归一化成空列表，后续编译只需遍历真实维度。
        List<String> dimensions = plan.dimensions() == null ? List.of()
                : plan.dimensions().stream().filter(item -> item != null && !"none".equals(item)).toList();
        Plan normalized = new Plan(plan.metric(), plan.start(), end.toString(), dimensions,
                plan.city(), cities, false);
        validate(normalized);
        return normalized;
    }
    public static void validate(Plan plan) {
        var metric = Catalog.DATA.metrics().get(plan.metric());
        if (metric == null) throw new IllegalArgumentException("不支持该指标");
        List<String> dimensions = plan.dimensions() == null ? List.of() : plan.dimensions();
        if (dimensions.size() > 2) throw new IllegalArgumentException("最多支持两个分组维度");
        for (String dimension : dimensions) {
            if (!metric.dimensions().contains(dimension)) throw new IllegalArgumentException("不支持该指标或分组");
        }
        long days = ChronoUnit.DAYS.between(LocalDate.parse(plan.start()), LocalDate.parse(plan.end()));
        if (days <= 0 || days > 366) throw new IllegalArgumentException("日期范围须为1至366天");
        if (plan.city() != null && (plan.city().isBlank() || !metric.dimensionJoins().containsKey("city"))) {
            throw new IllegalArgumentException("不支持该城市筛选");
        }
        if (plan.cities() != null && !plan.cities().isEmpty() && (plan.cities().stream().anyMatch(city -> city == null || city.isBlank())
                || !metric.dimensionJoins().containsKey("city"))) {
            throw new IllegalArgumentException("不支持该多城市筛选");
        }
        if (plan.city() != null && plan.cities() != null && !plan.cities().isEmpty()) {
            throw new IllegalArgumentException("单个城市与多城市不能同时指定");
        }
    }
    public static Set<String> required(Plan plan) {
        var metric = Catalog.DATA.metrics().get(plan.metric());
        Set<String> tables = new HashSet<>(metric.tables());
        if (plan.dimensions() != null) {
            for (String dimension : plan.dimensions()) {
                String dimensionTable = metric.dimensionTables().get(dimension);
                if (dimensionTable != null) tables.add(dimensionTable);
            }
        }
        String cityTable = metric.dimensionTables().get("city");
        if (hasCityFilter(plan) && cityTable != null) tables.add(cityTable);
        return tables;
    }
    public static boolean hasCityFilter(Plan plan) {
        return plan.city() != null || (plan.cities() != null && !plan.cities().isEmpty());
    }
}
