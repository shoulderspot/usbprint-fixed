package com.usbprint.core

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream

data class JobInfo(val id: Int, val name: String, val state: JobState, val reasons: List<String>, val sheetsCompleted: Int?)

enum class JobState(val code: Int) {
    PENDING(3), HELD(4), PROCESSING(5), STOPPED(6), CANCELED(7), ABORTED(8), COMPLETED(9), UNKNOWN(0);
    val isActive get() = this == PENDING || this == HELD || this == PROCESSING || this == STOPPED
    companion object { fun of(c: Int) = entries.firstOrNull { it.code == c } ?: UNKNOWN }
}

/** IPP operations over any HTTP transport (IPP-USB here). */
class IppClient(
    private val http: HttpOverPipe,
    private val printerUri: String = "ipp://localhost/ipp/print",
    private val userName: String = "usb-print"
) {
    private var nextId = 1
    private val path = printerUri.substringAfter("://").substringAfter('/', "").let { "/$it" }

    private fun opGroup(extra: List<IppAttr> = emptyList()) = IppGroup(
        IppTag.OPERATION, mutableListOf(
            IppAttr("attributes-charset", IppValue.charset("utf-8")),
            IppAttr("attributes-natural-language", IppValue.language("en")),
            IppAttr("printer-uri", IppValue.uri(printerUri)),
            IppAttr("requesting-user-name", IppValue.name(userName))
        ).apply { addAll(extra) }
    )

    private fun send(op: Int, groups: List<IppGroup>, data: InputStream? = null, dataLength: Long? = null): IppMessage {
        val head = IppCodec.encode(IppMessage(op, nextId++, groups))
        val body: InputStream; val len: Long?
        if (data == null) { body = ByteArrayInputStream(head); len = head.size.toLong() }
        else { body = SequenceInputStream(ByteArrayInputStream(head), data); len = dataLength?.plus(head.size) }
        val resp = http.requestStream("POST", path, mapOf("Content-Type" to "application/ipp"), body, len)
        if (resp.status != 200) throw IppException(0x0500, "HTTP ${resp.status} ${resp.reason}")
        val msg = IppCodec.decode(resp.body)
        if (!msg.isSuccess) throw IppException(msg.code, msg.group(IppTag.OPERATION)?.string("status-message") ?: "request rejected")
        return msg
    }

    fun getPrinterAttributes(requested: List<String> = listOf("all")): IppGroup {
        val req = IppAttr("requested-attributes", requested.map { IppValue.keyword(it) }.toMutableList())
        val msg = send(IppOp.GET_PRINTER_ATTRIBUTES, listOf(opGroup(listOf(req))))
        return msg.group(IppTag.PRINTER) ?: throw IppException(0x0400, "printer returned no attributes")
    }

    /**
     * Submits a job. [dataLength] null = stream with chunked encoding.
     * Returns the job id (or -1 if the printer did not report one).
     */
    fun printJob(data: InputStream, dataLength: Long?, jobName: String, attrs: JobAttributes): JobInfo {
        val op = opGroup(
            listOf(IppAttr("job-name", IppValue.name(jobName)), IppAttr("document-format", IppValue.mime(attrs.documentFormat))) + attrs.operationAttrs
        )
        val job = IppGroup(IppTag.JOB, attrs.jobAttrs.toMutableList())
        val groups = if (job.attrs.isEmpty()) listOf(op) else listOf(op, job)
        val msg = send(IppOp.PRINT_JOB, groups, data, dataLength)
        val g = msg.group(IppTag.JOB)
        return JobInfo(g?.int("job-id") ?: -1, jobName, JobState.of(g?.int("job-state") ?: 0), g?.strings("job-state-reasons") ?: emptyList(), null)
    }

    fun printJob(bytes: ByteArray, jobName: String, attrs: JobAttributes) = printJob(ByteArrayInputStream(bytes), bytes.size.toLong(), jobName, attrs)

    fun getJobs(which: String = "not-completed", limit: Int = 50): List<JobInfo> {
        val extra = listOf(
            IppAttr("which-jobs", IppValue.keyword(which)),
            IppAttr("limit", IppValue.int(limit)),
            IppAttr("requested-attributes", listOf("job-id", "job-name", "job-state", "job-state-reasons", "job-impressions-completed", "job-media-sheets-completed")
                .map { IppValue.keyword(it) }.toMutableList())
        )
        return send(IppOp.GET_JOBS, listOf(opGroup(extra))).groupsOf(IppTag.JOB).map {
            JobInfo(it.int("job-id") ?: -1, it.string("job-name") ?: "", JobState.of(it.int("job-state") ?: 0), it.strings("job-state-reasons"),
                it.int("job-media-sheets-completed") ?: it.int("job-impressions-completed"))
        }
    }

    private fun jobOp(op: Int, jobId: Int) { send(op, listOf(opGroup(listOf(IppAttr("job-id", IppValue.int(jobId)))))) }
    fun cancelJob(jobId: Int) = jobOp(IppOp.CANCEL_JOB, jobId)
    /** IPP has no "pause"; holding a pending job is the closest equivalent. */
    fun holdJob(jobId: Int) = jobOp(IppOp.HOLD_JOB, jobId)
    fun releaseJob(jobId: Int) = jobOp(IppOp.RELEASE_JOB, jobId)
    fun cancelAll() { send(IppOp.PURGE_JOBS, listOf(opGroup())) }
}
