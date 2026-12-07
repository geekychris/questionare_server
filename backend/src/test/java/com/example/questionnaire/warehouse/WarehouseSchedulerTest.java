package com.example.questionnaire.warehouse;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

class WarehouseSchedulerTest {

    final DimensionSync dims = mock(DimensionSync.class);
    final ResponseSink sink = mock(ResponseSink.class);
    final LakeWriter lake = mock(LakeWriter.class);

    WarehouseScheduler scheduler() {
        return new WarehouseScheduler(new WarehouseProperties(), dims, sink, null);
    }

    @Test
    void doesNothingWhenTheSinkIsNotConfigured() {
        WarehouseScheduler s = scheduler();
        s.tick();
        assertThat(s.runNow()).isFalse();
        verifyNoInteractions(dims, sink);
    }

    @Test
    void createsTheSchemaOnceThenSyncsAndDrainsEachPass() {
        WarehouseScheduler s = scheduler();
        assertThat(s.runOnce(lake)).isTrue();
        assertThat(s.runOnce(lake)).isTrue();
        verify(lake, times(1)).ensureSchema();
        verify(dims, times(2)).sync(lake);
        verify(sink, times(2)).drain(lake, 20);
        assertThat(s.lastError()).isNull();
    }

    @Test
    void aFailureIsRecordedAndTheNextPassRetries() {
        WarehouseScheduler s = scheduler();
        doThrow(new TrinoClient.WarehouseException("trino down", null)).when(sink).drain(any(), anyInt());
        assertThat(s.runOnce(lake)).isFalse();
        assertThat(s.lastError()).contains("trino down");
        doAnswer(i -> 0).when(sink).drain(any(), anyInt());
        assertThat(s.runOnce(lake)).isTrue(); // same batch is retried; the sink only advances its checkpoint on success
        assertThat(s.lastError()).isNull();
    }

    @Test
    void onlyOnePassRunsAtATime() throws Exception {
        WarehouseScheduler s = scheduler();
        CountDownLatch inside = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        doAnswer(i -> {
            inside.countDown();
            release.await(5, TimeUnit.SECONDS);
            return 0;
        }).when(sink).drain(any(), anyInt());
        Thread t = new Thread(() -> s.runOnce(lake));
        t.start();
        assertThat(inside.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(s.runOnce(lake)).isFalse(); // busy
        release.countDown();
        t.join(5000);
        assertThat(s.runOnce(lake)).isTrue();
    }
}
