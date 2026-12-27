package com.gogo564.printbox

data class Printer(val name: String, val uri: String)

/// 打印参数。sides / pageSet / printScaling 都是 cups-web 的原始取值。
data class PrintOptions(
    var copies: Int = 1,
    var color: Boolean = false,
    var sides: String = "one-sided",
    var orientation: String = "portrait",
    var paperSize: String = "A4",
    var printScaling: String = "auto-fit",
    var pageRange: String = "",
    var pageSet: String = "",
    var mirror: Boolean = false
)

data class Record(
    val id: Int,
    val filename: String,
    val status: String,
    val pages: Int,
    val createdAt: String,
    val sides: String,
    val orientation: String,
    val paperSize: String,
    val paperType: String,
    val printScaling: String,
    val pageSet: String,
    val copies: Int,
    val color: Boolean,
    val mirror: Boolean
)

data class JobItem(val jobId: Int, val title: String, val state: String)
