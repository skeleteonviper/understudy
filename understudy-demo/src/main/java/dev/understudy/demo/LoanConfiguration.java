package dev.understudy.demo;

import io.camunda.client.CamundaClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The second demo story ({@code --demo.story=loans}): an AI agent recommends, underwriters decide. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "demo.story", havingValue = "loans")
class LoanConfiguration {

  @Bean
  LoanWorkers loanWorkers(CamundaClient client, DemoProperties properties) {
    return new LoanWorkers(
        client, properties.ai().url().isBlank() ? new ScriptedAnalyst() : new ModelAnalyst(properties.ai()));
  }

  @Bean
  Underwriters underwriters(CamundaClient client, DemoProperties properties) {
    return new Underwriters(client, properties);
  }
}
