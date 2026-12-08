package com.example.questionnaire.labelhive;

import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Pulls the labels of running LabelHive jobs every {@code app.labelhive.poll-millis} (60 s) while the integration is on. */
@Component
public class LabelingScheduler {

    private final LabelHiveProperties props;
    private final LabelingRunService service;

    public LabelingScheduler(LabelHiveProperties props, LabelingRunService service) {
        this.props = props;
        this.service = service;
    }

    @Scheduled(fixedDelayString = "${app.labelhive.poll-millis:60000}", initialDelayString = "${app.labelhive.poll-millis:60000}")
    public void tick() {
        if (props.ready()) {
            service.pullAll();
        }
    }
}
