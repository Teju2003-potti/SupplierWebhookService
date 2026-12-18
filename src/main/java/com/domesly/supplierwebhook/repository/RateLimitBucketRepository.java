package com.domesly.supplierwebhook.repository;

import com.domesly.supplierwebhook.domain.RateLimitBucket;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface RateLimitBucketRepository extends JpaRepository<RateLimitBucket, Long> {
    Optional<RateLimitBucket> findByTenantId(String tenantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select b from RateLimitBucket b where b.tenantId = :tenantId")
    Optional<RateLimitBucket> findByTenantIdForUpdate(@Param("tenantId") String tenantId);
}
