package com.insurance.insurancemgmt.integration.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface IntegrationRequestRepository extends JpaRepository<IntegrationRequest, Long> {

    Optional<IntegrationRequest> findByCorrelationId(UUID correlationId);

    List<IntegrationRequest> findByStatus(IntegrationStatus status);

    List<IntegrationRequest> findByStatusIn(Collection<IntegrationStatus> statuses);

    /**
     * Compare-and-set status update (ADR-0006). The version is incremented in
     * the same statement so {@code @Version} stays consistent with the row.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update IntegrationRequest r set r.status = :next, r.version = r.version + 1, "
            + "r.updatedAt = :updatedAt, r.completedAt = :completedAt "
            + "where r.correlationId = :correlationId and r.status = :expected")
    int compareAndSetStatus(@Param("correlationId") UUID correlationId,
                            @Param("expected") IntegrationStatus expected,
                            @Param("next") IntegrationStatus next,
                            @Param("updatedAt") Instant updatedAt,
                            @Param("completedAt") Instant completedAt);

    /**
     * Compare-and-set status update that also stores the partner reference
     * returned by the synchronous submit (M5).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update IntegrationRequest r set r.status = :next, r.version = r.version + 1, "
            + "r.partnerReference = :partnerReference, "
            + "r.updatedAt = :updatedAt, r.completedAt = :completedAt "
            + "where r.correlationId = :correlationId and r.status = :expected")
    int compareAndSetStatusWithPartnerReference(@Param("correlationId") UUID correlationId,
                                                @Param("expected") IntegrationStatus expected,
                                                @Param("next") IntegrationStatus next,
                                                @Param("partnerReference") String partnerReference,
                                                @Param("updatedAt") Instant updatedAt,
                                                @Param("completedAt") Instant completedAt);

    /**
     * Compare-and-set status update that records the failure code/message
     * alongside a transition to {@code FAILED} (M5/M7).
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update IntegrationRequest r set r.status = :next, r.version = r.version + 1, "
            + "r.failureCode = :failureCode, r.failureMessage = :failureMessage, "
            + "r.updatedAt = :updatedAt, r.completedAt = :completedAt "
            + "where r.correlationId = :correlationId and r.status = :expected")
    int compareAndSetStatusWithFailure(@Param("correlationId") UUID correlationId,
                                       @Param("expected") IntegrationStatus expected,
                                       @Param("next") IntegrationStatus next,
                                       @Param("failureCode") String failureCode,
                                       @Param("failureMessage") String failureMessage,
                                       @Param("updatedAt") Instant updatedAt,
                                       @Param("completedAt") Instant completedAt);

    /**
     * Finds integration requests in {@link IntegrationStatus#AWAITING_CALLBACK}
     * whose {@code updatedAt} is older than the given cutoff, i.e. requests that
     * have been waiting for a callback longer than the configured timeout.
     */
    List<IntegrationRequest> findByStatusAndUpdatedAtBefore(
            IntegrationStatus status, Instant updatedAtBefore);
}
