package course.text2sql;

import com.alibaba.cloud.ai.graph.*;
import com.alibaba.cloud.ai.graph.action.*;
import java.util.*;
import java.util.concurrent.CompletableFuture;

/** 只有API明确改变等待状态后，图才继续走到执行或重新规划。 */
final class HumanFeedbackNode implements AsyncNodeActionWithConfig, InterruptableAction {
    @Override
    public Optional<InterruptionMetadata> interrupt(String node, OverAllState state, RunnableConfig config) {
        var session = StateCodec.read(state);
        boolean waiting = Set.of("clarify", "confirm").contains(session.stage);
        if (waiting) {
            // 记录「人工确认挂起」：节点确实被图调度到，但停在等待态。
            NodeTrace.finish(session.id, "human_feedback", "waiting", NodeTrace.begin(),
                    Map.of("stage", session.stage));
        }
        return waiting
                ? Optional.of(InterruptionMetadata.builder(node, state).addMetadata("stage", session.stage).build())
                : Optional.empty();
    }
    @Override
    public CompletableFuture<Map<String, Object>> apply(OverAllState state, RunnableConfig config) {
        var session = StateCodec.read(state);
        long started = NodeTrace.begin();
        String status = "ok";
        Map<String, Object> extra = Map.of("stage", String.valueOf(session.stage));
        try {
            return CompletableFuture.completedFuture(StateCodec.write(session));
        } catch (RuntimeException exception) {
            status = "error";
            throw exception;
        } finally {
            NodeTrace.finish(session.id, "human_feedback", status, started, extra);
        }
    }
}
