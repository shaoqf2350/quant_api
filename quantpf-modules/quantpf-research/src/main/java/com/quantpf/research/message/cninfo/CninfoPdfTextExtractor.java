package com.quantpf.research.message.cninfo;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 公告 PDF 正文抽取（2026-12-15 用户要求：本地保存正文）。
 *
 * <p>单文件上限 20MB、正文上限 200 000 字符；抽取失败只记录并返回 null，不影响采集主流程。</p>
 */
public final class CninfoPdfTextExtractor {

    private static final Logger LOG = LoggerFactory.getLogger(CninfoPdfTextExtractor.class);
    static final int MAX_CHARS = 200_000;

    private CninfoPdfTextExtractor() {
    }

    /** 抽取 PDF 文本；失败返回 null（调用方按“正文缺失”处理，不阻断入库）。 */
    public static String extract(byte[] pdf) {
        if (pdf == null || pdf.length == 0) {
            return null;
        }
        try (PDDocument document = Loader.loadPDF(pdf)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String text = stripper.getText(document);
            if (text == null || text.isBlank()) {
                return null;
            }
            String normalized = text.replace("\r\n", "\n").replace('\u0000', ' ').trim();
            return normalized.length() > MAX_CHARS ? normalized.substring(0, MAX_CHARS) : normalized;
        } catch (Exception ex) {
            LOG.warn("PDF 正文抽取失败（size={}）：{}", pdf.length, ex.getClass().getSimpleName());
            return null;
        }
    }
}
