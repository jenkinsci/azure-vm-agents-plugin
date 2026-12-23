package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.util.CleanUpAction;
import com.microsoft.azure.vmagent.util.ExecutionEngine;
import hudson.slaves.OfflineCause;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class MaxAgeTest {

    private static AzureVMComputer busyComputer(long ageHours) {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.getNode()).thenReturn(agent);
        when(computer.isAcceptingTasks()).thenReturn(true);
        when(agent.getCreationTime()).thenReturn(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(ageHours));
        return computer;
    }

    @Test
    void agentOlderThanTheMaximumAgeIsRetired() {
        AzureVMCloudRetensionStrategy strategy = new AzureVMCloudRetensionStrategy(30);
        strategy.setMaxAgeHours(24);
        AzureVMComputer computer = busyComputer(25);

        strategy.check(computer, mock(ExecutionEngine.class));

        verify(computer).setAcceptingTasks(false);
        verify(computer.getNode()).retire(any());
    }

    @Test
    void agentAUserTookOfflineIsKeptForThem() {
        AzureVMCloudRetensionStrategy strategy = new AzureVMCloudRetensionStrategy(30);
        strategy.setMaxAgeHours(24);
        AzureVMComputer computer = busyComputer(25);
        when(computer.isSetOfflineByUser()).thenReturn(true);

        strategy.check(computer, mock(ExecutionEngine.class));

        verify(computer, never()).setAcceptingTasks(false);
        verify(computer.getNode(), never()).retire(any());
    }

    @Test
    void youngerAgentsAndNoMaximumKeepTheAgent() {
        AzureVMCloudRetensionStrategy strategy = new AzureVMCloudRetensionStrategy(30);
        strategy.setMaxAgeHours(24);
        AzureVMComputer young = busyComputer(2);
        strategy.check(young, mock(ExecutionEngine.class));
        verify(young, never()).setAcceptingTasks(false);

        AzureVMComputer old = busyComputer(1000);
        new AzureVMCloudRetensionStrategy(30).check(old, mock(ExecutionEngine.class));
        verify(old, never()).setAcceptingTasks(false);
        assertThat(new AzureVMCloudRetensionStrategy(30).getMaxAgeHours(), is(0));
    }

    @Test
    void anAgentWhoseIdleShutdownStillFailsAfterItsRetriesIsSetForDeletion() throws Exception {
        AzureVMAgent agent = mock(AzureVMAgent.class);

        AzureVMCloudRetensionStrategy.deleteIfItFails(agent, () -> {
            throw new IllegalStateException("deallocation failed");
        }, new com.microsoft.azure.vmagent.retry.NoRetryStrategy()).call();

        verify(agent).setCleanUpAction(org.mockito.ArgumentMatchers.eq(CleanUpAction.DELETE), any());
    }

    @Test
    void anIdleAgentIsShutDownAndBlockedInOneStepUnderItsLock() throws Exception {
        AzureVMComputer computer = busyComputer(1);
        when(computer.isIdle()).thenReturn(true);
        when(computer.isOnline()).thenReturn(true);
        when(computer.getIdleStartMilliseconds()).thenReturn(0L);
        AzureVMAgent agent = computer.getNode();
        when(agent.isShutdownOnIdle()).thenReturn(true);
        ExecutionEngine engine = mock(ExecutionEngine.class);
        org.mockito.ArgumentCaptor<java.util.concurrent.Callable<Void>> task =
                org.mockito.ArgumentCaptor.forClass(java.util.concurrent.Callable.class);

        new AzureVMCloudRetensionStrategy(1).check(computer, engine);
        verify(engine).executeAsync(task.capture(), any());
        task.getValue().call();

        // so that an agent being started again is neither shut down nor left blocked
        verify(agent).shutdownAndBlockCleanUp(any());
        verify(agent, never()).blockCleanUpAction();
    }

    @Test
    void aQueuedCleanUpLeavesAnAgentThatTookABuildSinceItWasQueued() throws Exception {
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(agent.getNodeName()).thenReturn("linux-1");
        AzureVMComputer computer = mock(AzureVMComputer.class);
        when(agent.toComputer()).thenReturn(computer);
        when(agent.getCleanUpAction()).thenReturn(CleanUpAction.SHUTDOWN);
        when(computer.isIdle()).thenReturn(false);

        AzureVMAgentCleanUpTask.cleanUpTask(agent, java.util.logging.Level.FINE).call();
        verify(agent, never()).shutdownAndBlockCleanUp(any());

        when(computer.isIdle()).thenReturn(true);
        AzureVMAgentCleanUpTask.cleanUpTask(agent, java.util.logging.Level.FINE).call();
        verify(agent).shutdownAndBlockCleanUp(any());
    }

    @Test
    void anIdleRetiredAgentIsTakenOfflineForTheCleanUpWhenIdleAgentsAreKept() {
        AzureVMComputer computer = busyComputer(2);
        when(computer.isIdle()).thenReturn(true);
        when(computer.isOnline()).thenReturn(true);
        // such as one whose init script a restart cut short, which connected again
        when(computer.getNode().isRetired()).thenReturn(true);

        new AzureVMCloudRetensionStrategy(0).check(computer, mock(ExecutionEngine.class));

        verify(computer).setTemporaryOfflineCause(any(OfflineCause.IdleOfflineCause.class));
    }

    @Test
    void anIdleRetiredAgentIsTakenOfflineForTheCleanUpByTheOtherStrategiesToo() {
        AzureVMComputer once = busyComputer(2);
        when(once.isIdle()).thenReturn(true);
        when(once.isOnline()).thenReturn(true);
        when(once.getNode().isRetired()).thenReturn(true);
        AzureVMComputer pool = busyComputer(2);
        when(pool.isIdle()).thenReturn(true);
        when(pool.isOnline()).thenReturn(true);
        when(pool.getNode().isRetired()).thenReturn(true);

        new AzureVMCloudOnceRetentionStrategy().check(once);
        new AzureVMCloudPoolRetentionStrategy(0, 1).check(pool);

        verify(once).setTemporaryOfflineCause(any(OfflineCause.IdleOfflineCause.class));
        verify(pool).setTemporaryOfflineCause(any(OfflineCause.IdleOfflineCause.class));
    }
}
