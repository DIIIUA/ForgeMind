# Graphify — current source graph

Date: 2026-11-28. Deterministic AST extraction only; no LLM labeling, no model inference. The graph covers the local development tree, including unit/instrumentation test sources; it is not a graph of the Play APK alone.

**Runtime catalogue:** 76 tools / 12 areas; default Code Mode surface: `codemode_search`, `codemode_execute`. **Graphify:** 4610 nodes / 9942 clustered links / 315 source files / 266 communities. **JVM:** 425 tests, 0 failures, 0 errors, 0 skipped.

Production source files represented: 224; JVM/instrumentation test files: 81. Files with no extracted nodes and unsupported formats (including Android XML and AIDL) are not inferred as covered. External-name stub nodes can have an empty source path.

## Rebuild

```sh
graphify extract . --code-only --max-workers 2 --no-cluster --exclude 'docs/**' --exclude '**/schemas/**' --out <output>
graphify cluster-only <output> --no-label
graphify tree --graph <output>/graphify-out/graph.json --output docs/GRAPHIFY_TREE.html --root . --label ForgeMind
python docs/rebuild_catalogs.py --graph <output>/graphify-out/graph.json
```

Keep raw extraction separately when comparing edge totals. Graphify clustering converts structural edges into its graph representation and can collapse multiple same-endpoint relations; do not compare raw and clustered link counts as if they were the same metric. The old graph counted 3,466 nodes from a narrower scope; growth is not a feature-completion percentage.

[Interactive tree](GRAPHIFY_TREE.html) · [Interactive graph](graphify/graph.html) · [Graph report](graphify/GRAPH_REPORT.md) · [JSON](graphify/graph.json) · [Feature inventory](CURRENT_FUNCTIONALITY.md).

The graph establishes source relationships, not end-to-end behavior. `graph_coverage.py` only checks identifier mentions in documentation; passing it is not a functional completeness test.
