package com.raymond.icebergdiveinto

import org.apache.spark.sql.{DataFrame, SparkSession}
import org.apache.spark.sql.functions._

object NullSortExperimentDataGenerator {

  val tableNameList = Seq(
    ("local.db.test_nulls_first", "NULLS First"),
    ("local.db.test_nulls_last", "NULLS Last")
  )

  def main(args: Array[String]): Unit = {
    implicit val spark: SparkSession = SparkSessionCreator.createSparkSession(
      "Null Sort Experiment Data Generator"
    )

    println("=" * 80)
    println("Iceberg Nulls First vs Nulls Last Experiment")
    println("=" * 80)

    cleanupTables()
    val testData = createTestData()
    println("[1] Creating table with NULLS first")
    createTableWithNullsFirst(testData)
    createTableWithNullsLast(testData)
    showTableInfo()
    spark.stop()
  }

  private def createTestData()(implicit spark: SparkSession): DataFrame = {
    import spark.implicits._

    val data = (1 to 500000).map { i =>
      val category = s"cat_${i % 10}"
      val value = if (i % 10 < 3) None else Some(i % 1000)
      (i, category, value)
    }

    val df: DataFrame = data.toDF("id", "category", "value")
    df.groupBy("category")
      .agg(
        count("*").as("cnt"),
        count("value").as("non_null_cnt"),
        (count("*") - count("value")).as("null_cnt")
      )
      .orderBy("category")
      .show(10, truncate = false)

    df
  }

  def createTableWithNullsFirst(
      df: DataFrame
  )(implicit spark: SparkSession): Unit = {
    val tableName = tableNameList.head._1
    spark.sql(s"""
         |Create table if not exists $tableName (id INT, category STRING, value INT)
         |Using iceberg Partitioned by (category)
         |""".stripMargin)

    spark.sql(s"""
         |Alter table $tableName Write Ordered by value NULLS First
         |""".stripMargin)

    df.writeTo(tableName).append()

    println(s"Table $tableName created with nulls first")
  }

  def createTableWithNullsLast(
      df: DataFrame
  )(implicit spark: SparkSession): Unit = {
    val tableName = tableNameList.last._1
    spark.sql(s"""
        |Create table if not exists $tableName (id INT, category STRING, value INT)
        |Using iceberg Partitioned by (category)
        |""".stripMargin)

    spark.sql(s"""
        |Alter table $tableName Write Ordered by value NULLS Last
        |""".stripMargin)

    df.writeTo(tableName).append()

    println(s"Table $tableName created with nulls last")
  }

  def showTableInfo()(implicit spark: SparkSession): Unit = {
    for ((table, sortType) <- tableNameList) {
      val sortOrder = spark
        .sql(s"Describe extended $table")
        .filter("col_name = 'Sort Order'")
        .select("data_type")
        .collect()
        .headOption
        .map(_.getString(0))
        .getOrElse("None")
      println(s"Table $table has sort order: $sortOrder")

      val fileCount = spark.sql(s"Select * from $table.files").count()
      println(s"Table $table has $fileCount files")

    }
  }

  def cleanupTables()(implicit spark: SparkSession): Unit = {
    spark.sql("Create database if not exists local.db")
    for ((table, sortType) <- tableNameList) {
      try {
        spark.sql(s"drop table if exists $table")
        println(s"Table $table dropped")
      } catch {
        case e: Exception =>
          println(s"Failed to drop table $table: ${e.getMessage}")
      }
    }
  }

}
