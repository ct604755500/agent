package com.example.complaintassistant.service;

import com.example.complaintassistant.domain.model.PolicyEvidence;
import java.io.IOException;

/** 为业务工具检索规范条款，检索来源由配置决定。 */
public interface PolicyRetriever {
    /**
     * @param query 去掉首尾空白的业务关键词
     * @return 检索状态和可以引用的条款
     * @throws IOException 检索服务调用失败或返回内容无法读取
     */
    PolicyEvidence search(String query) throws IOException;
}
