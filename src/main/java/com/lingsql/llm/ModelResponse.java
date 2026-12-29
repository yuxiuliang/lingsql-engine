package com.lingsql.llm;

/**
 * 模型调用的标准化响应。
 *
 * @param content 模型输出
 * @param tokenCount Token 总量
 * @param providerRequestId 供应商响应请求标识，未返回时为空
 * @author 余炘洋
 * @date 2026-08-15
 */
record ModelResponse(String content, Integer tokenCount, String providerRequestId) {

    /**
     * 兼容构造：不含供应商请求标识。
     *
     * @param content 模型输出
     * @param tokenCount Token 总量
     */
    ModelResponse(String content, Integer tokenCount) {
        this(content, tokenCount, null);
    }
}
