package com.promptlab.auth;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Repository
public class UserRepository {
    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<AuthUser> findByUsername(String username) {
        return jdbc.sql("SELECT id, workspace_id, username, display_name, password_hash, active FROM users WHERE username = ?")
                .param(username)
                .query((rs, i) -> new AuthUser(rs.getLong("id"), rs.getLong("workspace_id"), rs.getString("username"),
                        rs.getString("display_name"), rs.getString("password_hash"), rs.getBoolean("active"), Set.of()))
                .optional()
                .map(u -> new AuthUser(u.id(), u.workspaceId(), u.username(), u.displayName(), u.passwordHash(), u.active(), rolesOf(u.id())));
    }

    public Set<Role> rolesOf(long userId) {
        List<String> names = jdbc.sql("SELECT r.name FROM user_roles ur JOIN roles r ON r.id = ur.role_id WHERE ur.user_id = ?")
                .param(userId).query(String.class).list();
        Set<Role> roles = EnumSet.noneOf(Role.class);
        names.forEach(n -> roles.add(Role.valueOf(n)));
        return roles;
    }
}
