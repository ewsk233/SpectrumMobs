package org.ewsk.spectrummobs.script

import java.util.TreeMap
import java.util.UUID
import org.ewsk.spectrummobs.core.OperationCode

sealed interface SkillStartResult {
    data class Started(val execution: SkillExecution) : SkillStartResult
    data class Rejected(val reason: String, val code: OperationCode = OperationCode.START_FAILED) : SkillStartResult
}

sealed interface RuntimeEvent {
    val executionId: UUID
    data class Suspended(override val executionId: UUID, val resumeAtTick: Long, val steps: Int) : RuntimeEvent
    data class BudgetYielded(override val executionId: UUID, val steps: Int) : RuntimeEvent
    data class Completed(override val executionId: UUID, val steps: Int) : RuntimeEvent
    data class Cancelled(override val executionId: UUID, val reason: String) : RuntimeEvent
    data class Failed(override val executionId: UUID, val message: String, val steps: Int) : RuntimeEvent
    data class EffectCleanupFailed(override val executionId: UUID, val effectKey: String, val message: String) : RuntimeEvent
}

class SkillScheduler(private val limits: RuntimeLimits = RuntimeLimits()) {
    private data class CooldownKey(val skillId: String, val casterKey: String)
    private data class CastingGroup(val casterKey: String, val name: String)
    private class Scope(
        val execution: SkillExecution,
        val linkedToParent: Boolean,
        val startedAt: Long,
        val order: Long,
        val castingGroup: CastingGroup,
        var terminalState: ExecutionState? = null,
        var reason: String? = null
    ) {
        val id get() = execution.id
        val context get() = execution.context
        val policy get() = execution.skill.casting
        val state get() = terminalState ?: execution.state
        var queue: ResumeQueue? = null
        var queueIndex = 0
    }

    private class ResumeQueue(val dueTick: Long? = null) {
        private val entries = ArrayList<Scope>()
        private var inCreationOrder = true
        val isEmpty get() = entries.isEmpty()

        fun add(scope: Scope) {
            if (entries.isNotEmpty() && entries.last().order > scope.order) inCreationOrder = false
            scope.queue = this
            scope.queueIndex = entries.size
            entries.add(scope)
        }

        fun remove(scope: Scope) {
            // 用尾项补位，打断长等待时只改两个位置。出队时恢复创建顺序。
            val last = entries.removeAt(entries.lastIndex)
            if (last !== scope) {
                entries[scope.queueIndex] = last
                last.queueIndex = scope.queueIndex
                inCreationOrder = false
            }
            scope.queue = null
        }

        fun merge(other: ResumeQueue) {
            entries.addAll(other.entries)
            inCreationOrder = false
        }

        fun take(): List<Scope> {
            if (!inCreationOrder) entries.sortWith { first, second -> first.order.compareTo(second.order) }
            for (scope in entries) {
                scope.queue = null
                scope.execution.onWaitEnded = null
            }
            return entries
        }
    }

    private val executions = linkedMapOf<UUID, SkillExecution>()
    private val scopes = linkedMapOf<UUID, Scope>()
    private val scopesByGroup = mutableMapOf<CastingGroup, MutableSet<Scope>>()
    private val casters = CasterReferenceIndex()
    private var runnable = ResumeQueue()
    private val waitingByTick = TreeMap<Long, ResumeQueue>()
    private var lastWaitQueue: ResumeQueue? = null
    private var nextOrder = 0L
    private val pendingReplacementParents = mutableListOf<UUID?>()
    private val onExternalWake: (SkillExecution) -> Unit = { execution ->
        val scope = scopes.getValue(execution.id)
        unschedule(scope)
        runnable.add(scope)
    }
    private val children = mutableMapOf<UUID, MutableSet<UUID>>()
    private val pendingEvents = mutableListOf<RuntimeEvent>()
    private val cooldowns = mutableMapOf<CooldownKey, Long>()
    private val states = mutableMapOf<String, MutableMap<String, RuntimeValue>>()
    private val stateWorlds = mutableMapOf<String, String?>()
    private val targetStates = mutableMapOf<String, MutableMap<String, RuntimeValue>>()
    private val worldStates = mutableMapOf<String, MutableMap<String, RuntimeValue>>()
    private val globalState = linkedMapOf<String, RuntimeValue>()
    private val evaluator = RuntimeEvaluator()
    private var currentTick: Long = 0

    val effects = RuntimeEffectRegistry(
        accepts = { id -> scopes[id]?.let { it.terminalState !in setOf(ExecutionState.CANCELLED, ExecutionState.FAILED) || !it.policy.cleanupOnCancel } == true },
        onChanged = ::prune,
        onFailure = { id, key, error -> pendingEvents += RuntimeEvent.EffectCleanupFailed(id, key, error.message ?: error.javaClass.simpleName) }
    )

