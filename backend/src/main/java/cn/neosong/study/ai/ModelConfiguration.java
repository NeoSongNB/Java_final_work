package cn.neosong.study.ai;

import cn.neosong.study.exception.ApiException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.openai.OpenAiChatModel;
import dev.langchain4j.model.openai.OpenAiChatRequestParameters;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class ModelConfiguration {
    static final String ARK_URL = "https://ark.cn-beijing.volces.com/api/v3";

    @Bean
    ChatModel studyChatModel(@Value("${app.model.base-url}") String baseUrl,
                            @Value("${app.model.name}") String name,
                            @Value("${app.model.timeout}") Duration timeout) {
        String key = System.getenv("APP_MODEL_API_KEY");
        if ((key == null || key.isBlank()) && baseUrl.equals("https://api.deepseek.com")) {
            key = System.getenv("DEEPSEEK_API_KEY");
        }
        if (key == null || key.isBlank()) {
            return new ChatModel() {
                @Override
                public ChatResponse doChat(ChatRequest request) {
                    throw ApiException.modelUnavailable("模型未配置，请设置 APP_MODEL_API_KEY");
                }
            };
        }
        return openAiCompatible(baseUrl, key, name, timeout);
    }

    static ChatModel openAiCompatible(String baseUrl, String key, String name, Duration timeout) {
        return openAiCompatible(baseUrl, key, name, timeout, usesArk(baseUrl));
    }

    static ChatModel openAiCompatible(String baseUrl, String key, String name, Duration timeout, boolean ark) {
        var builder = OpenAiChatModel.builder().baseUrl(baseUrl).apiKey(key).modelName(name).temperature(0.0)
                .timeout(timeout).maxRetries(0).logRequests(false).logResponses(false);
        if (ark) builder.defaultRequestParameters(OpenAiChatRequestParameters.builder().reasoningEffort("none").build());
        return builder.build();
    }

    static boolean usesArk(String baseUrl) {
        return ARK_URL.equals(baseUrl) || (ARK_URL + "/").equals(baseUrl);
    }
}
