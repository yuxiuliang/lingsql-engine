package com.lingsql.llm;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * OpenAI 兼容响应解析测试，覆盖供应商请求标识提取。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
class OpenAiChatResponseParserTest {

    private final OpenAiChatResponseParser parser = new OpenAiChatResponseParser(new ObjectMapper());

    @Test
    void parseShouldExtractProviderRequestIdAndTokens() {
        String json = """
                {
                  "id": "chatcmpl-abc123",
                  "choices": [{"message": {"content": "SELECT 1"}}],
                  "usage": {"total_tokens": 42}
                }
                """;

        OpenAiChatResponse response = parser.parse(json);

        assertEquals("SELECT 1", response.content());
        assertEquals(42, response.totalTokens());
        assertEquals("chatcmpl-abc123", response.providerRequestId());
    }

    @Test
    void parseShouldAllowMissingOrBlankProviderRequestId() {
        String json = """
                {
                  "id": "   ",
                  "choices": [{"message": {"content": "SELECT 1"}}],
                  "usage": {"total_tokens": 10}
                }
                """;

        OpenAiChatResponse response = parser.parse(json);

        assertEquals("SELECT 1", response.content());
        assertNull(response.providerRequestId());
    }
}
