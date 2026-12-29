import MarkdownIt from 'markdown-it';

/**
 * 安全 Markdown 渲染实例：严格禁止原始 HTML 与自动链接识别，仅允许安全协议链接，防 XSS。
 *
 * @author 余炘洋
 * @date 2026-12-29
 */
const safeMarkdown = new MarkdownIt({
  html: false,
  breaks: true,
  linkify: false,
  typographer: false
});

const SAFE_LINK_PROTOCOL = /^(?:https?:|mailto:)/i;

safeMarkdown.validateLink = (url: string): boolean => {
  const normalized = (url || '').trim();
  return SAFE_LINK_PROTOCOL.test(normalized);
};

const defaultLinkOpenRenderer =
  safeMarkdown.renderer.rules.link_open ||
  ((tokens, idx, options, _env, self) => self.renderToken(tokens, idx, options));

safeMarkdown.renderer.rules.link_open = (tokens, idx, options, env, self) => {
  tokens[idx].attrSet('target', '_blank');
  tokens[idx].attrSet('rel', 'noopener noreferrer');
  return defaultLinkOpenRenderer(tokens, idx, options, env, self);
};

/**
 * 将助手答复安全渲染为 HTML（严禁渲染未转义原始 HTML）。
 *
 * @param content 助手 Markdown 原文
 * @return 安全 HTML 字符串
 * @author 余炘洋
 * @date 2026-12-29
 */
export const renderSafeMarkdown = (content?: string): string => {
  if (!content) {
    return '';
  }
  return safeMarkdown.render(content);
};
