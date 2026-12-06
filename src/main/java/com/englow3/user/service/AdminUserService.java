package com.englow3.user.service;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import com.englow3.user.entity.Role;
import com.englow3.user.dto.result.AdminUserResult;

public interface AdminUserService {
    Page<AdminUserResult> search(String term, Role role, Pageable page);

    AdminUserResult changeRole(UUID id, Role expected, Role replacement);
}
