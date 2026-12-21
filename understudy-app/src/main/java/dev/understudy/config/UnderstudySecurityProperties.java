package dev.understudy.config;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How people and machines sign in to Understudy, bound from {@code understudy.security.*}.
 *
 * @param mode {@code basic} (default): HTTP Basic with {@code spring.security.user} as operator plus
 *     {@link #users()}; {@code oidc}: dashboard sign-in through an OpenID Connect provider and bearer
 *     JWTs for the API, configured with the standard {@code spring.security.oauth2.*} properties
 * @param allowDefaultPassword lets the documented default password {@code understudy} be used on a server that other
 *     machines can reach (mode {@code basic} only)
 * @param users further HTTP Basic users (mode {@code basic} only)
 * @param oidc how roles and names are read from the provider's claims (mode {@code oidc} only)
 */
@Validated
@ConfigurationProperties(prefix = "understudy.security")
public record UnderstudySecurityProperties(
    @NotNull @DefaultValue("basic") Mode mode,
    @DefaultValue("false") boolean allowDefaultPassword,
    @DefaultValue List<@Valid User> users,
    @Valid @DefaultValue Oidc oidc) {

  public enum Mode { BASIC, OIDC }

  /**
   * One HTTP Basic user.
   *
   * @param password encoded with its algorithm id, e.g. {@code {bcrypt}$2a$...} or, for trials only,
   *     {@code {noop}plain}
   */
  public record User(@NotBlank String name, @NotBlank String password, @NotEmpty Set<@NotNull Role> roles) {

    /** Keeps the password out of logs and error messages. */
    @Override
    public String toString() {
      return "User[name=" + name + ", roles=" + roles + "]";
    }
  }

  /**
   * Maps the provider's claims (ID token and user info for the dashboard, the access token for API
   * clients) to Understudy roles.
   *
   * @param rolesClaim claim listing the person's roles or groups; a nested claim is written as a path,
   *     e.g. {@code realm_access.roles} for Keycloak realm roles
   * @param viewerValues claim values that grant {@link Role#VIEWER}
   * @param operatorValues claim values that grant {@link Role#OPERATOR}
   * @param userNameClaim claim shown as the user's name; {@code sub} when a token lacks it
   * @param sessionMaxAge how long after signing in to the dashboard a person has to sign in again, however active they
   *     are; roles taken away at the provider take effect then at the latest
   */
  public record Oidc(
      @NotBlank @DefaultValue("roles") String rolesClaim,
      @DefaultValue("understudy-viewer") Set<@NotBlank String> viewerValues,
      @DefaultValue("understudy-operator") Set<@NotBlank String> operatorValues,
      @NotBlank @DefaultValue("preferred_username") String userNameClaim,
      @NotNull @DefaultValue("PT8H") Duration sessionMaxAge) {}
}
