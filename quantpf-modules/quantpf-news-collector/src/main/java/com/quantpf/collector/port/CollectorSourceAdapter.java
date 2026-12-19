package com.quantpf.collector.port;

import com.quantpf.collector.model.CollectorPayload;
import com.quantpf.collector.model.CollectorSource;

/**
 * 单源适配器 SPI：一个实现对应一个 parser_key + parser_version。
 *
 * <p>阶段 1 只定义接口与引擎调用约定，具体源适配器（RSS/RSSHub/JSON/HTML）在阶段 2
 * 实测清单通过后逐个加入；fetch 内不得打印/泄露密钥与 Cookie。</p>
 */
public interface CollectorSourceAdapter {

    String parserKey();

    String parserVersion();

    CollectorPayload fetch(CollectorSource source) throws Exception;
}
