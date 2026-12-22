package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * A pool agent past the retention time is retired, so that a busy agent is replaced too.
 */
class PoolRetentionTimeTest {

    private static AzureVMComputer busyComputer(long ageHours) {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.getNode()).thenReturn(agent);
        when(computer.isAcceptingTasks()).thenReturn(true);
        when(computer.isIdle()).thenReturn(false);
        when(agent.getCreationTime()).thenReturn(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(ageHours));
        return computer;
    }

    @Test
    void busyAgentPastTheRetentionTimeIsRetired() {
        AzureVMComputer computer = busyComputer(25);

        assertThat(new AzureVMCloudPoolRetentionStrategy(24, 1).retireIfRetentionTimeReached(computer), is(true));

        verify(computer).setAcceptingTasks(false);
        verify(computer.getNode()).retire(any());
    }

    @Test
    void youngerAgentsAndNoRetentionTimeKeepTheAgent() {
        AzureVMComputer young = busyComputer(2);
        assertThat(new AzureVMCloudPoolRetentionStrategy(24, 1).retireIfRetentionTimeReached(young), is(false));
        verify(young.getNode(), never()).retire(any());

        AzureVMComputer old = busyComputer(1000);
        assertThat(new AzureVMCloudPoolRetentionStrategy(0, 1).retireIfRetentionTimeReached(old), is(false));
        verify(old.getNode(), never()).retire(any());
    }

    @Test
    void busyAgentOfAChangedTemplateIsRetired() {
        AzureVMComputer computer = busyComputer(1);

        AzureVMCloudPoolRetentionStrategy.retireForChangedTemplate(computer);

        verify(computer).setAcceptingTasks(false);
        verify(computer.getNode()).retire(any());

        AzureVMComputer takenOffline = busyComputer(1);
        when(takenOffline.isSetOfflineByUser()).thenReturn(true);
        AzureVMCloudPoolRetentionStrategy.retireForChangedTemplate(takenOffline);
        verify(takenOffline.getNode(), never()).retire(any());
    }

    @Test
    void agentAUserTookOfflineIsKeptForThem() {
        AzureVMComputer computer = busyComputer(25);
        when(computer.isSetOfflineByUser()).thenReturn(true);

        assertThat(new AzureVMCloudPoolRetentionStrategy(24, 1).retireIfRetentionTimeReached(computer), is(false));

        verify(computer, never()).setAcceptingTasks(false);
        verify(computer.getNode(), never()).retire(any());
    }
}
