package dev.understudy.config;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;

/**
 * How people and machines authenticate in the active {@code understudy.security.mode}: everything
 * about the filter chain that differs between modes (credentials, sessions, CSRF, sign-in prompt).
 * Authorization, headers and error responses are the same in every mode ({@link SecurityConfiguration}).
 */
@FunctionalInterface
interface SignIn {

  void configure(HttpSecurity http) throws Exception;
}
