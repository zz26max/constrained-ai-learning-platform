package com.learningplatform.modules.learner.bkt;

import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BKT6 数学单元测试 + Python 逐步一致性。
 *
 * <p>夹具 /learner/bkt6-fixture.txt 由 experiments 的 Python 参考实现生成（r7_1_lib + bkt.train），
 * 与 Java 侧使用同一组拟合并收敛的参数。
 */
class BktCalculatorTest {

    private static final double EPS = 1e-10;

    @Test
    void parametersRejectIllegalValues() {
        assertThrows(IllegalArgumentException.class, () -> new BktParameters(0, 0.2, 0.1, 0.1, 0.2, 0.1));
        assertThrows(IllegalArgumentException.class, () -> new BktParameters(1.0, 0.2, 0.1, 0.1, 0.2, 0.1));
        assertThrows(IllegalArgumentException.class, () -> new BktParameters(0.2, 0.2, 0.6, 0.5, 0.2, 0.1));
        assertThrows(IllegalArgumentException.class, () -> new BktParameters(0.2, 0.2, 0.1, 0.1, 0.6, 0.5));
        assertThrows(IllegalArgumentException.class, () -> new BktParameters(Double.NaN, 0.2, 0.1, 0.1, 0.2, 0.1));
        assertThrows(IllegalArgumentException.class, () -> new BktParameters(0.2, -0.1, 0.1, 0.1, 0.2, 0.1));
    }

    @Test
    void filterAndTransitionAreSane() {
        assertTrue(BktCalculator.filterCorrect(0.3, 0.1, 0.1) > 0.3);
        assertTrue(BktCalculator.filterWrong(0.3, 0.1, 0.1) < 0.3);
        assertTrue(BktCalculator.transition(0.5, 0.2) > 0.5);
        assertEquals(0.5, BktCalculator.transition(0.5, 0.0), EPS);
    }

    @Test
    void emptySequenceRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> BktCalculator.replay(List.of(), BktModelProfiles.BKT6_R72));
    }

    @Test
    void pythonJavaConsistencyStepByStep() throws Exception {
        List<String> lines = readFixture();
        double[] params = parseParams(lines.stream().filter(l -> l.startsWith("PARAMS ")).findFirst().orElseThrow());
        double worst = 0.0;
        int cases = 0;
        int i = 0;
        double[] current = null;
        while (i < lines.size()) {
            String line = lines.get(i);
            if (line.startsWith("EXTPARAMS ")) {
                current = parseParams(line);
                i++;
                continue;
            }
            if (line.startsWith("CASE ")) {
                String[] parts = line.split("\\s+");
                int n = Integer.parseInt(parts[2]);
                double[] q = current != null ? current : params;
                BktParameters bp = new BktParameters(q[0], q[1], q[2], q[3], q[4], q[5]);
                List<BktObservation> obs = new ArrayList<>();
                List<double[]> expected = new ArrayList<>();
                for (int k = 0; k < n; k++) {
                    i++;
                    String[] s = lines.get(i).split("\\s+");
                    assertTrue(s[0].equals("STEP"), "期望 STEP: " + lines.get(i));
                    Instant at = Instant.parse("2026-01-01T00:00:00Z").plusSeconds(Integer.parseInt(s[1]));
                    obs.add(new BktObservation("e" + s[1], "s1", "kp1",
                            Integer.parseInt(s[2]) == 1, Integer.parseInt(s[3]) == 1, at));
                    expected.add(new double[]{Double.parseDouble(s[4]), Double.parseDouble(s[5]), Double.parseDouble(s[6])});
                }
                i++;
                String[] nx = lines.get(i).split("\\s+");
                assertTrue(nx[0].equals("NEXT"));
                double expectedNext = Double.parseDouble(nx[1]);
                for (int k = 1; k <= obs.size(); k++) {
                    LearnerState st = BktCalculator.replay(obs.subList(0, k), bp);
                    double[] exp = expected.get(k - 1);
                    worst = Math.max(worst, Math.abs(st.priorBeforeAnswer() - exp[0]));
                    worst = Math.max(worst, Math.abs(st.posteriorAfterAnswer() - exp[1]));
                    worst = Math.max(worst, Math.abs(st.nextPrior() - exp[2]));
                }
                LearnerState full = BktCalculator.replay(obs, bp);
                worst = Math.max(worst, Math.abs(full.nextCorrectProbability() - expectedNext));
                cases++;
            }
            i++;
        }
        assertTrue(cases >= 8, "夹具用例应至少 8 组，实际 " + cases);
        assertTrue(worst <= EPS, "Python/Java 逐步最大绝对误差 " + worst + " 超过 " + EPS);
        assertEquals("synthetic", BktModelProfiles.BKT6.dataSource());
    }

    private List<String> readFixture() throws Exception {
        try (var in = getClass().getResourceAsStream("/learner/bkt6-fixture.txt")) {
            assertNotNull(in, "夹具缺失: /learner/bkt6-fixture.txt");
            try (var r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                return r.lines().filter(l -> !l.isBlank()).toList();
            }
        }
    }

    private double[] parseParams(String line) {
        String[] s = line.split("\\s+");
        double[] v = new double[6];
        for (int k = 0; k < 6; k++) {
            v[k] = Double.parseDouble(s[k + 1]);
        }
        return v;
    }
}