package com.englow3.support.dto.request;

import java.util.UUID;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import com.englow3.support.dto.command.CreateSupportTicketCommand;

public record CreateSupportTicketRequest(@NotBlank @Size(max = 200) String title,
        @NotBlank @Size(max = 10000) String description, UUID imageId) {
    public CreateSupportTicketCommand toCommand() {
        return new CreateSupportTicketCommand(title, description, imageId);
    }
}
