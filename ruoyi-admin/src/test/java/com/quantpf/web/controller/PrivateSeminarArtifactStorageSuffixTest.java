package com.quantpf.web.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * sys_oss.file_suffix 改为“从 objectKey 推导”（唯一真源是对象键）。
 *
 * <p>旧链路（objectKey 以 {@code .md} 结尾）行为必须完全不变。</p>
 */
class PrivateSeminarArtifactStorageSuffixTest {

    @Test
    @DisplayName("key 后缀 .txt → .txt（旧实现会错落成 .md）")
    void textPlainSuffix() {
        assertEquals(".txt", PrivateSeminarArtifactStorage.suffixOf("quant/research/test/a/600000/abc.txt"));
    }

    @Test
    @DisplayName("key 后缀 .json → .json")
    void jsonSuffix() {
        assertEquals(".json", PrivateSeminarArtifactStorage.suffixOf("report/2026/abc.json"));
    }

    @Test
    @DisplayName("旧链路 key 后缀 .md → .md（行为不变）")
    void markdownSuffixUnchanged() {
        assertEquals(".md", PrivateSeminarArtifactStorage.suffixOf("quant/research/2026/12/01/report-1.md"));
    }

    @Test
    @DisplayName("key 无后缀 → null（走 mime 兜底）")
    void noSuffix() {
        assertNull(PrivateSeminarArtifactStorage.suffixOf("quant/research/abc"));
        assertNull(PrivateSeminarArtifactStorage.suffixOf(null));
    }

    @Test
    @DisplayName("key 后缀大写 → 转小写")
    void uppercaseSuffix() {
        assertEquals(".md", PrivateSeminarArtifactStorage.suffixOf("a/B.MD"));
    }

    @Test
    @DisplayName("key 后缀含怪字符或过长 → null（走兜底）")
    void weirdSuffix() {
        assertNull(PrivateSeminarArtifactStorage.suffixOf("a/b.m$d"));
        assertNull(PrivateSeminarArtifactStorage.suffixOf("a/b.123456789"));
        assertNull(PrivateSeminarArtifactStorage.suffixOf("a/b."));
    }
}