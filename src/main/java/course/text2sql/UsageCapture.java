package course.text2sql;

import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

/**
 * 模型 token 用量采集（评测中台成本统计用）。
 *
 * QueryPlanner 把注入的 ChatModel 包一层，模型每次返回时读取 usage；
 * 一次规划内可能有多轮工具调用，按线程累加，规划结束后写入 Session。
 */
final class UsageCapture {
    private static final ThreadLocal<int[]> USAGE = ThreadLocal.withInitial(() -> new int[2]);

    private UsageCapture() {
    }

    static void reset() {
        int[] usage = USAGE.get();
        usage[0] = 0;
        usage[1] = 0;
    }

    static void record(Usage usage) {
        if (usage == null) {
            return;
        }
        int[] current = USAGE.get();
        current[0] += number(usage.getPromptTokens());
        current[1] += number(usage.getCompletionTokens());
    }

    /** 返回 [promptTokens, completionTokens]。 */
    static int[] snapshot() {
        return USAGE.get().clone();
    }

    private static int number(Integer value) {
        return value == null ? 0 : value;
    }

    /** 只做透传与 usage 采集，不改变模型行为。 */
    static final class RecordingChatModel implements ChatModel {
        private final ChatModel delegate;

        RecordingChatModel(ChatModel delegate) {
            this.delegate = delegate;
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            ChatResponse response = delegate.call(prompt);
            if (response != null && response.getMetadata() != null) {
                record(response.getMetadata().getUsage());
            }
            return response;
        }

        @Override
        public ChatOptions getDefaultOptions() {
            return delegate.getDefaultOptions();
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            return delegate.stream(prompt);
        }
    }
}
