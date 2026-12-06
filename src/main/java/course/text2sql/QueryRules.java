package course.text2sql;

import java.util.*;
import static course.text2sql.Types.*;

final class QueryRules {
    static void check(Session session) {
        Decision decision = session.decision;
        if (!Set.of("query", "clarify", "reject").contains(decision.status())) {
            throw new IllegalArgumentException("invalid model status");
        }
        session.stage = decision.status();
        session.reason = decision.reason();
        if (!decision.status().equals("query")) return;
        Plan plan;
        try { plan = PlanContract.normalize(decision.plan()); }
        catch (IllegalArgumentException | java.time.DateTimeException exception) {
            session.stage = "reject";
            session.reason = exception.getMessage();
            return;
        }
        Set<?> known = Catalog.DATA.models().keySet();
        Set<String> selected = new HashSet<>(decision.tables());
        // required 由指标契约推导，是权威表集合；模型漏选不应直接拒绝。
        Set<String> required = PlanContract.required(plan);
        Set<String> unknown = new HashSet<>(selected);
        unknown.removeAll(known);
        Set<String> unknownRequired = new HashSet<>(required);
        unknownRequired.removeAll(known);
        if (!unknown.isEmpty() || !unknownRequired.isEmpty()) {
            session.stage = "reject";
            session.reason = "所选表未知或指标缺少必要业务表：" + (unknown.isEmpty() ? unknownRequired : unknown);
            return;
        }
        // 模型没给全表时用契约补全；多给的合法表保留为告警。
        selected.addAll(required);
        selected.removeAll(required);
        session.warnings = selected.isEmpty() ? List.of() : List.of("目录选择含冗余表：" + selected);
        session.decision = new Decision("query", decision.reason(), List.of(), plan,
                decision.tables(), decision.evidence());
        List<String> missing = new ArrayList<>();
        if (session.choice.metric() == null && (!hasEvidence(session, "metric") || !MeaningEvidence.metric(session))) missing.add("metric");
        if (session.choice.start() == null && (!hasEvidence(session, "date") || !MeaningEvidence.date(session))) missing.add("date");
        if (plan.dimensions() != null && !plan.dimensions().isEmpty() && !hasEvidence(session, "dimension")) missing.add("dimension");
        if (PlanContract.hasCityFilter(plan) && !hasEvidence(session, "city") && !hasEvidence(session, "cities")) missing.add("city");
        if (!missing.isEmpty()) clarify(session, "请补充明确依据：" + missing, missing);
        else session.stage = "review";
    }

    private static boolean hasEvidence(Session session, String field) {
        var evidence = session.decision.evidence();
        List<Evidence> quotes = evidence == null ? null : evidence.get(field);
        return quotes != null && !quotes.isEmpty() && quotes.stream().allMatch(item ->
                item.message() >= 0 && item.message() < session.messages.size()
                && item.quote() != null && !item.quote().isBlank()
                && session.messages.get(item.message()).contains(item.quote()));
    }

    static void clarify(Session session, String reason, List<String> missing) {
        Decision old = session.decision;
        session.stage = "clarify";
        session.reason = reason;
        session.decision = new Decision("clarify", reason, missing, old.plan(), old.tables(), old.evidence());
    }

    static void choose(Session session, Choice choice) {
        if (choice == null || !session.stage.equals("clarify")) throw new IllegalArgumentException("clarification required");
        if (choice.metric() != null && !Catalog.DATA.metrics().containsKey(choice.metric())) {
            throw new IllegalArgumentException("unknown metric choice");
        }
        if ((choice.start() == null) != (choice.end() == null)) throw new IllegalArgumentException("both dates required");
        Plan old = Objects.requireNonNull(session.decision.plan(), "clarification requires partial plan");
        String metric = choice.metric() == null ? old.metric() : choice.metric();
        String start = choice.start() == null ? old.start() : choice.start();
        String end = choice.end() == null ? old.end() : choice.end();
        Plan plan = new Plan(metric, start, end, old.dimensions(), old.city(), old.cities(),
                choice.start() == null ? old.end_inclusive() : false);
        // 点选值直接进入计划，原有分组与城市筛选原样保留。
        session.choice = new Choice(choice.metric() == null ? session.choice.metric() : choice.metric(),
                choice.start() == null ? session.choice.start() : choice.start(),
                choice.end() == null ? session.choice.end() : choice.end());
        List<String> tables = metric == null ? session.decision.tables() : new ArrayList<>(PlanContract.required(plan));
        List<String> missing = new ArrayList<>(session.decision.missing_fields());
        if (choice.metric() != null) missing.remove("metric");
        if (choice.start() != null) missing.remove("date");
        if (metric == null && !missing.contains("metric")) missing.add("metric");
        if ((start == null || end == null) && !missing.contains("date")) missing.add("date");
        session.decision = new Decision(missing.isEmpty() ? "query" : "clarify", "已采用用户选项",
                missing, plan, tables, session.decision.evidence());
        session.stage = "chosen";
    }
}
