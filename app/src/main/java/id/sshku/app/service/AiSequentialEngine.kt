package id.sshku.app.service

import id.sshku.app.model.AiCommandPlan
import id.sshku.app.model.AiPlanStep
import id.sshku.app.model.AiProvider
import id.sshku.app.model.AiSafetyAssessment
import id.sshku.app.model.AiStepStatus
import id.sshku.app.model.AiTaskStatus
import id.sshku.app.model.ErrorKind
import id.sshku.app.model.ExecOutput
import id.sshku.app.model.ServerConfig
import id.sshku.app.model.SshResult
import java.util.UUID

data class ParsedPlanStep(
    val title: String,
    val command: String,
    val explanation: String
)

data class ParsedCommandPlan(
    val summary: String,
    val steps: List<ParsedPlanStep>
)

sealed class StepPrecheckResult {
    data class Allowed(val safety: AiSafetyAssessment) : StepPrecheckResult()
    data class Blocked(val updatedPlan: AiCommandPlan, val safety: AiSafetyAssessment) : StepPrecheckResult()
    data class InvalidState(val reason: String) : StepPrecheckResult()
}

/**
 * Pure state machine governing sequential multi-step AI command execution:
 * - Evaluates AiCommandSafety blocklist per step.
 * - Enforces strict step-by-step order (no auto-run, explicit confirmation per step).
 * - Immediately halts and skips remaining steps on any failure (non-zero exit code, SSH error, or blocklist hit).
 */
object AiSequentialEngine {

    fun createPlan(
        server: ServerConfig,
        provider: AiProvider,
        model: String,
        prompt: String,
        parsed: ParsedCommandPlan,
        planId: String = UUID.randomUUID().toString(),
        nowMs: Long = System.currentTimeMillis()
    ): AiCommandPlan {
        val steps = parsed.steps.mapIndexed { idx, raw ->
            val cleanCmd = raw.command.trim()
            val safety = AiCommandSafety.assess(cleanCmd)
            AiPlanStep(
                index = idx + 1,
                title = raw.title.trim().ifBlank { "Langkah ${idx + 1}" },
                command = cleanCmd,
                explanation = raw.explanation.trim().ifBlank {
                    "Langkah ${idx + 1} dihasilkan oleh ${provider.label} ($model)."
                },
                safety = safety,
                status = if (safety.isBlocked) AiStepStatus.BLOCKED else AiStepStatus.PENDING,
                errorMessage = if (safety.isBlocked) safety.reason else ""
            )
        }

        val allBlocked = steps.isNotEmpty() && steps.all { it.safety.isBlocked }
        val firstBlocked = steps.firstOrNull()?.safety?.isBlocked == true
        val initialStatus = if (allBlocked) AiTaskStatus.BLOCKED else AiTaskStatus.PLANNED
        val haltedReason = if (firstBlocked) {
            "Langkah 1 terblokir oleh blocklist: ${steps.first().safety.reason}"
        } else {
            ""
        }

        return AiCommandPlan(
            id = planId,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
            serverId = server.id,
            serverName = server.name,
            provider = provider,
            model = model,
            prompt = prompt.trim(),
            summary = parsed.summary.trim().ifBlank {
                if (steps.size == 1) steps.first().explanation
                else "Rencana ${steps.size} langkah berurutan untuk: ${prompt.trim()}"
            },
            steps = steps,
            status = initialStatus,
            currentStepIndex = 0,
            haltedReason = haltedReason
        )
    }

    fun precheckStepForExecution(
        plan: AiCommandPlan,
        stepIndex: Int,
        editedCommand: String,
        nowMs: Long = System.currentTimeMillis()
    ): StepPrecheckResult {
        if (plan.status == AiTaskStatus.COMPLETED || plan.status == AiTaskStatus.FAILED ||
            plan.status == AiTaskStatus.ABORTED
        ) {
            return StepPrecheckResult.InvalidState("Tugas AI sudah berakhir dengan status ${plan.status.label}.")
        }
        if (stepIndex !in plan.steps.indices || stepIndex != plan.currentStepIndex) {
            return StepPrecheckResult.InvalidState("Eksekusi harus mengikuti urutan langkah (saat ini di langkah ${plan.currentStepIndex + 1}).")
        }

        val cleanCmd = editedCommand.trim()
        val safety = AiCommandSafety.assess(cleanCmd)
        if (safety.isBlocked) {
            val updatedSteps = plan.steps.mapIndexed { idx, s ->
                when {
                    idx < stepIndex -> s
                    idx == stepIndex -> s.copy(
                        command = cleanCmd,
                        safety = safety,
                        status = AiStepStatus.BLOCKED,
                        errorMessage = safety.reason
                    )
                    else -> s.copy(
                        status = AiStepStatus.SKIPPED,
                        errorMessage = "Dilewati karena langkah ${stepIndex + 1} diblokir blocklist."
                    )
                }
            }
            val blockedPlan = plan.copy(
                updatedAtMs = nowMs,
                steps = updatedSteps,
                status = AiTaskStatus.BLOCKED,
                haltedReason = "Berhenti pada langkah ${stepIndex + 1}: ${safety.reason}"
            )
            return StepPrecheckResult.Blocked(blockedPlan, safety)
        }
        return StepPrecheckResult.Allowed(safety)
    }

