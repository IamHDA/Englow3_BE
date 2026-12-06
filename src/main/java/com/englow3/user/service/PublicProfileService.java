package com.englow3.user.service;

import java.util.UUID;

import com.englow3.user.dto.result.PublicProfileResult;

public interface PublicProfileService {

    /** The public side of one account, for its wall. */
    PublicProfileResult wall(UUID userId);
}
