package com.medislot.ai.config;

import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import com.google.genai.types.HttpRetryOptions;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatModel;
import org.springframework.ai.google.genai.GoogleGenAiChatOptions;
import org.springframework.ai.google.genai.common.GoogleGenAiThinkingLevel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.retry.RetryPolicy;
import org.springframework.core.retry.RetryTemplate;

@Configuration(proxyBeanMethods = false)
public class AssistantModel {
    @Bean
    @ConditionalOnProperty(name = "medislot.assistant.gemini-enabled", matchIfMissing = true)
    public Client assistantGeminiClient(@Value("${GEMINI_API_KEY}") String key) {
        if (key.isBlank()) { throw new IllegalStateException("GEMINI_API_KEY is required."); }
        return Client.builder().apiKey(key).vertexAI(false)
                .httpOptions(HttpOptions.builder().timeout(8000)
                        .retryOptions(HttpRetryOptions.builder().attempts(1)).build())
                .build();
    }

    @Bean
    @ConditionalOnProperty(name = "medislot.assistant.gemini-enabled", matchIfMissing = true)
    ChatModel assistantChatModel(Client client) {
        var options = GoogleGenAiChatOptions.builder().model("gemini-3.1-flash-lite")
                .maxOutputTokens(512).thinkingLevel(GoogleGenAiThinkingLevel.MINIMAL)
                .includeThoughts(true).googleSearchRetrieval(false).useCachedContent(false).build();
        return GoogleGenAiChatModel.builder().genAiClient(client).options(options)
                .retryTemplate(new RetryTemplate(RetryPolicy.builder().maxRetries(0).build())).build();
    }

    @Bean
    ChatClient assistantChatClient(ChatModel chatModel) {
        // Only the application executes a validated tool call, at most once per turn.
        return ChatClient.builder(chatModel)
                .defaultAdvisors(ToolCallingAdvisor.builder().toolExecutionEligibilityChecker(response -> false).build())
                .build();
    }
}
