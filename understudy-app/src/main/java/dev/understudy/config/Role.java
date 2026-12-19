package dev.understudy.config;

/**
 * What a signed-in person may do in Understudy. {@link #OPERATOR} includes everything {@link #VIEWER}
 * may do (see {@link SecurityConfiguration#roleHierarchy()}).
 */
public enum Role {

  /** Reads everything: scorecards, evidence, rules, downloads and the dashboard. */
  VIEWER,

  /** Also changes state: trains challengers, graduates, deploys and demotes. */
  OPERATOR;

  /** The Spring Security authority that carries this role. */
  public String authority() {
    return "ROLE_" + name();
  }
}
