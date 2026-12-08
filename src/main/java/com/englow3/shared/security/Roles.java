package com.englow3.shared.security;

import com.englow3.shared.error.ForbiddenException;

public final class Roles {

    public static final String ADMIN = "ADMIN";
    public static final String STAFF = "STAFF";

    /** {@code @PreAuthorize} expression for Admin-only endpoints. */
    public static final String ADMIN_ONLY = "hasRole('ADMIN')";
    /** {@code @PreAuthorize} expression for endpoints open to Staff and Admin. */
    public static final String BACK_OFFICE = "hasAnyRole('ADMIN','STAFF')";

    private Roles() {
    }

    /** The Spring Security authority granted for a role. */
    public static String authority(String role) {
        return "ROLE_" + role;
    }

    public static boolean isBackOffice(String role) {
        return ADMIN.equals(role) || STAFF.equals(role);
    }

    public static void requireBackOffice(CurrentUser currentUser) {
        if (!currentUser.hasRole(ADMIN) && !currentUser.hasRole(STAFF)) {
            throw new ForbiddenException("ACCESS_DENIED", "Back-office access required");
        }
    }
}
