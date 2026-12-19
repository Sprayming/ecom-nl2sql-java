package course.text2sql;

import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.checkpoint.savers.file.FileSystemSaver;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static course.text2sql.Types.*;

/** 教学模拟验证流程，与真实模型得分分开。 */
class WorkflowTest {
    static String databaseUrl() {
        return "jdbc:sqlite:" + System.getProperty("nl2sql.db", "data/ecom_platform.db");
    }
    @Test void choicesCheckpointAndConcurrentConfirmation(@TempDir Path folder) throws Exception {
        var saver = SaverConfig.builder().register(FileSystemSaver.builder().targetFolder(folder).build()).build();
        var database = new ReadOnlyQueryExecutor(new DriverManagerDataSource(databaseUrl()));
        QueryPlanner fake = new QueryPlanner(null) {
            @Override public Decision interpret(Session s) {
                return new Decision("clarify", "请选择日期", List.of("date"),
                        new Plan("gmv", null, null, List.of("city"), null, null, true),
                        List.of("ads_order_day_metric"), Map.of(
                            "metric", List.of(new Evidence(0,"成交额")),
                            "dimension", List.of(new Evidence(0,"按城市"))));
            }
        };
        var workflow = new Workflow(fake, database, saver);
        var controller = new SessionController(workflow, null);
        Session initial = controller.create(Map.of("question", "按城市列出成交额"));
        assertEquals("clarify", initial.stage);assertEquals(0,initial.executions);
        assertThrows(ResponseStatusException.class, () -> controller.respond(initial.id,new Reply(0,"confirm",null,null)));
        Session chosen = controller.respond(initial.id, new Reply(0,"choose",null,new Choice(null,"2026-11-01","2026-11-20")));
        assertEquals("confirm",chosen.stage);assertEquals(List.of("city"),chosen.decision.plan().dimensions());
        // 换一个 Workflow 实例重新读文件，验证没有 Redis 也能恢复会话。
        var reloaded = SaverConfig.builder().register(FileSystemSaver.builder().targetFolder(folder).build()).build();
        var restored = new Workflow(fake,database,reloaded).get(initial.id);
        assertEquals(chosen.choice,restored.choice);assertEquals(chosen.decision,restored.decision);
        assertThrows(ResponseStatusException.class, () -> controller.respond(initial.id,new Reply(0,"confirm",null,null)));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> confirm = () -> {
                try { return controller.respond(initial.id,new Reply(1,"confirm",null,null)).stage.equals("done"); }
                catch (ResponseStatusException e) { assertEquals(409,e.getStatusCode().value());return false; }
            };
            var results = pool.invokeAll(List.of(confirm,confirm));
            assertNotEquals(results.get(0).get(),results.get(1).get());
        } finally { pool.shutdown(); }
        assertEquals(1,controller.get(initial.id).executions);
    }
}
