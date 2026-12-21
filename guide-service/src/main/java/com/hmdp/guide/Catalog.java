package com.hmdp.guide;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class Catalog {
    private final RestClient api;

    Catalog() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(2500);
        api = RestClient.builder().baseUrl("http://127.0.0.1:8081").requestFactory(factory).build();
    }

    boolean authenticated(String token) {
        if (token == null || !token.matches("[a-fA-F0-9]{32}")) return false;
        try {
            var response = api.get().uri("/user/me").header("authorization",token)
                    .retrieve().body(JsonNode.class);
            return response != null && response.path("data").hasNonNull("id");
        } catch (RuntimeException e) {
            return false;
        }
    }

    String orderStatus(String token, long orderId) {
        var response = api.get().uri("/voucher-order/{id}/status", orderId)
                .header("authorization",token).retrieve().body(JsonNode.class);
        if (response == null || !response.path("success").asBoolean()) return "UNKNOWN";
        return response.path("data").asText("UNKNOWN");
    }

    JsonNode get(String path) {
        var response = api.get().uri(path).retrieve().body(JsonNode.class);
        if (response == null || !response.path("success").asBoolean()) {
            throw new IllegalArgumentException(response == null ? "服务暂不可用" :
                    response.path("errorMsg").asText("未查到结果"));
        }
        return response.path("data");
    }
}
