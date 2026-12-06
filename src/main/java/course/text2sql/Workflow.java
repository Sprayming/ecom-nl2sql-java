package course.text2sql;

import com.alibaba.cloud.ai.graph.*;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.state.strategy.ReplaceStrategy;
import java.util.*;
import org.springframework.stereotype.Component;
import static com.alibaba.cloud.ai.graph.action.AsyncNodeAction.node_async;
import static com.alibaba.cloud.ai.graph.action.AsyncEdgeAction.edge_async;
import static course.text2sql.Types.*;

@Component
public class Workflow {
    private final CompiledGraph graph;
    public Workflow(QueryPlanner planner, ReadOnlyQueryExecutor database, SaverConfig saverConfig) throws Exception {
        var definition = new StateGraph(() -> Map.of("session", new ReplaceStrategy()))
                .addNode("planner", node_async(state -> {
                    Session session = StateCodec.read(state);
                    long started = NodeTrace.begin();
                    String status = "ok";
                    try {
                        try { session.decision = planner.interpret(session); }
                        catch (org.springframework.core.convert.ConversionException | IllegalArgumentException exception) {
                            session.stage = "error";
                            session.reason = "模型输出格式错误：" + exception.getMessage();
                            status = "error";
                            return StateCodec.write(session);
                        }
                        session.stage = "checking";
                        return StateCodec.write(session);
                    } finally {
                        NodeTrace.finish(session.id, "planner", status, started,
                                Map.of("stage", String.valueOf(session.stage),
                                        "prompt_tokens", session.promptTokens,
                                        "completion_tokens", session.completionTokens,
                                        "total_tokens", session.totalTokens));
                    }
                }))
                .addNode("plan_validation", node_async(state -> {
                    Session session = StateCodec.read(state);
                    long started = NodeTrace.begin();
                    String status = "ok";
                    try {
                        QueryRules.check(session);
                        if (session.stage.equals("review")) session.stage = "confirm";
                        return StateCodec.write(session);
                    } catch (RuntimeException exception) {
                        status = "error";
                        throw exception;
                    } finally {
                        NodeTrace.finish(session.id, "plan_validation", status, started,
                                Map.of("stage", String.valueOf(session.stage)));
                    }
                }))
                .addNode("human_feedback", new HumanFeedbackNode())
                .addNode("sql_execute", node_async(state -> {
                    Session session = StateCodec.read(state);
                    long started = NodeTrace.begin();
                    String status = "ok";
                    try {
                        if (!Set.of("approved", "executing").contains(session.stage)) throw new IllegalStateException("confirmation required");
                        try {
                            session.rows = database.execute(SemanticSqlCompiler.compile(session.decision.plan()));
                            session.executions++;
                            session.stage = "done";
                        } catch (java.sql.SQLException exception) {
                            session.stage = "error";
                            session.reason = "数据库执行失败：" + exception.getMessage();
                            status = "error";
                        }
                        return StateCodec.write(session);
                    } catch (RuntimeException exception) {
                        status = "error";
                        throw exception;
                    } finally {
                        NodeTrace.finish(session.id, "sql_execute", status, started,
                                Map.of("stage", String.valueOf(session.stage)));
                    }
                }))
                .addEdge(StateGraph.START, "planner")
                .addConditionalEdges("planner", edge_async(s -> StateCodec.read(s).stage.equals("checking") ? "plan_validation" : "end"), Map.of("plan_validation", "plan_validation", "end", StateGraph.END))
                .addConditionalEdges("plan_validation", edge_async(s -> switch (StateCodec.read(s).stage) {
                    case "confirm", "clarify" -> "human_feedback";
                    default -> "end";
                }), Map.of("human_feedback", "human_feedback", "end", StateGraph.END))
                .addConditionalEdges("human_feedback", edge_async(s -> switch (StateCodec.read(s).stage) {
                    case "approved", "executing" -> "sql_execute";
                    case "pending" -> "planner";
                    case "chosen" -> "plan_validation";
                    default -> "end";
                }), Map.of("sql_execute", "sql_execute", "planner", "planner", "plan_validation", "plan_validation", "end", StateGraph.END))
                .addEdge("sql_execute", StateGraph.END);
        graph = definition.compile(CompileConfig.builder().saverConfig(saverConfig).build());
    }
    private RunnableConfig config(String id) { return RunnableConfig.builder().threadId(id).build(); }
    public void start(Session session) { graph.invokeAndGetOutput(StateCodec.write(session), config(session.id)); }
    public Session get(String id) { return StateCodec.read(graph.getState(config(id)).state()); }
    /** 只把状态写回 checkpoint，不推进流程；供锁内快速落状态使用。 */
    public void saveState(Session session) throws Exception {
        graph.updateState(config(session.id), StateCodec.write(session), "human_feedback");
    }
    public void resume(Session session) throws Exception {
        var updated = graph.updateState(config(session.id), StateCodec.write(session), "human_feedback");
        graph.invokeAndGetOutput((Map<String, Object>) null, RunnableConfig.builder(updated)
                .addMetadata(RunnableConfig.HUMAN_FEEDBACK_METADATA_KEY, "resume").build());
    }
}
