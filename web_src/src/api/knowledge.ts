import {request} from '@/utils/request';

/**
 * 知识库文档状态。
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
export type KnowledgeDocumentStatus = 'DRAFT' | 'PUBLISHED' | 'ARCHIVED';

/**
 * 通用分页结果。
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
export interface PageResult<T> {
  list: T[];
  total: number;
  page: number;
  size: number;
}

/**
 * 知识库文档视图。
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
export interface KnowledgeDocumentView {
  id: number;
  tenantId: string;
  title: string;
  content: string;
  source: string;
  version: string;
  status: KnowledgeDocumentStatus;
  createdBy?: string | null;
  createdAt?: string;
  updatedAt?: string;
}

/**
 * 新建知识库文档请求。
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
export interface KnowledgeDocumentCreateRequest {
  tenantId?: string;
  title: string;
  content: string;
  source: string;
  version?: string;
}

/**
 * 更新知识库文档请求。
 *
 * @author 余炘洋
 * @date 2026-10-28
 */
export interface KnowledgeDocumentUpdateRequest {
  title: string;
  content: string;
  source: string;
  version?: string;
}

/**
 * 分页查询知识库文档。
 *
 * @param params 查询条件
 * @return 分页结果
 * @author 余炘洋
 * @date 2026-10-28
 */
export const fetchKnowledgeDocuments = async (params: {
  tenantId?: string;
  status?: string;
  keyword?: string;
  page?: number;
  size?: number;
} = {}): Promise<PageResult<KnowledgeDocumentView>> => {
  const query = new URLSearchParams();
  if (params.tenantId) {
    query.set('tenantId', params.tenantId);
  }
  if (params.status) {
    query.set('status', params.status);
  }
  if (params.keyword) {
    query.set('keyword', params.keyword);
  }
  query.set('page', String(params.page ?? 1));
  query.set('size', String(params.size ?? 20));
  return request<PageResult<KnowledgeDocumentView>>(
    `/api/v1/admin/knowledge-documents?${query.toString()}`
  );
};

/**
 * 创建知识库文档（默认草稿状态）。
 *
 * @param payload 创建请求
 * @return 文档视图
 * @author 余炘洋
 * @date 2026-10-28
 */
export const createKnowledgeDocument = async (
  payload: KnowledgeDocumentCreateRequest
): Promise<KnowledgeDocumentView> => {
  return request<KnowledgeDocumentView>('/api/v1/admin/knowledge-documents', {
    method: 'POST',
    body: JSON.stringify(payload)
  });
};

/**
 * 更新知识库文档。
 *
 * @param id      文档主键
 * @param payload 更新请求
 * @return 文档视图
 * @author 余炘洋
 * @date 2026-10-28
 */
export const updateKnowledgeDocument = async (
  id: number,
  payload: KnowledgeDocumentUpdateRequest
): Promise<KnowledgeDocumentView> => {
  return request<KnowledgeDocumentView>(
    `/api/v1/admin/knowledge-documents/${encodeURIComponent(String(id))}`,
    {
      method: 'PUT',
      body: JSON.stringify(payload)
    }
  );
};

/**
 * 发布知识库文档并触发受控索引构建。
 *
 * @param id 文档主键
 * @return 发布后的文档视图
 * @author 余炘洋
 * @date 2026-10-28
 */
export const publishKnowledgeDocument = async (id: number): Promise<KnowledgeDocumentView> => {
  return request<KnowledgeDocumentView>(
    `/api/v1/admin/knowledge-documents/${encodeURIComponent(String(id))}/publish`,
    {
      method: 'POST'
    }
  );
};

/**
 * 归档知识库文档并清理其检索分块。
 *
 * @param id 文档主键
 * @return 归档后的文档视图
 * @author 余炘洋
 * @date 2026-10-28
 */
export const archiveKnowledgeDocument = async (id: number): Promise<KnowledgeDocumentView> => {
  return request<KnowledgeDocumentView>(
    `/api/v1/admin/knowledge-documents/${encodeURIComponent(String(id))}/archive`,
    {
      method: 'POST'
    }
  );
};

/**
 * 删除知识库文档。
 *
 * @param id 文档主键
 * @return 空响应
 * @author 余炘洋
 * @date 2026-10-28
 */
export const deleteKnowledgeDocument = async (id: number): Promise<void> => {
  return request<void>(
    `/api/v1/admin/knowledge-documents/${encodeURIComponent(String(id))}`,
    {
      method: 'DELETE'
    }
  );
};
