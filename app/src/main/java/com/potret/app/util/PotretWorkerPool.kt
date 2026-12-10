package com.potret.app.util

import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

object PotretWorkerPool {
    val threadCount: Int = Runtime.getRuntime().availableProcessors().coerceIn(4, 8)

    private val counter = AtomicInteger(1)
    private val pool: ExecutorService = Executors.newFixedThreadPool(
        threadCount,
        ThreadFactory { r ->
            Thread(r, "PotretWorker-${counter.getAndIncrement()}").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY + 1
            }
        }
    )

    fun parallelRange(total: Int, minChunk: Int = 16, block: (start: Int, end: Int) -> Unit) {
        if (total <= 0) return
        val workers = (total / minChunk).coerceIn(1, threadCount)
        if (workers <= 1) {
            block(0, total)
            return
        }
        val latch = CountDownLatch(workers)
        var firstError: Throwable? = null
        for (w in 0 until workers) {
            val start = (total * w) / workers
            val end = (total * (w + 1)) / workers
            pool.execute {
                try {
                    if (start < end) {
                        block(start, end)
                    }
                } catch (t: Throwable) {
                    firstError = t
                } finally {
                    latch.countDown()
                }
            }
        }
        latch.await()
        firstError?.let { throw it }
    }
}
