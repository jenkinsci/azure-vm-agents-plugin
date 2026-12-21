package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.util.CleanUpAction;
import hudson.model.Executor;
import org.junit.jupiter.api.Test;

class MaxUsesTest {

    @Test
    void agentIsRetiredAfterItsMaximumNumberOfBuilds() {
        AzureVMCloudRetensionStrategy strategy = new AzureVMCloudRetensionStrategy(30);
        strategy.setMaxUses(2);
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(agent.countUse()).thenReturn(1, 2);
        when(computer.getNode()).thenReturn(agent);
        Executor executor = mock(Executor.class);
        when(executor.getOwner()).thenReturn(computer);

        strategy.taskAccepted(executor, null);
        verify(computer, never()).setAcceptingTasks(false);

        strategy.taskAccepted(executor, null);
        verify(computer).setAcceptingTasks(false);
        verify(agent).setCleanUpAction(eq(CleanUpAction.DELETE), any());
    }

    @Test
    void noLimitByDefault() {
        AzureVMCloudPoolRetentionStrategy strategy = new AzureVMCloudPoolRetentionStrategy(24, 1);
        assertThat(strategy.getMaxUses(), is(0));
        AzureVMComputer computer = mock(AzureVMComputer.class);
        Executor executor = mock(Executor.class);
        when(executor.getOwner()).thenReturn(computer);

        strategy.taskAccepted(executor, null);

        verify(computer, never()).getNode();
        strategy.setMaxUses(-3);
        assertThat(strategy.getMaxUses(), is(0));
    }
}
