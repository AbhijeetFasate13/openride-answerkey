package com.openride.common.events;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Contracted topic topology (guide 060 §3): 6 partitions each. */
@Configuration
@ConditionalOnProperty(value = "events.enabled", havingValue = "true", matchIfMissing = true)
public class TopicTopology {

  @Bean
  public NewTopic tripEvents(@Value("${events.partitions:6}") int partitions) {
    return new NewTopic("trip.events", partitions, (short) 1);
  }

  @Bean
  public NewTopic driverEvents(@Value("${events.partitions:6}") int partitions) {
    return new NewTopic("driver.events", partitions, (short) 1);
  }

  @Bean
  public NewTopic paymentEvents(@Value("${events.partitions:6}") int partitions) {
    return new NewTopic("payment.events", partitions, (short) 1);
  }
}
