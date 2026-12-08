package com.englow3.shared.security;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

public class SupabaseRoleConverter implements Converter<Jwt, Collection<GrantedAuthority>> {

    private static final String APP_METADATA = "app_metadata";
    private static final String ROLE = "role";

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        Map<String, Object> appMetadata = jwt.getClaimAsMap(APP_METADATA);
        if (appMetadata == null || !(appMetadata.get(ROLE) instanceof String role) || role.isBlank()) {
            return List.of();
        }
        return List.of(new SimpleGrantedAuthority(Roles.authority(role.trim().toUpperCase(Locale.ROOT))));
    }
}
