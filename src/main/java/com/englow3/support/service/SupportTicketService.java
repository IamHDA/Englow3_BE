package com.englow3.support.service;

import java.util.UUID;
import org.springframework.data.domain.Page;
import com.englow3.support.dto.command.CreateSupportTicketCommand;
import com.englow3.support.dto.command.HandleSupportTicketCommand;
import com.englow3.support.dto.result.SupportImageUploadResult;
import com.englow3.support.dto.result.SupportTicketResult;
import com.englow3.support.entity.SupportTicketStatus;

public interface SupportTicketService {
    SupportImageUploadResult startImageUpload(String contentType, long contentLength);

    SupportTicketResult create(CreateSupportTicketCommand command);

    Page<SupportTicketResult> mine(int page, int size);

    Page<SupportTicketResult> queue(SupportTicketStatus status, int page, int size);

    SupportTicketResult handle(UUID id, HandleSupportTicketCommand command);
}
