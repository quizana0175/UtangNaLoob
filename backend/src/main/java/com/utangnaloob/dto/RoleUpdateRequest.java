package com.utangnaloob.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.NotEmpty;
import java.util.Set;

public class RoleUpdateRequest {

    @NotEmpty(message = "At least one role must be provided")
    @Size(max = 3, message = "A user can have at most 3 roles")
    private Set<@NotBlank(message = "Role names cannot be blank")
                @Pattern(regexp = "(?i)(ROLE_)?(BORROWER|UNDERWRITER|ADMIN)",
                        message = "Role must be BORROWER, UNDERWRITER or ADMIN") String> roles;

    public RoleUpdateRequest() {
    }

    public RoleUpdateRequest(Set<String> roles) {
        this.roles = roles;
    }

    public Set<String> getRoles() {
        return roles;
    }

    public void setRoles(Set<String> roles) {
        this.roles = roles;
    }
}
