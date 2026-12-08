package com.englow3.user.service;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.englow3.shared.error.NotFoundException;
import com.englow3.user.dto.result.PublicProfileResult;
import com.englow3.user.entity.Role;
import com.englow3.user.entity.User;
import com.englow3.user.helper.AvatarPreset;
import com.englow3.user.repository.UserRepository;

@Service
public class PublicProfileService {

    private final UserRepository userRepo;
    private final String publicBaseUrl;
    private final String presetBaseUrl;

    public PublicProfileService(UserRepository userRepo, @Value("${app.storage.public-base-url}") String publicBaseUrl,
            @Value("${app.avatar.preset-base-url}") String presetBaseUrl) {
        this.userRepo = userRepo;
        this.publicBaseUrl = publicBaseUrl;
        this.presetBaseUrl = presetBaseUrl;
    }

    @Transactional(readOnly = true)
    public PublicProfileResult wall(UUID userId) {
        User user = userRepo.findById(userId)
                .orElseThrow(() -> new NotFoundException("USER_NOT_FOUND", "No such user"));
        boolean staff = user.getRole() == Role.ADMIN || user.getRole() == Role.STAFF;
        String bannerUrl = user.getBannerObjectKey() == null ? null : publicBaseUrl + "/" + user.getBannerObjectKey();
        return new PublicProfileResult(user.getId(), user.getDisplayName(),
                AvatarPreset.urlForStoredKey(user.getAvatarObjectKey(), presetBaseUrl, publicBaseUrl), bannerUrl, staff,
                user.getCreatedAt());
    }
}
