package com.englow3.blog.service;

import java.util.UUID;

import org.springframework.stereotype.Component;

import com.englow3.blog.entity.BlogPost;

@Component
class BlogReadRule {

    boolean canRead(BlogPost post, UUID viewerId) {
        return post.isReadableBy(viewerId);
    }
}
