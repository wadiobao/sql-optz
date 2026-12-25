package io.github.wadiobao.sqloptz.api.explain;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable node in a PostgreSQL {@code EXPLAIN (FORMAT JSON)} plan tree.
 *
 * @param nodeType     PostgreSQL plan node type (for example {@code Seq Scan}, {@code Index Scan})
 * @param relationName target table/relation name if applicable, or {@code null}
 * @param planRows     planner's estimated output rows for this node
 * @param totalCost    planner's estimated total cost for this node
 * @param children     nested child plan nodes; never {@code null}, unmodifiable
 * @since 0.1.0
 */
public record PlanNode(
        String nodeType,
        String relationName,
        double planRows,
        double totalCost,
        List<PlanNode> children) {

    public PlanNode {
        Objects.requireNonNull(nodeType, "nodeType");
        children = List.copyOf(children);
    }

    /**
     * Recursively finds all {@code Seq Scan} nodes whose estimated {@code planRows} meets or
     * exceeds {@code minRowsThreshold}.
     *
     * @param minRowsThreshold minimum estimated row count to flag
     * @return list of matching {@code Seq Scan} nodes (never {@code null})
     */
    public List<PlanNode> findLargeSeqScans(long minRowsThreshold) {
        List<PlanNode> matches = new ArrayList<>();
        collectSeqScans(this, minRowsThreshold, matches);
        return matches;
    }

    private static void collectSeqScans(PlanNode node, long minRowsThreshold, List<PlanNode> out) {
        if ("Seq Scan".equals(node.nodeType) && node.planRows >= minRowsThreshold) {
            out.add(node);
        }
        for (PlanNode child : node.children) {
            collectSeqScans(child, minRowsThreshold, out);
        }
    }
}
