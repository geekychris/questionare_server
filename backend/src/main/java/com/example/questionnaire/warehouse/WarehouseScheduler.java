package com.example.questionnaire.warehouse;

import com.example.questionnaire.config.SchedulingConfig;
import com.example.questionnaire.events.Pseudonymizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Runs the sink every {@code app.warehouse.poll-millis} when {@code app.warehouse.url} is set: schema
 * (first time), dimension tables, then response batches. One run at a time. A failure is logged and
 * the checkpoint stays put, so the next tick retries the same batch.
 */
@Component
public class WarehouseScheduler {

    private static final Logger log = LoggerFactory.getLogger(WarehouseScheduler.class);

    private final WarehouseProperties props;
    private final DimensionSync dimensions;
    private final ResponseSink sink;
    private final LabelSink labelSink;
    private final LakeWriter lake;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile boolean schemaReady;
    private volatile String lastError;

    public WarehouseScheduler(WarehouseProperties props, DimensionSync dimensions, ResponseSink sink, Pseudonymizer pseudonyms) {
        this(props, dimensions, sink, pseudonyms, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public WarehouseScheduler(WarehouseProperties props, DimensionSync dimensions, ResponseSink sink, Pseudonymizer pseudonyms,
                              LabelSink labelSink) {
        this.labelSink = labelSink;
        this.props = props;
        this.dimensions = dimensions;
        this.sink = sink;
        this.lake = props.enabled() ? new TrinoLakeWriter(new TrinoClient(props), props, WarehouseTables.MIGRATIONS) : null;
    }

    @Scheduled(scheduler = SchedulingConfig.WAREHOUSE, fixedDelayString = "${app.warehouse.poll-millis:30000}", initialDelay = 10000)
    public void tick() {
        if (props.enabled()) {
            runOnce(lake);
        }
    }

    /** One pass now with the configured warehouse; false when the sink is off, busy or failed. */
    public boolean runNow() {
        return props.enabled() && runOnce(lake);
    }

    /** One pass with the given writer; false when another pass was running or this one failed. */
    public boolean runOnce(LakeWriter writer) {
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        try {
            if (!schemaReady) {
                writer.ensureSchema();
                schemaReady = true;
            }
            dimensions.sync(writer);
            sink.drain(writer, 20);
            if (labelSink != null) {
                labelSink.sync(writer);
            }
            lastError = null;
            return true;
        } catch (RuntimeException e) {
            lastError = e.toString();
            log.warn("warehouse: sink pass failed, will retry: {}", e.toString());
            return false;
        } finally {
            running.set(false);
        }
    }

    public String lastError() {
        return lastError;
    }
}
