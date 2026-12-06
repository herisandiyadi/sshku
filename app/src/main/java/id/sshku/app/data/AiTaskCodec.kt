package id.sshku.app.data

import id.sshku.app.model.AiCommandPlan
import id.sshku.app.model.AiPlanStep
import id.sshku.app.model.AiProvider
import id.sshku.app.model.AiRiskLevel
import id.sshku.app.model.AiSafetyAssessment
import id.sshku.app.model.AiStepStatus
import id.sshku.app.model.AiTaskStatus
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure JSON codec and filter helpers for persistent AI Task List & Task Detail.
 * Guarantees that API keys are NEVER part of the schema and are scrubbed if any
 * caller passes secrets for defense-in-depth redaction.
 */
object AiTaskCodec {
    private const val MAX_OUTPUT_SUMMARY_CHARS = 1500
    private const val MAX_ERROR_CHARS = 600

    fun scrubSecrets(text: String, secretsToScrub: List<String>): String {
        var out = text
        for (secret in secretsToScrub) {
            val s = secret.trim()
            if (s.length >= 6) {
                out = out.replace(s, "[REDACTED_API_KEY]")
            }
        }
        return out
    }

    fun sanitizePlan(plan: AiCommandPlan, secretsToScrub: List<String> = emptyList()): AiCommandPlan {
        fun scrub(text: String): String = scrubSecrets(text, secretsToScrub)

        return plan.copy(
            prompt = scrub(plan.prompt),
            summary = scrub(plan.summary),
            haltedReason = scrub(plan.haltedReason),
            steps = plan.steps.map { step ->
                step.copy(
                    title = scrub(step.title),
                    command = scrub(step.command),
                    explanation = scrub(step.explanation),
                    outputSummary = scrub(step.outputSummary).take(MAX_OUTPUT_SUMMARY_CHARS),
                    errorMessage = scrub(step.errorMessage).take(MAX_ERROR_CHARS)
                )
            }
        )
    }

    fun toJson(tasks: List<AiCommandPlan>, secretsToScrub: List<String> = emptyList()): String {
        val arr = JSONArray()
        for (rawTask in tasks) {
            val t = sanitizePlan(rawTask, secretsToScrub)
            val o = JSONObject()
            o.put("id", t.id)
            o.put("createdAtMs", t.createdAtMs)
            o.put("updatedAtMs", t.updatedAtMs)
            o.put("serverId", t.serverId)
            o.put("serverName", t.serverName)
            o.put("provider", t.provider.key)
            o.put("model", t.model)
            o.put("prompt", t.prompt)
            o.put("summary", t.summary)
            o.put("status", t.status.name)
            o.put("currentStepIndex", t.currentStepIndex)
            o.put("haltedReason", t.haltedReason)

            val stepsArr = JSONArray()
            for (s in t.steps) {
                val so = JSONObject()
                so.put("index", s.index)
                so.put("title", s.title)
                so.put("command", s.command)
                so.put("explanation", s.explanation)
                so.put("riskLevel", s.safety.riskLevel.name)
                so.put("isBlocked", s.safety.isBlocked)
                so.put("safetyReason", s.safety.reason)
                so.put("matchedRule", s.safety.matchedRule)
                so.put("status", s.status.name)
                if (s.exitCode != null) so.put("exitCode", s.exitCode)
                so.put("outputSummary", s.outputSummary)
                so.put("errorMessage", s.errorMessage)
                stepsArr.put(so)
            }
            o.put("steps", stepsArr)
            arr.put(o)
        }
        return arr.toString()
    }

    fun fromJson(raw: String?): List<AiCommandPlan> {
        if (raw.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val result = ArrayList<AiCommandPlan>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", "").trim()
                if (id.isEmpty()) continue

                val status = try {
                    AiTaskStatus.valueOf(o.optString("status", AiTaskStatus.PLANNED.name))
                } catch (_: Exception) {
                    AiTaskStatus.PLANNED
                }

                val stepsArr = o.optJSONArray("steps") ?: JSONArray()
                val steps = ArrayList<AiPlanStep>(stepsArr.length())
                for (j in 0 until stepsArr.length()) {
                    val so = stepsArr.optJSONObject(j) ?: continue
                    val risk = try {
                        AiRiskLevel.valueOf(so.optString("riskLevel", AiRiskLevel.CAUTION.name))
                    } catch (_: Exception) {
                        AiRiskLevel.CAUTION
                    }
                    val stepStatus = try {
                        AiStepStatus.valueOf(so.optString("status", AiStepStatus.PENDING.name))
                    } catch (_: Exception) {
                        AiStepStatus.PENDING
                    }
                    val exitCode = if (so.has("exitCode") && !so.isNull("exitCode")) so.optInt("exitCode") else null
                    steps.add(
                        AiPlanStep(
                            index = so.optInt("index", j + 1),
                            title = so.optString("title", "Langkah ${j + 1}"),
                            command = so.optString("command", ""),
                            explanation = so.optString("explanation", ""),
                            safety = AiSafetyAssessment(
                                riskLevel = risk,
                                isBlocked = so.optBoolean("isBlocked", false),
                                reason = so.optString("safetyReason", ""),
                                matchedRule = so.optString("matchedRule", "")
                            ),
                            status = stepStatus,
                            exitCode = exitCode,
                            outputSummary = so.optString("outputSummary", ""),
                            errorMessage = so.optString("errorMessage", "")
                        )
                    )
                }

                result.add(
                    AiCommandPlan(
                        id = id,
                        createdAtMs = o.optLong("createdAtMs", 0L),
                        updatedAtMs = o.optLong("updatedAtMs", o.optLong("createdAtMs", 0L)),
                        serverId = o.optString("serverId", ""),
                        serverName = o.optString("serverName", ""),
                        provider = AiProvider.fromKey(o.optString("provider", AiProvider.OPENAI.key)),
                        model = o.optString("model", ""),
                        prompt = o.optString("prompt", ""),
                        summary = o.optString("summary", ""),
                        steps = steps,
                        status = status,
                        currentStepIndex = o.optInt("currentStepIndex", 0),
                        haltedReason = o.optString("haltedReason", "")
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun filterTasks(
        tasks: List<AiCommandPlan>,
        statusFilter: AiTaskStatus? = null,
        query: String = ""
    ): List<AiCommandPlan> {
        val q = query.trim().lowercase()
        return tasks.filter { task ->
            val matchStatus = statusFilter == null || task.status == statusFilter
            val matchQuery = q.isEmpty() ||
                task.prompt.lowercase().contains(q) ||
                task.summary.lowercase().contains(q) ||
                task.serverName.lowercase().contains(q) ||
                task.provider.label.lowercase().contains(q) ||
                task.model.lowercase().contains(q) ||
                task.steps.any { it.command.lowercase().contains(q) || it.title.lowercase().contains(q) }
            matchStatus && matchQuery
        }
    }
}
