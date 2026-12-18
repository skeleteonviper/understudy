package dev.understudy;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Understudy watches how people complete Camunda 8 user tasks, learns a challenger decision model in
 * shadow mode, proves how often it agrees with them, and graduates the task to a DMN decision only
 * once the evidence says it is safe.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class UnderstudyApplication {

  public static void main(String[] args) {
    SpringApplication.run(UnderstudyApplication.class, args);
  }
}
