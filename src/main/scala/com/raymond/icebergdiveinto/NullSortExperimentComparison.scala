package com.raymond.icebergdiveinto

import org.apache.hadoop.conf.Configuration
import org.apache.hadoop.fs.{FileSystem, Path}
import org.apache.parquet.hadoop.ParquetFileReader
import org.apache.parquet.hadoop.util.HadoopInputFile
import org.apache.spark.sql.SparkSession

import scala.jdk.CollectionConverters._

object NullSortExperimentComparison {

  private val tableNameList: Seq[(String, String)] =
    NullSortExperimentDataGenerator.tableNameList

  def main(args: Array[String]): Unit = {
    val mode = if (args.length > 0) args(0) else "all"

    printSeparator(s"Compare: NULLS first vs NULLS last (mode: $mode)")

    implicit val spark: SparkSession =
      SparkSessionCreator.createSparkSession("Null Sort Experiment Comparison")

    mode match {
      case "first" =>
        println("\n🔥 PROFILING MODE: NULLS FIRST only")
        profileSingleTable("local.db.test_nulls_first", "NULLS First")

      case "last" =>
        println("\n🔥 PROFILING MODE: NULLS LAST only")
        profileSingleTable("local.db.test_nulls_last", "NULLS Last")

      case "all" | _ =>
        for (table <- tableNameList) analyzeTable(table._1, table._2)
        compareMetadata()
        compareQueryPerformance()
    }

    spark.stop()
  }

  private def profileSingleTable(tableName: String, sortType: String)(implicit spark: SparkSession): Unit = {
    println(s"\n📊 Profiling: $sortType")
    println("=" * 80)

    // Get Java PID
    val runtime = java.lang.management.ManagementFactory.getRuntimeMXBean
    val pid = runtime.getName.split("@")(0)
    println(s"🔍 Java PID: $pid")
    println(s"📍 Attach profiler now:")
    println(s"   cd ~/async-profiler-4.2-macos")
    println(s"   ./bin/asprof -d 40 -f flamegraph-$sortType.html $pid")
    println("=" * 80)

    // Wait for profiler to attach
    println("\n⏳ Waiting 15 seconds for you to attach profiler...")
    Thread.sleep(15000)

    println(s"\n🚀 Starting queries for $sortType...")

    // Run the queries multiple times
    val queries = Seq(
      ("COUNT with filter", s"SELECT COUNT(*) FROM $tableName WHERE value IS NOT NULL"),
      ("SUM aggregation", s"SELECT SUM(value) FROM $tableName WHERE value IS NOT NULL"),
      ("AVG aggregation", s"SELECT AVG(value) FROM $tableName WHERE value IS NOT NULL")
    )

    queries.foreach { case (queryName, query) =>
      println(s"\n  Running: $queryName")

      // Run 20 times to get enough samples
      (1 to 20).foreach { i =>
        val start = System.nanoTime()
        spark.sql(query).collect()
        val duration = (System.nanoTime() - start) / 1_000_000.0
        print(f".")
        if (i % 10 == 0) println(f" ($i/20, ${duration}%.1f ms)")
      }
      println()
    }

    println("\n✅ Profiling complete! Check the flamegraph.")
  }