    fun currentTick(): Long = currentTick
    /** 程序完成后仍可由持有的效果启动子技能；取消或失败的作用域不能复活。 */
    fun acceptsChildren(parent: RuntimeContext): Boolean = scopes[parent.executionId]?.let {
        it.context === parent && (it.terminalState == null || it.terminalState == ExecutionState.COMPLETED)
    } == true
    fun activeExecutions(): List<SkillExecution> = executions.values.toList()
    fun casterReferences(): List<RuntimeValue.EntityValue> = casters.snapshot()

    fun executionInfos(): List<SkillExecutionInfo> = scopes.values.map { scope ->
        val execution = scope.execution
        val context = scope.context
        SkillExecutionInfo(scope.id, execution.skill.id, context.casterKey, context.worldKey,
            scope.policy.group, scope.state, scope.startedAt,
            if (scope.state == ExecutionState.WAITING) ((execution.waitingUntilTick ?: currentTick) - currentTick).coerceAtLeast(0) else 0,
            execution.skill.source, execution.currentLocation, context.parentExecutionId, context.rootExecutionId,
            context.skillDepth, scope.linkedToParent, children[scope.id]?.size ?: 0, effects.count(scope.id), scope.reason)
    }

    fun start(
        skill: TypedSkill,
        casterKey: String,
        variables: Map<String, RuntimeValue> = emptyMap(),
        actions: RuntimeActionRegistry = RuntimeActionRegistry(),
        worldKey: String? = null,
        entityResolver: RuntimeEntityResolver = RuntimeEntityResolver { it },
        arguments: Map<String, RuntimeValue> = emptyMap(),
        parent: RuntimeContext? = null,
        linkedToParent: Boolean = true,
        ruleFunctions: Map<String, TypedRuleFunction> = emptyMap()
    ): SkillStartResult {
        if (parent != null && !acceptsChildren(parent)) {
            return SkillStartResult.Rejected("Parent skill execution is no longer active", OperationCode.PARENT_INACTIVE)
        }
        val depth = (parent?.skillDepth ?: 0) + 1
        if (depth > limits.maxCallDepth) return SkillStartResult.Rejected("Maximum skill call depth exceeded: ${limits.maxCallDepth}", OperationCode.DEPTH_LIMIT)
        val id = UUID.randomUUID()
        val context = RuntimeContext(variables, actions, casterKey, limits.maxCallDepth,
            limits.maxQueryTargets, worldKey, limits.maxStateEntries,
            states.getOrPut(casterKey) { linkedMapOf() }, targetStates, worldStates, globalState,
            entityResolver, id, skill.id, parent?.executionId, parent?.rootExecutionId ?: id, depth, effects,
            ruleFunctions, limits.maxStepsPerResume)
        context.currentTick = currentTick
        ruleFunctions.keys.map { it.substringBefore('.') }.distinct().forEach { namespace ->
            context.variables.putIfAbsent(namespace, RuntimeValue.ServiceValue(namespace))
        }
        stateWorlds[casterKey] = worldKey
        try {
            bindSkillParameters(skill, context, arguments)
            val requires = skill.requires?.let { evaluator.evaluate(it, context) }
            if (requires != null && (requires as? RuntimeValue.BooleanValue)?.value != true) {
                return SkillStartResult.Rejected("Skill requires condition was not satisfied", OperationCode.CONDITION_FAILED)
            }
            val cooldown = skill.cooldown?.let { evaluator.evaluate(it, context) }
            val cooldownTicks = when (cooldown) {
                null -> 0L
                is RuntimeValue.DurationValue -> cooldown.ticks
                else -> throw RuntimeEvaluationException("Skill cooldown runtime value is not Duration")
            }
            val key = CooldownKey(skill.id, casterKey)
            val readyAt = cooldowns[key] ?: 0L
            if (currentTick < readyAt) return SkillStartResult.Rejected("Skill is on cooldown; wait ${readyAt - currentTick} ticks", OperationCode.COOLDOWN)

            val group = CastingGroup(casterKey, skill.casting.group)
            val linkedParent = parent?.takeIf { linkedToParent }
            val replaced = when (skill.casting.concurrency) {
                CastingConcurrency.PARALLEL -> emptySet()
                CastingConcurrency.REJECT -> {
                    if (conflicts(group, linkedParent).any()) {
                        return SkillStartResult.Rejected("Casting group is already active: ${group.name}", OperationCode.GROUP_BUSY)
                    }
                    emptySet()
                }
                CastingConcurrency.REPLACE -> linkedSubtree(conflicts(group, linkedParent).asIterable())
            }
            if (!hasCapacity(replaced, linkedParent)) {
                return SkillStartResult.Rejected("Maximum active skill scopes reached: ${limits.maxActiveExecutions}", OperationCode.CAPACITY)
            }
            if (replaced.isNotEmpty()) {
                // 清理回调可能再次施法。预留容量，并在换掉最后一个联动子技能时暂时保留父作用域。
                pendingReplacementParents.add(linkedParent?.executionId)
                try {
                    cancelScopes(replaced, "Replaced by skill ${skill.id}")
                } finally {
                    pendingReplacementParents.removeAt(pendingReplacementParents.lastIndex)
                }
            }
            // 替换过程可能触发平台回调，再次确认父实例仍然可用。
            if (linkedParent != null && !acceptsChildren(linkedParent)) {
                return SkillStartResult.Rejected("Parent skill execution was cancelled during replacement", OperationCode.PARENT_INACTIVE)
            }
            val execution = SkillExecution(id, skill, context, limits)
            val scope = Scope(execution, linkedParent != null, currentTick, nextOrder++, group)
            scopes[id] = scope
            executions[id] = execution
            scopesByGroup.getOrPut(group) { linkedSetOf() }.add(scope)
            casters.add(scope.order, context.caster)
            runnable.add(scope)
            if (linkedParent != null) children.getOrPut(linkedParent.executionId) { linkedSetOf() }.add(id)
            if (cooldownTicks > 0) cooldowns[key] = if (Long.MAX_VALUE - currentTick < cooldownTicks) Long.MAX_VALUE else currentTick + cooldownTicks
            return SkillStartResult.Started(execution)
        } catch (error: RuntimeEvaluationException) {
            return SkillStartResult.Rejected("Skill start failed: ${error.message}")
        }
    }

