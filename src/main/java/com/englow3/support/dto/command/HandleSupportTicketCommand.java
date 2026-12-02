package com.englow3.support.dto.command;

import com.englow3.support.entity.SupportTicketStatus;

public record HandleSupportTicketCommand(SupportTicketStatus status, String response, long version) {
}
