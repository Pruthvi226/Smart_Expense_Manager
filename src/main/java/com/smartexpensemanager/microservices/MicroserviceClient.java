package com.smartexpensemanager.microservices;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.smartexpensemanager.dto.response.AnalyticsResponse;
import com.smartexpensemanager.dto.response.PagedResponse;
import com.smartexpensemanager.entity.Notification;
import com.smartexpensemanager.exception.ResourceNotFoundException;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name="app.microservices.enabled", havingValue="true")
public class MicroserviceClient {
    private final ObjectMapper mapper;
    private final String analytics, notifications, token, role, ledgerUrl, deletionToken;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public MicroserviceClient(ObjectMapper mapper,
            @Value("${app.microservices.analytics-url:http://analytics:8000}") String analytics,
            @Value("${app.microservices.notifications-url:http://notifications:8000}") String notifications,
            @Value("${app.microservices.token:}") String token,
            @Value("${app.distributed.role:legacy}") String role,
            @Value("${app.distributed.ledger-url:http://ledger:10000}") String ledgerUrl,
            @Value("${app.distributed.deletion-token:}") String deletionToken) {
        if (token.length() < 32) throw new IllegalArgumentException("Microservices token must contain at least 32 characters");
        this.mapper=mapper; this.analytics=analytics; this.notifications=notifications; this.token=token;
        this.role=role; this.ledgerUrl=ledgerUrl; this.deletionToken=deletionToken;
        if ("identity".equals(role) && deletionToken.length()<32) throw new IllegalArgumentException("Deletion token required");
    }

    private HttpResponse<String> call(String method, String url, String body) {
        try {
            var request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(5))
                    .header("Authorization", "Bearer " + token).header("Content-Type", "application/json")
                    .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RemoteServiceException();
        } catch (Exception e) {
            throw new RemoteServiceException();
        }
    }

    private String success(HttpResponse<String> response) {
        if (response.statusCode() < 200 || response.statusCode() >= 300) throw new RemoteServiceException();
        return response.body();
    }

    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception e) { throw new RemoteServiceException(); }
    }

    private <T> T parse(String value, TypeReference<T> type) {
        try { return mapper.readValue(value, type); }
        catch (Exception e) { throw new RemoteServiceException(); }
    }

    public AnalyticsResponse analytics(Map<String,Object> snapshot) {
        return parse(success(call("POST", analytics+"/internal/v1/analytics", json(snapshot))), new TypeReference<AnalyticsResponse>() {});
    }

    public void deliver(String payload) {
        if ("identity".equals(role)) {
            try {
                var event=mapper.readTree(payload);
                if ("USER_DELETED".equals(event.path("type").asText())) {
                    var request=HttpRequest.newBuilder(URI.create(ledgerUrl+"/api/internal/v1/ledger/deletion"))
                        .timeout(Duration.ofSeconds(5)).header("Content-Type","application/json")
                        .header("X-SEM-Deletion-Token",deletionToken)
                        .POST(HttpRequest.BodyPublishers.ofString(json(Map.of("userId",event.path("userId").asLong())))).build();
                    success(http.send(request,HttpResponse.BodyHandlers.ofString()));
                }
            } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new RemoteServiceException(); }
              catch (Exception e) { throw new RemoteServiceException(); }
        }
        success(call("POST", notifications+"/internal/v1/events", payload));
    }

    public PagedResponse<Notification> inbox(Long user, int page, int size) {
        return parse(success(call("GET", notifications+"/internal/v1/users/"+user+"/notifications?page="+page+"&size="+size, null)),
                new TypeReference<PagedResponse<Notification>>() {});
    }

    public List<Notification> export(Long user) {
        return parse(success(call("GET", notifications+"/internal/v1/users/"+user+"/export", null)),
                new TypeReference<List<Notification>>() {});
    }

    public void mark(Long user, Long id) {
        var response = call("PATCH", notifications+"/internal/v1/users/"+user+"/notifications/"+id+"/read", null);
        if (response.statusCode()==404) throw new ResourceNotFoundException("Notification","id",id);
        success(response);
    }
}
