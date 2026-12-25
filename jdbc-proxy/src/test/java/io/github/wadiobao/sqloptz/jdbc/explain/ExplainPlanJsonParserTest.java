package io.github.wadiobao.sqloptz.jdbc.explain;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.wadiobao.sqloptz.api.explain.PlanNode;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class ExplainPlanJsonParserTest {

    @Test
    void parsesNestedPostgresExplainJsonAndFindsLargeSeqScans() {
        String json = """
                [
                  {
                    "Plan": {
                      "Node Type": "Hash Join",
                      "Total Cost": 450.25,
                      "Plan Rows": 120,
                      "Plans": [
                        {
                          "Node Type": "Seq Scan",
                          "Relation Name": "orders",
                          "Total Cost": 310.00,
                          "Plan Rows": 5000
                        },
                        {
                          "Node Type": "Hash",
                          "Total Cost": 15.00,
                          "Plan Rows": 25,
                          "Plans": [
                            {
                              "Node Type": "Seq Scan",
                              "Relation Name": "small_lookup",
                              "Total Cost": 12.00,
                              "Plan Rows": 25
                            }
                          ]
                        }
                      ]
                    }
                  }
                ]
                """;

        Optional<PlanNode> planOpt = ExplainPlanJsonParser.parse(json);
        assertThat(planOpt).isPresent();
        PlanNode root = planOpt.get();
        assertThat(root.nodeType()).isEqualTo("Hash Join");
        assertThat(root.children()).hasSize(2);

        List<PlanNode> largeScans = root.findLargeSeqScans(1_000L);
        assertThat(largeScans).hasSize(1);
        assertThat(largeScans.get(0).relationName()).isEqualTo("orders");
        assertThat(largeScans.get(0).planRows()).isEqualTo(5000.0);
    }

    @Test
    void returnsEmptyOnMalformedOrBlankJson() {
        assertThat(ExplainPlanJsonParser.parse(null)).isEmpty();
        assertThat(ExplainPlanJsonParser.parse("   ")).isEmpty();
        assertThat(ExplainPlanJsonParser.parse("{not valid json")).isEmpty();
        assertThat(ExplainPlanJsonParser.parse("[]")).isEmpty();
    }

    @Test
    void rejectsExcessivelyDeepJsonWithoutStackOverflow() {
        String deep = "[".repeat(250) + "]".repeat(250);
        assertThat(ExplainPlanJsonParser.parse(deep)).isEmpty();
    }
}
