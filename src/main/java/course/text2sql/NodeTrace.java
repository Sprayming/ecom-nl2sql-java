package course.text2sql;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 图节点级 trace 落盘器（供评测中台按节点回放）。
 *
 * 每个图节点执行时写一行 JSONL：session_id / node / status / duration_ms / ts / stage。
 * 路径优先级：-Dnode.trace.path > 环境变量 NODE_TRACE_PATH > 项目根 logs/node_trace.jsonl。
 * 写入失败只吞掉异常：trace 是旁路观测，不能影响业务主流程。
 */
final class NodeTrace {
    private static final Object LOCK = new Object();

    private NodeTrace() {
    }

    /** 节点开始时间（纳秒），传给 {@link #finish} 计算耗时。 */
    static long begin() {
        return System.nanoTime();
    }

    static Path path() {
        String configured = System.getProperty(
                "node.trace.path",
                System.getenv().getOrDefault("NODE_TRACE_PATH", ""));
        return configured.isBlank()
                ? Paths.get("logs", "node_trace.jsonl")
                : Paths.get(configured);
    }

    static void finish(String sessionId, String node, String status, long startedNanos, Map<String, Object> extra) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("ts", Instant.now().toString());
        row.put("session_id", sessionId == null ? "" : sessionId);
        row.put("node", node);
        row.put("status", status);
        row.put("duration_ms", Math.round((System.nanoTime() - startedNanos) / 10_000.0) / 100.0);
        if (extra != null) {
            row.putAll(extra);
        }
        try {
            Path target = path();
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            synchronized (LOCK) {
                Files.writeString(
                        target,
                        Json.write(row) + System.lineSeparator(),
                        StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE,
                        StandardOpenOption.APPEND);
            }
        } catch (IOException | RuntimeException ignored) {
            // 旁路观测失败不影响业务
        }
    }
}