    fun tick(tick: Long = currentTick + 1, beforeResume: () -> Unit = {}): List<RuntimeEvent> {
        require(tick >= currentTick) { "Runtime tick cannot move backwards" }
        currentTick = tick
        beforeResume()
        val batch = takeRunnable(tick)
        if (batch.isEmpty()) return drainEvents()
        val events = mutableListOf<RuntimeEvent>()
        events += drainEvents()
        batch.forEach { scope ->
            val execution = scope.execution
            if (scope.terminalState != null) return@forEach
            val result = execution.resume(tick)
            // 同步事件或替换可能在一次动作内部取消当前实例，不能再把它标记为完成。
            if (scope.terminalState != null) return@forEach
            when (result) {
                is ResumeResult.NotReady -> waitUntil(scope, checkNotNull(execution.waitingUntilTick))
                is ResumeResult.Suspended -> {
                    waitUntil(scope, result.resumeAtTick)
                    events += RuntimeEvent.Suspended(execution.id, result.resumeAtTick, result.steps)
                }
                is ResumeResult.BudgetYielded -> {
                    runnable.add(scope)
                    events += RuntimeEvent.BudgetYielded(execution.id, result.steps)
                }
                is ResumeResult.Completed -> {
                    executions.remove(execution.id)
                    scope.terminalState = ExecutionState.COMPLETED
                    events += RuntimeEvent.Completed(execution.id, result.steps)
                    prune(execution.id)
                }
                is ResumeResult.Cancelled -> cancelExecution(execution.id, result.reason)
                is ResumeResult.Failed -> {
                    executions.remove(execution.id)
                    scope.terminalState = ExecutionState.FAILED
                    scope.reason = result.message
                    val location = execution.currentLocation
                    events += RuntimeEvent.Failed(execution.id, "${execution.skill.source}:${location.line}:${location.column}: ${result.message}", result.steps)
                    cancelScopes(linkedSubtree(children[execution.id]?.toList().orEmpty()), "Parent execution failed: ${execution.id}")
                    if (scope.policy.cleanupOnCancel) effects.cleanup(scope.id)
                    prune(scope.id)
                }
            }
        }
        events += drainEvents()
        return events
    }

    private fun takeRunnable(tick: Long): List<Scope> {
        // 冻结本批次，动作中新建或用完步数的实例留给下一轮。
        var batch = if (runnable.isEmpty) null else runnable.also { runnable = ResumeQueue() }
        while (waitingByTick.isNotEmpty() && waitingByTick.firstKey() <= tick) {
            val due = waitingByTick.pollFirstEntry().value
            if (due === lastWaitQueue) lastWaitQueue = null
            if (batch == null) batch = due else batch.merge(due)
        }
        return batch?.take().orEmpty()
    }