    fun markStepRunning(
        plan: AiCommandPlan,
        stepIndex: Int,
        editedCommand: String,
        nowMs: Long = System.currentTimeMillis()
    ): AiCommandPlan {
        val cleanCmd = editedCommand.trim()
        val safety = AiCommandSafety.assess(cleanCmd)
        val updatedSteps = plan.steps.mapIndexed { idx, s ->
            if (idx == stepIndex) {
                s.copy(
                    command = cleanCmd,
                    safety = safety,
                    status = AiStepStatus.RUNNING,
                    errorMessage = ""
                )
            } else {
                s
            }
        }
        return plan.copy(
            updatedAtMs = nowMs,
            steps = updatedSteps,
            status = AiTaskStatus.IN_PROGRESS
        )
    }

    fun applyStepResult(
        plan: AiCommandPlan,
        stepIndex: Int,
        editedCommand: String,
        result: SshResult<ExecOutput>,
        nowMs: Long = System.currentTimeMillis()
    ): AiCommandPlan {
        val cleanCmd = editedCommand.trim()
        val safety = AiCommandSafety.assess(cleanCmd)

        return when (result) {
            is SshResult.Success -> {
                val out = result.data
                val outputSummary = formatOutputSummary(out.stdout, out.stderr)
                if (out.exitCode == 0) {
                    val nextIdx = stepIndex + 1
                    val updatedSteps = plan.steps.mapIndexed { idx, s ->
                        if (idx == stepIndex) {
                            s.copy(
                                command = cleanCmd,
                                safety = safety,
                                status = AiStepStatus.SUCCESS,
                                exitCode = out.exitCode,
                                outputSummary = outputSummary,
                                errorMessage = ""
                            )
                        } else {
                            s
                        }
                    }
                    val allDone = nextIdx >= updatedSteps.size
                    plan.copy(
                        updatedAtMs = nowMs,
                        steps = updatedSteps,
                        status = if (allDone) AiTaskStatus.COMPLETED else AiTaskStatus.IN_PROGRESS,
                        currentStepIndex = nextIdx,
                        haltedReason = ""
                    )
                } else {
                    // Stop immediately on non-zero exit code!
                    val reason = "Berhenti pada langkah ${stepIndex + 1} (${plan.steps[stepIndex].title}): exit code ${out.exitCode}."
                    val updatedSteps = plan.steps.mapIndexed { idx, s ->
                        when {
                            idx < stepIndex -> s
                            idx == stepIndex -> s.copy(
                                command = cleanCmd,
                                safety = safety,
                                status = AiStepStatus.FAILED,
                                exitCode = out.exitCode,
                                outputSummary = outputSummary,
                                errorMessage = "Perintah gagal dengan exit code ${out.exitCode}."
                            )
                            else -> s.copy(
                                status = AiStepStatus.SKIPPED,
                                errorMessage = "Dilewati karena langkah ${stepIndex + 1} gagal (exit ${out.exitCode})."
                            )
                        }
                    }
                    plan.copy(
                        updatedAtMs = nowMs,
                        steps = updatedSteps,
                        status = AiTaskStatus.FAILED,
                        haltedReason = reason
                    )
                }
            }
            is SshResult.Failure -> {
                val err = result.error
                val (stepStatus, taskStatus) = when (err.kind) {
                    ErrorKind.AI_BLOCKED -> AiStepStatus.BLOCKED to AiTaskStatus.BLOCKED
                    ErrorKind.ABORTED -> AiStepStatus.ABORTED to AiTaskStatus.ABORTED
                    else -> AiStepStatus.FAILED to AiTaskStatus.FAILED
                }
                val reason = "Berhenti pada langkah ${stepIndex + 1}: ${err.title} — ${err.cause}"
                val updatedSteps = plan.steps.mapIndexed { idx, s ->
                    when {
                        idx < stepIndex -> s
                        idx == stepIndex -> s.copy(
                            command = cleanCmd,
                            safety = safety,
                            status = stepStatus,
                            errorMessage = "${err.title}: ${err.cause}"
                        )
                        else -> s.copy(
                            status = AiStepStatus.SKIPPED,
                            errorMessage = "Dilewati karena langkah ${stepIndex + 1} tidak berhasil (${stepStatus.label})."
                        )
                    }
                }
                plan.copy(
                    updatedAtMs = nowMs,
                    steps = updatedSteps,
                    status = taskStatus,
                    haltedReason = reason
                )
            }
        }
    }

    fun abortPlan(
        plan: AiCommandPlan,
        reason: String = "Dibatalkan oleh pengguna sebelum semua langkah selesai.",
        nowMs: Long = System.currentTimeMillis()
    ): AiCommandPlan {
        val updatedSteps = plan.steps.map { s ->
            when (s.status) {
                AiStepStatus.PENDING -> s.copy(status = AiStepStatus.SKIPPED, errorMessage = "Dilewati (tugas dibatalkan).")
                AiStepStatus.RUNNING -> s.copy(status = AiStepStatus.ABORTED, errorMessage = reason)
                else -> s
            }
        }
        return plan.copy(
            updatedAtMs = nowMs,
            steps = updatedSteps,
            status = AiTaskStatus.ABORTED,
            haltedReason = reason
        )
    }

    fun formatOutputSummary(stdout: String, stderr: String, maxChars: Int = 1200): String {
        val sb = StringBuilder()
        if (stdout.isNotBlank()) sb.append(stdout.trimEnd())
        if (stderr.isNotBlank()) {
            if (sb.isNotEmpty()) sb.append("\n--- stderr ---\n")
            sb.append(stderr.trimEnd())
        }
        val text = if (sb.isEmpty()) "(perintah selesai tanpa output)" else sb.toString()
        return if (text.length <= maxChars) text else text.take(maxChars) + "\n… (dipotong)"
    }
}
