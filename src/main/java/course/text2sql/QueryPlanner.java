package course.text2sql;

import com.alibaba.cloud.ai.graph.agent.ReactAgent;
import java.util.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.stereotype.Component;
import static course.text2sql.Types.*;

@Component
public class QueryPlanner {
    private final ChatModel model;
    public QueryPlanner(ChatModel model) { this.model = new UsageCapture.RecordingChatModel(model); }

    public Decision interpret(Session session) throws Exception {
        var agent = ReactAgent.builder().name("query_planner").model(model)
                .instruction(Json.resource("policy.txt"))
                .tools(ToolCallbacks.from(Catalog.DATA))
                .outputSchema(Json.resource("decision-schema.json")).build();
        UsageCapture.reset();
        // 目录随消息内联下发：政策已明确不通过工具读取目录，模型单轮即可拿到指标与口径。
        var message = agent.call(Json.write(Map.of("catalog", Catalog.DATA.readCatalog(),
                "messages_oldest_first", session.messages)));
        int[] usage = UsageCapture.snapshot();
        session.promptTokens += usage[0];
        session.completionTokens += usage[1];
        session.totalTokens = session.promptTokens + session.completionTokens;
        return parseDecision(message.getText());
    }

    static Decision parseDecision(String result) {
        Decision decision = new BeanOutputConverter<>(Decision.class).convert(result);
        if (decision != null && "query".equals(decision.status()) && decision.plan() == null
                && decision.reason() != null && decision.reason().matches("(?s).*(?:不支持|不受支持|超出支持范围|故reject).*")) {
            decision = new Decision("reject", decision.reason(), decision.missing_fields(), null,
                    decision.tables(), decision.evidence());
        }
        if (decision == null || decision.status() == null || decision.reason() == null
                || decision.tables() == null || decision.missing_fields() == null
                || decision.evidence() == null || (!decision.status().equals("reject")
                    && (decision.plan() == null || decision.plan().dimensions() == null))) {
            throw new IllegalArgumentException("incomplete structured decision");
        }
        return decision;
    }

}
