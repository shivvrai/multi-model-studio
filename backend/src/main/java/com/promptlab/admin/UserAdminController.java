package com.promptlab.admin;

import com.promptlab.auth.AuthUser;
import com.promptlab.auth.CurrentUser;
import com.promptlab.auth.Role;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api")
@Tag(name = "Users, roles and projects")
public class UserAdminController {
    private final UserAdminService service;

    public UserAdminController(UserAdminService service) { this.service = service; }

    public record CreateUserRequest(@NotBlank @Size(max = 60) String username, @NotBlank @Size(max = 120) String displayName,
                                    @NotBlank @Size(min = 8, max = 100) String password, @NotEmpty Set<Role> roles) {}
    public record UpdateUserRequest(String displayName, Boolean active, Set<Role> roles, String password) {}
    public record CreateProjectRequest(@NotBlank @Size(max = 120) String name, String description) {}
    public record MembersRequest(@NotEmpty List<Long> userIds) {}

    @GetMapping("/users")
    @PreAuthorize("hasRole('ADMIN')")
    public List<UserAdminService.UserView> list() { return service.list(CurrentUser.get().workspaceId()); }

    @PostMapping("/users")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public UserAdminService.UserView create(@Valid @RequestBody CreateUserRequest r) {
        return service.create(CurrentUser.get().workspaceId(), r.username(), r.displayName(), r.password(), r.roles());
    }

    @PatchMapping("/users/{id}")
    @PreAuthorize("hasRole('ADMIN')")
    public UserAdminService.UserView update(@PathVariable long id, @RequestBody UpdateUserRequest r) {
        requireSameWorkspace(id);
        return service.update(CurrentUser.get().id(), id, r.displayName(), r.active(), r.roles(), r.password());
    }

    @PutMapping("/users/{id}/roles")
    @PreAuthorize("hasRole('ADMIN')")
    public UserAdminService.UserView setRoles(@PathVariable long id, @RequestBody @NotEmpty Set<Role> roles) {
        requireSameWorkspace(id);
        return service.update(CurrentUser.get().id(), id, null, null, roles, null);
    }

    @GetMapping("/roles")
    public List<Map<String, Object>> roles() { return service.roles(); }

    /** Lightweight directory (id + name) so non-admins can see who owns a prompt or memory. */
    @GetMapping("/users/directory")
    public List<Map<String, Object>> directory() {
        return service.list(CurrentUser.get().workspaceId()).stream()
                .map(u -> Map.<String, Object>of("id", u.id(), "username", u.username(), "displayName", u.displayName()))
                .toList();
    }

    @GetMapping("/projects")
    public List<UserAdminService.ProjectView> projects() {
        AuthUser u = CurrentUser.get();
        return u.isAdmin() ? service.projects(u.workspaceId()) : service.projectsForUser(u.workspaceId(), u.id());
    }

    @PostMapping("/projects")
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize("hasRole('ADMIN')")
    public UserAdminService.ProjectView createProject(@Valid @RequestBody CreateProjectRequest r) {
        return service.createProject(CurrentUser.get().workspaceId(), r.name(), r.description());
    }

    @PutMapping("/projects/{id}/members")
    @PreAuthorize("hasRole('ADMIN')")
    public List<UserAdminService.ProjectView> setMembers(@PathVariable long id, @Valid @RequestBody MembersRequest r) {
        AuthUser u = CurrentUser.get();
        service.setProjectMembers(u.workspaceId(), id, r.userIds());
        return service.projects(u.workspaceId());
    }

    private void requireSameWorkspace(long userId) {
        // single-workspace demo: list() is scoped by workspace; get() verifies existence
        boolean same = service.list(CurrentUser.get().workspaceId()).stream().anyMatch(v -> v.id() == userId);
        if (!same) throw com.promptlab.common.ApiException.notFound("User");
    }
}
