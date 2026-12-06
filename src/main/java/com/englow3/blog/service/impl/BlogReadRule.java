package com.englow3.blog.service.impl;

import java.util.UUID;

import org.springframework.stereotype.Component;

import com.englow3.blog.entity.BlogPost;

/**
 * The one read rule of the blog, asked by every service that opens, lists under, edits, comments on, likes, reports or
 * deletes a post: a post the viewer may not read does not exist for them. Hidden and removed posts are read only by
 * their author. What a service answers when the rule refuses is its own - always the "not found" of what was asked for,
 * so the moderation state is never revealed - and so is what it loads; this holds only the question.
 * <p>
 * One bean, so that the rule has one home and a service's test can refuse a read without staging a moderation state.
 * Package-private: no other module and no controller asks the blog's rule.
 */
@Component
class BlogReadRule {

    /** Published, or the viewer's own in any status. */
    boolean canRead(BlogPost post, UUID viewerId) {
        return post.isReadableBy(viewerId);
    }
}
