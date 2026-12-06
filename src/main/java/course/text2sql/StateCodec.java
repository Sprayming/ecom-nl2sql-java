package course.text2sql;

import java.util.Map;
import com.alibaba.cloud.ai.graph.OverAllState;
import static course.text2sql.Types.Session;

/** checkpoint只保存一种表示，节点拿到的是独立的业务状态对象。 */
final class StateCodec {
    static Session read(OverAllState state) {
        return Json.read(state.value("session").orElseThrow().toString(), Session.class);
    }
    static Map<String, Object> write(Session session) {
        return Map.of("session", Json.write(session));
    }
}
