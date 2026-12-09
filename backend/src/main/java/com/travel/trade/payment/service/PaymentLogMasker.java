package com.travel.trade.payment.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 回调日志脱敏：签名、买家标识、密钥类字段统一替换为 ***。
 */
@Component
@RequiredArgsConstructor
public class PaymentLogMasker {

    private final ObjectMapper objectMapper;

    public String maskBody(Object body) {
        try {
            JsonNode node = objectMapper.valueToTree(body);
            maskNode(node);
            return objectMapper.writeValueAsString(node);
        } catch (Exception e) {
            return "\"***\"";
        }
    }

    public String maskSignature(String signature) {
        if (!StringUtils.hasText(signature)) {
            return null;
        }
        if (signature.length() <= 12) {
            return "***";
        }
        return signature.substring(0, 6) + "***" + signature.substring(signature.length() - 4);
    }

    private void maskNode(JsonNode node) {
        if (node instanceof ObjectNode objectNode) {
            List<String> names = new ArrayList<>();
            objectNode.fieldNames().forEachRemaining(names::add);
            for (String name : names) {
                if (isSensitive(name)) {
                    objectNode.put(name, "***");
                } else {
                    maskNode(objectNode.get(name));
                }
            }
        } else if (node != null && node.isArray()) {
            node.forEach(this::maskNode);
        }
    }

    private static boolean isSensitive(String name) {
        String key = name.toLowerCase(Locale.ROOT);
        return key.contains("sign") || key.contains("buyer")
                || key.contains("private") || key.contains("cert")
                || key.equals("key") || key.endsWith("_key");
    }
}
