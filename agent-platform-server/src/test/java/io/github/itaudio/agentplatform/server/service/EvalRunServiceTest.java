// d:\myproject\agent-platform\agent-platform-server\src\test\java\io\github\itaudio\agentplatform\server\service\EvalRunServiceTest.java
package io.github.itaudio.agentplatform.server.service;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.itaudio.agentplatform.adapter.eval.local.LocalEvalDatasetAdapter;
import io.github.itaudio.agentplatform.adapter.eval.local.RuleEvalJudgeAdapter;
import io.github.itaudio.agentplatform.spi.eval.EvalDatasetPort;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** EvalRunService 测试：默认装配真实产出打分、空集不报通过、失败沉淀。 */
class EvalRunServiceTest {

    @Test
    @DisplayName("happy path：逐条真实产出后打分并汇总")
    void runsRealOutputsAndScores() {
        LocalEvalDatasetAdapter dataset = new LocalEvalDatasetAdapter();
        dataset.install(new EvalDatasetPort.EvalDataset("v1", List.of(
                new EvalDatasetPort.EvalSample("s1", "ping", "pong", Map.of()),
                new EvalDatasetPort.EvalSample("s2", "hello", "world", Map.of()))));
        dataset.activate("v1");
        EvalRunService service = new EvalRunService(dataset, new RuleEvalJudgeAdapter(),
                (agent, version, session, input) -> "ping".equals(input) ? "pong" : "mars");

        EvalRunService.EvalReport report = service.run("agent-a", "1.0.0", "v1");

        assertThat(report.total()).isEqualTo(2);
        assertThat(report.passedCount()).isEqualTo(1);
        assertThat(report.failedCount()).isEqualTo(1);
        assertThat(report.passed()).isFalse();
        assertThat(report.results()).extracting(EvalRunService.SampleResult::sampleId)
                .containsExactly("s1", "s2");
    }

    @Test
    @DisplayName("failure path：空集不报通过")
    void emptyDatasetDoesNotPass() {
        LocalEvalDatasetAdapter dataset = new LocalEvalDatasetAdapter();
        dataset.install(new EvalDatasetPort.EvalDataset("empty", List.of()));
        dataset.activate("empty");
        EvalRunService service = new EvalRunService(dataset, new RuleEvalJudgeAdapter(),
                (agent, version, session, input) -> "unused");

        EvalRunService.EvalReport report = service.run("agent-a", null, "empty");

        assertThat(report.total()).isZero();
        assertThat(report.passed()).isFalse();
        assertThat(report.note()).isNotBlank();
    }
}
