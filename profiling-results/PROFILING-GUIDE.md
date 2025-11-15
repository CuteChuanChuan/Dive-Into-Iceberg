# 🔥 Async-Profiler Usage Guide

This guide explains how to use async-profiler to compare NULLS FIRST vs NULLS LAST performance.

## 📋 Prerequisites

- ✅ async-profiler installed at `<async-profiler-folder>`
- ✅ Java/Scala project can run
- ✅ Test data generated (test_nulls_first and test_nulls_last tables)

## 🚀 Quick Start

### Method: Manual Profiling (Recommended)

**Terminal 1: Run the program**
```bash
cd <project-folder>

# Profile NULLS First
sbt "runMain com.example.icebergdiveinto.NullSortExperimentComparison first"

# OR Profile NULLS Last
sbt "runMain com.example.icebergdiveinto.NullSortExperimentComparison last"
```

The program will display:
```
🔍 Java PID: 12345
📍 Attach profiler now:
   cd <async-profiler-folder>
   ./bin/asprof -d 40 -f flamegraph-NULLS First.html 12345
⏳ Waiting 15 seconds for you to attach profiler...
```

**Terminal 2: Within 15 seconds, run:**
```bash
cd <async-profiler-folder>
./bin/asprof -d 40 -f <project-folder>/profiling-results/flamegraph-first.html <PID>
```

---

## 📊 View Results

### Flame Graph Locations

```bash
./profiling-results/flamegraph-first.html
./profiling-results/flamegraph-last.html
```

### Open Flame Graphs

```bash
open ./profiling-results/flamegraph-first.html
open ./profiling-results/flamegraph-last.html
```

---

## 🔍 How to Read Flame Graphs

### Basic Concepts

- **Width** = CPU time percentage (wider = slower)
- **Height** = Call stack depth (not performance-related)
- **Color** = Random (can be ignored)

### Usage Tips

1. **Search Function** (top right) - Enter function name to highlight
2. **Click to Zoom** - Click any stack frame to zoom in
3. **View Details** - Hover over a function to see details

### Key Functions to Search

- `BatchScan` - Data scanning
- `Filter` - Filtering operations
- `ParquetFileReader` - File reading
- `HashAggregate` - Aggregation

---

## 📚 Reference

- [async-profiler GitHub](https://github.com/async-profiler/async-profiler)
- [Flame Graph Introduction](http://www.brendangregg.com/flamegraphs.html)
