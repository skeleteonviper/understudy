package dev.understudy.config;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** Names who is behind a change, for the audit trail. */
public final class CurrentUser {

  /** Changes Understudy makes by itself: scheduled training and drift demotion. */
  public static final String UNDERSTUDY = "system:understudy";

  private CurrentUser() {}

  public static String name() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication == null ? UNDERSTUDY : authentication.getName();
  }
}
