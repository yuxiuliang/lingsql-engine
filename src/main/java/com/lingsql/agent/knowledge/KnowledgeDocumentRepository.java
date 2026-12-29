package com.lingsql.agent.knowledge;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/**
 * 知识库文档仓储：支持受控关键词召回与租户隔离管理查询。
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
public interface KnowledgeDocumentRepository extends JpaRepository<KnowledgeDocument, Long>,
        JpaSpecificationExecutor<KnowledgeDocument> {

    /**
     * 单词项检索返回的默认条数上限。
     */
    int DEFAULT_SEARCH_LIMIT = 20;

    /**
     * 按租户检索已发布知识文档（强制 LIKE 通配符转义与 Top20 上限）。
     *
     * @param tenantId 租户标识
     * @param keyword  已转义通配符的关键词
     * @param pageable 条数上限
     * @return 命中文档列表
     * @author 余炘洋
     * @date 2026-10-28
     */
    @Query("""
            select d from KnowledgeDocument d
            where d.tenantId = :tenantId
              and d.status = 'PUBLISHED'
              and (
                lower(d.title) like lower(concat('%', :keyword, '%')) escape '\\'
                or lower(d.content) like lower(concat('%', :keyword, '%')) escape '\\'
              )
            order by d.id asc
            """)
    List<KnowledgeDocument> searchTop(@Param("tenantId") String tenantId,
                                      @Param("keyword") String keyword,
                                      Pageable pageable);

    /**
     * 按租户检索已发布知识文档（默认限制 Top20，兼容既有调用方与测试）。
     *
     * @param tenantId 租户标识
     * @param keyword  已转义通配符的关键词
     * @return 最多 20 条命中文档
     * @author 余炘洋
     * @date 2026-10-28
     */
    default List<KnowledgeDocument> search(String tenantId, String keyword) {
        return searchTop(tenantId, keyword, PageRequest.of(0, DEFAULT_SEARCH_LIMIT));
    }

    /**
     * 按主键与租户标识定位文档，保证租户隔离。
     *
     * @param id       文档主键
     * @param tenantId 租户标识
     * @return 文档
     * @author 余炘洋
     * @date 2026-10-28
     */
    Optional<KnowledgeDocument> findByIdAndTenantId(Long id, String tenantId);
}
