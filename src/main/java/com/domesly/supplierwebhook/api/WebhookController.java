package com.domesly.supplierwebhook.api;

import com.domesly.supplierwebhook.service.WebhookIngestionService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/webhooks")
public class WebhookController {
    private final WebhookIngestionService ingestionService;

    public WebhookController(WebhookIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @PostMapping("/{tenantId}")
    public ResponseEntity<ApiResponse> receive(
            @PathVariable String tenantId,
            @RequestHeader("X-Event-Id") String eventId,
            @RequestHeader("X-Signature") String signature,
            @RequestBody String rawBody) {
        var result = ingestionService.ingest(tenantId, eventId, signature, rawBody);
        return switch (result.status()) {
            case "ACCEPTED" -> ResponseEntity.status(HttpStatus.ACCEPTED)
                    .body(new ApiResponse(result.status(), false));
            case "DUPLICATE" -> ResponseEntity.ok(new ApiResponse(result.status(), true));
            case "UNKNOWN_TENANT" -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(new ApiResponse(result.status(), false));
            case "RATE_LIMITED" -> ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .body(new ApiResponse(result.status(), false));
            default -> ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                    .body(new ApiResponse(result.status(), false));
        };
    }

    public record ApiResponse(String status, boolean duplicate) {}
}
