#!/bin/bash
# Profile NULLS Last queries

set -e

PROFILER_DIR=~/async-profiler-4.2-macos
OUTPUT_DIR="./profiling-results"

echo "🔥 Profiling NULLS LAST table"
echo "================================"

# Create output directory
mkdir -p "$OUTPUT_DIR"

# Start the program in background
echo "📦 Starting Spark program..."
sbt "runMain com.example.icebergdiveinto.NullSortExperimentComparison last" &
PROGRAM_PID=$!

# Wait for Spark to fully start
echo "⏳ Waiting for Spark to initialize (20 seconds)..."
sleep 20

# Find Java PID - try multiple patterns
echo "🔍 Looking for Java process..."
JAVA_PID=$(jps -l | grep -E "NullSort|SparkSubmit" | awk '{print $1}' | tail -1)

if [ -z "$JAVA_PID" ]; then
  echo "❌ Error: Cannot find Java process"
  kill $PROGRAM_PID 2>/dev/null || true
  exit 1
fi

echo "✅ Found Java PID: $JAVA_PID"
echo "🔍 Starting profiler..."

# Start profiling
cd "$PROFILER_DIR"
./bin/asprof -d 40 -f "$OUTPUT_DIR/flamegraph-nulls-last.html" $JAVA_PID

echo "✅ Profiling complete!"
echo "📊 Flamegraph saved to: $OUTPUT_DIR/flamegraph-nulls-last.html"

# Wait for program to finish
wait $PROGRAM_PID

# Open the flamegraph
open "$OUTPUT_DIR/flamegraph-nulls-last.html"

echo "🎉 Done!"
