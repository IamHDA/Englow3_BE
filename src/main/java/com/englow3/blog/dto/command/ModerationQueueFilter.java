package com.englow3.blog.dto.command;

import com.englow3.blog.entity.BlogQueueSort;
import com.englow3.blog.entity.BlogTargetType;

public record ModerationQueueFilter(BlogTargetType type, BlogQueueSort sort) {
}
