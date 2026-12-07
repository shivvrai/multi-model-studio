package com.promptlab.admin;

import com.promptlab.auth.Role;
import com.promptlab.common.ApiException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

@Service
public class UserAdminService {
    public record UserView(long id, String username, String displayName, boolean active, List<Role> roles,
                           List<Long> projectIds, OffsetDateTime createdAt) {}

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;

    public UserAdminService(JdbcClient jdbc, PasswordEncoder encoder) {
        this.jdbc = jdbc;
        this.encoder = encoder;
    }

    public List<UserView> list(long workspaceId) {
        List<Long> ids = jdbc.sql("SELECT id FROM users WHERE workspace_id = ? ORDER BY id").param(workspaceId).query(Long.class).list();
        return ids.stream().map(this::get).toList();
    }

    public UserView get(long id) {
        record Row(long id, String username, String displayName, boolean active, OffsetDateTime createdAt) {}
        Row r = jdbc.sql("SELECT id, username, display_name, active, created_at FROM users WHERE id = ?").param(id)
                .query((rs, i) -> new Row(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getBoolean(4),
                        rs.getObject(5, OffsetDateTime.class))).optional().orElseThrow(() -> ApiException.notFound("User"));
        List<Role> roles = jdbc.sql("SELECT r.name FROM user_roles ur JOIN roles r ON r.id = ur.role_id WHERE ur.user_id = ? ORDER BY r.id")
                .param(id).query(String.class).list().stream().map(Role::valueOf).toList();
        List<Long> projects = jdbc.sql("SELECT project_id FROM project_members WHERE user_id = ? ORDER BY project_id")
                .param(id).query(Long.class).list();
        return new UserView(r.id(), r.username(), r.displayName(), r.active(), roles, projects, r.createdAt());
    }

    @Transactional
    public UserView create(long workspaceId, String username, String displayName, String password, Collection<Role> roles) {
        String uname = username.trim().toLowerCase();
        if (!uname.matches("^[a-z0-9._-]{3,60}$")) throw ApiException.badRequest("Username must be 3-60 chars of a-z, 0-9, . _ -");
        if (password == null || password.length() < 8) throw ApiException.badRequest("Password must be at least 8 characters");
        boolean exists = jdbc.sql("SELECT count(*) FROM users WHERE username = ?").param(uname).query(Long.class).single() > 0;
        if (exists) throw ApiException.conflict("Username already exists");
        long id = jdbc.sql("INSERT INTO users (workspace_id, username, display_name, password_hash) VALUES (?,?,?,?) RETURNING id")
                .param(workspaceId).param(uname).param(displayName.trim()).param(encoder.encode(password))
                .query(Long.class).single();
        setRoles(id, roles);
        return get(id);
    }

    @Transactional
    public UserView update(long actingUserId, long id, String displayName, Boolean active, Collection<Role> roles, String password) {
        get(id);
        if (displayName != null && !displayName.isBlank())
            jdbc.sql("UPDATE users SET display_name = ? WHERE id = ?").param(displayName.trim()).param(id).update();
        if (active != null) {
            if (!active && id == actingUserId) throw ApiException.badRequest("You cannot deactivate yourself");
            jdbc.sql("UPDATE users SET active = ? WHERE id = ?").param(active).param(id).update();
        }
        if (password != null && !password.isBlank()) {
            if (password.length() < 8) throw ApiException.badRequest("Password must be at least 8 characters");
            jdbc.sql("UPDATE users SET password_hash = ? WHERE id = ?").param(encoder.encode(password)).param(id).update();
        }
        if (roles != null) {
            if (id == actingUserId && !roles.contains(Role.ADMIN)) throw ApiException.badRequest("You cannot remove your own ADMIN role");
            setRoles(id, roles);
        }
        return get(id);
    }

    @Transactional
    public void setRoles(long userId, Collection<Role> roles) {
        if (roles == null || roles.isEmpty()) throw ApiException.badRequest("A user needs at least one role");
        jdbc.sql("DELETE FROM user_roles WHERE user_id = ?").param(userId).update();
        for (Role r : new LinkedHashSet<>(roles)) {
            jdbc.sql("INSERT INTO user_roles (user_id, role_id) SELECT ?, id FROM roles WHERE name = ?")
                    .param(userId).param(r.name()).update();
        }
    }

    public List<Map<String, Object>> roles() {
        return jdbc.sql("SELECT name, description FROM roles ORDER BY id").query().listOfRows();
    }

    // ---- projects
    public record ProjectView(long id, String name, String description, List<Long> memberIds) {}

    public List<ProjectView> projects(long workspaceId) {
        return jdbc.sql("SELECT id, name, description FROM projects WHERE workspace_id = ? ORDER BY id").param(workspaceId)
                .query((rs, i) -> new ProjectView(rs.getLong(1), rs.getString(2), rs.getString(3), List.of())).list()
                .stream().map(p -> new ProjectView(p.id(), p.name(), p.description(),
                        jdbc.sql("SELECT user_id FROM project_members WHERE project_id = ? ORDER BY user_id").param(p.id()).query(Long.class).list()))
                .toList();
    }

    public List<ProjectView> projectsForUser(long workspaceId, long userId) {
        return projects(workspaceId).stream().filter(p -> p.memberIds().contains(userId)).toList();
    }

    @Transactional
    public ProjectView createProject(long workspaceId, String name, String description) {
        long id = jdbc.sql("INSERT INTO projects (workspace_id, name, description) VALUES (?,?,?) RETURNING id")
                .param(workspaceId).param(name.trim()).param(description).query(Long.class).single();
        return projects(workspaceId).stream().filter(p -> p.id() == id).findFirst().orElseThrow();
    }

    @Transactional
    public void setProjectMembers(long workspaceId, long projectId, Collection<Long> userIds) {
        boolean ok = jdbc.sql("SELECT count(*) FROM projects WHERE id = ? AND workspace_id = ?").param(projectId).param(workspaceId)
                .query(Long.class).single() > 0;
        if (!ok) throw ApiException.notFound("Project");
        jdbc.sql("DELETE FROM project_members WHERE project_id = ?").param(projectId).update();
        for (Long uid : new LinkedHashSet<>(userIds)) {
            jdbc.sql("INSERT INTO project_members (project_id, user_id) SELECT ?, id FROM users WHERE id = ? AND workspace_id = ?")
                    .param(projectId).param(uid).param(workspaceId).update();
        }
    }
}
