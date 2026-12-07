package com.privatespace;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FlowchartUxIT {
    @TempDir Path directory;

    @Test
    void drawsReconnectsAndReopensAManuallyRoutedFlowchart() throws Exception {
        var fixture = new LearningMindmapIT();
        fixture.directory = directory;
        fixture.persistsFlowchartInteractions();
    }
}
