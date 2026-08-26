# ADR-032 — H3 resolution for the supply/demand heatmap

Resolution 9 (edge ≈ 174 m): matches city-block granularity for pickup-cell
heatmaps — res 7 (≈5 km) blurs neighborhood demand, res 11 (≈25 m) fragments
it below useful density. Stored as UInt64 cell IDs — fixed width, compresses
well columnar, cheaper joins than strings.
