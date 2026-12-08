package com.englow3.blog.service;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.englow3.blog.dto.result.BlogImageResult;
import com.englow3.blog.helper.BlogMarkdown;
import com.englow3.blog.repository.BlogPostImageRepository;
import com.englow3.shared.storage.PresignedUrlResolver;

import lombok.RequiredArgsConstructor;

@Component
@RequiredArgsConstructor
class BlogImageLinks {

    private final BlogPostImageRepository imageRepo;
    private final PresignedUrlResolver presignedUrls;

    @Value("${app.storage.blog-bucket}")
    private String blogBucket;

    @Value("${app.storage.blog-image-url-ttl:PT3H}")
    private Duration imageUrlTtl;

    List<BlogImageResult> of(UUID postId, String body) {
        List<UUID> order = BlogMarkdown.imageReferences(body);
        return imageRepo.findByPostId(postId).stream()
                .sorted((a, b) -> Integer.compare(position(order, a.getId()), position(order, b.getId())))
                .map(image -> new BlogImageResult(image.getId(),
                        presignedUrls.resolve(blogBucket, image.getObjectKey(), imageUrlTtl)))
                .toList();
    }

    private static int position(List<UUID> order, UUID id) {
        int index = order.indexOf(id);
        return index < 0 ? Integer.MAX_VALUE : index;
    }
}
