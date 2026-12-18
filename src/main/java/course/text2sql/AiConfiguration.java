package course.text2sql;

import com.alibaba.cloud.ai.graph.checkpoint.BaseCheckpointSaver;
import com.alibaba.cloud.ai.graph.checkpoint.config.SaverConfig;
import com.alibaba.cloud.ai.graph.checkpoint.savers.file.FileSystemSaver;
import com.alibaba.cloud.ai.graph.checkpoint.savers.redis.RedisSaver;
import java.nio.file.Path;
import java.util.Map;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.*;
import org.springframework.ai.openai.api.OpenAiApi;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.*;
import org.springframework.retry.support.RetryTemplate;

@Configuration
public class AiConfiguration {
    @Bean(destroyMethod = "shutdown")
    @ConditionalOnExpression("'${app.redis-url:}'.trim().length() > 0")
    public RedissonClient redisClient(@Value("${app.redis-url}") String url) {
        Config config = new Config();
        config.useSingleServer().setAddress(url);
        return Redisson.create(config);
    }
    // 没有 Redis 时把 checkpoint 落到本地目录，同样能跨重启恢复会话。
    @Bean
    public SaverConfig saverConfig(ObjectProvider<RedissonClient> redis,
            @Value("${app.checkpoint-dir:data/checkpoints}") String checkpointDir) {
        RedissonClient client = redis.getIfAvailable();
        BaseCheckpointSaver saver = client == null
                ? FileSystemSaver.builder().targetFolder(Path.of(checkpointDir)).build()
                : RedisSaver.builder().redisson(client).build();
        return SaverConfig.builder().register(saver).build();
    }
    @Bean
    public ChatModel chatModel() {
        // 模型平台通过环境变量注入，默认仍是硅基流动，便于切换供应商（TokenPlus / DeepSeek 等）。
        var baseUrl = System.getenv().getOrDefault("LLM_BASE_URL", "https://api.siliconflow.cn");
        var apiKey = System.getenv().getOrDefault("LLM_API_KEY",
                System.getenv().getOrDefault("SILICONFLOW_API_KEY", ""));
        var model = System.getenv().getOrDefault("LLM_MODEL", "deepseek-ai/DeepSeek-V4.1-Flash");
        var api = OpenAiApi.builder().baseUrl(baseUrl).apiKey(apiKey).build();
        var options = OpenAiChatOptions.builder().model(model)
                .temperature(0.0).maxTokens(1800).extraBody(Map.of("enable_thinking", false))
                .internalToolExecutionEnabled(false).build();
        return OpenAiChatModel.builder().openAiApi(api).defaultOptions(options)
                .retryTemplate(RetryTemplate.builder().maxAttempts(1).fixedBackoff(1).build()).build();
    }
}
