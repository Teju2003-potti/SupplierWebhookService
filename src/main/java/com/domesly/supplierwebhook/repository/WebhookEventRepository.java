package com.domesly.supplierwebhook.repository;

import com.domesly.supplierwebhook.domain.WebhookEvent;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface WebhookEventRepository extends JpaRepository<WebhookEvent, Long> {
    Optional<WebhookEvent> findByTenantIdAndEventId(String tenantId, String eventId);
    List<WebhookEvent> findByTenantIdOrderByReceivedAtDesc(String tenantId);
    List<WebhookEvent> findByStatusIn(List<String> statuses);
    List<WebhookEvent> findByTenantIdAndStatusOrderByReceivedAtDesc(String tenantId, String status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select e from WebhookEvent e
            where e.status = 'RECEIVED'
               or (e.status = 'RETRY_SCHEDULED' and (e.nextRetryAt is null or e.nextRetryAt <= :now))
               or (e.status = 'PROCESSING' and e.processingStartedAt is not null and e.processingStartedAt <= :staleBefore)
            order by e.receivedAt asc
            """)
    List<WebhookEvent> findDueEventsForUpdate(
            @Param("now") Instant now,
            @Param("staleBefore") Instant staleBefore,
            Pageable pageable
    );
}
