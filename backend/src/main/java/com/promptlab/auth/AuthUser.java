package com.promptlab.auth;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import java.util.Collection;
import java.util.Set;

/** Authenticated principal. Demo-grade: backed by HTTP Basic + bcrypt hashes in PostgreSQL. */
public record AuthUser(long id, long workspaceId, String username, String displayName, String passwordHash,
                       boolean active, Set<Role> roles) implements UserDetails {

    public boolean has(Role role) { return roles.contains(role); }
    public boolean isAdmin() { return roles.contains(Role.ADMIN); }

    /** Pure consumer: cannot view prompt templates, system instructions, or draft/internal history. */
    public boolean isConsumerOnly() {
        return roles.contains(Role.CONSUMER)
                && !hasAny(Role.ADMIN, Role.PROMPT_CREATOR, Role.PROMPT_WRITER, Role.ANALYST);
    }

    public boolean hasAny(Role... rs) {
        for (Role r : rs) if (roles.contains(r)) return true;
        return false;
    }

    @Override public Collection<? extends GrantedAuthority> getAuthorities() {
        return roles.stream().map(r -> new SimpleGrantedAuthority(r.authority())).toList();
    }
    @Override public String getPassword() { return passwordHash; }
    @Override public String getUsername() { return username; }
    @Override public boolean isEnabled() { return active; }
}