    private fun waitUntil(scope: Scope, due: Long) {
        val last = lastWaitQueue
        val queue = if (last != null && last.dueTick == due) last else {
            waitingByTick.getOrPut(due) { ResumeQueue(due) }.also { lastWaitQueue = it }
        }
        queue.add(scope)
        scope.execution.onWaitEnded = onExternalWake
    }

    private fun unschedule(scope: Scope) {
        val queue = scope.queue ?: return
        queue.remove(scope)
        scope.execution.onWaitEnded = null
        if (queue.dueTick != null && queue.isEmpty) {
            waitingByTick.remove(queue.dueTick)
            if (queue === lastWaitQueue) lastWaitQueue = null
        }
    }

    fun cancel(executionId: UUID, reason: String = "Execution cancelled"): Boolean = cancelExecution(executionId, reason).isNotEmpty()

    fun cancelExecution(executionId: UUID, reason: String = "Execution cancelled"): List<UUID> =
        cancelScopes(linkedSubtree(listOf(executionId)), reason)

    fun cancelForPhaseChange(casterKey: String, previousPhase: String): List<UUID> {
        val ids = scopes.values.filter {
            it.context.casterKey == casterKey && it.policy.cancelOnPhaseChange &&
                it.context.phase == previousPhase
        }.map { it.id }
        return cancelScopes(linkedSubtree(ids), "Phase changed from $previousPhase")
    }

    fun interruptByCaster(casterKey: String, reason: String): List<UUID> {
        val ids = scopes.values.filter { it.context.casterKey == casterKey }.map { it.id }
        return cancelScopes(linkedSubtree(ids), reason, forceCleanup = true)
    }

    fun cancelByCaster(casterKey: String, reason: String = "Caster lifecycle ended"): List<UUID> {
        val cancelled = interruptByCaster(casterKey, reason)
        states.remove(casterKey)
        targetStates.remove(casterKey)
        stateWorlds.remove(casterKey)
        cooldowns.keys.removeAll { it.casterKey == casterKey }
        return cancelled
    }

    fun cancelByWorld(worldKey: String, reason: String = "World unloaded", preserveCaster: (String) -> Boolean = { false }): List<UUID> {
        val ids = scopes.values.filter { it.context.worldKey == worldKey && !preserveCaster(it.context.casterKey) }.map { it.id }
        val cancelled = cancelScopes(linkedSubtree(ids), reason, forceCleanup = true)
        stateWorlds.filter { it.value == worldKey && !preserveCaster(it.key) }.keys.toList().forEach { caster ->
            states.remove(caster)
            stateWorlds.remove(caster)
            cooldowns.keys.removeAll { it.casterKey == caster }
        }
        worldStates.remove(worldKey)
        return cancelled
    }

    fun cancelAll(reason: String = "Runtime disabled"): List<UUID> {
        val cancelled = cancelScopes(scopes.keys.toSet(), reason, forceCleanup = true)
        states.clear()
        stateWorlds.clear()
        targetStates.clear()
        worldStates.clear()
        globalState.clear()
        cooldowns.clear()
        return cancelled
    }

    private fun cancelScopes(ids: Set<UUID>, reason: String, forceCleanup: Boolean = false): List<UUID> {
        val selected = ids.mapNotNull(scopes::get).filter { it.terminalState != ExecutionState.CANCELLED || forceCleanup }
        // 先终止整个子树，再清理资源，防止清理回调重新启动被取消的父实例。
        selected.forEach { scope ->
            executions.remove(scope.id)
            unschedule(scope)
            scope.execution.cancel(reason)
            scope.terminalState = ExecutionState.CANCELLED
            scope.reason = reason
            pendingEvents += RuntimeEvent.Cancelled(scope.id, reason)
            prune(scope.id)
        }
        selected.asReversed().forEach { scope ->
            if (forceCleanup || scope.policy.cleanupOnCancel) effects.cleanup(scope.id)
        }
        return selected.map { it.id }
    }

    private fun linkedSubtree(roots: Iterable<UUID>): Set<UUID> {
        val found = linkedSetOf<UUID>()
        fun visit(id: UUID) {
            if (id !in scopes || !found.add(id)) return
            children[id]?.toList()?.forEach(::visit)
        }
        roots.forEach(::visit)
        return found
    }

    private fun ancestors(id: UUID): Set<UUID> {
        val result = linkedSetOf<UUID>()
        var current: UUID? = id
        while (current != null && result.add(current)) {
            val scope = scopes[current]
            current = if (scope?.linkedToParent == true) scope.context.parentExecutionId else null
        }
        return result
    }

