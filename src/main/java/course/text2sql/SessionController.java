package course.text2sql;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import static course.text2sql.Types.*;

@RestController
public class SessionController {
    private final Workflow workflow;
    private final RedissonClient redis;
    private final Object[] locks = Stream.generate(Object::new).limit(32).toArray();
    public SessionController(Workflow workflow, @Nullable RedissonClient redis) {
        this.workflow = workflow;
        this.redis = redis;
    }
    @GetMapping("/health") public Map<String, String> health() { return Map.of("status", "ok"); }
    @PostMapping("/sessions")
    public Session create(@RequestBody Map<String, String> body) {
        String question = body.get("question");
        if (question == null || question.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        Session session = new Session();
        session.id = UUID.randomUUID().toString();
        session.messages.add(question);
        workflow.start(session);
        return workflow.get(session.id);
    }
    @GetMapping("/sessions/{id}") public Session get(@PathVariable String id) { return workflow.get(id); }
    @GetMapping("/choices")
    public Map<String, String> choices() {
        Map<String, String> choices = new LinkedHashMap<>();
        choices.put("gmv", "成交额");
        choices.put("order_count", "订单量");
        choices.put("avg_order_amount", "客单价");
        choices.put("refund_rate", "退款率");
        choices.put("refund_orders", "退款单量");
        choices.put("after_sale_orders", "售后单量");
        choices.put("refund_amount", "退款金额");
        choices.put("refund_completion_rate", "退款完成率");
        choices.put("active_buyers", "下单买家数");
        choices.put("other", "都不是，重新描述");
        return choices;
    }
    @PostMapping("/sessions/{id}/respond")
    public Session respond(@PathVariable String id, @RequestBody Reply reply) throws Exception {
        Session session = advanceLocked(id, reply);
        // 执行放在锁外：模型调用和查库耗时再长，也不会阻塞同一会话的其他请求。
        try {
            if ("ask".equals(reply.action())) {
                // 多轮追问沿用同一 threadId，但要从 START 重新进入 planner 重新规划。
                workflow.start(session);
            } else {
                workflow.resume(session);
            }
        } catch (Exception exception) {
            session.stage = "error";
            session.reason = "执行失败：" + exception.getMessage();
            workflow.saveState(session);
            throw exception;
        }
        return workflow.get(id);
    }

    /** 锁内只做「读-校验-迁移-落状态」，不做模型调用和 SQL 执行。 */
    private Session advanceLocked(String id, Reply reply) throws Exception {
        if (redis == null) {
            synchronized (locks[Math.floorMod(id.hashCode(), locks.length)]) {
                return advance(id, reply);
            }
        }
        RLock lock = redis.getLock("lock:session:" + id);
        if (!lock.tryLock(3, TimeUnit.SECONDS)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        try { return advance(id, reply); }
        finally { lock.unlock(); }
    }

    private Session advance(String id, Reply reply) throws Exception {
        Session session = workflow.get(id);
        // done 之后允许继续追问（多轮），其余状态仍只接受 confirm / clarify。
        boolean canFollowUp = "done".equals(session.stage) && "ask".equals(reply.action());
        if (session.revision != reply.revision()
                || (!canFollowUp && !Set.of("confirm", "clarify").contains(session.stage))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT);
        }
        switch (reply.action()) {
            case "confirm" -> {
                if (!session.stage.equals("confirm")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                session.stage = "executing";
            }
            case "cancel" -> session.stage = "cancelled";
            case "choose" -> QueryRules.choose(session, reply.choice());
            case "reply", "ask" -> {
                if (reply.text() == null || reply.text().isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                if ("ask".equals(reply.action()) && !"done".equals(session.stage)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
                }
                if ("reply".equals(reply.action())
                        && (session.choice.metric() != null || session.choice.start() != null)) {
                    session.messages.add("此前本人选择的口径和日期：" + session.choice);
                }
                if ("ask".equals(reply.action())) {
                    // 新一轮问题不继承上一轮结果，避免失败时返回旧数据。
                    session.rows = List.of();
                    session.reason = "";
                    session.executions = 0;
                }
                session.messages.add(reply.text());
                session.choice = new Choice(null, null, null);
                session.stage = "pending";
            }
            default -> throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        session.revision++;
        workflow.saveState(session);
        return session;
    }
}
