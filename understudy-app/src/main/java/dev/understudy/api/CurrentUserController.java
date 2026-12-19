package dev.understudy.api;

import dev.understudy.config.Role;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import org.springframework.security.access.hierarchicalroles.RoleHierarchy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Who is signed in and what they may do, so the dashboard can offer only the actions the person's
 * role allows. It is a convenience for the interface: the server checks every request itself.
 */
@RestController
public class CurrentUserController {

  private final RoleHierarchy roleHierarchy;

  public CurrentUserController(RoleHierarchy roleHierarchy) {
    this.roleHierarchy = roleHierarchy;
  }

  /** @param roles every role the account holds, including those implied by another (an operator also views) */
  public record CurrentUser(String name, List<Role> roles) {}

  @GetMapping("/api/me")
  public CurrentUser me(Authentication authentication) {
    Set<String> granted = AuthorityUtils.authorityListToSet(
        roleHierarchy.getReachableGrantedAuthorities(authentication.getAuthorities()));
    return new CurrentUser(authentication.getName(),
        Arrays.stream(Role.values()).filter(role -> granted.contains(role.authority())).toList());
  }
}