    private fun isBusy(id: UUID): Boolean = id in executions || children[id]?.any(::isBusy) == true

    private fun conflicts(group: CastingGroup, parent: RuntimeContext?): Sequence<UUID> {
        val members = scopesByGroup[group] ?: return emptySequence()
        val exempt = parent?.let { ancestors(it.executionId) }.orEmpty()
        return members.asSequence().map { it.id }.filter { it !in exempt && isBusy(it) }
    }

    private fun hasCapacity(cancelled: Set<UUID>, linkedParent: RuntimeContext?): Boolean {
        val limit = limits.maxActiveExecutions - pendingReplacementParents.size
        if (scopes.size < limit) return true
        // 普通启动直接使用作用域数。清理回调期间，已释放的作用域可能还没走到 prune。
        if (cancelled.isEmpty() && !effects.inCleanup) return false
        val retained = mutableMapOf<UUID, Boolean>()
        fun remains(id: UUID): Boolean = retained.getOrPut(id) {
            val scope = scopes.getValue(id)
            val active = id in executions && id !in cancelled
            val retainedEffects = effects.count(id) > 0 && (id !in cancelled || !scope.policy.cleanupOnCancel)
            active || retainedEffects || id == linkedParent?.executionId || id in pendingReplacementParents ||
                children[id]?.any(::remains) == true
        }
        // 正常满员时只需释放一个名额，检查本次替换的子树即可。
        if (!effects.inCleanup && scopes.size == limit) return cancelled.any { !remains(it) }
        return scopes.keys.count(::remains) < limit
    }

    private fun prune(id: UUID) {
        val scope = scopes[id] ?: return
        if (id in executions || effects.count(id) > 0 || !children[id].isNullOrEmpty()) return
        if (scope.terminalState == ExecutionState.COMPLETED && id in pendingReplacementParents) return
        scopes.remove(id)
        val members = scopesByGroup.getValue(scope.castingGroup)
        members.remove(scope)
        if (members.isEmpty()) scopesByGroup.remove(scope.castingGroup)
        casters.remove(scope.order, scope.context.caster)
        children.remove(id)
        if (scope.linkedToParent) scope.context.parentExecutionId?.let { parent ->
            children[parent]?.remove(id)
            if (children[parent].isNullOrEmpty()) children.remove(parent)
            prune(parent)
        }
    }

    private fun drainEvents(): List<RuntimeEvent> = pendingEvents.toList().also { pendingEvents.clear() }

    private fun bindSkillParameters(skill: TypedSkill, context: RuntimeContext, arguments: Map<String, RuntimeValue>) {
        val known = skill.parameters.map { it.name }.toSet()
        arguments.keys.filterNot { it in known }.forEach { throw RuntimeEvaluationException("Unknown skill argument: $it") }
        skill.parameters.forEach { parameter ->
            val value = arguments[parameter.name]
                ?: parameter.defaultValue?.let { evaluator.evaluate(it, context) }
                ?: throw RuntimeEvaluationException("Missing skill argument: ${parameter.name}")
            if (!matches(value, parameter.type)) {
                throw RuntimeEvaluationException("Skill argument '${parameter.name}' has type ${value::class.simpleName}; expected ${parameter.type.displayName}")
            }
            context.variables[parameter.name] = value
        }
    }

    private fun matches(value: RuntimeValue, type: ScriptType): Boolean = when (type) {
        ScriptType.Number -> value is RuntimeValue.NumberValue
        ScriptType.Numeric -> value is RuntimeValue.NumberValue || value is RuntimeValue.PercentageValue
        ScriptType.Text -> value is RuntimeValue.TextValue
        ScriptType.Boolean -> value is RuntimeValue.BooleanValue
        ScriptType.Duration -> value is RuntimeValue.DurationValue
        ScriptType.Percentage -> value is RuntimeValue.PercentageValue
        ScriptType.Entity -> value is RuntimeValue.EntityValue || value == RuntimeValue.NullValue
        ScriptType.Player -> value == RuntimeValue.NullValue || (value is RuntimeValue.EntityValue && value.kind == RuntimeValue.EntityKind.PLAYER)
        ScriptType.Position -> value is RuntimeValue.PositionValue
        ScriptType.Particle -> value is RuntimeValue.ParticleValue
        ScriptType.Unit -> value == RuntimeValue.UnitValue
        ScriptType.OperationResult -> value is RuntimeValue.OperationResultValue
        is ScriptType.ListType -> value is RuntimeValue.ListValue && value.values.all { matches(it, type.elementType) }
        is ScriptType.TypeParameter -> matches(value, type.bound)
        else -> true
    }
}
