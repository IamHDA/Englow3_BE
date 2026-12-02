package com.englow3.support.dto.command;

import java.util.UUID;

public record CreateSupportTicketCommand(String title, String description, UUID imageId) {
}
