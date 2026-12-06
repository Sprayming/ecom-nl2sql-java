package course.text2sql;

import java.util.*;

public final class Types {
    public record Plan(String metric, String start, String end, List<String> dimensions,
                       String city, List<String> cities, Boolean end_inclusive) {}
    public record Evidence(int message, String quote) {}
    public record Decision(String status, String reason, List<String> missing_fields,
                           Plan plan, List<String> tables, Map<String, List<Evidence>> evidence) {}
    public record Choice(String metric, String start, String end) {}
    public record Reply(int revision, String action, String text, Choice choice) {}
    public record Sql(String text, List<Object> params) {}

    public static class Session {
        public String id, stage = "pending", reason = "";
        public int revision, executions;
        // 模型 token 用量（评测中台按会话统计成本）。
        public int promptTokens, completionTokens, totalTokens;
        public List<String> messages = new ArrayList<>();
        public Decision decision;
        public Choice choice = new Choice(null, null, null);
        public List<String> warnings = new ArrayList<>();
        public List<List<Object>> rows = new ArrayList<>();
    }
}
