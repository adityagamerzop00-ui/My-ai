package com.localagent.universal

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class UniversalEngineTest {
    private class EchoSkill : UniversalSkill {
        override val contract = SkillContract("echo_skill", 1, "Echo", setOf("echo"), setOf("text"), setOf("result"), featureFlag = "echo")
        override suspend fun execute(input: Map<String, String>, workspace: File) = mapOf("result" to input.getValue("text"))
    }
    @Test fun registryDiscoversAndValidatesSkill() = runBlocking {
        val registry = SkillRegistry(); registry.register(EchoSkill())
        assertEquals("echo_skill", registry.forIntent("echo").single().contract.id)
        val result = UniversalExecutionEngine(registry) { it == "echo" }.execute("echo_skill", mapOf("text" to "ok"), Files.createTempDirectory("friday").toFile())
        assertEquals("ok", result["result"])
        assertTrue(runCatching { UniversalExecutionEngine(registry) { true }.execute("echo_skill", emptyMap(), File("/tmp")) }.isFailure)
    }
    @Test fun validatesOrderAndRejectsCycles() {
        val plan = ExecutionPlan("test", "echo_skill", listOf(TaskNode("b", listOf("a")), TaskNode("a", emptyList())))
        assertEquals(listOf("a", "b"), PlanValidator.ordered(plan).map { it.id })
        assertTrue(runCatching { PlanValidator.validate(ExecutionPlan("bad", "echo_skill", listOf(TaskNode("a", listOf("b")), TaskNode("b", listOf("a"))))) }.isFailure)
    }
    @Test fun runtimePressureReducesWorkAndCheckpointPersists() {
        val budget = ResourceManager.budget(RuntimeSnapshot(900, 300, 4, 10))
        assertEquals(1, budget.activeLayerBatch); assertFalse(budget.mayStartHeavyWork)
        val dir = Files.createTempDirectory("checkpoint").toFile(); val store = CheckpointStore(dir)
        store.write("job1", mapOf("n1" to TaskState.COMPLETED))
        assertEquals(TaskState.COMPLETED, store.read("job1")["n1"])
    }
    @Test fun videoDagHasNoCyclesAndAllDependenciesResolve() {
        val ordered = PlanValidator.ordered(VideoProductionPlan.create())
        assertEquals("intent", ordered.first().id); assertEquals("archive", ordered.last().id)
    }
    @Test fun taskExecutorRunsHandlersChecksOutputsRetriesAndCheckpoints() = runBlocking {
        val dir = Files.createTempDirectory("engine").toFile(); val calls = mutableMapOf<String, Int>()
        val plan = ExecutionPlan("exec1", "echo_skill", listOf(
            TaskNode("first", emptyList(), requiredOutputs = setOf("value"), retryPolicy = RetryPolicy(2, 0)),
            TaskNode("second", listOf("first"), requiredInputs = setOf("first.value"), requiredOutputs = setOf("done"))
        ))
        val handlers = mapOf<String, NodeHandler>(
            "first" to NodeHandler { _, _ -> calls["first"] = (calls["first"] ?: 0) + 1; if (calls["first"] == 1) error("transient") else NodeResult(mapOf("value" to "ready")) },
            "second" to NodeHandler { _, context -> NodeResult(mapOf("done" to context.values.getValue("first.value"))) }
        )
        var stored = emptyMap<String, TaskState>()
        val executor = UniversalTaskExecutor(handlers, CheckpointCoordinator { _, states, _ -> stored = states })
        val result = executor.execute(plan, dir)
        assertEquals(TaskState.COMPLETED, result.state); assertEquals(2, calls["first"])
        assertEquals("ready", result.outputs["second.done"]); assertEquals(TaskState.COMPLETED, stored["second"])
    }
}
