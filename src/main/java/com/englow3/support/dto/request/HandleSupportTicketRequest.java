package com.englow3.support.dto.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import com.englow3.support.entity.SupportTicketStatus;
import com.englow3.support.dto.command.HandleSupportTicketCommand;

public record HandleSupportTicketRequest(@NotNull SupportTicketStatus status, @Size(max = 5000) String response,
        @NotNull @PositiveOrZero Long version) {
    public HandleSupportTicketCommand toCommand() {
        return new HandleSupportTicketCommand(status, response, version);
    }
}
