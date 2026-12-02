package com.englow3.support.repository;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import com.englow3.support.entity.SupportTicket;
import com.englow3.support.entity.SupportTicketStatus;

public interface SupportTicketRepository extends JpaRepository<SupportTicket, UUID> {
    Page<SupportTicket> findByReporterId(UUID reporterId, Pageable pageable);

    Page<SupportTicket> findByStatus(SupportTicketStatus status, Pageable pageable);
}
