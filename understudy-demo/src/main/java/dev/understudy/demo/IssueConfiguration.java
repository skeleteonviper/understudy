package dev.understudy.demo;

import io.camunda.client.CamundaClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The live story ({@code --demo.story=issues}): real GitHub issues, a real AI agent, the maintainers' decisions. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "demo.story", havingValue = "issues")
class IssueConfiguration {

  @Bean
  IssueDesk issueDesk(CamundaClient client, DemoProperties properties) {
    return new IssueDesk(client, properties);
  }
}
