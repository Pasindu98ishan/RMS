package com.santhula.rms.printing.repo;

import com.santhula.rms.printing.domain.PrintJob;
import com.santhula.rms.printing.domain.PrintJobStatus;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface PrintJobRepository extends JpaRepository<PrintJob, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from PrintJob j where j.id = :id")
    Optional<PrintJob> findByIdForUpdate(@Param("id") UUID id);

    List<PrintJob> findByTerminalIdAndStatusInOrderByCreatedAtAsc(UUID terminalId, Collection<PrintJobStatus> statuses);

    List<PrintJob> findByTerminalIdOrderByCreatedAtDesc(UUID terminalId, Pageable page);

    List<PrintJob> findByTerminalIdAndStatusOrderByCreatedAtDesc(UUID terminalId, PrintJobStatus status, Pageable page);

    /** SENT jobs the agent never answered, and QUEUED jobs nobody picked up, older than {@code before}. */
    @Query("select j from PrintJob j where (j.status = com.santhula.rms.printing.domain.PrintJobStatus.SENT and j.sentAt < :before) "
            + "or (j.status = com.santhula.rms.printing.domain.PrintJobStatus.QUEUED and j.updatedAt < :before)")
    List<PrintJob> findStuck(@Param("before") Instant before);
}
