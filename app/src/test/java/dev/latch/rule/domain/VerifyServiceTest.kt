package dev.latch.rule.domain

import dev.latch.rule.core.log.EventAction
import dev.latch.rule.core.log.EventLog
import dev.latch.rule.core.log.EventSource
import dev.latch.rule.core.log.LatchEvent
import dev.latch.rule.core.model.Capability
import dev.latch.rule.core.model.OpMode
import dev.latch.rule.core.model.Rule
import dev.latch.rule.core.model.RuleDocument
import dev.latch.rule.core.model.RuleGroup
import dev.latch.rule.core.result.ShellResult
import dev.latch.rule.data.ResultStore
import dev.latch.rule.data.RuleLoadResult
import dev.latch.rule.data.RuleStore
import dev.latch.rule.data.VerificationSnapshot
import dev.latch.rule.engine.RuleEngine
import dev.latch.rule.privilege.PrivilegeBroker
import dev.latch.rule.privilege.PrivilegeStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VerifyServiceTest {

    private val rule = Rule(
        id = "rule-camera",
        name = "禁止相机",
        targetPackage = "com.example.app",
        capability = Capability.AppOp("CAMERA", OpMode.IGNORE),
    )

    @Test
    fun `drift is repaired and batch events keep one outcome per rule`() = runBlocking {
        val broker = DriftThenAppliedBroker()
        val events = RecordingEventLog()
        val resultStore = InMemoryResultStore()
        val service = VerifyService(
            InMemoryRuleStore(RuleDocument(groups = listOf(RuleGroup("g", "组", "", listOf(rule))))),
            resultStore,
            RuleEngine(broker),
            events,
        )

        val report = service.verifyAndRepair(EventSource.UI)

        assertEquals(1, report.checked)
        assertEquals(1, report.repaired)
        assertEquals(0, report.remainingDrifted)
        assertEquals(0, report.remainingFailed)
        assertEquals("APPLIED", resultStore.snapshot.results.getValue(rule.id).state.name)

        val verifyBatch = events.all().single { it.action == EventAction.VERIFY && it.ruleId == null }
        assertEquals("drifted", verifyBatch.outcome)
        assertTrue(verifyBatch.detail!!.contains("checked=1 applied=0 drifted=1 failed=0"))

        val repairBatch = events.all().single { it.action == EventAction.REPAIR && it.ruleId == null }
        assertEquals("ok", repairBatch.outcome)
        val detail = repairBatch.detail.orEmpty()
        assertTrue(detail.contains("checked=1 applied=1 drifted=0 failed=0"))
        assertTrue(detail.contains("repaired=1"))
    }

    private class DriftThenAppliedBroker : PrivilegeBroker {

        private var applied = false

        override fun status(): PrivilegeStatus = PrivilegeStatus.READY

        override suspend fun execute(command: String): ShellResult = when (command) {
            "cmd appops set --uid com.example.app CAMERA ignore" -> {
                applied = true
                ShellResult(0, "", "")
            }
            "cmd appops get com.example.app CAMERA" -> {
                val mode = if (applied) "ignore" else "allow"
                ShellResult(0, "Uid mode: CAMERA: $mode", "")
            }
            else -> ShellResult(1, "", "unexpected command: $command")
        }
    }

    private class RecordingEventLog : EventLog {
        private val recorded = mutableListOf<LatchEvent>()

        override suspend fun record(event: LatchEvent) {
            recorded += event
        }

        fun all(): List<LatchEvent> = recorded.toList()
    }

    private class InMemoryRuleStore(private val document: RuleDocument) : RuleStore {
        override fun load(): RuleLoadResult = RuleLoadResult.Success(document)

        override fun save(document: RuleDocument) = Unit
    }

    private class InMemoryResultStore : ResultStore {
        var snapshot = VerificationSnapshot()

        override fun load(): VerificationSnapshot = snapshot

        override fun save(snapshot: VerificationSnapshot) {
            this.snapshot = snapshot
        }
    }
}
