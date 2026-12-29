package com.lingsql.billing.service;

import lombok.extern.slf4j.Slf4j;
import org.openpdf.text.Document;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.PageSize;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfWriter;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 计费对账 PDF 导出器：生成不可变的图文对账回执。
 *
 * <p>使用 OpenPDF（LGPL/MPL）而非 iText（AGPL），避免开源项目的许可证传染风险；
 * 优先尝试宿主环境或内置中文字体以正确渲染中文表头与内容，缺失时安全降级为默认字体。</p>
 *
 * @author 余炘洋
 * @date 2026-10-05
 */
@Slf4j
@Component
public class BillingReconcilePdfExporter {

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final List<String> SYSTEM_CJK_FONT_CANDIDATES = List.of(
            "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/noto-cjk/NotoSansCJK-Regular.ttc",
            "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc",
            "/usr/share/fonts/truetype/arphic/uming.ttc",
            "C:\\Windows\\Fonts\\msyh.ttc",
            "C:\\Windows\\Fonts\\simsun.ttc",
            "C:\\Windows\\Fonts\\simhei.ttf"
    );

    /**
     * 导出计费对账 PDF。
     *
     * @param title   报告标题
     * @param headers 表头
     * @param rows    数据行
     * @return PDF 字节数组
     */
    public byte[] export(String title, List<String> headers, List<List<String>> rows) {
        if (headers == null || headers.isEmpty()) {
            throw new IllegalArgumentException("对账表头不能为空");
        }
        BaseFont cjkBaseFont = resolveCjkBaseFont();
        Font titleFont = createFont(cjkBaseFont, 16, Font.BOLD);
        Font bodyFont = createFont(cjkBaseFont, 10, Font.NORMAL);
        Font headerFont = createFont(cjkBaseFont, 10, Font.BOLD);
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Document document = new Document(PageSize.A4);
            PdfWriter.getInstance(document, out);
            document.open();
            document.add(new Paragraph(title == null ? "" : title, titleFont));
            document.add(new Paragraph("生成时间: " + LocalDateTime.now().format(DATE_TIME_FORMATTER), bodyFont));
            document.add(new Paragraph(" ", bodyFont));

            PdfPTable table = new PdfPTable(headers.size());
            table.setWidthPercentage(100);
            for (String header : headers) {
                PdfPCell cell = new PdfPCell(new Phrase(header == null ? "" : header, headerFont));
                cell.setHorizontalAlignment(Element.ALIGN_CENTER);
                table.addCell(cell);
            }
            if (rows != null) {
                for (List<String> row : rows) {
                    for (int i = 0; i < headers.size(); i++) {
                        String cellValue = row != null && i < row.size() && row.get(i) != null ? row.get(i) : "";
                        table.addCell(new PdfPCell(new Phrase(cellValue, bodyFont)));
                    }
                }
            }
            document.add(table);
            document.close();
            return out.toByteArray();
        } catch (Exception exception) {
            log.error("对账 PDF 导出失败: title={}", title, exception);
            throw new IllegalStateException("对账 PDF 导出失败", exception);
        }
    }

    private Font createFont(BaseFont baseFont, float size, int style) {
        if (baseFont != null) {
            return new Font(baseFont, size, style);
        }
        return new Font(Font.HELVETICA, size, style);
    }

    private BaseFont resolveCjkBaseFont() {
        for (String candidate : SYSTEM_CJK_FONT_CANDIDATES) {
            try {
                if (!Files.isRegularFile(Path.of(candidate))) {
                    continue;
                }
                String fontSpec = candidate.toLowerCase().endsWith(".ttc") ? candidate + ",0" : candidate;
                return BaseFont.createFont(fontSpec, BaseFont.IDENTITY_H, BaseFont.EMBEDDED);
            } catch (Exception ignored) {
                // 候选字体不可用时静默尝试下一个字体
            }
        }
        try {
            return BaseFont.createFont("STSong-Light", "UniGB-UCS2-H", BaseFont.NOT_EMBEDDED);
        } catch (Exception ignored) {
            log.debug("未检测到可用中文字体，对账 PDF 导出已降级为默认 Helvetica 字体");
            return null;
        }
    }
}