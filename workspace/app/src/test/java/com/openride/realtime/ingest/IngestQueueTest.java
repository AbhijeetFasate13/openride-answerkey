package com.openride.realtime.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class IngestQueueTest {

  @Test
  void overflowShedsOldestAndAdmitsNewest() {
    IngestQueue<String> q = new IngestQueue<>(3);
    q.offerLast("A");
    q.offerLast("B");
    q.offerLast("C");

    var result = q.offerLast("D");

    assertThat(result.evicted()).isEqualTo("A"); // oldest shed
    assertThat(q.size()).isEqualTo(3);
    assertThat(q.droppedTotal()).isEqualTo(1);
    List<String> drained = new ArrayList<>();
    q.drainInto(drained, 10);
    assertThat(drained).containsExactly("B", "C", "D"); // newest survived
  }

  @Test
  void underCapacityNothingIsDropped() {
    IngestQueue<Integer> q = new IngestQueue<>(100);
    for (int i = 0; i < 100; i++) {
      assertThat(q.offerLast(i).evicted()).isNull();
    }
    assertThat(q.droppedTotal()).isZero();
    assertThat(q.size()).isEqualTo(100);
  }
}
