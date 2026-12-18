package dev.understudy.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class DemoPropertiesTest {

  @Test
  void defaultsDescribeTheStandardDemo() {
    DemoProperties properties = bind(Map.of());

    assertThat(properties.claims()).isEqualTo(300);
    assertThat(properties.noise()).isEqualTo(0.03);
    assertThat(properties.drift()).isFalse();
    assertThat(properties.handlers()).containsExactly("alice", "bob", "chandra", "dmitri");
    assertThat(properties.pollInterval()).isEqualTo(Duration.ofMillis(500));
    assertThat(properties.idleTimeout()).isEqualTo(Duration.ofSeconds(60));
  }

  @Test
  void bindsOverrides() {
    DemoProperties properties =
        bind(Map.of("demo.claims", "5", "demo.drift", "true", "demo.handlers", "erin,farid"));

    assertThat(properties.claims()).isEqualTo(5);
    assertThat(properties.drift()).isTrue();
    assertThat(properties.handlers()).containsExactly("erin", "farid");
  }

  @Test
  void rejectsMeaninglessSettings() {
    assertThatThrownBy(() -> bind(Map.of("demo.claims", "-1")))
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessageContaining("demo.claims");
  }

  private static DemoProperties bind(Map<String, String> values) {
    return new Binder(new MapConfigurationPropertySource(values))
        .bindOrCreate("demo", DemoProperties.class);
  }
}