  def analyzeTable(tableName: String, sortType: String)(implicit
      spark: SparkSession
  ): Unit = {
    printSeparator(s"Parquet Stats: $sortType")

    val files = spark
      .sql(s"Select file_path, partition from $tableName.files")
      .collect()

    val conf = new Configuration()
    val fs = FileSystem.get(conf)

    // Group files by partition
    val filesByPartition = files
      .map(row => (row.getAs[Any](1).toString, row.getString(0)))
      .groupBy(_._1)

    println(
      f"\n${"Partition"}%-12s | ${"Files"}%-6s | ${"Rows"}%-10s | ${"Value Stats"}%-30s"
    )
    println("-" * 70)

    filesByPartition.toSeq.sortBy(_._1).foreach {
      case (partition, partitionFiles) =>
        val partitionName = partition.replace("[", "").replace("]", "")
        val numFiles = partitionFiles.length

        // Aggregate stats from all files in this partition
        val allStats = partitionFiles.map { case (_, filePath) =>
          getParquetFileStats(fs, conf, filePath)
        }

        val totalNulls = allStats.map(_._3).sum
        val totalRows = allStats.map(_._4).sum

        val statsStr =
          if (totalNulls > 0) f"All nulls ($totalNulls%,d)"
          else {
            val minValues = allStats.filter(_._1 != "N/A").map(_._1)
            val maxValues = allStats.filter(_._2 != "N/A").map(_._2)
            if (minValues.nonEmpty && maxValues.nonEmpty) {
              val overallMin = minValues.min
              val overallMax = maxValues.max
              f"min=$overallMin, max=$overallMax"
            } else "N/A"
          }

        println(
          f"$partitionName%-12s | $numFiles%-6d | $totalRows%,10d | $statsStr%-30s"
        )
    }

    println(
      s"\nTotal partitions: ${filesByPartition.size}, Total files: ${files.length}"
    )
  }

  private def compareMetadata()(implicit spark: SparkSession): Unit = {
    printSeparator("Metadata Comparison: Side-by-Side")

    // Helper function to decode bounds
    def decodeBound(value: Any): String = value match {
      case bytes: Array[Byte] =>
        if (bytes.length == 4) {
          s"${java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt}"
        } else if (bytes.length == 8) {
          s"${java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).getLong}"
        } else new String(bytes, "UTF-8")
      case other => other.toString
    }

    // Fetch metadata from both tables
    val firstFiles = spark
      .sql(s"""
           |SELECT partition, record_count, null_value_counts, lower_bounds, upper_bounds
           |FROM local.db.test_nulls_first.files ORDER BY partition
           |""".stripMargin)
      .collect()

    val lastFiles = spark
      .sql(s"""
           |SELECT partition, record_count, null_value_counts, lower_bounds, upper_bounds
           |FROM local.db.test_nulls_last.files ORDER BY partition
           |""".stripMargin)
      .collect()

    println(
      f"\n${"Partition"}%-12s | ${"NULLS First"}%-40s | ${"NULLS Last"}%-40s | ${"Same?"}%-5s"
    )
    println("-" * 110)

    // Compare first few partitions
    firstFiles.indices.foreach { i =>
      val first = firstFiles(i)
      val last = lastFiles(i)

      val partition = first.getAs[Any](0).toString
      val nullCountFirst = first.getMap[Int, Long](2).getOrElse(3, 0L)
      val nullCountLast = last.getMap[Int, Long](2).getOrElse(3, 0L)

      val lowerFirst =
        first.getMap[Int, Any](3).get(3).map(decodeBound).getOrElse("N/A")
      val lowerLast =
        last.getMap[Int, Any](3).get(3).map(decodeBound).getOrElse("N/A")
      val upperFirst =
        first.getMap[Int, Any](4).get(3).map(decodeBound).getOrElse("N/A")
      val upperLast =
        last.getMap[Int, Any](4).get(3).map(decodeBound).getOrElse("N/A")

      val firstSummary =
        if (nullCountFirst > 0) f"nulls=$nullCountFirst%-6d"
        else f"bounds=[$lowerFirst%-5s, $upperFirst%-5s]"

      val lastSummary =
        if (nullCountLast > 0) f"nulls=$nullCountLast%-6d"
        else f"bounds=[$lowerLast%-5s, $upperLast%-5s]"

      val same = if (firstSummary == lastSummary) "✓" else "✗"

      println(
        f"$partition%-12s | $firstSummary%-40s | $lastSummary%-40s | $same%-5s"
      )
    }
  }

