package com.englow3.user.service;

import java.util.Locale;
import java.util.UUID;
import org.springframework.data.domain.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.englow3.user.repository.*;
import com.englow3.user.entity.*;
import com.englow3.user.dto.result.*;
import com.englow3.user.api.UserDirectory;
import com.englow3.shared.error.*;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class AdminUserService {
    private final UserRepository userRepo;
    private final UserDirectory directory;

    @Transactional(readOnly = true)
    public Page<AdminUserResult> search(String term, Role role, Pageable page) {
        String value = term == null ? "" : term.strip();
        if (value.length() > 200)
            throw new BadRequestException("SEARCH_TOO_LONG", "Search must be at most 200 characters");
        return userRepo
                .searchForAdmin("%" + value.toLowerCase(Locale.ROOT) + "%", role,
                        PageRequest.of(page.getPageNumber(), Math.min(page.getPageSize(), 50)))
                .map(AdminUserResult::of);
    }

    @Transactional
    public AdminUserResult changeRole(UUID id, Role expected, Role replacement) {
        // ------------- [1]. Both roles must be given -------------
        if (expected == null || replacement == null)
            throw new BadRequestException("ROLE_CHANGE_INVALID", "Choose both roles");
        // ------------- [2]. Serialise role changes; only an administrator, never on themselves -------------
        UUID actor = directory.requireCurrentUserId();
        userRepo.lockRoleChanges();
        if (userRepo.findById(actor).map(User::getRole).orElse(null) != Role.ADMIN)
            throw new ForbiddenException("ADMIN_REQUIRED", "Only administrators may change roles");
        if (actor.equals(id))
            throw new ConflictException("SELF_ROLE_CHANGE_NOT_ALLOWED",
                    "Ask another administrator to change your role");
        // ------------- [3]. Lock the user and change the role -------------
        User user = userRepo.lockById(id).orElseThrow(() -> new NotFoundException("USER_NOT_FOUND", "User not found"));
        user.changeRole(expected, replacement);
        userRepo.flush();
        return AdminUserResult.of(user);
    }
}
