package com.hmdp.guide;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Component
class Catalog {
    private final RestClient api;

    String preferences(String token, java.util.UUID session, String action, String value) {
        String path = "/guide-preferences/" + session;
        RestClient.RequestHeadersSpec<?> request = switch (action) {
            case "保存偏好" -> api.post().uri(path).contentType(
                    org.springframework.http.MediaType.parseMediaType("text/plain;charset=UTF-8")).body(value);
            case "清除偏好" -> api.delete().uri(path);
            default -> api.get().uri(path);
        };
        var response = request.header("authorization",token).retrieve().body(JsonNode.class);
        if (response == null || !response.path("success").asBoolean()) throw new IllegalStateException();
        return response.path("data").asText("");
    }

    Catalog() {
        this(8081);
    }

    @org.springframework.beans.factory.annotation.Autowired
    Catalog(@org.springframework.beans.factory.annotation.Value("${hmdp.guide.business-port:8081}") int port) {
        if (port < 1 || port > 65535) throw new IllegalArgumentException("业务端口无效");
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(1000);
        factory.setReadTimeout(2500);
        api = RestClient.builder().baseUrl("http://127.0.0.1:"+port).requestFactory(factory).build();
    }

    boolean authenticated(String token) {
        if (token == null || !token.matches("[a-fA-F0-9]{32}")) return false;
        try {
            var response = api.get().uri("/user/me").header("authorization",token)
                    .retrieve().body(JsonNode.class);
            if (response == null || !response.path("success").asBoolean()
                    || !response.path("data").hasNonNull("id"))
                throw new org.springframework.web.client.RestClientException("无法确认登录状态");
            return true;
        } catch (org.springframework.web.client.HttpClientErrorException.Unauthorized e) {
            return false;
        }
    }

    JsonNode favorites(String token, int page) {
        var response = api.get().uri("/favorites?page={page}",page)
                .header("authorization",token).retrieve().body(JsonNode.class);
        if (response == null || !response.path("success").asBoolean()) throw new IllegalStateException();
        return response.path("data");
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