  private def compareQueryPerformance()(implicit spark: SparkSession): Unit = {
    printSeparator("Query Performance Comparison")

    val queries = Seq(
      (
        "WHERE value IS NOT NULL (COUNT)",
        "SELECT COUNT(*) FROM TABLE_NAME WHERE value IS NOT NULL"
      ),
      (
        "WHERE value IS NOT NULL (SUM)",
        "SELECT SUM(value) FROM TABLE_NAME WHERE value IS NOT NULL"
      ),
      (
        "WHERE value IS NOT NULL (AVG)",
        "SELECT AVG(value) FROM TABLE_NAME WHERE value IS NOT NULL"
      ),
      (
        "WHERE value IS NULL",
        "SELECT COUNT(*) FROM TABLE_NAME WHERE value IS NULL"
      ),
      ("COUNT(*) - no filter", "SELECT COUNT(*) FROM TABLE_NAME")
    )

    queries.foreach { case (queryName, queryTemplate) =>
      println(s"\n Query: $queryName")
      println("-" * 80)

      // Warm up and run multiple times
      val firstQuery =
        queryTemplate.replace("TABLE_NAME", "local.db.test_nulls_first")
      val lastQuery =
        queryTemplate.replace("TABLE_NAME", "local.db.test_nulls_last")

      // Warm up
      spark.sql(firstQuery).count()
      spark.sql(lastQuery).count()

      // Measure multiple runs
      val numRuns = 10
      val firstTimes = (1 to numRuns).map { _ =>
        val start = System.nanoTime()
        spark.sql(firstQuery).count()
        (System.nanoTime() - start) / 1_000_000.0
      }

      val lastTimes = (1 to numRuns).map { _ =>
        val start = System.nanoTime()
        spark.sql(lastQuery).count()
        (System.nanoTime() - start) / 1_000_000.0
      }

      val firstAvg = firstTimes.sum / firstTimes.length
      val lastAvg = lastTimes.sum / lastTimes.length
      val speedup = ((firstAvg - lastAvg) / firstAvg * 100)

      println(
        f"  NULLS First: avg=${firstAvg}%.2f ms, min=${firstTimes.min}%.2f ms, max=${firstTimes.max}%.2f ms"
      )
      println(
        f"  NULLS Last:  avg=${lastAvg}%.2f ms, min=${lastTimes.min}%.2f ms, max=${lastTimes.max}%.2f ms"
      )

      if (Math.abs(speedup) > 5) {
        val winner = if (speedup > 0) "NULLS Last" else "NULLS First"
        println(f"  ⚡ $winner is ${Math.abs(speedup)}%.1f%% faster!")
      } else println(f"  ≈ No significant difference (${speedup}%.1f%%)")

      // Show query plan for both tables
      println("\n  Query Plan (NULLS First):")
      spark.sql(firstQuery).explain(extended = false)

      println("\n  Query Plan (NULLS Last):")
      spark.sql(lastQuery).explain(extended = false)
    }
  }

  private def printSeparator(sectionName: String): Unit = {
    println("\n")
    println("=" * 80)
    println(sectionName)
    println("=" * 80)
  }

  private def getParquetFileStats(
      fs: FileSystem,
      conf: Configuration,
      filePath: String
  ): (String, String, Long, Long) = {
    try {
      val path = new Path(filePath)
      val inputFile = HadoopInputFile.fromPath(path, conf)
      val reader = ParquetFileReader.open(inputFile)

      try {
        val metadata = reader.getFooter
        val schema = metadata.getFileMetaData.getSchema
        val valueColumn =
          schema.getColumns.asScala.find(_.getPath.mkString(".") == "value")

        if (valueColumn.isDefined) {
          val rowGroups = metadata.getBlocks.asScala
          val totalRows = rowGroups.map(_.getRowCount).sum

          // Get stats from first row group
          val firstRowGroup = rowGroups.head
          val columns = firstRowGroup.getColumns.asScala
          val valueStats = columns.find(_.getPath.toDotString == "value")

          valueStats
            .map { stats =>
              val columnStats = stats.getStatistics
              if (columnStats.hasNonNullValue) {
                (
                  columnStats.minAsString(),
                  columnStats.maxAsString(),
                  0L,
                  totalRows
                )
              } else {
                ("N/A", "N/A", columnStats.getNumNulls, totalRows)
              }
            }
            .getOrElse(("N/A", "N/A", 0L, totalRows))
        } else {
          ("N/A", "N/A", 0L, 0L)
        }
      } finally {
        reader.close()
      }
    } catch {
      case e: Exception =>
        ("ERROR", "ERROR", 0L, 0L)
    }
  }
}
