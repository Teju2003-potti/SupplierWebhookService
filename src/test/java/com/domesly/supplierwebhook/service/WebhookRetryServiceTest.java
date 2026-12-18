package com.domesly.supplierwebhook.service;

import com.domesly.supplierwebhook.domain.WebhookEvent;
import com.domesly.supplierwebhook.repository.WebhookEventRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "app.retry.poll-interval-ms=60000")
class WebhookRetryServiceTest {
    @Autowired
    private WebhookEventRepository repository;

    @Autowired
    private WebhookRetryService retryService;

    @Test
    void successfulEventBecomesProcessed() {
        WebhookEvent event = repository.saveAndFlush(
                new WebhookEvent("retry-test", "success-" + System.nanoTime(), "{\"ok\":true}"));

        retryService.processDueEvents();

        WebhookEvent updated = repository.findById(event.getId()).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo("PROCESSED");
        assertThat(updated.getAttempts()).isZero();
    }

    @Test
    void repeatedFailuresEventuallyMoveEventToDeadLetterQueue() {
        WebhookEvent event = repository.saveAndFlush(
                new WebhookEvent("retry-test", "failure-" + System.nanoTime(),
                        "{\"simulateFailure\":true}"));

        retryService.processDueEvents();
        WebhookEvent afterFirst = repository.findById(event.getId()).orElseThrow();
        assertThat(afterFirst.getStatus()).isEqualTo("RETRY_SCHEDULED");
        assertThat(afterFirst.getAttempts()).isEqualTo(1);

        // Make the retry due immediately for a deterministic test.
        afterFirst.recordFailure("test clock adjustment", Instant.now().minusSeconds(30));
        repository.saveAndFlush(afterFirst);
        // It now has attempt 2 and a retry time in the past.
        retryService.processDueEvents();

        WebhookEvent afterThird = repository.findById(event.getId()).orElseThrow();
        assertThat(afterThird.getStatus()).isEqualTo("DEAD_LETTER");
        assertThat(afterThird.getAttempts()).isEqualTo(3);
        assertThat(afterThird.getLastError()).contains("Simulated downstream");
    }
}
